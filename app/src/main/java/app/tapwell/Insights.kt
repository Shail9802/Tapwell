package app.tapwell

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

/**
 * On-device habit insights. Everything here is plain arithmetic (counts, medians and shares) over the phone's own
 * history; there is no machine-learning model, and nothing is sent anywhere.
 *
 * Habit logs are kept for 90 days, so a compact per-habit, per-day summary keeps a year of patterns:
 * completions by hour, when the daily goal was met, timing against the reminder, how each log was made and the
 * gaps between logs.
 */
internal data class DaySummary(
    val count: Int = 0,
    /** Completions per local hour, 24 entries. */
    val hours: List<Int> = List(24) { 0 },
    val millilitres: Int = 0,
    /** Minute of the day the daily goal was first met, or null. */
    val goalMinute: Int? = null,
    /** Logs with a known due time, their summed offset in minutes (late positive) and how many were within 10 min. */
    val timed: Int = 0,
    val offsetSum: Int = 0,
    val onTime: Int = 0,
    val sources: Map<HabitLogSource, Int> = emptyMap(),
    /** Minutes between consecutive logs on this day (gaps over six hours are ignored). */
    val gapCount: Int = 0,
    val gapSum: Int = 0,
    /**
     * Reminder-timed logs by the local hour they were due, and how many of those waited [LATE_MINUTES] or more.
     * Logs due inside a quiet-hours or meal pause aren't counted, so a working pause doesn't look like a delay.
     */
    val dueHours: List<Int> = List(24) { 0 },
    val lateHours: List<Int> = List(24) { 0 }
) {
    init {
        require(hours.size == 24 && count >= 0 && hours.all { it >= 0 })
        require(dueHours.size == 24 && lateHours.size == 24 && dueHours.all { it >= 0 } && lateHours.all { it >= 0 })
        require(goalMinute == null || goalMinute in 0 until 1440)
    }
}

internal typealias HabitDays = Map<String, Map<LocalDate, DaySummary>>

internal const val DAILY_RETENTION_DAYS = 400L
/** A reminder answered this late counts towards a possible meal break at that hour. */
internal const val LATE_MINUTES = 20
/** Offsets are capped so one overnight quiet period can't swamp the averages. */
private const val OFFSET_CAP = 180

/** Signed minutes between a log and the time it was due; positive is late. */
internal fun dueOffsetMinutes(time: Long, dueAt: Long): Int = ((time - dueAt) / 60_000.0).roundToInt()

private fun minuteOfDay(time: Long, offsetSeconds: Int, zone: ZoneId): Pair<LocalDate, Int> {
    val local = Instant.ofEpochMilli(time).atZone(runCatching { ZoneOffset.ofTotalSeconds(offsetSeconds) }.getOrNull() ?: zone)
    return local.toLocalDate() to local.hour * 60 + local.minute
}

