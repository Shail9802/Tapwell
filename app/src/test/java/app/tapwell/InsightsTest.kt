package app.tapwell

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InsightsTest {
    private val zone = ZoneOffset.UTC
    private val monday = LocalDate.of(2026, 11, 2)

    private fun at(day: LocalDate, hour: Int, minute: Int = 0) = day.atTime(hour, minute).toInstant(zone).toEpochMilli()
    private fun entry(day: LocalDate, hour: Int, minute: Int = 0, due: Long? = null, ml: Int? = null, source: HabitLogSource = HabitLogSource.NFC) =
        HabitLogEntry("$day-$hour-$minute", "WATER", "Water", at(day, hour, minute), 0, ml, source, dueAt = due)

    @Test fun offsetsReadAsEarlyOrLate() {
        val due = at(monday, 14, 3)
        assertEquals(10, dueOffsetMinutes(at(monday, 14, 13), due))
        assertEquals("10 min late", dueOffsetText(10))
        assertEquals("5 min early", dueOffsetText(-5))
        assertEquals("On time", dueOffsetText(0))
        assertEquals("1 hr 5 min late", dueOffsetText(65))
        assertEquals("2 hr early", dueOffsetText(-120))
    }

    @Test fun dueTimeRoundTripsThroughTheLog() {
        val logged = entry(monday, 14, 13, due = at(monday, 14, 3))
        assertEquals(logged.dueAt, decodeHabitLogs(encodeHabitLogs(listOf(logged))).single().dueAt)
        // Entries from earlier versions have no due time.
        assertNull(decodeHabitLogs("""[{"id":"a","habitId":"WATER","habitTitle":"Water","time":5,"offset":0}]""").single().dueAt)
    }

    @Test fun summaryRecordsHoursGoalTimingSourcesAndGaps() {
        var days: HabitDays = emptyMap()
        days = days.record(entry(monday, 9, 0, due = at(monday, 8, 55), ml = 500), null, false, monday, zone)
        days = days.record(entry(monday, 10, 30, due = at(monday, 10, 0), ml = 500, source = HabitLogSource.WIDGET),
            at(monday, 9, 0), true, monday, zone)
        val day = days.getValue("WATER").getValue(monday)
        assertEquals(2, day.count)
        assertEquals(1, day.hours[9])
        assertEquals(1, day.hours[10])
        assertEquals(1000, day.millilitres)
        assertEquals(10 * 60 + 30, day.goalMinute)
        assertEquals(2, day.timed)
        assertEquals(35, day.offsetSum)
        assertEquals(1, day.onTime)
        assertEquals(mapOf(HabitLogSource.NFC to 1, HabitLogSource.WIDGET to 1), day.sources)
        assertEquals(90, day.gapSum)
        assertEquals(days, decodeHabitDays(encodeHabitDays(days)))
    }

    @Test fun summaryKeepsAboutAYear() {
        val old = monday.minusDays(DAILY_RETENTION_DAYS + 1)
        var days: HabitDays = emptyMap()
        days = days.record(entry(old, 9), null, true, old, zone)
        days = days.record(entry(monday, 9), null, true, monday, zone)
        assertEquals(setOf(monday), days.getValue("WATER").keys)
    }

    @Test fun startingSummaryComesFromKeptLogs() {
        val logs = listOf(entry(monday, 9, ml = 500), entry(monday, 11, ml = 500), entry(monday.plusDays(1), 9, ml = 500))
        val days = habitDaysFromLogs(logs, waterGoalMl = 1000, today = monday.plusDays(1), zone = zone).getValue("WATER")
        assertEquals(11 * 60, days.getValue(monday).goalMinute)
        assertNull(days.getValue(monday.plusDays(1)).goalMinute)
        assertEquals(120, days.getValue(monday).gapSum)
    }

    /** Four weeks: goal at 11:00 on weekdays, missed on weekends; logs at 9 and 11, 15 min late. */
    private fun fourWeeks(): Map<LocalDate, DaySummary> = (0L until 28L).associate { offset ->
        val day = monday.plusDays(offset)
        val weekend = day.dayOfWeek == DayOfWeek.SATURDAY || day.dayOfWeek == DayOfWeek.SUNDAY
        day to DaySummary(
            count = if (weekend) 1 else 2,
            hours = List(24) { if (it == 9 || (it == 11 && !weekend)) 1 else 0 },
            goalMinute = if (weekend) null else 11 * 60,
            timed = 2, offsetSum = 30, onTime = 0,
            sources = mapOf(HabitLogSource.NFC to 2),
            gapCount = 1, gapSum = 120
        )
    }

    @Test fun insightsFindRhythmBestDaysPaceAndTiming() {
        val today = monday.plusDays(28)
        val insights = habitInsights(fourWeeks(), today, nowMinute = 10 * 60, todayCount = 0, todayDone = false)
        assertTrue(insights.enoughData)
        assertEquals(8, insights.peaks.first().startHour) // 8–10 and 10–12 tie on count; the earlier wins.
        assertEquals(1f, insights.weekdayRate!!, 0.001f)
        assertEquals(0f, insights.weekendRate!!, 0.001f)
        assertEquals(11 * 60, insights.typicalGoalMinute)
        assertEquals(1, insights.usualByNow)
        assertEquals(Pace.BEHIND, insights.pace)
        assertEquals(15, insights.averageOffset)
        assertEquals(120, insights.averageGap)
        assertEquals(listOf(HabitLogSource.NFC to 1f), insights.sourceShares)
        // A one-hour reminder against a two-hour habit suggests two hours; a close match suggests nothing.
        assertEquals(120, suggestedIntervalMinutes(insights, 60))
        assertNull(suggestedIntervalMinutes(insights, 110))
    }

    @Test fun insightsWaitForEnoughHistory() {
        val today = monday.plusDays(5)
        val insights = habitInsights(fourWeeks().filterKeys { it.isBefore(today) }, today, 600, 0, false)
        assertFalse(insights.enoughData)
        assertNull(insights.pace)
        assertNull(suggestedIntervalMinutes(insights, 60))
    }

    @Test fun mergeKeepsTheFullerDay() {
        val small = mapOf("WATER" to mapOf(monday to DaySummary(count = 1)))
        val big = mapOf("WATER" to mapOf(monday to DaySummary(count = 3), monday.plusDays(1) to DaySummary(count = 1)))
        val merged = mergeHabitDays(small, big).getValue("WATER")
        assertEquals(3, merged.getValue(monday).count)
        assertEquals(2, merged.size)
    }
    private fun days(vararg pairs: Pair<LocalDate, Int>): String =
        encodeHabitDays(mapOf("WATER" to pairs.associate { (day, n) -> day to DaySummary(count = n) }))

    @Test fun backupMergeRestoreKeepsTheFullerDayAndAddsMissingDays() {
        val phone = mapOf<String, Any>("habit_days" to days(monday to 4))
        val backup = mapOf<String, Any>("habit_days" to days(monday to 1, monday.minusDays(200) to 3))
        val plan = planRestore(phone, backup, setOf(BackupPart.HISTORY), RestoreMode.MERGE, emptyMap(), at(monday, 12), zone)
        val restored = decodeHabitDays(plan.edits["habit_days"] as String).getValue("WATER")
        assertEquals(4, restored.getValue(monday).count) // This phone's fuller day is kept.
        assertEquals(3, restored.getValue(monday.minusDays(200)).count) // Older than the 90-day logs, still restored.
        assertTrue("Added 1 day of insights history" in plan.summary)
        assertEquals(BackupPart.HISTORY, backupPart("habit_days"))
    }

    @Test fun backupReplaceRestoreTakesTheBackupAndSameDataChangesNothing() {
        val phone = mapOf<String, Any>("habit_days" to days(monday to 4))
        val backup = mapOf<String, Any>("habit_days" to days(monday.minusDays(1) to 2))
        val replaced = planRestore(phone, backup, setOf(BackupPart.HISTORY), RestoreMode.REPLACE, emptyMap(), at(monday, 12), zone)
        assertEquals(setOf(monday.minusDays(1)), decodeHabitDays(replaced.edits["habit_days"] as String).getValue("WATER").keys)
        val same = planRestore(phone, phone, setOf(BackupPart.HISTORY), RestoreMode.MERGE, emptyMap(), at(monday, 12), zone)
        assertFalse("habit_days" in same.edits)
    }

    @Test fun backupFilesCarryInsightsAndRejectBrokenOnes() {
        val file = BackupFile(1L, "Test", "3.5.0", mapOf("habit_days" to days(monday to 2)))
        assertEquals(file.values, decodeBackup(encodeBackup(file)).values)
        val broken = BackupFile(1L, "Test", "3.5.0", mapOf("habit_days" to """{"WATER":{"2026-11-02":{"n":-1,"h":[]}}}"""))
        assertTrue(runCatching { decodeBackup(encodeBackup(broken)) }.isFailure)
    }
}
