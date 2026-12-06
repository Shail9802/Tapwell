package app.tapwell

import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MealsTest {
    private val zone = ZoneOffset.UTC
    private val friday = LocalDate.of(2026, 12, 4)
    private val saturday = friday.plusDays(1)
    private val monFri = 31

    private fun at(day: LocalDate, minute: Int) = day.atStartOfDay().plusMinutes(minute.toLong()).toInstant(zone).toEpochMilli()
    private fun meal(day: LocalDate, start: Int, end: Int, kind: Meal = Meal.LUNCH, auto: Boolean = false) =
        MealEntry("$kind-$day-$start", kind, at(day, start), at(day, end), 0, auto)

    @Test fun pausesFollowWeekdaysAndSkipAFinishedMeal() {
        val lunch = ReminderSnooze(true, 13 * 60, 14 * 60, days = monFri)
        assertEquals(at(friday, 14 * 60), snoozedUntil(listOf(lunch), at(friday, 13 * 60 + 30), zone))
        assertEquals(0L, snoozedUntil(listOf(lunch), at(saturday, 13 * 60 + 30), zone)) // Not a workday.
        val weekend = ReminderSnooze(true, 14 * 60, 15 * 60 + 30, days = ALL_DAYS and monFri.inv())
        assertEquals(at(saturday, 15 * 60 + 30), snoozedUntil(listOf(lunch, weekend), at(saturday, 14 * 60 + 30), zone))
        // Lunch already logged today: the rest of today's break no longer holds reminders.
        assertEquals(0L, snoozedUntil(listOf(lunch.copy(except = friday)), at(friday, 13 * 60 + 30), zone))
        assertEquals(DayType.OFF, dayType(saturday, monFri))
        assertEquals("Mon–Fri", daysText(monFri))
        assertEquals("Sat, Sun", daysText(ALL_DAYS and monFri.inv()))
    }

    @Test fun mealLengthStartsAtNinetyMinutesThenLearns() {
        assertEquals(MEAL_DEFAULT_MINUTES, expectedMealMinutes(emptyList(), Meal.LUNCH))
        val five = (1L..5L).map { meal(friday.minusDays(it), 13 * 60, 13 * 60 + 30 + it.toInt() * 5) }
        assertEquals(45, expectedMealMinutes(five, Meal.LUNCH))
        // Meals that ended on their own don't teach the length, and dinners don't teach lunch.
        val noisy = five.take(4) + meal(friday, 13 * 60, 15 * 60, auto = true) + meal(friday, 20 * 60, 21 * 60, Meal.DINNER)
        assertEquals(MEAL_DEFAULT_MINUTES, expectedMealMinutes(noisy, Meal.LUNCH))
    }

    @Test fun activeMealPausesUntilTheQuestionThenItsAnswerWindow() {
        val active = ActiveMeal(Meal.LUNCH, at(friday, 780), at(friday, 870))
        assertEquals(at(friday, 870), active.pausedUntil())
        val asked = active.copy(askedAt = at(friday, 870))
        assertEquals(at(friday, 870 + MEAL_ANSWER_MINUTES), asked.pausedUntil())
        assertEquals(active, decodeActiveMeal(encodeActiveMeal(active)))
    }

    @Test fun loggedMealsTuneWorkdaysAndDaysOffSeparately() {
        val workdays = (0L..13L).map { friday.minusDays(it) }.filter { dayType(it, monFri) == DayType.WORK }
            .map { meal(it, 13 * 60 + 5, 13 * 60 + 50) }
        val weekends = (0L..27L).map { saturday.minusDays(it) }.filter { dayType(it, monFri) == DayType.OFF }.take(6)
            .map { meal(it, 14 * 60 + 20, 15 * 60 + 10) }
        val log = workdays + weekends
        val work = mealPattern(log, Meal.LUNCH, DayType.WORK, monFri, saturday, zone)!!
        assertEquals(13 * 60 + 5, work.startMinute)
        assertEquals(13 * 60 + 50, work.endMinute)
        val off = mealPattern(log, Meal.LUNCH, DayType.OFF, monFri, saturday, zone)!!
        assertEquals(14 * 60 + 20, off.startMinute)
        // To the quarter hour: 1:00–2:00 PM on workdays and 2:15–3:15 PM on days off.
        assertEquals(780 to 840, mealWindowFromLog(work, MealSnooze(false, 750, 840)))
        assertEquals(855 to 915, mealWindowFromLog(off, MealSnooze(true, 750, 840)))
        assertNull(mealWindowFromLog(work, MealSnooze(true, 780, 840))) // Already matches.
        assertNull(mealPattern(log.take(4), Meal.LUNCH, DayType.WORK, monFri, saturday, zone))
    }

    @Test fun mealLogsRoundTripMergeAndRejectBadEntries() {
        val log = listOf(meal(friday, 780, 830), meal(friday, 1200, 1250, Meal.DINNER, auto = true))
        assertEquals(log, decodeMealLog(encodeMealLog(log)))
        val merged = mergeMealLogs(log.take(1), log)
        assertEquals(2, merged.size)
        assertTrue(runCatching { decodeMealLog("""[{"id":"a","meal":"LUNCH","start":10,"end":5}]""") }.isFailure)
        assertTrue(runCatching { decodeMealLog("""[{"id":"a","meal":"BRUNCH","start":1,"end":5}]""") }.isFailure)
        assertEquals(1, retainMeals(log + meal(friday.minusDays(500), 780, 800), at(friday, 1300)).count { it.meal == Meal.LUNCH })
    }

    @Test fun busyTimesLastOneDayAndPauseOnlyThatDay() {
        val pause = BusyPause("id-1", "Standup", 600, 630, friday)
        assertEquals(listOf(pause), decodeBusyPauses(encodeBusyPauses(listOf(pause))))
        assertTrue(runCatching { BusyPause("id", "x", 600, 600, friday) }.isFailure)
        assertTrue(runCatching { BusyPause("id", "x", 630, 600, friday) }.isFailure)
        // Weekly busy times saved by 3.6.0 have no date and are dropped.
        assertTrue(decodeBusyPauses("""[{"id":"old","name":"Class","start":600,"end":660,"days":31,"enabled":true}]""").isEmpty())
        // Each day starts empty: only today's entries count, in time order.
        val later = BusyPause("id-2", "Review", 900, 960, friday)
        assertEquals(listOf(pause, later), busyToday(listOf(later, BusyPause("id-0", "Old", 600, 630, friday.minusDays(1)), pause), friday))
        assertTrue(busyToday(listOf(pause, later), saturday).isEmpty())
        // Reminders wait inside the time on its day, and not at the same time the next day.
        assertEquals(at(friday, 630), snoozedUntil(listOf(pause.snooze()), at(friday, 610), zone))
        assertEquals(0L, snoozedUntil(listOf(pause.snooze()), at(saturday, 610), zone))
        assertEquals(0L, snoozedUntil(listOf(pause.snooze()), at(friday, 630), zone))
    }

    @Test fun mealButtonFollowsTheTimeOfDay() {
        assertNull(mealNow(2 * 60))
        assertNull(mealNow(9 * 60 + 59))
        assertEquals(Meal.LUNCH, mealNow(10 * 60))
        assertEquals(Meal.LUNCH, mealNow(15 * 60 + 59))
        assertEquals(Meal.DINNER, mealNow(16 * 60))
        assertEquals(Meal.DINNER, mealNow(23 * 60 + 30))
    }

    private fun reminders(day: LocalDate, late: Int?) = DaySummary(
        dueHours = List(24) { if (it == 9 || it == 13) 1 else 0 }, lateHours = List(24) { if (it == late) 1 else 0 })

    @Test fun delaySuggestionsSplitByDayTypeAndRespectNotAMeal() {
        // Workdays: the 1 PM reminder waits. Days off: nothing waits.
        val days = (1L..28L).map { saturday.minusDays(it) }.associateWith { reminders(it, if (dayType(it, monFri) == DayType.WORK) 13 else null) }
        val all = mapOf("WATER" to days)
        val lunch = MealSnooze(false, 750, 840)
        val work = suggestMealBreak(Meal.LUNCH, DayType.WORK, lunch, all, saturday, monFri)!!
        assertEquals(listOf(13), work.hours)
        assertEquals(DayType.WORK, work.type)
        assertNull(suggestMealBreak(Meal.LUNCH, DayType.OFF, lunch, all, saturday, monFri))
        // "Not a meal" stops it.
        assertNull(suggestMealBreak(Meal.LUNCH, DayType.WORK, lunch, all, saturday, monFri, setOf(dismissedKey(Meal.LUNCH, DayType.WORK, 13))))
    }

    @Test fun backupsCarryMealsAndTheirSettings() {
        val log = encodeMealLog(listOf(meal(friday, 780, 830)))
        val plan = planRestore(emptyMap(), mapOf("meal_log" to log), setOf(BackupPart.HISTORY), RestoreMode.MERGE, emptyMap(), at(saturday, 600), zone)
        assertEquals(1, decodeMealLog(plan.edits["meal_log"] as String).size)
        assertTrue("Added 1 logged meal" in plan.summary)
        assertEquals(BackupPart.HISTORY, backupPart("meal_log"))
        for (key in listOf("snooze_LUNCH_off_start", "meal_water_wait", "meal_extend", "meal_prompts", "busy_pauses", "meal_dismissed")) {
            assertEquals(key, BackupPart.SETTINGS, backupPart(key))
        }
        val file = BackupFile(1L, "Test", "3.6.0", mapOf("meal_water_wait" to 30, "snooze_LUNCH_off_start" to 855,
            "busy_pauses" to encodeBusyPauses(listOf(BusyPause("b", "Standup", 600, 630, friday))), "meal_log" to log))
        assertEquals(file.values, decodeBackup(encodeBackup(file)).values)
        val bad = BackupFile(1L, "Test", "3.6.0", mapOf("meal_water_wait" to 500))
        assertTrue(runCatching { decodeBackup(encodeBackup(bad)) }.isFailure)
    }
}