/** Adds one log to the summary. [previousTime] is the habit's previous log on the same day, if any. */
internal fun HabitDays.record(
    entry: HabitLogEntry, previousTime: Long?, goalMetNow: Boolean, today: LocalDate, zone: ZoneId = ZoneId.systemDefault(),
    duePaused: Boolean = false
): HabitDays {
    val (day, minute) = minuteOfDay(entry.time, entry.offsetSeconds, zone)
    val days = this[entry.habitId].orEmpty()
    val old = days[day] ?: DaySummary()
    val offset = entry.dueAt?.let { dueOffsetMinutes(entry.time, it).coerceIn(-OFFSET_CAP, OFFSET_CAP) }
    val gap = previousTime?.let { ((entry.time - it) / 60_000).toInt() }?.takeIf { it in 1..360 }
    val dueHour = entry.dueAt?.takeIf { !duePaused }?.let { minuteOfDay(it, entry.offsetSeconds, zone).second / 60 }
    val updated = old.copy(
        count = old.count + 1,
        hours = old.hours.toMutableList().also { it[minute / 60]++ },
        millilitres = old.millilitres + (entry.millilitres ?: 0),
        goalMinute = old.goalMinute ?: minute.takeIf { goalMetNow },
        timed = old.timed + if (offset != null) 1 else 0,
        offsetSum = old.offsetSum + (offset ?: 0),
        onTime = old.onTime + if (offset != null && abs(offset) <= 10) 1 else 0,
        sources = old.sources + (entry.source to (old.sources[entry.source] ?: 0) + 1),
        gapCount = old.gapCount + if (gap != null) 1 else 0,
        gapSum = old.gapSum + (gap ?: 0),
        dueHours = if (dueHour == null) old.dueHours else old.dueHours.toMutableList().also { it[dueHour]++ },
        lateHours = if (dueHour == null || (offset ?: 0) < LATE_MINUTES) old.lateHours
            else old.lateHours.toMutableList().also { it[dueHour]++ }
    )
    val oldest = today.minusDays(DAILY_RETENTION_DAYS)
    return this + (entry.habitId to (days + (day to updated)).filterKeys { !it.isBefore(oldest) })
}

/** Starts the summary from the logs the phone still keeps. Water days use the current goal. */
internal fun habitDaysFromLogs(
    logs: List<HabitLogEntry>, waterGoalMl: Int, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()
): HabitDays {
    var result: HabitDays = emptyMap()
    for ((_, entries) in logs.groupBy { it.habitId }) {
        val sorted = entries.sortedBy { it.time }
        var previous: HabitLogEntry? = null
        var dayMl = 0
        var goalDay: LocalDate? = null
        for (entry in sorted) {
            val day = entry.localDate(zone)
            val sameDay = previous?.localDate(zone) == day
            dayMl = (if (sameDay) dayMl else 0) + (entry.millilitres ?: 0)
            val met = if (entry.habitId == Habit.WATER.id) dayMl >= waterGoalMl else true
            val firstMet = met && goalDay != day
            if (firstMet) goalDay = day
            result = result.record(entry, previous?.time?.takeIf { sameDay }, firstMet, today, zone)
            previous = entry
        }
    }
    return result
}

/** Merges two summaries: for a day both have, the one with more logs wins. */
internal fun mergeHabitDays(phone: HabitDays, backup: HabitDays): HabitDays =
    (phone.keys + backup.keys).associateWith { id ->
        val mine = phone[id].orEmpty()
        val theirs = backup[id].orEmpty()
        (mine.keys + theirs.keys).associateWith { day ->
            val a = mine[day]
            val b = theirs[day]
            if (a == null) b!! else if (b == null || a.count >= b.count) a else b
        }
    }

internal fun encodeHabitDays(days: HabitDays): String = JSONObject().apply {
    for ((id, byDay) in days.toSortedMap()) put(id, JSONObject().apply {
        for ((day, s) in byDay.toSortedMap()) put(day.toString(), JSONObject().apply {
            put("n", s.count)
            put("h", JSONArray(s.hours))
            if (s.millilitres > 0) put("ml", s.millilitres)
            s.goalMinute?.let { put("goal", it) }
            if (s.timed > 0) put("timed", s.timed).put("offset", s.offsetSum).put("onTime", s.onTime)
            put("src", JSONObject().apply { for ((source, n) in s.sources) put(source.name, n) })
            if (s.gapCount > 0) put("gaps", s.gapCount).put("gapSum", s.gapSum)
            if (s.dueHours.any { it > 0 }) put("dh", JSONArray(s.dueHours)).put("lh", JSONArray(s.lateHours))
        })
    })
}.toString()

