package app.tapwell

import org.junit.Assert.*
import org.junit.Test

class HabitLogsTest {
    private val reading = Habit("custom_reading", "Reading")
    private fun entry(id: String, habit: Habit, time: Long, ml: Int? = null) =
        HabitLogEntry(id, habit.id, habit.title, time, 19_800, ml, HabitLogSource.NFC, "Desk")

    @Test fun entriesAreSegregatedByHabitNewestFirst() {
        val logs = listOf(
            entry("w1", Habit.WATER, 1_000, 250),
            entry("s1", Habit.STAND, 2_000),
            entry("w2", Habit.WATER, 3_000, 250)
        )
        val groups = groupHabitLogs(logs, listOf(Habit.WATER, Habit.STAND, reading))
        assertEquals(listOf("WATER", "STAND", "custom_reading"), groups.map { it.habitId })
        assertEquals(listOf("w2", "w1"), groups[0].entries.map { it.id })
        assertEquals(listOf("s1"), groups[1].entries.map { it.id })
        assertTrue("A habit with no entries still gets its own empty group", groups[2].entries.isEmpty())
    }

    @Test fun deletedHabitsKeepTheirEntriesUnderTheRecordedTitle() {
        val groups = groupHabitLogs(listOf(entry("r1", reading, 5_000)), listOf(Habit.WATER))
        assertEquals(listOf("WATER", "custom_reading"), groups.map { it.habitId })
        assertEquals("Reading", groups[1].title)
    }

    @Test fun daysFollowTheLocalTimeTheDrinkWasLoggedIn() {
        // 23:30 and 00:30 IST straddle local midnight but are the same UTC day.
        val lateNight = entry("late", Habit.WATER, 1_796_407_200_000, 250) // 2026-12-04 23:30 IST
        val earlyMorning = entry("early", Habit.WATER, 1_796_410_800_000, 250) // 2026-12-05 00:30 IST
        val afterThat = entry("later", Habit.WATER, 1_796_443_543_321, 250) // 2026-12-05 09:35 IST
        val days = habitLogDays(listOf(lateNight, afterThat, earlyMorning), java.time.ZoneOffset.UTC)
        assertEquals(listOf(java.time.LocalDate.of(2026, 12, 5), java.time.LocalDate.of(2026, 12, 4)), days.map { it.date })
        assertEquals(listOf("later", "early"), days[0].entries.map { it.id })
        assertEquals(500, days[0].totalMl)
        assertEquals(listOf("late"), days[1].entries.map { it.id })
    }

    @Test fun logsSurviveEncodingAndSkipCorruptEntries() {
        val logs = listOf(entry("w1", Habit.WATER, 1_000, 250), entry("s1", Habit.STAND, 2_000))
        assertEquals(logs, decodeHabitLogs(encodeHabitLogs(logs)))
        assertEquals(1, decodeHabitLogs("""[{"id":"x"},${encodeHabitLogs(logs.take(1)).trim('[', ']')}]""").size)
        assertTrue(decodeHabitLogs("not json").isEmpty())
    }
}
