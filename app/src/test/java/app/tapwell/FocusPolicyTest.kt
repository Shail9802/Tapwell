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

    @Test fun chosenMethodRunsWhileItWorksOtherwiseUsageAccessStandsIn() {
        assertEquals(FocusBlocker.ON_DEMAND, runningBlocker(FocusBlocker.ON_DEMAND, chosenReady = true, usageReady = true))
        assertEquals(FocusBlocker.USAGE, runningBlocker(FocusBlocker.ACCESSIBILITY, chosenReady = false, usageReady = true))
        assertEquals(FocusBlocker.USAGE, runningBlocker(FocusBlocker.ON_DEMAND, chosenReady = false, usageReady = true))
        assertNull(runningBlocker(FocusBlocker.ACCESSIBILITY, chosenReady = false, usageReady = false))
        assertNull(runningBlocker(FocusBlocker.USAGE, chosenReady = false, usageReady = false))
    }

    @Test fun onlyLooseningShortsBlockingNeedsTheFocusTag() {
        assertTrue(blockerChangeNeedsTag(FocusBlocker.ACCESSIBILITY, FocusBlocker.USAGE, locks))
        assertTrue(blockerChangeNeedsTag(FocusBlocker.ON_DEMAND, FocusBlocker.USAGE, locks))
        assertFalse(blockerChangeNeedsTag(FocusBlocker.ACCESSIBILITY, FocusBlocker.ON_DEMAND, locks))
        assertFalse(blockerChangeNeedsTag(FocusBlocker.USAGE, FocusBlocker.ACCESSIBILITY, locks))
        assertFalse("Every method blocks whole apps", blockerChangeNeedsTag(FocusBlocker.ACCESSIBILITY, FocusBlocker.USAGE, setOf(INSTAGRAM)))
    }

    @Test fun accessibilityHearsOnlyFromLockedApps() {
        assertEquals(setOf(INSTAGRAM, YOUTUBE), lockedPackages(locks))
        assertEquals(setOf(YOUTUBE), lockedPackages(setOf(SHORTS, YOUTUBE)))
        assertEquals(emptySet<String>(), lockedPackages(emptySet()))
    }

    @Test fun switchingTapwellsServiceKeepsOtherServices() {
        val forms = listOf("app.tapwell/app.tapwell.FocusService", "app.tapwell/.FocusService")
        val talkBack = "com.google.android.marvin.talkback/.TalkBackService"
        assertEquals("app.tapwell/app.tapwell.FocusService", accessibilityServicesWith(null, forms, true))
        assertEquals("$talkBack:app.tapwell/app.tapwell.FocusService", accessibilityServicesWith(talkBack, forms, true))
        assertEquals("Not added twice, whichever spelling Android saved",
            "$talkBack:app.tapwell/app.tapwell.FocusService", accessibilityServicesWith("app.tapwell/.FocusService:$talkBack", forms, true))
        assertEquals(talkBack, accessibilityServicesWith("$talkBack:app.tapwell/.FocusService", forms, false))
        assertEquals("", accessibilityServicesWith("app.tapwell/app.tapwell.FocusService", forms, false))
        assertEquals("", accessibilityServicesWith("", forms, false))
    }

    private companion object {
        const val LAUNCHER = "com.sec.android.app.launcher"
    }
}