internal fun decodeHabitDays(encoded: String): HabitDays {
    require(encoded.length <= 2 * 1024 * 1024)
    val json = JSONObject(encoded)
    require(json.length() <= 500)
    return json.keys().asSequence().associateWith { id ->
        require(id.length in 1..64)
        val byDay = json.getJSONObject(id)
        require(byDay.length() <= 1000)
        byDay.keys().asSequence().associate { key ->
            val d = byDay.getJSONObject(key)
            val hours = d.getJSONArray("h").let { array -> (0 until array.length()).map { array.getInt(it) } }
            val src = d.optJSONObject("src") ?: JSONObject()
            fun hourly(key: String) = d.optJSONArray(key)?.let { array -> (0 until array.length()).map { array.getInt(it) } } ?: List(24) { 0 }
            LocalDate.parse(key) to DaySummary(
                count = d.getInt("n").also { require(it in 0..10_000) },
                hours = hours,
                millilitres = d.optInt("ml").also { require(it in 0..1_000_000) },
                goalMinute = if (d.has("goal")) d.getInt("goal") else null,
                timed = d.optInt("timed").also { require(it >= 0) },
                offsetSum = d.optInt("offset"),
                onTime = d.optInt("onTime").also { require(it >= 0) },
                sources = src.keys().asSequence().mapNotNull { name ->
                    HabitLogSource.entries.firstOrNull { it.name == name }?.let { it to src.getInt(name).also { n -> require(n >= 0) } }
                }.toMap(),
                gapCount = d.optInt("gaps").also { require(it >= 0) },
                gapSum = d.optInt("gapSum").also { require(it >= 0) },
                dueHours = hourly("dh"),
                lateHours = hourly("lh")
            )
        }
    }
}

// ---------- Insights ----------

internal data class TimeWindow(val startHour: Int, val share: Float)

internal enum class Pace { AHEAD, ON_TRACK, BEHIND }

internal data class HabitInsights(
    /** Days from the first logged day through yesterday (at most a year). */
    val spanDays: Int,
    val loggedDays: Int,
    val goalDays: Int,
    val enoughData: Boolean,
    /** Up to two busiest two-hour windows. */
    val peaks: List<TimeWindow>,
    val hours: List<Int>,
    val weekdayRate: Float?,
    val weekendRate: Float?,
    val toughestDay: DayOfWeek?,
    /** Median minute of the day the goal was met. */
    val typicalGoalMinute: Int?,
    /** Today's position against the usual count by this hour; null when today is already done or data is thin. */
    val pace: Pace?,
    val usualByNow: Int?,
    val averageOffset: Int?,
    val onTimeShare: Float?,
    val sourceShares: List<Pair<HabitLogSource, Float>>,
    val averageGap: Int?
)

internal const val INSIGHT_MIN_SPAN = 14
internal const val INSIGHT_MIN_LOGGED = 7

private fun median(values: List<Int>): Int? = values.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }

/**
 * Patterns for one habit over the last year. [todayCount] and [nowMinute] describe today, which is excluded from
 * the history so a half-finished day never drags the averages down.
 */
