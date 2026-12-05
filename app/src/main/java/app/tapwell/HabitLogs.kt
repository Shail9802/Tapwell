package app.tapwell

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal enum class HabitLogSource(val label: String) {
    NFC("NFC"),
    REMINDER("Reminder"),
    WIDGET("Widget"),
    APP("App"),
    /** Rebuilt from an earlier version's water journal, which did not record how a drink was logged. */
    IMPORTED("Earlier version")
}

/** Timestamped habit completion entry kept locally for chronological review. */
internal data class HabitLogEntry(
    val id: String,
    val habitId: String,
    val habitTitle: String,
    val time: Long,
    val offsetSeconds: Int,
    val millilitres: Int? = null,
    val source: HabitLogSource = HabitLogSource.APP,
    val tagLabel: String? = null,
    val early: Boolean = false,
    /** When the habit was due at the time of this log; null for entries before 3.5.0 and logs with nothing due. */
    val dueAt: Long? = null
) {
    init {
        require(id.isNotBlank() && habitId.isNotBlank() && habitTitle.isNotBlank() && time > 0)
        require(offsetSeconds in -64_800..64_800)
        require(millilitres == null || millilitres > 0)
        require(dueAt == null || dueAt > 0)
    }

    fun localDate(fallbackZone: ZoneId = ZoneId.systemDefault()): LocalDate {
        val zone = runCatching { ZoneOffset.ofTotalSeconds(offsetSeconds) }.getOrNull() ?: fallbackZone
        return Instant.ofEpochMilli(time).atZone(zone).toLocalDate()
    }
}

internal fun newHabitLogEntry(
    habit: Habit,
    time: Long,
    millilitres: Int? = null,
    source: HabitLogSource = HabitLogSource.APP,
    tagLabel: String? = null,
    early: Boolean = false,
    dueAt: Long? = null,
    zone: ZoneId = ZoneId.systemDefault()
): HabitLogEntry = HabitLogEntry(
    id = UUID.randomUUID().toString(),
    habitId = habit.id,
    habitTitle = habit.title,
    time = time,
    offsetSeconds = zone.rules.getOffset(Instant.ofEpochMilli(time)).totalSeconds,
    millilitres = millilitres,
    source = source,
    tagLabel = tagLabel?.trim()?.takeIf { it.isNotEmpty() },
    early = early,
    dueAt = dueAt?.takeIf { it > 0 }
)

internal fun encodeHabitLogs(entries: List<HabitLogEntry>): String = JSONArray().apply {
    entries.forEach { entry ->
        put(JSONObject().apply {
            put("id", entry.id)
            put("habitId", entry.habitId)
            put("habitTitle", entry.habitTitle)
            put("time", entry.time)
            put("offset", entry.offsetSeconds)
            if (entry.millilitres != null) put("ml", entry.millilitres)
            put("source", entry.source.name)
            if (entry.tagLabel != null) put("tagLabel", entry.tagLabel)
            put("early", entry.early)
            if (entry.dueAt != null) put("due", entry.dueAt)
        })
    }
}.toString()

internal fun decodeHabitLogs(encoded: String): List<HabitLogEntry> {
    val array = runCatching { JSONArray(encoded) }.getOrNull() ?: return emptyList()
    return buildList {
        for (index in 0 until array.length()) {
            val value = array.optJSONObject(index) ?: continue
            val parsed = runCatching {
                val sourceName = value.optString("source", HabitLogSource.APP.name)
                val source = HabitLogSource.entries.firstOrNull { it.name == sourceName } ?: HabitLogSource.APP
                HabitLogEntry(
                    id = value.getString("id"),
                    habitId = value.getString("habitId"),
                    habitTitle = value.getString("habitTitle"),
                    time = value.getLong("time"),
                    offsetSeconds = value.getInt("offset"),
                    millilitres = if (value.has("ml") && !value.isNull("ml")) value.getInt("ml") else null,
                    source = source,
                    tagLabel = value.optString("tagLabel").takeIf { it.isNotBlank() },
                    early = value.optBoolean("early", false),
                    dueAt = if (value.has("due")) value.getLong("due").takeIf { it > 0 } else null
                )
            }.getOrNull()
            if (parsed != null) add(parsed)
        }
    }
}

internal fun retainHabitLogs(entries: List<HabitLogEntry>, now: Long): List<HabitLogEntry> =
    entries.filter { it.time >= now - 90L * 24 * 60 * MINUTE }
        .sortedByDescending { it.time }
        .take(500)

internal fun habitLogsInRange(
    entries: List<HabitLogEntry>,
    firstDay: LocalDate,
    lastDay: LocalDate,
    zone: ZoneId = ZoneId.systemDefault()
): List<HabitLogEntry> = entries
    .filter { entry ->
        val day = entry.localDate(zone)
        day in firstDay..lastDay
    }
    .sortedByDescending { it.time }

/** One habit's slice of the log, so each habit can be reviewed separately. */
internal data class HabitLogGroup(val habitId: String, val title: String, val entries: List<HabitLogEntry>)

/**
 * Groups log entries under their habit, newest first. Every current habit gets a group (possibly empty) in
 * [habits] order; entries whose habit has since been deleted follow under their last recorded title.
 */
internal fun groupHabitLogs(entries: List<HabitLogEntry>, habits: List<Habit>): List<HabitLogGroup> {
    val byHabit = entries.sortedByDescending { it.time }.groupBy { it.habitId }
    val current = habits.map { HabitLogGroup(it.id, it.title, byHabit[it.id].orEmpty()) }
    val known = habits.mapTo(HashSet()) { it.id }
    val removed = byHabit.filterKeys { it !in known }
        .map { (id, list) -> HabitLogGroup(id, list.first().habitTitle, list) }
        .sortedByDescending { it.entries.first().time }
    return current + removed
}

/** One local day of a habit's log, newest entry first. */
internal data class HabitLogDay(val date: LocalDate, val entries: List<HabitLogEntry>) {
    val totalMl: Int get() = entries.sumOf { it.millilitres ?: 0 }
}

/** Splits entries into local days (by each entry's recorded offset), newest day first. */
internal fun habitLogDays(entries: List<HabitLogEntry>, zone: ZoneId = ZoneId.systemDefault()): List<HabitLogDay> =
    entries.sortedByDescending { it.time }
        .groupBy { it.localDate(zone) }
        .map { (date, list) -> HabitLogDay(date, list) }
        .sortedByDescending { it.date }
