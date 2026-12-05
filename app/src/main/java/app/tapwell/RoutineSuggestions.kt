package app.tapwell

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Quiet-hours and meal-break suggestions. Like habit insights, these are plain statistics on the phone's own data
 * (the sleep diary and habit log timing), never a model, and nothing changes until the user confirms.
 */

/** The usual sleep window from the diary: median bedtime and wake time over recent nights. */
internal data class SleepPattern(val bedtime: Int, val wake: Int, val nights: Int) {
    val minutes: Int get() = Math.floorMod(wake - bedtime, 1440)
}

/** The usual first and last habit log, by hour; [lastHour] can pass midnight (24 is midnight to 1 AM). */
internal data class DayPattern(val firstHour: Int, val lastHour: Int, val days: Int)

internal enum class QuietReason { DIARY, STILL_ACTIVE, ACTIVE_EARLY }

internal data class QuietSuggestion(val startMinute: Int, val endMinute: Int, val reason: QuietReason)

internal data class MealSuggestion(
    val meal: Meal, val type: DayType, val startMinute: Int, val endMinute: Int,
    /** The hours whose delayed reminders led to this suggestion. */
    val hours: List<Int>,
    /** Share of reminders due in the window that waited [LATE_MINUTES] or more. */
    val lateShare: Float, val reminders: Int
)

internal const val SLEEP_MIN_NIGHTS = 5
private const val SLEEP_WINDOW_DAYS = 30L
private const val ACTIVITY_MIN_DAYS = 14
private const val MEAL_WINDOW_DAYS = 60L
private const val MEAL_MIN_REMINDERS = 6

private fun median(values: List<Int>): Int = values.sorted()[values.size / 2]

/** Medians of clock times that may cross midnight: times are unwrapped around noon first. */
private fun clockMedian(minutes: List<Int>): Int =
    Math.floorMod(median(minutes.map { Math.floorMod(it - 720, 1440) }) + 720, 1440)

private fun localMinute(time: Long, zone: ZoneId) = Instant.ofEpochMilli(time).atZone(zone).let { it.hour * 60 + it.minute }

/** Shortest distance between two clock times, in minutes. */
private fun clockDistance(a: Int, b: Int): Int = Math.floorMod(a - b, 1440).let { minOf(it, 1440 - it) }

private fun roundTo15(minute: Int) = Math.floorMod((minute + 7) / 15 * 15, 1440)

internal fun sleepPattern(nights: List<SleepNight>, now: Long, zone: ZoneId): SleepPattern? {
    val recent = nights.filter { it.end <= now && now - it.end <= SLEEP_WINDOW_DAYS * 86_400_000L && it.minutes in 180..900 }
    if (recent.size < SLEEP_MIN_NIGHTS) return null
    return SleepPattern(clockMedian(recent.map { localMinute(it.start, zone) }), clockMedian(recent.map { localMinute(it.end, zone) }), recent.size)
}

/** When habits are usually first and last logged, across every habit, from the last 30 days before today. */
internal fun dayPattern(days: HabitDays, today: LocalDate): DayPattern? {
    val from = today.minusDays(SLEEP_WINDOW_DAYS)
    val hours = mutableMapOf<LocalDate, IntArray>()
    for (byDay in days.values) for ((day, summary) in byDay) {
        if (day.isBefore(from) || !day.isBefore(today)) continue
        val total = hours.getOrPut(day) { IntArray(24) }
        summary.hours.forEachIndexed { hour, n -> total[hour] += n }
    }
    val firsts = mutableListOf<Int>()
    val lasts = mutableListOf<Int>()
    for ((day, counts) in hours) {
        // A day runs from 4 AM to 4 AM, so a log at 12:30 AM is the end of the evening before.
        val next = hours[day.plusDays(1)]
        val active = (4..23).filter { counts[it] > 0 } + (0..3).filter { (next?.get(it) ?: 0) > 0 }.map { it + 24 }
        if (active.isEmpty()) continue
        firsts += active.first()
        lasts += active.last()
    }
    if (firsts.size < ACTIVITY_MIN_DAYS) return null
    return DayPattern(median(firsts), median(lasts), firsts.size)
}

/**
 * Quiet hours that match when you actually sleep. With a sleep diary, they start 15 minutes before your usual
 * bedtime and end at your usual wake time. Without one, they only move when your logs show you're regularly
 * still active after quiet hours start, or before they end. Offered when a change is at least 30 minutes.
 */
