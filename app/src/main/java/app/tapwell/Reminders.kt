package app.tapwell

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import java.time.ZoneId

internal object Reminders {
    const val WATER_DISMISSED = "app.tapwell.WATER_DISMISSED"
    const val WATER_TEST_DISMISSED = "app.tapwell.WATER_TEST_DISMISSED"
    const val TEST_EXPIRY = "test_expiry"

    fun exactAllowed(context: Context): Boolean =
        context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    fun notificationsAllowed(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java).areNotificationsEnabled() &&
            (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED)

    fun reconcile(context: Context) {
        val store = Store.get(context)
        val alarms = context.getSystemService(AlarmManager::class.java)
        val notifications = context.getSystemService(NotificationManager::class.java)
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val snoozes = store.reminderSnoozes()
        // A bedtime routine or a meal in progress holds every reminder until it ends.
        val sessionEnds = maxOf(store.sleepSessionUntil().takeIf { it > now } ?: 0L, store.mealPauseUntil(now))
        val waterWait = store.waterWaitUntil(now)
        val pausedNow = maxOf(snoozedUntil(snoozes, now, zone), sessionEnds)
        val sleepEnds = maxOf(quietUntil(store.quietHours(), now, zone), sessionEnds)
        // While driving, only Water reminds, and only on long drives; the rest waits for the drive to end.
        val drivingSince = store.drivingSince(now)
        val waterAfter = store.drivingSettings().waterAfterMinutes * MINUTE
        val popups = arrayListOf<String>()
        for (habit in store.habits()) {
            val settings = store.habitSettings(habit)
            val alarm = alarmIntent(context, habit)
            if (!store.habitReady(habit, settings)) {
                alarms.cancel(alarm)
                notifications.cancel(notificationTag(habit), notificationId(habit))
                continue
            }
            val state = store.habitState(habit, now)
            // Do not leave an older ongoing Water notification visible throughout sleep either.
            // Its due state remains intact and a single notification is posted after quiet hours.
            if (sleepEnds > now) notifications.cancel(notificationTag(habit), notificationId(habit))
            var trigger = deferReminder(reminderTrigger(settings, state), now, snoozes, zone)
            if (trigger > 0 && sessionEnds > now) trigger = maxOf(trigger, sessionEnds)
            // Water waits a little after a meal; logging it early is still fine.
            if (trigger > 0 && habit == Habit.WATER && waterWait > now) trigger = maxOf(trigger, waterWait)
            trigger = drivingTrigger(habit, trigger, drivingSince, waterAfter)
            if (state.sentAt == 0L) notifications.cancel(notificationTag(habit), notificationId(habit))
            if (trigger in 1..now) {
                if (notificationsAllowed(context)) {
                    val importance = notify(context, notifications, habit, settings, state)
                    if (importance >= NotificationManager.IMPORTANCE_DEFAULT) popups.add(habit.id)
                    store.markReminderSent(habit, state, now, posted = importance > NotificationManager.IMPORTANCE_NONE)
                    trigger = drivingTrigger(habit, deferReminder(reminderTrigger(settings, state.copy(sentAt = now)), now, snoozes, zone),
                        drivingSince, waterAfter)
                } else {
                    trigger = now + DEFAULT_RETRY_MINUTES * MINUTE
                }
            } else if (pausedNow == 0L && waterWait == 0L && drivingSince == 0L && habit == Habit.WATER && hasPendingAlert(state, now) &&
                notificationsAllowed(context) && notifications.activeNotifications.none {
                    it.id == notificationId(Habit.WATER) && it.notification.deleteIntent != null
                }
            ) {
                notify(context, notifications, habit, settings, state, restored = true)
            }
            val next = reminderWake(habit, trigger, now, zone)
            if (next == 0L) {
                alarms.cancel(alarm)
                continue
            }
            try {
                if (alarms.canScheduleExactAlarms()) {
                    alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, alarm)
                } else {
                    alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, alarm)
                }
            } catch (_: SecurityException) {
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, alarm)
            }
        }
        if (popups.isNotEmpty()) {
            showPopup(context, notifications, reminderScreen(context).putStringArrayListExtra(ReminderActivity.EXTRA_POPUPS, popups))
        }
        MealAlerts.reconcile(context)
    }

    fun test(context: Context, habit: Habit): Boolean =
        postTest(context, habit, SystemClock.elapsedRealtime() + MINUTE, restored = false)

    fun restoreWaterTest(context: Context, expiry: Long) {
        postTest(context, Habit.WATER, expiry, restored = true)
    }

    private fun postTest(context: Context, habit: Habit, expiry: Long, restored: Boolean): Boolean {
        val remaining = expiry - SystemClock.elapsedRealtime()
        if (remaining <= 0) return false
        if (!notificationsAllowed(context)) return false
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = ReminderAlerts.channel(context, manager, habit)
        if (channel.importance == NotificationManager.IMPORTANCE_NONE) return false
        if (Store.get(context).habitSettings(habit).needsNfc) NfcAutomation.enableIfNeeded(context)
        val screen = reminderScreen(context).putExtra(ReminderActivity.EXTRA_TEST_HABIT, habit.id)
        val open = PendingIntent.getActivity(context, TEST_ID, screen,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val alert = notification(context, channel.id, "Test reminder · ${habit.title}", "Tap to try the reminder screen. Nothing is logged and your timer stays as it is.", open)
            .setTimeoutAfter(remaining)
        if (habit == Habit.WATER) {
            val dismiss = Intent(context, ReminderReceiver::class.java).setAction(WATER_TEST_DISMISSED)
                .putExtra(TEST_EXPIRY, expiry)
            keepWaterAlert(alert, open, dismissIntent(context, dismiss), restored)
        } else alert.setAutoCancel(true)
        manager.notify(TEST_ID, alert.build())
        if (channel.importance >= NotificationManager.IMPORTANCE_DEFAULT) showPopup(context, manager, screen)
        return true
    }

    fun cancelTest(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(TEST_ID)
    }

    fun restoreWaterReminder(context: Context) {
        val habit = Habit.WATER
        val store = Store.get(context)
        val settings = store.habitSettings(habit)
        val now = System.currentTimeMillis()
        val state = store.habitState(habit, now)
        if (!store.habitReady(habit, settings) || !hasPendingAlert(state, now)) return
        val zone = ZoneId.systemDefault()
        if (snoozedUntil(store.reminderSnoozes(), now, zone) > now || store.sleepSessionUntil() > now ||
            store.mealPauseUntil(now) > 0 || store.waterWaitUntil(now) > 0 || store.drivingSince(now) > 0) {
            // Schedule the wake boundary instead of recreating a dismissed Water notification
            // during a meal or overnight quiet hours.
            reconcile(context)
            return
        }
        if (!notificationsAllowed(context)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        val importance = notify(context, manager, habit, settings, state, restored = true)
        if (importance >= NotificationManager.IMPORTANCE_DEFAULT) {
            showPopup(context, manager, reminderScreen(context).putExtra(ReminderActivity.EXTRA_HABIT, habit.id))
        }
    }

    private fun showPopup(context: Context, manager: NotificationManager, screen: Intent) {
        // Never cover navigation with a full-screen prompt while driving; the notification is enough.
        if (Store.get(context).drivingSince(System.currentTimeMillis()) > 0) return
        if (!Settings.canDrawOverlays(context) || manager.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL) return
        try {
            context.startActivity(screen)
        } catch (_: SecurityException) {
            // The notification still opens the reminder if Android denies the background launch.
        }
    }

    fun cancel(context: Context, habit: Habit) {
        val alarm = alarmIntent(context, habit)
        context.getSystemService(AlarmManager::class.java).cancel(alarm)
        alarm.cancel()
        context.getSystemService(NotificationManager::class.java)
            .cancel(notificationTag(habit), notificationId(habit))
    }

    private fun alarmIntent(context: Context, habit: Habit): PendingIntent = PendingIntent.getBroadcast(
        context, requestCode(habit),
        Intent(context, ReminderReceiver::class.java).setAction("app.tapwell.REMIND")
            .setData(habitUri(habit)),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun notify(
        context: Context,
        manager: NotificationManager,
        habit: Habit,
        settings: HabitSettings,
        state: HabitState,
        restored: Boolean = false
    ): Int {
        val channel = ReminderAlerts.channel(context, manager, habit)
        if (settings.needsNfc && channel.importance != NotificationManager.IMPORTANCE_NONE) {
            NfcAutomation.enableIfNeeded(context)
        }
        val open = PendingIntent.getActivity(
            context, requestCode(habit),
            reminderScreen(context)
                .setData(habitUri(habit))
                .putExtra(ReminderActivity.EXTRA_HABIT, habit.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val title = when (habit) {
            Habit.WATER -> "Time to drink water"
            Habit.STAND -> "Time to stand up"
            else -> habit.title
        }
        val body = when {
            habit == Habit.WATER ->
                "Drink ${waterAmount(context, settings.servingMl)}, then scan your Water tag. ${waterAmount(context, state.loggedMl)} of ${waterAmount(context, settings.goalMl)} so far today."
            habit == Habit.STAND -> "Stand up and stretch, then scan your Stand tag."
            settings.needsNfc -> "Scan a paired tag when you’re done."
            else -> "Tap to mark it done."
        }
        val alert = notification(context, channel.id, title, body, open)
        if (habit == Habit.WATER) {
            val dismiss = Intent(context, ReminderReceiver::class.java).setAction(WATER_DISMISSED)
            keepWaterAlert(alert, open, dismissIntent(context, dismiss), restored)
        }
        manager.notify(notificationTag(habit), notificationId(habit), alert.build())
        return channel.importance
    }

    private fun notification(context: Context, channel: String, title: String, body: String, open: PendingIntent) =
        NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_tapwell_mark)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(open)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setCategory(Notification.CATEGORY_REMINDER)

    private fun dismissIntent(context: Context, intent: Intent): PendingIntent = PendingIntent.getBroadcast(
        context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun keepWaterAlert(
        builder: NotificationCompat.Builder,
        open: PendingIntent,
        dismiss: PendingIntent,
        restored: Boolean
    ) {
        builder.setOngoing(true)
            .setAutoCancel(false)
            .setDeleteIntent(dismiss)
            .addAction(R.drawable.ic_water, "Scan Water tag", open)
        if (restored) builder.setSilent(true)
    }

    private const val TEST_ID = 200

    private fun reminderScreen(context: Context) =
        Intent(context, ReminderActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    private fun requestCode(habit: Habit) = if (habit == Habit.STAND) 1 else 0
    private fun notificationId(habit: Habit) = 100 + requestCode(habit)
    private fun notificationTag(habit: Habit): String? = habit.id.takeIf { habit.role == null }
    private fun habitUri(habit: Habit): Uri? = notificationTag(habit)?.let { Uri.fromParts("tapwell-habit", it, null) }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Reminders.WATER_DISMISSED -> Reminders.restoreWaterReminder(context)
            Reminders.WATER_TEST_DISMISSED -> Reminders.restoreWaterTest(context, intent.getLongExtra(Reminders.TEST_EXPIRY, 0))
            MealAlerts.TICK, MealAlerts.START, MealAlerts.SKIP, MealAlerts.FINISH, MealAlerts.NOT_YET -> MealAlerts.handle(context, intent)
            else -> {
                if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) migrateLauncherAppearance(context)
                if (intent.action == Intent.ACTION_BOOT_COMPLETED) Store.get(context).clearDrivingState()
                if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) Driving.sync(context)
                Reminders.reconcile(context)
                if (Store.get(context).waterExportEnabled()) WaterHealth.schedule(context)
                FocusWatcher.sync(context)
            }
        }
    }
}
