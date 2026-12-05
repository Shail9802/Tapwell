package app.tapwell

import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AchievementsTest {
    private val day1 = LocalDate.of(2026, 12, 1)
    private val now = 1_796_443_543_321L

    private fun HabitProgress.done(habit: String, day: LocalDate, ml: Int? = null, complete: Boolean = true,
                                   tag: Boolean = false, active: Set<String> = setOf(habit)) =
        recordCompletion(habit, day, ml, tag, complete, active, now)

    @Test fun streaksGrowOnConsecutiveDaysAndRestartAfterAGap() {
        var progress = HabitProgress()
        for (offset in 0L..4L) progress = progress.done("STAND", day1.plusDays(offset))
        progress = progress.done("STAND", day1.plusDays(4)) // A second log on the same day doesn't add a day.
        val stats = progress.stats("STAND")
        assertEquals(5, stats.streak)
        assertEquals(6, stats.completions)
        assertEquals(5, stats.days)
        // Alive on the next day (at risk), gone the day after.
        assertEquals(5, stats.current(day1.plusDays(5)))
        assertTrue(stats.atRisk(day1.plusDays(5)))
        assertEquals(0, stats.current(day1.plusDays(6)))
        val restarted = progress.done("STAND", day1.plusDays(7)).stats("STAND")
        assertEquals(1, restarted.streak)
        assertEquals(5, restarted.best)
    }

    @Test fun waterCountsTheDayOnlyOnceTheGoalIsReached() {
        var progress = HabitProgress().done("WATER", day1, 250, complete = false)
        assertEquals(0, progress.stats("WATER").streak)
        assertEquals(250L, progress.millilitres)
        progress = progress.done("WATER", day1, 250, complete = true)
        assertEquals(1, progress.stats("WATER").streak)
    }

    @Test fun badgesAreAwardedOnceAndQueuedForCelebration() {
        var progress = HabitProgress().done("STAND", day1, tag = true)
        assertEquals(setOf("FIRST_STEP", "PERFECT_1"), progress.unseen)
        progress = progress.copy(unseen = emptySet())
        progress = progress.done("STAND", day1.plusDays(1)).done("STAND", day1.plusDays(2))
        assertEquals(setOf("STREAK_3"), progress.unseen)
        assertEquals(setOf("FIRST_STEP", "PERFECT_1", "STREAK_3"), progress.badges.keys)
        assertEquals(1, progress.tagScans)
    }

    @Test fun dailyGoalIsCelebratedOnceOnTheLogThatReachesIt() {
        var progress = HabitProgress().done("WATER", day1, 250, complete = false)
        assertTrue(progress.goalsToCelebrate(day1).isEmpty())
        progress = progress.done("WATER", day1, 750, complete = true)
        assertEquals(listOf("WATER"), progress.goalsToCelebrate(day1))
        progress = progress.celebrated().done("WATER", day1, 250, complete = true) // An extra drink after the goal.
        assertTrue(progress.goalsToCelebrate(day1).isEmpty())
        // An uncelebrated goal from yesterday is never shown today.
        val stale = HabitProgress().done("STAND", day1)
        assertTrue(stale.goalsToCelebrate(day1.plusDays(1)).isEmpty())
        assertEquals(1, stale.goalDays)
    }

    @Test fun goalBadgesCountGoalDaysAcrossHabits() {
        var progress = HabitProgress()
        for (offset in 0L until 5L) progress = progress.done("WATER", day1.plusDays(offset), 1000).done("STAND", day1.plusDays(offset))
        assertEquals(10, progress.goalDays)
        assertTrue("GOALS_10" in progress.badges)
        assertEquals(progress, decodeProgress(encodeProgress(progress)))
    }

    @Test fun perfectDaysNeedEveryActiveHabit() {
        val active = setOf("WATER", "STAND")
        var progress = HabitProgress().done("STAND", day1, active = active)
        assertEquals(0, progress.perfectDays)
        progress = progress.done("WATER", day1, 1000, active = active)
        assertEquals(1, progress.perfectDays)
        progress = progress.done("WATER", day1, 250, active = active) // Extra drinks don't add perfect days.
        assertEquals(1, progress.perfectDays)
    }

    @Test fun startingRecordComesFromKeptLogsWithoutCelebrating() {
        fun entry(id: String, habit: String, day: LocalDate, ml: Int? = null, tag: String? = null) = HabitLogEntry(
            id, habit, habit, day.atTime(9, 0).toInstant(ZoneOffset.UTC).toEpochMilli(), 0, ml, HabitLogSource.NFC, tag)
        val logs = listOf(
            entry("a", "WATER", day1, 500), entry("b", "WATER", day1, 500),
            entry("c", "WATER", day1.plusDays(1), 500, "Desk"), // Below the 1 L goal: doesn't count.
            entry("d", "STAND", day1), entry("e", "STAND", day1.plusDays(1))
        )
        val progress = progressFromLogs(logs, waterGoalMl = 1000, now = now, zone = ZoneOffset.UTC)
        assertEquals(1, progress.stats("WATER").streak)
        assertEquals(2, progress.stats("STAND").streak)
        assertEquals(1, progress.tagScans)
        assertTrue("FIRST_STEP" in progress.badges)
        assertTrue(progress.unseen.isEmpty())
    }

    @Test fun mergeKeepsTheBestOfBothAndRoundTrips() {
        val phone = HabitProgress(mapOf("STAND" to HabitStats(2, day1.plusDays(9), 4, 6, 10, 0, 3)),
            badges = mapOf("FIRST_STEP" to 50L), unseen = setOf("FIRST_STEP"))
        val backup = HabitProgress(mapOf("STAND" to HabitStats(8, day1.plusDays(5), 8, 9, 12, 0, 1),
            "WATER" to HabitStats(1, day1, 1, 1, 4, 1000, 0)), perfectDays = 2,
            badges = mapOf("FIRST_STEP" to 10L, "STREAK_7" to 20L))
        val merged = mergeProgress(phone, backup)
        val stand = merged.stats("STAND")
        assertEquals(2, stand.streak) // This phone's streak is the more recent one.
        assertEquals(8, stand.best)
        assertEquals(12, stand.completions)
        assertEquals(3, stand.tagScans)
        assertEquals(1000L, merged.stats("WATER").millilitres)
        assertEquals(mapOf("FIRST_STEP" to 10L, "STREAK_7" to 20L), merged.badges)
        assertEquals(2, merged.perfectDays)
        assertEquals(merged, decodeProgress(encodeProgress(merged)))
    }

    @Test fun decodingRejectsImpossibleRecordsAndDropsUnknownBadges() {
        val bad = """{"habits":{"STAND":{"streak":5,"best":2,"days":1,"completions":1,"ml":0,"tagScans":0,"streakEnd":"2026-12-01"}}}"""
        assertTrue(runCatching { decodeProgress(bad) }.isFailure)
        val future = """{"habits":{},"badges":{"FIRST_STEP":1,"FUTURE":2},"unseen":["FUTURE"]}"""
        val decoded = decodeProgress(future)
        assertEquals(setOf("FIRST_STEP"), decoded.badges.keys)
        assertFalse("FUTURE" in decoded.unseen)
    }

    @Test fun backupRestoresStreaksAlongsideHistory() {
        val backup = HabitProgress(mapOf("STAND" to HabitStats(3, day1, 3, 3, 3, 0, 0)), badges = mapOf("STREAK_3" to 1L),
            unseen = setOf("STREAK_3"))
        val plan = planRestore(emptyMap(), mapOf("habit_progress" to encodeProgress(backup)), setOf(BackupPart.HISTORY),
            RestoreMode.MERGE, emptyMap(), now, ZoneOffset.UTC)
        val restored = decodeProgress(plan.edits["habit_progress"] as String)
        assertEquals(3, restored.stats("STAND").best)
        assertTrue(restored.unseen.isEmpty()) // Restored badges aren't celebrated again.
        assertEquals(BackupPart.HISTORY, backupPart("habit_progress"))
    }
}
