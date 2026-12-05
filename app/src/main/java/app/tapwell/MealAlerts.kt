package app.tapwell

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Meal-time notifications: "Lunch time?" when a meal break starts, an ongoing note while you eat, and
 * "Finished lunch?" at the usual end. Called at the end of every reminder reconcile, so boot, time changes and app
 * updates reschedule it too.
 */
internal object MealAlerts {
    const val TICK = "app.tapwell.MEAL_TICK"
    const val START = "app.tapwell.MEAL_START"
    const val SKIP = "app.tapwell.MEAL_SKIP"
    const val FINISH = "app.tapwell.MEAL_FINISH"
    const val NOT_YET = "app.tapwell.MEAL_NOT_YET"
    const val EXTRA_MEAL = "meal"
    private const val CHANNEL = "meal_times"
    private const val PROMPT_ID = 300
    private const val SESSION_ID = 301

    fun reconcile(context: Context) {
        val store = Store.get(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val allowed = Reminders.notificationsAllowed(context)
        var next = 0L
        val active = store.activeMeal()
        if (active != null) {
            manager.cancel(PROMPT_ID)
            when {
                active.askedAt > 0 && now >= active.pausedUntil() -> {
                    // Nobody answered "Finished?": the meal ends when the question was asked.
                    store.finishMeal(active.askedAt, auto = true)
                    manager.cancel(SESSION_ID)
                    Reminders.reconcile(context)
                    return
                }
                active.askedAt == 0L && now >= active.askAt -> {
                    store.markMealAsked(now)
                    manager.cancel(SESSION_ID) // A fresh post, so the question alerts even after "Not yet".
                    if (allowed) manager.notify(SESSION_ID, question(context, active.copy(askedAt = now), zone))
                    next = now + MEAL_ANSWER_MINUTES * MINUTE
                }
                else -> {
                    if (allowed) manager.notify(SESSION_ID, if (active.askedAt > 0) question(context, active, zone) else ongoing(context, active, zone))
                    next = active.pausedUntil()
                }
            }
        } else {
            manager.cancel(SESSION_ID)
            next = prompt(context, store, manager, now, zone, allowed)
        }
        schedule(context, next)
    }

    /** Posts "Lunch time?" while a meal break is on and that meal isn't logged yet; returns the next break start. */
    private fun prompt(context: Context, store: Store, manager: NotificationManager, now: Long, zone: ZoneId, allowed: Boolean): Long {
        if (!store.mealPrompts()) { manager.cancel(PROMPT_ID); return 0L }
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val work = store.workDays()
        val eaten = store.mealLog().filter { it.date(zone) == today }.map { it.meal }.toSet()
        var next = 0L
        var showing: Meal? = null
        for (meal in Meal.entries) {
            if (!store.mealSnooze(meal).enabled) continue
            for (day in listOf(today, today.plusDays(1))) {
                val window = store.mealSnooze(meal, dayType(day, work))
                val start = at(day, window.startMinute, zone)
                val end = at(day, window.endMinute, zone)
                val key = "${meal.name}:$day"
                if (day == today && (meal in eaten || store.mealPromptSkipped() == key)) continue
                if (now < start) { if (next == 0L || start < next) next = start; continue }
                if (day == today && now < end && showing == null) {
                    showing = meal
                    if (store.mealPromptShown() != key && allowed) {
                        manager.notify(PROMPT_ID, promptNotification(context, meal, end - now + 60 * MINUTE))
                        store.markMealPromptShown(key)
                    }
                }
            }
        }
        return next
    }

    private fun at(day: LocalDate, minute: Int, zone: ZoneId) =
        day.atStartOfDay().plusMinutes(minute.toLong()).atZone(zone).toInstant().toEpochMilli()

    private fun channel(context: Context): String {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Meal times", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Asks when you start and finish a meal, so reminders wait while you eat."
            })
        }
        return CHANNEL
    }

    private fun action(context: Context, action: String, meal: Meal, code: Int): PendingIntent = PendingIntent.getBroadcast(
        context, code, Intent(context, ReminderReceiver::class.java).setAction(action).putExtra(EXTRA_MEAL, meal.name),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun base(context: Context, title: String, body: String) = NotificationCompat.Builder(context, channel(context))
        .setSmallIcon(R.drawable.ic_tapwell_mark)
        .setContentTitle(title)
        .setContentText(body)
        .setStyle(NotificationCompat.BigTextStyle().bigText(body))
        .setCategory(Notification.CATEGORY_REMINDER)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setContentIntent(PendingIntent.getActivity(context, 310,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra("open_tab", "HABITS"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))

    private fun promptNotification(context: Context, meal: Meal, timeout: Long): Notification {
        val name = meal.title.lowercase()
        return base(context, "${meal.title} time?", "Tap Start $name when you begin eating. Reminders wait until you finish.")
            .setAutoCancel(true)
            .setTimeoutAfter(timeout)
            .addAction(R.drawable.ic_tapwell_mark, "Start $name", action(context, START, meal, 311))
            .addAction(R.drawable.ic_tapwell_mark, "Not today", action(context, SKIP, meal, 312))
            .build()
    }

    private fun ongoing(context: Context, active: ActiveMeal, zone: ZoneId): Notification {
        val name = active.meal.title.lowercase()
        return base(context, "${active.meal.title} since ${clockAt(context, active.start, zone)}",
            "Reminders are paused. Tap Finish $name when you’re done; Tapwell checks in at ${clockAt(context, active.askAt, zone)}.")
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .addAction(R.drawable.ic_tapwell_mark, "Finish $name", action(context, FINISH, active.meal, 313))
            .build()
    }

    private fun question(context: Context, active: ActiveMeal, zone: ZoneId): Notification {
        val name = active.meal.title.lowercase()
        val extend = Store.get(context).mealExtend()
        return base(context, "Finished $name?",
            "Started ${clockAt(context, active.start, zone)}. If you don’t answer, it’s logged as finished at ${clockAt(context, active.askedAt, zone)}.")
            .setOnlyAlertOnce(true)
            .addAction(R.drawable.ic_tapwell_mark, "Yes, finished", action(context, FINISH, active.meal, 314))
            .addAction(R.drawable.ic_tapwell_mark, "Not yet (+$extend min)", action(context, NOT_YET, active.meal, 315))
            .build()
    }

    private fun clockAt(context: Context, time: Long, zone: ZoneId) =
        clockText(context, Instant.ofEpochMilli(time).atZone(zone).let { it.hour * 60 + it.minute })

    private fun schedule(context: Context, next: Long) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val tick = PendingIntent.getBroadcast(context, 320, Intent(context, ReminderReceiver::class.java).setAction(TICK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        if (next <= 0L) { alarms.cancel(tick); return }
        try {
            if (alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, tick)
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, tick)
        } catch (_: SecurityException) {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, tick)
        }
    }

    /** Handles a notification button or the meal alarm. */
    fun handle(context: Context, intent: Intent) {
        val store = Store.get(context)
        val now = System.currentTimeMillis()
        val meal = intent.getStringExtra(EXTRA_MEAL)?.let { name -> Meal.entries.firstOrNull { it.name == name } }
        val manager = context.getSystemService(NotificationManager::class.java)
        when (intent.action) {
            START -> if (meal != null) { manager.cancel(PROMPT_ID); store.startMeal(meal, now) }
            SKIP -> if (meal != null) {
                manager.cancel(PROMPT_ID)
                store.skipMealPrompt("${meal.name}:${localDay(now, ZoneId.systemDefault())}")
            }
            FINISH -> { manager.cancel(SESSION_ID); store.finishMeal(now, auto = false) }
            NOT_YET -> store.extendMeal(now)
        }
        Reminders.reconcile(context)
    }
}
