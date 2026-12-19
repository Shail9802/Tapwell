package app.tapwell

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/** How Tapwell notices a locked app coming to the front. */
internal enum class FocusBlocker {
    /** Tapwell's Accessibility service: blocks apps and the Shorts player. Some payment apps refuse to open while it's on. */
    ACCESSIBILITY,

    /** Usage access and Display over other apps: blocks whole apps, not Shorts. No Accessibility needed. */
    USAGE
}

/** Brings the Focus gate for [target] to the front. */
internal fun openFocusGate(context: Context, target: String) {
    context.startActivity(
        Intent(context, GateActivity::class.java)
            .putExtra(GateActivity.EXTRA_TARGET, target)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    )
}

/**
 * The Usage access blocker. While the screen is on and an app is locked, it reads Android's activity events about
 * every 0.7 s and shows the same Focus gate as the Accessibility service, with the same NFC unlock. Starting the
 * gate from the background is allowed because Tapwell holds Display over other apps.
 *
 * It can't see inside an app, so YouTube Shorts is not blocked this way.
 */
class FocusWatcher : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val tracker = ForegroundTracker()
    private val policy = FocusPolicy()
    private val poll = Runnable { poll() }
    private val recheck = Runnable { inspect() }
    private var cursor = 0L
    private var receiverRegistered = false
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            handler.removeCallbacks(poll)
            handler.removeCallbacks(recheck)
            if (intent.action == Intent.ACTION_SCREEN_ON) handler.post(poll)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(this),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (!wanted(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!receiverRegistered) {
            ContextCompat.registerReceiver(this, screen,
                IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) },
                ContextCompat.RECEIVER_NOT_EXPORTED)
            receiverRegistered = true
            // An app that has stayed in front for a while resumed before the service started: look back an hour.
            cursor = System.currentTimeMillis() - HOUR
        }
        handler.removeCallbacks(poll)
        if (getSystemService(PowerManager::class.java).isInteractive) handler.post(poll)
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (receiverRegistered) unregisterReceiver(screen)
        super.onDestroy()
    }

    private fun poll() {
        if (!wanted(this)) {
            stopSelf()
            return
        }
        val now = System.currentTimeMillis()
        var changed = false
        screenEvents(this, cursor, now)?.forEach { changed = tracker.apply(it) || changed }
        cursor = now
        if (changed) inspect()
        handler.postDelayed(poll, POLL_INTERVAL)
    }

    private fun inspect() {
        handler.removeCallbacks(recheck)
        val store = Store.get(this)
        val foreground = tracker.top?.packageName?.takeIf { it != packageName }
        // Shorts plays inside YouTube's main screen, so only whole locked apps are recognized here.
        val target = focusTarget(foreground, store.locks()) { false }
        val decision = policy.decide(target, target?.let(store::accessLeft) ?: 0L, {
            FocusUsage.budget(this, target!!, store.dailyLimit(target), System.currentTimeMillis())
        }, SystemClock.elapsedRealtime())
        when (decision) {
            FocusDecision.Ignore -> Unit
            is FocusDecision.Allow -> handler.postDelayed(recheck, decision.recheckIn)
            is FocusDecision.Wait -> handler.postDelayed(recheck, decision.recheckIn)
            is FocusDecision.Gate -> openFocusGate(this, decision.target)
        }
    }

    companion object {
        private const val CHANNEL = "focus_lock"
        private const val NOTIFICATION_ID = 7301
        private const val POLL_INTERVAL = 700L
        private const val HOUR = 60 * MINUTE

        /** Whether this blocker should be running: chosen, needed and allowed. */
        internal fun wanted(context: Context): Boolean {
            val store = Store.get(context)
            return store.focusBlocker() == FocusBlocker.USAGE && ready(context) && store.locks().isNotEmpty()
        }

        /** Both permissions the Usage access blocker needs. */
        internal fun ready(context: Context): Boolean = FocusUsage.allowed(context) && Settings.canDrawOverlays(context)

        /** Starts or stops the watcher to match the settings. Safe to call often. */
        internal fun sync(context: Context) {
            val intent = Intent(context, FocusWatcher::class.java)
            if (!wanted(context)) {
                context.stopService(intent)
                return
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: IllegalStateException) {
                // Android refused a start from the background; the next app open or boot starts it.
            }
        }

        /** The last [limit] app screens Android reported in front, newest first. Null without Usage access. */
        internal fun recentScreens(context: Context, now: Long, limit: Int = 20): List<ScreenEvent>? =
            screenEvents(context, now - HOUR, now)?.filter { it.resumed }?.takeLast(limit)?.reversed()

        private fun screenEvents(context: Context, from: Long, to: Long): List<ScreenEvent>? {
            if (!FocusUsage.allowed(context) || to <= from) return null
            val events = try {
                context.getSystemService(UsageStatsManager::class.java).queryEvents(from, to)
            } catch (_: SecurityException) {
                return null
            } ?: return null
            val event = UsageEvents.Event()
            val screens = mutableListOf<ScreenEvent>()
            while (events.hasNextEvent() && events.getNextEvent(event)) {
                val resumed = when (event.eventType) {
                    UsageEvents.Event.ACTIVITY_RESUMED -> true
                    UsageEvents.Event.ACTIVITY_PAUSED -> false
                    else -> continue
                }
                screens += ScreenEvent(resumed, event.packageName, event.className.orEmpty(), event.timeStamp)
            }
            return screens
        }

        private fun notification(context: Context): Notification {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL) == null) {
                manager.createNotificationChannel(NotificationChannel(CHANNEL, "Focus lock", NotificationManager.IMPORTANCE_MIN).apply {
                    description = "Shown while Tapwell watches for locked apps with Usage access."
                    setShowBadge(false)
                })
            }
            return NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_tapwell_mark)
                .setContentTitle("Focus lock is on")
                .setContentText("Locked apps open after you scan your Focus tag.")
                .setOngoing(true)
                .setSilent(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setContentIntent(PendingIntent.getActivity(context, 7301,
                    Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                .build()
        }
    }
}
