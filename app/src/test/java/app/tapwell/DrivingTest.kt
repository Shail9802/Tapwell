package app.tapwell

import org.junit.Assert.assertEquals
import org.junit.Test

class DrivingTest {
    private val start = 1_000_000_000L
    private val hour = 60 * MINUTE

    @Test
    fun shortDrivesHoldWaterUntilTheFirstFullHour() {
        // Water due 10 minutes into the drive reminds at the one-hour mark, not before.
        assertEquals(start + hour, drivingTrigger(Habit.WATER, start + 10 * MINUTE, start, hour))
        // Already overdue when the drive began: still the first checkpoint.
        assertEquals(start + hour, drivingTrigger(Habit.WATER, start - 30 * MINUTE, start, hour))
        assertEquals(start + hour, drivingTrigger(Habit.WATER, start + hour, start, hour))
    }

    @Test
    fun longDrivesRemindWaterOncePerCheckpoint() {
        // After the one-hour reminder, the five-minute retry waits for the two-hour mark.
        assertEquals(start + 2 * hour, drivingTrigger(Habit.WATER, start + hour + 5 * MINUTE, start, hour))
        assertEquals(start + 3 * hour, drivingTrigger(Habit.WATER, start + 2 * hour + 1, start, hour))
        assertEquals(start + 90 * MINUTE, drivingTrigger(Habit.WATER, start + 10 * MINUTE, start, 90 * MINUTE))
    }

    @Test
    fun otherHabitsWaitForTheDriveToEnd() {
        assertEquals(0L, drivingTrigger(Habit.STAND, start + 10 * MINUTE, start, hour))
        assertEquals(0L, drivingTrigger(Habit("custom", "Stretch"), start + 3 * hour, start, hour))
        // Not driving, or nothing scheduled: unchanged.
        assertEquals(start + 10 * MINUTE, drivingTrigger(Habit.STAND, start + 10 * MINUTE, 0L, hour))
        assertEquals(0L, drivingTrigger(Habit.WATER, 0L, start, hour))
    }

    @Test
    fun eitherSourceStartsOneContinuousDrive() {
        assertEquals(0L, drivingSince(0L, 0L, start))
        assertEquals(start, drivingSince(start, 0L, start + hour))
        assertEquals(start, drivingSince(start + 20 * MINUTE, start, start + hour))
        // A missed "stopped" signal must not hold reminders indefinitely.
        assertEquals(0L, drivingSince(start, 0L, start + DRIVING_MAX_MILLIS + 1))
        // A future timestamp (clock change) is ignored.
        assertEquals(0L, drivingSince(start + hour, 0L, start))
    }
}
