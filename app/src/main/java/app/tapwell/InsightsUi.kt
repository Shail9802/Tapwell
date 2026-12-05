package app.tapwell

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs

private fun percent(value: Float) = "${(value * 100).toInt()}%"

private fun windowText(context: Context, window: TimeWindow) =
    "${clockText(context, window.startHour * 60)}–${clockText(context, (window.startHour + 2) * 60 % 1440)}"

/** Activity → Insights: patterns from the phone's own history, one card per habit. */
@Composable
internal fun HabitInsightsSection(activity: MainActivity, now: Long) {
    val store = activity.store
    val revision by store.revision.collectAsState()
    val zone = ZoneId.systemDefault()
    val today = localDay(now, zone)
    val nowMinute = java.time.Instant.ofEpochMilli(now).atZone(zone).let { it.hour * 60 + it.minute }
    val days = remember(revision) { store.habitDays() }
    val habits = store.habits().filter { days[it.id].orEmpty().isNotEmpty() }
    Text("Insights", style = MaterialTheme.typography.titleLarge)
    Text("Patterns worked out on this phone from up to a year of your logs. No account, no model and nothing sent anywhere.",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (habits.isEmpty()) {
        UiSection("No patterns yet") {
            Text("Log a habit for a couple of weeks and Tapwell will show when you usually do it, which days go best and how you’re pacing today.",
                style = MaterialTheme.typography.bodyMedium)
        }
    }
    habits.forEach { habit ->
        val todaySummary = days[habit.id]?.get(today)
        val insights = remember(revision, habit.id, today, nowMinute / 15) {
            habitInsights(days[habit.id].orEmpty(), today, nowMinute, todaySummary?.count ?: 0, todaySummary?.goalMinute != null)
        }
        HabitInsightsCard(activity, habit, insights)
    }
    RoutineCard(activity, now, days, revision)
}

/** A confirmed change waiting in a dialog. */
private class PendingChange(val title: String, val body: String, val action: String, val run: () -> Unit)

/** Sleep and meal-break suggestions for when reminders pause. Nothing changes until the user confirms. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun RoutineCard(activity: MainActivity, now: Long, days: HabitDays, revision: Long) {
    val store = activity.store
    val zone = ZoneId.systemDefault()
    val today = localDay(now, zone)
    val quiet = remember(revision) { store.quietHours() }
    val sleep = remember(revision, today) { sleepPattern(SleepStore(activity).nights(), now, zone) }
    val day = remember(revision, today) { dayPattern(days, today) }
    val quietSuggestion = remember(quiet, sleep, day) { suggestQuietHours(quiet, sleep, day) }
    val work = store.workDays()
    val log = remember(revision) { store.mealLog() }
    val dismissed = remember(revision) { store.mealDismissed() }
    val busy = remember(revision) { store.busyPauses() }
    var pending by remember { mutableStateOf<PendingChange?>(null) }
    fun range(start: Int, end: Int) = "${clockText(activity, start)}–${clockText(activity, end)}"
    fun typeDays(type: DayType) = if (type == DayType.WORK) work else ALL_DAYS and work.inv()
    UiSection("Sleep and meal breaks") {
        when {
            sleep != null -> Insight("Sleep", "Over your last ${sleep.nights} logged nights you usually slept " +
                "${range(sleep.bedtime, sleep.wake)}, about ${spanText(sleep.minutes)}.")
            day != null -> Insight("Your day", "You usually log your first habit around ${clockText(activity, day.firstHour * 60)} " +
                "and your last around ${clockText(activity, day.lastHour % 24 * 60)}.")
            else -> Text("Log sleep in the Sleep tab, or keep logging habits, and Tapwell will suggest quiet hours that match when you sleep.",
                style = MaterialTheme.typography.bodyMedium)
        }
        val current = if (quiet.enabled) "Quiet hours are ${range(quiet.startMinute, quiet.endMinute)}" else "Quiet hours are off"
        quietSuggestion?.let { suggestion ->
            val why = when (suggestion.reason) {
                QuietReason.DIARY -> "$current. Matching them to your sleep pauses reminders while you sleep and brings them back when you wake."
                QuietReason.STILL_ACTIVE -> "$current, but you’re usually still logging habits after they start, so reminders pause while you’re awake."
                QuietReason.ACTIVE_EARLY -> "$current, but you’re usually up and logging habits before they end."
            }
            Insight("Quiet hours", why)
            OutlinedButton(onClick = {
                pending = PendingChange("Change quiet hours?",
                    "Reminders will pause ${range(suggestion.startMinute, suggestion.endMinute)}. Due reminders wait until quiet hours end. " +
                        "You can change this any time in Settings → Reminders → Quiet hours.", "Change") {
                    store.saveQuietHours(QuietHours(true, suggestion.startMinute, suggestion.endMinute))
                    activity.notice("Quiet hours ${range(suggestion.startMinute, suggestion.endMinute)}")
                }
            }) { Text("Use ${range(suggestion.startMinute, suggestion.endMinute)}") }
        }
        var anyMeal = false
        for (meal in Meal.entries) for (type in DayType.entries) {
            if (typeDays(type) == 0) continue
            val window = store.mealSnooze(meal, type)
            val name = meal.title.lowercase()
            val when_ = "on ${type.label.lowercase()} (${daysText(typeDays(type))})"
            val pattern = mealPattern(log, meal, type, work, today, zone)
            if (pattern != null) {
                // Logged meals are the best evidence: they say when you actually ate.
                anyMeal = true
                Insight("${meal.title} · ${type.label.lowercase()}",
                    "From ${pattern.meals} logged ${if (meal == Meal.LUNCH) "lunches" else "dinners"} $when_, you usually eat ${range(pattern.startMinute, pattern.endMinute)}.")
                mealWindowFromLog(pattern, window)?.let { (start, end) ->
                    OutlinedButton(onClick = {
                        pending = PendingChange("${if (window.enabled) "Change" else "Turn on"} $name break?",
                            "On ${type.label.lowercase()}, reminders due ${range(start, end)} will wait until you finish $name. " +
                                "You can still log a habit during a meal.", if (window.enabled) "Change" else "Turn on") {
                            store.saveMealWindow(meal, type, true, start, end)
                            activity.notice("${meal.title} break ${range(start, end)}")
                        }
                    }) { Text("Use ${range(start, end)} ${type.label.lowercase()}") }
                }
                continue
            }
            val suggestion = suggestMealBreak(meal, type, window, days, today, work, dismissed, busy) ?: continue
            anyMeal = true
            val (start, end) = suggestion.startMinute to suggestion.endMinute
            val keys = suggestion.hours.map { dismissedKey(meal, type, it) }
            Insight("${meal.title} break? · ${type.label.lowercase()}",
                "${when_.replaceFirstChar { it.uppercase() }}, reminders due around ${range(suggestion.hours.first() * 60, (suggestion.hours.last() + 1) * 60)} " +
                    "waited $LATE_MINUTES minutes or more ${percent(suggestion.lateShare)} of the time (${suggestion.reminders} reminders). " +
                    "Tapwell can’t tell why. If that’s when you eat, a $name break holds them until you’re done.")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    pending = PendingChange("${if (window.enabled) "Change" else "Turn on"} $name break?",
                        "Reminders due ${range(start, end)} on ${type.label.lowercase()} will wait until the break ends. You can still log " +
                            "a habit during a meal, and change this any time in Settings → Reminders → Meal breaks.",
                        if (window.enabled) "Change" else "Turn on") {
                        store.saveMealWindow(meal, type, true, start, end)
                        activity.notice("${meal.title} break ${range(start, end)}")
                    }
                }) { Text("${if (window.enabled) "Use" else "Turn on"} ${range(start, end)}") }
                TextButton(onClick = {
                    store.dismissMealHours(keys)
                    activity.notice("Got it. Tapwell won’t suggest a $name break then.")
                }) { Text("Not a meal") }
                TextButton(onClick = {
                    pending = PendingChange("Pause reminders as a busy time?",
                        "Reminders due ${range(start, end)} on ${type.label.lowercase()} will wait until it ends. Edit or remove it in " +
                            "Settings → Reminders → Busy times.", "Add") {
                        store.saveBusyPauses(store.busyPauses() + BusyPause(java.util.UUID.randomUUID().toString(), "Busy time", start, end, typeDays(type)))
                        store.dismissMealHours(keys)
                        activity.notice("Busy time ${range(start, end)} added")
                    }
                }) { Text("Pause as busy time") }
            }
        }
        if (!anyMeal && quietSuggestion == null && (sleep != null || day != null)) {
            Text("Your quiet hours and meal breaks already fit your routine.", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    pending?.let { change ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(change.title) },
            text = { Text(change.body) },
            confirmButton = { TextButton(onClick = { change.run(); Reminders.reconcile(activity); pending = null }) { Text(change.action) } },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun HabitInsightsCard(activity: MainActivity, habit: Habit, insights: HabitInsights) {
    UiSection(habit.title) {
        if (!insights.enoughData) {
            val progress = minOf(insights.spanDays.toFloat() / INSIGHT_MIN_SPAN, insights.loggedDays.toFloat() / INSIGHT_MIN_LOGGED).coerceIn(0f, 1f)
            Text("Keep logging: patterns appear after about two weeks with at least $INSIGHT_MIN_LOGGED days logged. " +
                "So far: ${insights.spanDays} ${if (insights.spanDays == 1) "day" else "days"}, ${insights.loggedDays} logged.",
                style = MaterialTheme.typography.bodyMedium)
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            return@UiSection
        }
        // Rhythm
        if (insights.peaks.isNotEmpty()) {
            Insight("Your rhythm", "Most active " + insights.peaks.joinToString(" and ") {
                "${windowText(activity, it)} (${percent(it.share)})"
            } + ".")
            HourChart(activity, insights)
        }
        // Goal days by weekday
        val weekday = insights.weekdayRate
        val weekend = insights.weekendRate
        if (weekday != null || weekend != null) {
            val parts = buildList {
                add("Goal reached on ${insights.goalDays} of ${insights.spanDays} days")
                if (weekday != null) add("weekdays ${percent(weekday)}")
                if (weekend != null) add("weekends ${percent(weekend)}")
            }
            val toughest = insights.toughestDay?.getDisplayName(TextStyle.FULL, Locale.getDefault())
            Insight("Best days", parts.joinToString(" · ") + "." + (toughest?.let { " $it is usually the hardest." } ?: ""))
        }
        // Pace
        insights.typicalGoalMinute?.let { minute ->
            val usual = "You usually reach your goal by ${clockText(activity, minute)}."
            val today = when (insights.pace) {
                Pace.AHEAD -> " Today you’re ahead of your usual pace."
                Pace.ON_TRACK -> " Today you’re on track."
                Pace.BEHIND -> insights.usualByNow?.let { " By now you’ve usually logged $it; you’re a little behind." } ?: ""
                null -> ""
            }
            Insight("Pace", usual + today)
        }
        // Timing against the reminder
        insights.averageOffset?.let { offset ->
            val timing = when {
                abs(offset) < 1 -> "You usually log right when it’s due"
                offset > 0 -> "You usually log ${dueOffsetText(offset).removeSuffix(" late")} after it’s due"
                else -> "You usually log ${dueOffsetText(offset).removeSuffix(" early")} before it’s due"
            }
            Insight("Timing", "$timing · ${percent(insights.onTimeShare ?: 0f)} within 10 minutes.")
        }
        // How it's logged
        if (insights.sourceShares.isNotEmpty()) {
            Insight("How you log", insights.sourceShares.take(3).joinToString(" · ") { (source, share) -> "${source.label} ${percent(share)}" })
        }
        IntervalSuggestion(activity, habit, insights)
    }
}

@Composable
private fun Insight(title: String, body: String) {
    Column(Modifier.semantics(mergeDescendants = true) { }) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text(body, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Logs by hour of day across the year. */
@Composable
private fun HourChart(context: Context, insights: HabitInsights) {
    val color = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val max = (insights.hours.maxOrNull() ?: 0).coerceAtLeast(1)
    val description = "Logs by hour. Busiest: " + insights.peaks.joinToString(", ") { windowText(context, it) }
    Column {
        Canvas(Modifier.fillMaxWidth().height(72.dp).semantics { contentDescription = description }) {
            val gap = 3.dp.toPx()
            val width = (size.width - gap * 23) / 24
            insights.hours.forEachIndexed { hour, count ->
                val x = hour * (width + gap)
                drawRoundRect(track, Offset(x, 0f), Size(width, size.height), CornerRadius(width / 2))
                if (count > 0) {
                    val height = (size.height * count / max).coerceAtLeast(width)
                    drawRoundRect(color, Offset(x, size.height - height), Size(width, height), CornerRadius(width / 2))
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf(0, 6, 12, 18).forEach {
                Text(clockText(context, it * 60).replace(":00", ""), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Offers a reminder interval that matches the usual gap between logs; nothing changes until the user confirms. */
@Composable
private fun IntervalSuggestion(activity: MainActivity, habit: Habit, insights: HabitInsights) {
    val store = activity.store
    val settings = store.habitSettings(habit)
    if (!settings.enabled) return
    val current = (settings.intervalMillis / 60_000).toInt()
    val suggested = suggestedIntervalMinutes(insights, current) ?: return
    var confirming by rememberSaveable(habit.id) { mutableStateOf(false) }
    Insight("Suggestion", "You usually log about every ${durationText(insights.averageGap!! * 60_000L)}, " +
        "but reminders come every ${durationText(settings.intervalMillis)}. A ${durationText(suggested * 60_000L)} interval may fit your rhythm better.")
    OutlinedButton(onClick = { confirming = true }) { Text("Use ${durationText(suggested * 60_000L)}") }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("Change ${habit.title} reminders?") },
            text = { Text("Reminders will come every ${durationText(suggested * 60_000L)} instead of every ${durationText(settings.intervalMillis)}. You can change this any time in Configure.") },
            confirmButton = {
                TextButton(onClick = {
                    store.saveHabit(habit, habit.title, settings.copy(minutes = suggested, intervalSeconds = suggested * 60))
                    Reminders.reconcile(activity)
                    activity.notice("${habit.title} reminders every ${durationText(suggested * 60_000L)}")
                    confirming = false
                }) { Text("Change") }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("Cancel") } }
        )
    }
}
