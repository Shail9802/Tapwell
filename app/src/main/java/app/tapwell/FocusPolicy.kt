package app.tapwell

/** What a blocker should do about the app in front. Shared by every way Tapwell can notice that app. */
internal sealed interface FocusDecision {
    /** Nothing locked is in front. */
    data object Ignore : FocusDecision

    /** A Focus session or work break is open; look again after [recheckIn] ms, when it may have ended. */
    data class Allow(val recheckIn: Long) : FocusDecision

    /** The gate was just shown; look again after [recheckIn] ms instead of prompting twice. */
    data class Wait(val recheckIn: Long) : FocusDecision

    /** Show the Focus gate for [target]. For Shorts, close the player with Back first. */
    data class Gate(val target: String) : FocusDecision {
        val pressBack: Boolean get() = target == SHORTS
    }
}

/** The locked target in front, or null. [showsShorts] is only asked when YouTube is in front and Shorts is locked. */
internal fun focusTarget(foreground: String?, locks: Set<String>, showsShorts: () -> Boolean): String? = when {
    foreground == null || locks.isEmpty() -> null
    foreground in locks -> foreground
    foreground == YOUTUBE && SHORTS in locks && showsShorts() -> SHORTS
    else -> null
}

/**
 * Decides whether a locked [target] may stay open. [accessLeft] is the open session or work break, [budget] the
 * daily limit, read only while a session is open. Times are [elapsed] realtime; one gate per 500 ms at most.
 */
internal class FocusPolicy {
    private var lastGate = Long.MIN_VALUE

    fun decide(target: String?, accessLeft: Long, budget: () -> FocusBudget, elapsed: Long): FocusDecision {
        if (target == null) return FocusDecision.Ignore
        if (accessLeft > 0) {
            val daily = budget()
            if (daily.blocked == null) return FocusDecision.Allow(minOf(accessLeft, daily.remaining) + 80)
        }
        if (lastGate != Long.MIN_VALUE && elapsed - lastGate in 0 until THROTTLE) {
            return FocusDecision.Wait(THROTTLE - (elapsed - lastGate))
        }
        lastGate = elapsed
        return FocusDecision.Gate(target)
    }

    private companion object {
        const val THROTTLE = 500L
    }
}

/** One Usage access event that matters for knowing which screen is in front. */
internal data class ScreenEvent(val resumed: Boolean, val packageName: String, val className: String, val at: Long)

/**
 * The app screen in front, followed from Android's activity resumed and paused events in time order. A pause of
 * the screen in front leaves nothing known in front until the next resume (screen off, a switch in progress).
 */
internal class ForegroundTracker {
    var top: ScreenEvent? = null
        private set

    /** Applies [event] and reports whether the app or screen in front changed. */
    fun apply(event: ScreenEvent): Boolean {
        val before = top
        if (event.resumed) top = event
        else if (top?.packageName == event.packageName && top?.className == event.className) top = null
        return before?.packageName != top?.packageName || before?.className != top?.className
    }

    fun clear() {
        top = null
    }
}
