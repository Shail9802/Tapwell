package app.tapwell

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo

class FocusService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private val inspect = Runnable { inspectForeground() }
    private val expiry = Runnable { inspectForeground() }
    private val policy = FocusPolicy()
    // Held here: SharedPreferences keeps its listeners only weakly.
    private var lockWatch: SharedPreferences.OnSharedPreferenceChangeListener? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        limitToLockedApps()
        lockWatch = Store.get(this).onLocksChanged(::limitToLockedApps)
        // The always-on method is back: the Usage access fallback steps aside.
        FocusWatcher.sync(this)
        inspectForeground()
    }

    /**
     * Android sends events only from the packages on the lock list (YouTube for Shorts), so the service hears
     * nothing from other apps, payment apps included. With no locks it listens to Tapwell alone, since an empty
     * list would mean every app.
     */
    private fun limitToLockedApps() {
        val info = serviceInfo ?: return
        info.packageNames = lockedPackages(Store.get(this).locks()).ifEmpty { setOf(packageName) }.toTypedArray()
        serviceInfo = info
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val locks = Store.get(this).locks()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            event.packageName?.toString() !in locks &&
            !(event.packageName?.toString() == YOUTUBE && SHORTS in locks)
        ) return
        if (!handler.hasCallbacks(inspect)) handler.postDelayed(inspect, 90)
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        lockWatch?.let(Store.get(this)::stopWatching)
        // Turned off in Settings: Usage access stands in if the always-on method was chosen.
        FocusWatcher.sync(this)
        super.onDestroy()
    }

    private fun inspectForeground() {
        handler.removeCallbacks(expiry)
        val store = Store.get(this)
        // With the Usage access blocker chosen, FocusWatcher shows the gate; two blockers would prompt twice.
        if (store.focusBlocker() == FocusBlocker.USAGE) return
        val locks = store.locks()
        if (locks.isEmpty()) return
        val root = rootInActiveWindow ?: return
        val target = focusTarget(root.packageName?.toString(), locks) { showsShorts(root) }
        val decision = policy.decide(target, target?.let(store::accessLeft) ?: 0L, {
            FocusUsage.budget(this, target!!, store.dailyLimit(target), System.currentTimeMillis())
        }, SystemClock.elapsedRealtime())
        when (decision) {
            FocusDecision.Ignore -> Unit
            is FocusDecision.Allow -> handler.postDelayed(expiry, decision.recheckIn)
            is FocusDecision.Wait -> handler.postDelayed(expiry, decision.recheckIn)
            is FocusDecision.Gate -> if (decision.pressBack && performGlobalAction(GLOBAL_ACTION_BACK)) {
                // Give YouTube time to close the player before bringing the gate to the front.
                handler.postDelayed({ openFocusGate(this, decision.target) }, 300)
            } else {
                openFocusGate(this, decision.target)
            }
        }
    }

    private fun showsShorts(root: AccessibilityNodeInfo): Boolean {
        val pending = ArrayDeque<AccessibilityNodeInfo>()
        pending.add(root)
        var visited = 0
        while (pending.isNotEmpty() && visited++ < 650) {
            val node = pending.removeLast()
            if (!node.isVisibleToUser) continue
            val id = node.viewIdResourceName?.substringAfterLast('/') ?: ""
            if (isShortsPlayerId(id)) return true
            // The Shorts shortcut in the ordinary bottom bar must stay visible and usable.
            // Only its selected tab state indicates that the Shorts screen is actually open.
            if (node.isSelected && node.isClickable && node.contentDescription?.toString().equals("Shorts", true)) {
                return true
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let(pending::add)
        }
        return false
    }

    companion object {
        internal fun enabled(context: Context): Boolean {
            val expected = ComponentName(context, FocusService::class.java)
            val manager = context.getSystemService(AccessibilityManager::class.java)
            return manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .any { ComponentName(it.resolveInfo.serviceInfo.packageName, it.resolveInfo.serviceInfo.name) == expected }
        }
    }
}
