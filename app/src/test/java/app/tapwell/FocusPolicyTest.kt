package app.tapwell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusPolicyTest {
    private val locks = setOf(INSTAGRAM, SHORTS)
    private val open = { FocusBudget(Long.MAX_VALUE) }

    @Test fun onlyLockedAppsAndTheShortsPlayerAreTargets() {
        var asked = false
        val shorts = { asked = true; true }
        assertEquals(INSTAGRAM, focusTarget(INSTAGRAM, locks, shorts))
        assertFalse("Shorts is only checked while YouTube is in front", asked)
        assertEquals(SHORTS, focusTarget(YOUTUBE, locks, shorts))
        assertNull("Normal YouTube stays usable", focusTarget(YOUTUBE, locks) { false })
        assertNull(focusTarget(YOUTUBE, setOf(INSTAGRAM)) { true })
        assertNull(focusTarget("com.example.bank", locks, shorts))
        assertNull(focusTarget(null, locks, shorts))
        assertNull(focusTarget(INSTAGRAM, emptySet(), shorts))
    }

    @Test fun lockedAppWithoutSessionShowsTheGateOnlyPressingBackForShorts() {
        assertEquals(FocusDecision.Gate(INSTAGRAM), FocusPolicy().decide(INSTAGRAM, 0, open, 1_000))
        assertFalse(FocusDecision.Gate(INSTAGRAM).pressBack)
        assertTrue(FocusDecision.Gate(SHORTS).pressBack)
        assertEquals(FocusDecision.Ignore, FocusPolicy().decide(null, 0, open, 1_000))
    }

    @Test fun openSessionAllowsUntilTheSessionOrDailyLimitEnds() {
        assertEquals(FocusDecision.Allow(60_080), FocusPolicy().decide(INSTAGRAM, 60_000, open, 0))
        assertEquals(FocusDecision.Allow(20_080), FocusPolicy().decide(INSTAGRAM, 60_000, { FocusBudget(20_000) }, 0))
    }

    @Test fun reachedDailyLimitGatesEvenWithAnOpenSession() {
        val decision = FocusPolicy().decide(INSTAGRAM, 60_000, { FocusBudget(0, "limit reached") }, 0)
        assertEquals(FocusDecision.Gate(INSTAGRAM), decision)
    }

    @Test fun dailyLimitIsNotReadWithoutASession() {
        FocusPolicy().decide(INSTAGRAM, 0, { throw AssertionError("budget read") }, 0)
    }

    @Test fun repeatedPromptsWithinHalfASecondWaitForTheRest() {
        val policy = FocusPolicy()
        assertEquals(FocusDecision.Gate(INSTAGRAM), policy.decide(INSTAGRAM, 0, open, 10_000))
        assertEquals(FocusDecision.Wait(300), policy.decide(INSTAGRAM, 0, open, 10_200))
        assertEquals(FocusDecision.Gate(INSTAGRAM), policy.decide(INSTAGRAM, 0, open, 10_500))
    }

    @Test fun trackerFollowsTheScreenInFront() {
        val tracker = ForegroundTracker()
        assertTrue(tracker.apply(ScreenEvent(true, LAUNCHER, "Home", 1)))
        // Android pauses the old screen before or after resuming the new one; either order ends on the new one.
        assertTrue(tracker.apply(ScreenEvent(true, INSTAGRAM, "Main", 2)))
        assertFalse(tracker.apply(ScreenEvent(false, LAUNCHER, "Home", 3)))
        assertEquals(INSTAGRAM, tracker.top?.packageName)
        assertTrue(tracker.apply(ScreenEvent(false, INSTAGRAM, "Main", 4)))
        assertNull("Screen off or a switch in progress", tracker.top)
        assertTrue(tracker.apply(ScreenEvent(true, INSTAGRAM, "Main", 5)))
        assertTrue("A new screen of the same app counts", tracker.apply(ScreenEvent(true, INSTAGRAM, "Reels", 6)))
        assertFalse("The earlier screen pausing leaves the newer one in front",
            tracker.apply(ScreenEvent(false, INSTAGRAM, "Main", 7)))
        assertEquals("Reels", tracker.top?.className)
    }

    private companion object {
        const val LAUNCHER = "com.sec.android.app.launcher"
    }
}