internal fun suggestQuietHours(current: QuietHours, sleep: SleepPattern?, day: DayPattern?): QuietSuggestion? {
    if (sleep != null) {
        val start = roundTo15(sleep.bedtime - 15)
        val end = roundTo15(sleep.wake)
        if (start == end) return null
        val differs = clockDistance(start, current.startMinute) >= 30 || clockDistance(end, current.endMinute) >= 30
        return if (!current.enabled || differs) QuietSuggestion(start, end, QuietReason.DIARY) else null
    }
    if (day == null || !current.enabled) return null
    // Compare on a 4 AM-based day so late-evening starts and early-morning ends order correctly.
    val startHourMark = Math.floorMod(current.startMinute - 240, 1440) + 240
    val lastActiveMinute = day.lastHour * 60 + 30
    if (lastActiveMinute >= startHourMark + 30) {
        val start = Math.floorMod((day.lastHour + 1) * 60, 1440)
        if (start != current.endMinute) return QuietSuggestion(start, current.endMinute, QuietReason.STILL_ACTIVE)
    }
    val firstActiveMinute = day.firstHour * 60
    if (current.endMinute in 241..720 && firstActiveMinute <= current.endMinute - 30) {
        if (firstActiveMinute != current.startMinute) return QuietSuggestion(current.startMinute, firstActiveMinute, QuietReason.ACTIVE_EARLY)
    }
    return null
}

private fun Meal.searchHours(): IntRange = when (this) { Meal.LUNCH -> 11..14; Meal.DINNER -> 17..21 }

/**
 * A possible meal break where reminders regularly wait, on one kind of day (workdays or days off). An hour
 * qualifies when at least [MEAL_MIN_REMINDERS] reminders were due in it over the last 60 days, at least half waited
 * [LATE_MINUTES] minutes or more, and that's at least twice the usual rate. Tapwell can't tell that you were eating,
 * only that reminders waited, so hours the user marked "Not a meal" ([dismissed]) or covered by a busy time are
 * skipped. The break covers the worst hour and a qualifying neighbour, and grows an existing break rather than
 * moving it, up to three hours.
 */
internal fun suggestMealBreak(
    meal: Meal, type: DayType, current: MealSnooze, days: HabitDays, today: LocalDate, workDays: Int = 31,
    dismissed: Set<String> = emptySet(), busy: List<BusyPause> = emptyList()
): MealSuggestion? {
    val from = today.minusDays(MEAL_WINDOW_DAYS)
    val due = IntArray(24)
    val late = IntArray(24)
    for (byDay in days.values) for ((day, summary) in byDay) {
        if (day.isBefore(from) || !day.isBefore(today) || dayType(day, workDays) != type) continue
        for (h in 0 until 24) { due[h] += summary.dueHours[h]; late[h] += summary.lateHours[h] }
    }
    val typeDays = if (type == DayType.WORK) workDays else ALL_DAYS and workDays.inv()
    fun busyAt(h: Int) = busy.any { pause ->
        pause.enabled && pause.days and typeDays != 0 && pause.endMinute > pause.startMinute &&
            h * 60 < pause.endMinute && (h + 1) * 60 > pause.startMinute
    }
    val overall = if (due.sum() == 0) return null else late.sum().toFloat() / due.sum()
    fun rate(h: Int) = if (due[h] == 0) 0f else late[h].toFloat() / due[h]
    fun qualifies(h: Int) = h in meal.searchHours() && due[h] >= MEAL_MIN_REMINDERS && rate(h) >= .5f && rate(h) >= 2 * overall &&
        dismissedKey(meal, type, h) !in dismissed && !busyAt(h)
    val worst = meal.searchHours().filter(::qualifies).maxByOrNull(::rate) ?: return null
    val neighbour = listOf(worst - 1, worst + 1).filter(::qualifies).maxByOrNull(::rate)
    val hours = listOfNotNull(worst, neighbour).sorted()
    var start = hours.first() * 60
    var end = (hours.last() + 1) * 60
    if (current.enabled && current.endMinute > current.startMinute) {
        // Only the uncovered part of the day counts, so a working break is extended rather than replaced.
        if (start >= current.startMinute && end <= current.endMinute) return null
        start = minOf(start, current.startMinute)
        end = maxOf(end, current.endMinute)
        if (end - start > 180) return null
    }
    val reminders = hours.sumOf { due[it] }
    return MealSuggestion(meal, type, start, end, hours, hours.sumOf { late[it] }.toFloat() / reminders, reminders)
}
