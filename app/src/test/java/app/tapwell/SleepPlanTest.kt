package app.tapwell

import java.time.ZoneId
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class SleepPlanTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private fun night(hour: Int, minute: Int, length: Int, rested: Int): SleepNight {
        val start = LocalDate.of(2026, 11, 14).atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()
        return SleepNight(start, start + length * MINUTE, rested)
    }
    @Test fun coldStartUsesAgeAppropriateDuration() {
        assertEquals(540, suggestSleep(16, 420, emptyList(), zone).duration)
        assertEquals(480, suggestSleep(25, 420, emptyList(), zone).duration)
        assertEquals(23 * 60, suggestSleep(25, 420, emptyList(), zone).bedtime)
    }
    @Test fun shortNightsCannotTeachAnUnsafeDurationTarget() {
        val nights = List(10) { night(2, 0, 300, 5) }
        assertEquals(480, suggestSleep(25, 420, nights, zone).duration)
        assertEquals(0, suggestSleep(25, 420, nights, zone).samples)
    }
    @Test fun bedtimeAdvanceCrossesMidnightInSmallSteps() {
        val nights = List(4) { night(0, 10, 480, 4) }
        assertEquals(23 * 60 + 55, suggestSleep(25, 420, nights, zone).bedtime)
        assertEquals(4, suggestSleep(25, 420, nights, zone).samples)
    }
    private fun at(day: Int, hour: Int, minute: Int = 0) =
        LocalDate.of(2026, 12, day).atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    @Test fun aBedtimeAfterMidnightBelongsToTheNightBefore() {
        assertEquals(LocalDate.of(2026, 12, 5), nightOf(at(5, 23, 30), zone))
        assertEquals(LocalDate.of(2026, 12, 5), nightOf(at(6, 1), zone))
        assertEquals(LocalDate.of(2026, 12, 5), nightOf(at(6, 5, 59), zone))
        assertEquals(LocalDate.of(2026, 12, 6), nightOf(at(6, 6), zone))
    }

    @Test fun theFirstWaterLogAfterQuietTimeIsTheWakeUp() {
        val start = at(6, 1)
        val quietUntil = at(6, 7)
        // During the bedtime's quiet time, or inside quiet hours, a drink doesn't end the night.
        assertEquals(false, waterLogEndsSleep(start, quietUntil, 0, at(6, 3)))
        assertEquals(false, waterLogEndsSleep(start, quietUntil, at(6, 7, 30), at(6, 7, 10)))
        // After both, it does.
        assertEquals(true, waterLogEndsSleep(start, quietUntil, 0, at(6, 7, 8)))
        assertEquals(true, waterLogEndsSleep(start, quietUntil, 0, quietUntil))
        // No bedtime in progress, or one left running for more than a day, is left alone.
        assertEquals(false, waterLogEndsSleep(0, 0, 0, at(6, 8)))
        assertEquals(false, waterLogEndsSleep(start, quietUntil, 0, at(7, 2)))
    }
}
