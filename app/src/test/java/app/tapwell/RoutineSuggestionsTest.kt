package app.tapwell

import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RoutineSuggestionsTest {
    private val zone = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 12, 5)
    private val now = today.atTime(12, 0).toInstant(zone).toEpochMilli()

    private fun night(daysAgo: Long, bed: Int, wake: Int): SleepNight {
        val wakeDay = today.minusDays(daysAgo)
        val bedDay = if (bed > wake) wakeDay.minusDays(1) else wakeDay
        return SleepNight(bedDay.atStartOfDay().plusMinutes(bed.toLong()).toInstant(zone).toEpochMilli(),
            wakeDay.atStartOfDay().plusMinutes(wake.toLong()).toInstant(zone).toEpochMilli(), 4)
    }

    @Test fun diaryMediansHandleMidnight() {
        val nights = listOf(night(1, 23 * 60 + 50, 7 * 60), night(2, 10, 7 * 60 + 10), night(3, 23 * 60 + 40, 6 * 60 + 50),
            night(4, 0, 7 * 60), night(5, 23 * 60 + 55, 7 * 60 + 5))
        val pattern = sleepPattern(nights, now, zone)!!
        assertEquals(23 * 60 + 55, pattern.bedtime)
        assertEquals(7 * 60, pattern.wake)
        assertEquals(5, pattern.nights)
        assertNull(sleepPattern(nights.take(4), now, zone))
    }

    @Test fun quietHoursFollowTheDiaryOnlyWhenTheyDiffer() {
        val sleep = SleepPattern(bedtime = 23 * 60 + 50, wake = 7 * 60 + 40, nights = 7)
        val suggestion = suggestQuietHours(QuietHours(true, 22 * 60 + 30, 7 * 60), sleep, null)!!
        assertEquals(23 * 60 + 30, suggestion.startMinute) // 15 minutes before bed, to the quarter hour.
        assertEquals(7 * 60 + 45, suggestion.endMinute)
        assertEquals(QuietReason.DIARY, suggestion.reason)
        assertNull(suggestQuietHours(QuietHours(true, 23 * 60 + 30, 7 * 60 + 30), sleep, null))
        // Quiet hours that are off are offered even when the times already match.
        assertEquals(QuietReason.DIARY, suggestQuietHours(QuietHours(false, 23 * 60 + 30, 7 * 60 + 45), sleep, null)?.reason)
    }

    private fun day(vararg hours: Int) = DaySummary(count = hours.size, hours = List(24) { h -> hours.count { it == h } })

    @Test fun lateEveningLogsMoveQuietHoursLater() {
        // Three weeks of logs from 8 AM until past midnight (12:30 AM is the next day's hour 0).
        val days = mapOf("WATER" to (1L..21L).associate { today.minusDays(it) to day(0, 8, 14, 23) })
        val pattern = dayPattern(days, today)!!
        assertEquals(8, pattern.firstHour)
        assertEquals(24, pattern.lastHour)
        val suggestion = suggestQuietHours(QuietHours(true, 22 * 60 + 30, 7 * 60), null, pattern)!!
        assertEquals(QuietReason.STILL_ACTIVE, suggestion.reason)
        assertEquals(60, suggestion.startMinute)
        assertEquals(7 * 60, suggestion.endMinute)
        // Logs that end before quiet hours start leave them alone.
        val early = mapOf("WATER" to (1L..21L).associate { today.minusDays(it) to day(8, 21) })
        assertNull(suggestQuietHours(QuietHours(true, 22 * 60 + 30, 7 * 60), null, dayPattern(early, today)))
    }

    @Test fun earlyMorningLogsEndQuietHoursSooner() {
        val days = mapOf("STAND" to (1L..21L).associate { today.minusDays(it) to day(5, 12, 20) })
        val suggestion = suggestQuietHours(QuietHours(true, 22 * 60 + 30, 7 * 60), null, dayPattern(days, today))!!
        assertEquals(QuietReason.ACTIVE_EARLY, suggestion.reason)
        assertEquals(5 * 60, suggestion.endMinute)
    }

    private fun reminders(late: Map<Int, Int>, due: Map<Int, Int>) = DaySummary(
        dueHours = List(24) { due[it] ?: 0 }, lateHours = List(24) { late[it] ?: 0 })

    @Test fun lunchBreakCoversHoursWhereRemindersWait() {
        // Ten weekdays: reminders at 9, 11, 13 and 15; the 1 PM one usually waits.
        val days = mapOf("WATER" to (1L..10L).associate {
            today.minusDays(it) to reminders(late = mapOf(13 to 1), due = mapOf(9 to 1, 11 to 1, 13 to 1, 15 to 1))
        })
        val lunch = suggestMealBreak(Meal.LUNCH, DayType.WORK, MealSnooze(false, 12 * 60 + 30, 14 * 60), days, today, ALL_DAYS)!!
        assertEquals(13 * 60, lunch.startMinute)
        assertEquals(14 * 60, lunch.endMinute)
        assertEquals(1f, lunch.lateShare, 0.001f)
        assertEquals(10, lunch.reminders)
        // An existing break grows to cover the hour rather than moving.
        val grown = suggestMealBreak(Meal.LUNCH, DayType.WORK, MealSnooze(true, 12 * 60, 13 * 60), days, today, ALL_DAYS)!!
        assertEquals(12 * 60, grown.startMinute)
        assertEquals(14 * 60, grown.endMinute)
        // A break that already covers it, or a dinner search, suggests nothing.
        assertNull(suggestMealBreak(Meal.LUNCH, DayType.WORK, MealSnooze(true, 12 * 60 + 30, 14 * 60), days, today, ALL_DAYS))
        assertNull(suggestMealBreak(Meal.DINNER, DayType.WORK, MealSnooze(false, 19 * 60 + 30, 21 * 60 + 30), days, today, ALL_DAYS))
    }

    @Test fun mealBreaksNeedEnoughRemindersAndAClearDelay() {
        val few = mapOf("WATER" to (1L..4L).associate { today.minusDays(it) to reminders(mapOf(13 to 1), mapOf(13 to 1, 9 to 1)) })
        assertNull(suggestMealBreak(Meal.LUNCH, DayType.WORK, MealSnooze(false, 750, 840), few, today, ALL_DAYS))
        // Always late everywhere: lunch is no worse than the rest of the day.
        val always = mapOf("WATER" to (1L..10L).associate { today.minusDays(it) to reminders(mapOf(9 to 1, 13 to 1), mapOf(9 to 1, 13 to 1)) })
        assertNull(suggestMealBreak(Meal.LUNCH, DayType.WORK, MealSnooze(false, 750, 840), always, today, ALL_DAYS))
    }

    @Test fun pausedRemindersDontCountAndHourlyTimingRoundTrips() {
        val due = today.atTime(13, 5).toInstant(zone).toEpochMilli()
        val entry = HabitLogEntry("a", "WATER", "Water", due + 30 * 60_000, 0, 250, HabitLogSource.NFC, dueAt = due)
        val counted = emptyMap<String, Map<LocalDate, DaySummary>>().record(entry, null, false, today, zone)
        val summary = counted.getValue("WATER").getValue(today)
        assertEquals(1, summary.dueHours[13])
        assertEquals(1, summary.lateHours[13])
        assertEquals(counted, decodeHabitDays(encodeHabitDays(counted)))
        val paused = emptyMap<String, Map<LocalDate, DaySummary>>().record(entry, null, false, today, zone, duePaused = true)
        assertEquals(0, paused.getValue("WATER").getValue(today).dueHours.sum())
    }
}
