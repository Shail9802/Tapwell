package app.tapwell

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

/**
 * Meal times. A logged meal records when you actually started and finished eating. While a meal is going,
 * reminders pause; Water then waits a little longer after you finish. Logged meals tune the meal-break times,
 * separately for workdays and days off. Everything stays on the phone.
 */

internal enum class DayType(val label: String) { WORK("Workdays"), OFF("Days off") }

internal fun dayType(date: LocalDate, workDays: Int): DayType = if (workDays.hasDay(date)) DayType.WORK else DayType.OFF

/** "Mon–Fri", "Sat, Sun", "Mon, Wed, Fri". */
internal fun daysText(days: Int): String {
    val names = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
    val chosen = (0 until 7).filter { days and (1 shl it) != 0 }
    if (chosen.isEmpty()) return "No days"
    if (chosen.size == 7) return "Every day"
    val contiguous = chosen.size >= 3 && chosen.last() - chosen.first() == chosen.size - 1
    return if (contiguous) "${names[chosen.first()]}–${names[chosen.last()]}" else chosen.joinToString(", ") { names[it] }
}

internal data class MealEntry(
    val id: String, val meal: Meal, val start: Long, val end: Long, val offsetSeconds: Int,
    /** True when the meal ended on its own because the "Finished?" question went unanswered. */
    val auto: Boolean = false
) {
    init { require(end > start && end - start <= 6 * 3_600_000L) }
    val minutes: Int get() = ((end - start) / 60_000).toInt()
    fun zone(fallback: ZoneId): ZoneId = runCatching { ZoneOffset.ofTotalSeconds(offsetSeconds) }.getOrNull() ?: fallback
    fun date(fallback: ZoneId): LocalDate = Instant.ofEpochMilli(start).atZone(zone(fallback)).toLocalDate()
}

internal fun newMealEntry(meal: Meal, start: Long, end: Long, auto: Boolean, zone: ZoneId = ZoneId.systemDefault()) = MealEntry(
    UUID.randomUUID().toString(), meal, start, end, zone.rules.getOffset(Instant.ofEpochMilli(start)).totalSeconds, auto)

/** A meal in progress. Tapwell asks whether it's finished at [askAt]; [askedAt] is when it last asked. */
internal data class ActiveMeal(val meal: Meal, val start: Long, val askAt: Long, val askedAt: Long = 0)

/** An unanswered "Finished?" question ends the meal at the time it was asked, after this long. */
internal const val MEAL_ANSWER_MINUTES = 15
internal const val MEAL_DEFAULT_MINUTES = 90
internal const val MEAL_MIN_LOGGED = 5
private const val MEAL_PATTERN_DAYS = 60L

/** Until when a meal in progress keeps reminders paused. */
internal fun ActiveMeal.pausedUntil(): Long = if (askedAt > 0) askedAt + MEAL_ANSWER_MINUTES * 60_000L else askAt

/** The usual length of this meal from recent logged meals, or 1 hr 30 min until there are enough of them. */
internal fun expectedMealMinutes(log: List<MealEntry>, meal: Meal): Int {
    val recent = log.filter { it.meal == meal && !it.auto }.sortedBy { it.start }.takeLast(10)
    if (recent.size < MEAL_MIN_LOGGED) return MEAL_DEFAULT_MINUTES
    return recent.map { it.minutes }.sorted()[recent.size / 2].coerceIn(10, 180)
}

internal data class MealPattern(val meal: Meal, val type: DayType, val startMinute: Int, val endMinute: Int, val meals: Int)

private fun minuteOf(time: Long, zone: ZoneId) = Instant.ofEpochMilli(time).atZone(zone).let { it.hour * 60 + it.minute }

/** Median start and end of this meal on this kind of day, from the last 60 days, once 5 have been logged. */
internal fun mealPattern(log: List<MealEntry>, meal: Meal, type: DayType, workDays: Int, today: LocalDate, zone: ZoneId): MealPattern? {
    val chosen = log.filter {
        val date = it.date(zone)
        it.meal == meal && !it.auto && dayType(date, workDays) == type && date.isBefore(today.plusDays(1)) &&
            !date.isBefore(today.minusDays(MEAL_PATTERN_DAYS))
    }
    if (chosen.size < MEAL_MIN_LOGGED) return null
    val starts = chosen.map { minuteOf(it.start, it.zone(zone)) }.sorted()
    val ends = chosen.map { minuteOf(it.end, it.zone(zone)) }.sorted()
    return MealPattern(meal, type, starts[starts.size / 2], ends[ends.size / 2], chosen.size)
}

