package app.tapwell

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
        return
    }
    habits.forEach { habit ->
        val todaySummary = days[habit.id]?.get(today)
        val insights = remember(revision, habit.id, today, nowMinute / 15) {
            habitInsights(days[habit.id].orEmpty(), today, nowMinute, todaySummary?.count ?: 0, todaySummary?.goalMinute != null)
        }
        HabitInsightsCard(activity, habit, insights)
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
