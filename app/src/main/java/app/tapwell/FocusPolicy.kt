package app.tapwell

/**
 * How Tapwell notices a locked app coming to the front. The user picks one; only one runs at a time.
 * [blocksShorts]: whether it can tell the Shorts player from the rest of YouTube.
 */
internal enum class FocusBlocker(val title: String, val blocksShorts: Boolean) {
    /** Tapwell's Accessibility service, always on. Some payment apps refuse to open while it's on. */
    ACCESSIBILITY("Accessibility", true),

    /** The same service, switched on by Tapwell only while a locked app is in front. Needs a one-time ADB grant. */
    ON_DEMAND("Accessibility only while a locked app is open", true),

    /** Usage access and Display over other apps. Whole apps only; no Accessibility. */
    USAGE("Usage access", false)
}

/**
 * The method that actually runs: the chosen one while it works, otherwise Usage access as a fallback, otherwise
 * none. For [FocusBlocker.USAGE], [chosenReady] and [usageReady] are the same.
 */
internal fun runningBlocker(chosen: FocusBlocker, chosenReady: Boolean, usageReady: Boolean): FocusBlocker? = when {
    chosenReady -> chosen
    usageReady -> FocusBlocker.USAGE
    else -> null
}

/** Changing to a method that blocks less while a lock depends on it takes the Focus tag, like other loosening. */
internal fun blockerChangeNeedsTag(from: FocusBlocker, to: FocusBlocker, locks: Set<String>): Boolean =
    from.blocksShorts && !to.blocksShorts && SHORTS in locks

/** The app packages behind the lock list: Shorts is YouTube. The only apps the Accessibility service hears from. */
internal fun lockedPackages(locks: Set<String>): Set<String> = locks.mapTo(mutableSetOf(), ::focusPackage)

/**
 * Android's colon-separated enabled-services setting with Tapwell's service added or removed. [forms] are the
 * spellings of Tapwell's component (full and short class name); other apps' services are kept as they are.
 */
internal fun accessibilityServicesWith(current: String?, forms: List<String>, enabled: Boolean): String {
    val others = current.orEmpty().split(':').filter { it.isNotBlank() && it !in forms }
    return (if (enabled) others + forms.first() else others).joinToString(":")
}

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