/**
 * A meal-break window from logged meals: from the usual start to the usual end, widened to the quarter hour.
 * Offered when it's off by 15 minutes or more from the current window, or the break is off.
 */
internal fun mealWindowFromLog(pattern: MealPattern, current: MealSnooze): Pair<Int, Int>? {
    val start = pattern.startMinute / 15 * 15
    val end = ((pattern.endMinute + 14) / 15 * 15).coerceAtMost(1439)
    if (end <= start) return null
    val differs = abs(start - current.startMinute) >= 15 || abs(end - current.endMinute) >= 15
    return (start to end).takeIf { !current.enabled || differs }
}

internal fun retainMeals(log: List<MealEntry>, now: Long): List<MealEntry> =
    log.filter { now - it.start <= 400L * 86_400_000L }.sortedBy { it.start }.takeLast(1500)

internal fun mergeMealLogs(phone: List<MealEntry>, backup: List<MealEntry>): List<MealEntry> =
    (phone + backup.filter { entry -> phone.none { it.id == entry.id } }).sortedBy { it.start }

internal fun encodeMealLog(log: List<MealEntry>): String = JSONArray().apply {
    log.forEach { put(JSONObject().put("id", it.id).put("meal", it.meal.name).put("start", it.start).put("end", it.end)
        .put("offset", it.offsetSeconds).put("auto", it.auto)) }
}.toString()

internal fun decodeMealLog(encoded: String): List<MealEntry> {
    val array = JSONArray(encoded)
    require(array.length() <= 2000)
    return (0 until array.length()).map { i ->
        val row = array.getJSONObject(i)
        MealEntry(row.getString("id").also { require(it.length in 1..64) }, Meal.valueOf(row.getString("meal")),
            row.getLong("start"), row.getLong("end"), row.optInt("offset").also { require(abs(it) <= 18 * 3600) },
            row.optBoolean("auto"))
    }
}

internal fun encodeActiveMeal(meal: ActiveMeal): String = JSONObject().put("meal", meal.meal.name).put("start", meal.start)
    .put("askAt", meal.askAt).put("askedAt", meal.askedAt).toString()

internal fun decodeActiveMeal(encoded: String): ActiveMeal? = runCatching {
    val json = JSONObject(encoded)
    ActiveMeal(Meal.valueOf(json.getString("meal")), json.getLong("start"), json.getLong("askAt"), json.optLong("askedAt"))
}.getOrNull()

/**
 * A busy time for one day only, such as today's meeting. Meetings move from day to day, so busy times aren't
 * repeated: each day starts with none, and the ones added for it are cleared when the day ends.
 */
internal data class BusyPause(val id: String, val name: String, val startMinute: Int, val endMinute: Int, val date: LocalDate) {
    init {
        require(id.length in 1..64 && name.length in 1..40 && startMinute in 0..1438 && endMinute in 1..1439)
        require(endMinute > startMinute)
    }
    /** Pauses reminders on [date] only. */
    fun snooze() = ReminderSnooze(true, startMinute, endMinute, only = date)
}

/** Busy times for [today]; earlier days' entries and those saved by versions that repeated them weekly are dropped. */
internal fun busyToday(pauses: List<BusyPause>, today: LocalDate) = pauses.filter { it.date == today }.sortedBy { it.startMinute }

internal fun encodeBusyPauses(pauses: List<BusyPause>): String = JSONArray().apply {
    pauses.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("start", it.startMinute).put("end", it.endMinute)
        .put("date", it.date.toString())) }
}.toString()

internal fun decodeBusyPauses(encoded: String): List<BusyPause> {
    val array = JSONArray(encoded)
    require(array.length() <= 20)
    return (0 until array.length()).mapNotNull { i ->
        val row = array.getJSONObject(i)
        // Weekly busy times from 3.6.0 have no date; they no longer apply.
        val date = row.optString("date").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        BusyPause(row.getString("id"), row.getString("name"), row.getInt("start"), row.getInt("end"), LocalDate.parse(date))
    }
}

/** A reminder-delay suggestion the user said isn't a meal: "LUNCH:WORK:13". */
internal fun dismissedKey(meal: Meal, type: DayType, hour: Int) = "${meal.name}:${type.name}:$hour"