internal fun habitInsights(days: Map<LocalDate, DaySummary>, today: LocalDate, nowMinute: Int, todayCount: Int, todayDone: Boolean): HabitInsights {
    val past = days.filterKeys { it.isBefore(today) && !it.isBefore(today.minusDays(365)) }
    val first = past.keys.minOrNull()
    val span = if (first == null) 0 else (today.toEpochDay() - first.toEpochDay()).toInt()
    val logged = past.values.count { it.count > 0 }
    val goalDays = past.filterValues { it.goalMinute != null }
    val enough = span >= INSIGHT_MIN_SPAN && logged >= INSIGHT_MIN_LOGGED

    val hours = List(24) { h -> past.values.sumOf { it.hours[h] } }
    val total = hours.sum()
    val peaks = buildList {
        val taken = mutableSetOf<Int>()
        repeat(2) {
            val best = (0..22).filter { it !in taken && it + 1 !in taken }
                .maxByOrNull { hours[it] + hours[it + 1] } ?: return@repeat
            val share = if (total == 0) 0f else (hours[best] + hours[best + 1]).toFloat() / total
            if (share >= .1f) {
                add(TimeWindow(best, share))
                taken += (best - 1)..(best + 2)
            }
        }
    }

    // Every day in the span counts, so a day with no logs is a missed day.
    val spanDays = if (first == null) emptyList() else (0 until span).map { first.plusDays(it.toLong()) }
    fun rate(filter: (DayOfWeek) -> Boolean): Float? {
        val chosen = spanDays.filter { filter(it.dayOfWeek) }
        return if (chosen.isEmpty()) null else chosen.count { days[it]?.goalMinute != null }.toFloat() / chosen.size
    }
    val weekend = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
    val toughest = DayOfWeek.entries.mapNotNull { dow ->
        val chosen = spanDays.filter { it.dayOfWeek == dow }
        if (chosen.size < 2) null else dow to chosen.count { days[it]?.goalMinute != null }.toFloat() / chosen.size
    }.minByOrNull { it.second }?.first

    val typical = median(goalDays.values.mapNotNull { it.goalMinute })
    // The usual count by the end of the current hour on days the goal was met.
    val usualByNow = if (goalDays.size < 5) null else median(goalDays.values.map { s -> s.hours.take(nowMinute / 60 + 1).sum() })
    val pace = when {
        todayDone || usualByNow == null || !enough -> null
        todayCount > usualByNow -> Pace.AHEAD
        todayCount >= usualByNow -> Pace.ON_TRACK
        else -> Pace.BEHIND
    }

    val timed = past.values.sumOf { it.timed }
    val sources = past.values.flatMap { it.sources.entries }.groupBy({ it.key }, { it.value }).mapValues { it.value.sum() }
    val sourceTotal = sources.values.sum()
    val gaps = past.values.sumOf { it.gapCount }
    return HabitInsights(
        spanDays = span, loggedDays = logged, goalDays = goalDays.size, enoughData = enough,
        peaks = peaks, hours = hours,
        weekdayRate = rate { it !in weekend }, weekendRate = rate { it in weekend }, toughestDay = toughest,
        typicalGoalMinute = typical, pace = pace, usualByNow = usualByNow,
        averageOffset = if (timed >= 5) (past.values.sumOf { it.offsetSum }.toFloat() / timed).roundToInt() else null,
        onTimeShare = if (timed >= 5) past.values.sumOf { it.onTime }.toFloat() / timed else null,
        sourceShares = sources.entries.sortedByDescending { it.value }.map { it.key to it.value.toFloat() / sourceTotal },
        averageGap = if (gaps >= 10) (past.values.sumOf { it.gapSum }.toFloat() / gaps).roundToInt() else null
    )
}

/**
 * A reminder interval that matches how often the habit is actually done, offered only when the usual gap differs
 * from the current interval by more than a quarter. Rounded to 5 minutes, between 15 minutes and 4 hours.
 */
internal fun suggestedIntervalMinutes(insights: HabitInsights, currentMinutes: Int): Int? {
    val gap = insights.averageGap ?: return null
    if (!insights.enoughData || currentMinutes <= 0) return null
    if (abs(gap - currentMinutes).toFloat() / currentMinutes <= .25f) return null
    val suggestion = ((gap + 2) / 5 * 5).coerceIn(15, 240)
    return suggestion.takeIf { it != currentMinutes }
}

/** "10 min", "2 hr", "1 hr 5 min". */
internal fun spanText(minutes: Int): String {
    val size = abs(minutes)
    return if (size < 60) "$size min" else if (size % 60 == 0) "${size / 60} hr" else "${size / 60} hr ${size % 60} min"
}

/** "10 min late", "5 min early", "On time", "1 hr 5 min late". */
internal fun dueOffsetText(minutes: Int): String {
    if (abs(minutes) < 1) return "On time"
    return if (minutes > 0) "${spanText(minutes)} late" else "${spanText(minutes)} early"
}
