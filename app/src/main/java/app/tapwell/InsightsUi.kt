package app.tapwell

import androidx.compose.ui.draw.clip

import androidx.compose.foundation.background

import androidx.compose.foundation.layout.size

import androidx.compose.foundation.layout.fillMaxHeight

import androidx.compose.foundation.layout.padding

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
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
    SectionTitle("Insights")
    Text("Worked out on this phone from up to a year of logs. Nothing leaves your phone.",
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
        quietSuggestion?.let { suggestion ->
            // The tiles show the times; the caption says only why.
            val why = when (suggestion.reason) {
                QuietReason.DIARY -> "Matches the sleep you’ve logged"
                QuietReason.STILL_ACTIVE -> "You’re usually still logging habits after they start"
                QuietReason.ACTIVE_EARLY -> "You’re usually up and logging habits before they end"
            }
            Heading("Quiet hours")
            StatRow {
                StatTile(if (quiet.enabled) range(quiet.startMinute, quiet.endMinute) else "Off", null, "now", null)
                StatTile(range(suggestion.startMinute, suggestion.endMinute), null, "suggested", 1f)
            }
            Caption(why)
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
            ActionList {
                OutlinedButton(onClick = {
                    pending = PendingChange("${if (window.enabled) "Change" else "Turn on"} $name break?",
                        "Reminders due ${range(start, end)} on ${type.label.lowercase()} will wait until the break ends. You can still log " +
                            "a habit during a meal, and change this any time in Settings → Reminders → Meal breaks.",
                        if (window.enabled) "Change" else "Turn on") {
                        store.saveMealWindow(meal, type, true, start, end)
                        activity.notice("${meal.title} break ${range(start, end)}")
                    }
                }) { Text("${if (window.enabled) "Use" else "Turn on"} ${range(start, end)}") }
                ActionRow("Not a meal", "Stop suggesting a break at this time") {
                    store.dismissMealHours(keys)
                    activity.notice("Got it. Tapwell won’t suggest a $name break then.")
                }
                ActionRow("Pause as busy time", "For a meeting or class instead") {
                    pending = PendingChange("Pause reminders as a busy time?",
                        "Reminders due ${range(start, end)} on ${type.label.lowercase()} will wait until it ends. Edit or remove it in " +
                            "Settings → Reminders → Busy times.", "Add") {
                        store.saveBusyPauses(store.busyPauses() + BusyPause(java.util.UUID.randomUUID().toString(), "Busy time", start, end, typeDays(type)))
                        store.dismissMealHours(keys)
                        activity.notice("Busy time ${range(start, end)} added")
                    }
                }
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
            // Still collecting: two tiles that fill as the days add up, and one short line.
            StatRow {
                StatTile("${insights.spanDays.coerceAtMost(INSIGHT_MIN_SPAN)}", "/$INSIGHT_MIN_SPAN", "days tracked",
                    insights.spanDays.toFloat() / INSIGHT_MIN_SPAN)
                StatTile("${insights.loggedDays.coerceAtMost(INSIGHT_MIN_LOGGED)}", "/$INSIGHT_MIN_LOGGED", "days logged",
                    insights.loggedDays.toFloat() / INSIGHT_MIN_LOGGED)
            }
            Caption("Patterns unlock when both are full.")
            return@UiSection
        }
        // When: the hour chart says it best; the caption names the busiest window.
        if (insights.peaks.isNotEmpty()) {
            Heading("When you log")
            HourChart(activity, insights)
            Caption("Busiest " + insights.peaks.joinToString(" and ") { windowText(activity, it) })
        }
        // Goal days
        val weekday = insights.weekdayRate
        val weekend = insights.weekendRate
        if (weekday != null || weekend != null) {
            Heading("Goal reached")
            StatRow {
                StatTile("${insights.goalDays}", "/${insights.spanDays}", "days",
                    insights.goalDays.toFloat() / insights.spanDays.coerceAtLeast(1))
                if (weekday != null) StatTile(percent(weekday), null, "weekdays", weekday)
                if (weekend != null) StatTile(percent(weekend), null, "weekends", weekend)
            }
            insights.toughestDay?.let { Caption("${it.getDisplayName(TextStyle.FULL, Locale.getDefault())}s are usually hardest") }
        }
        // Pace today
        insights.typicalGoalMinute?.let { minute ->
            Heading("Today’s pace")
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) { }) {
                    Text(clockText(activity, minute), style = MaterialTheme.typography.headlineSmall)
                    Caption("usually done by")
                }
                insights.pace?.let { PaceChip(it, insights.usualByNow) }
            }
        }
        // Timing against the reminder
        insights.averageOffset?.let { offset ->
            Heading("Timing")
            StatRow {
                StatTile(percent(insights.onTimeShare ?: 0f), null, "within 10 min", insights.onTimeShare ?: 0f)
                StatTile(if (abs(offset) < 1) "On time" else spanText(offset), null,
                    when { abs(offset) < 1 -> "on average"; offset > 0 -> "late on average"; else -> "early on average" }, null)
            }
        }
        // How it's logged
        if (insights.sourceShares.isNotEmpty()) {
            Heading("How you log")
            SourceBar(insights.sourceShares)
        }
        IntervalSuggestion(activity, habit, insights)
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun Caption(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun StatRow(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

/** A big number with a short label; when [fraction] is given the tile fills with colour to show it. */
@Composable
private fun androidx.compose.foundation.layout.RowScope.StatTile(value: String, of: String?, label: String, fraction: Float?) {
    val colors = MaterialTheme.colorScheme
    androidx.compose.material3.Surface(Modifier.weight(1f).fillMaxHeight(), shape = MaterialTheme.shapes.medium,
        color = colors.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth()
            .then(if (fraction != null) Modifier.progressFill(fraction, colors.primaryContainer) else Modifier)
            .semantics(mergeDescendants = true) { }
            .padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.Bottom) {
                Text(value, style = MaterialTheme.typography.titleLarge, maxLines = 1)
                if (of != null) Text(of, Modifier.padding(start = 2.dp, bottom = 2.dp), style = MaterialTheme.typography.labelLarge,
                    color = colors.onSurfaceVariant)
            }
            Text(label, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        }
    }
}

/** Ahead / on track / behind as a small coloured pill with a symbol, so the state isn't shown by colour alone. */
@Composable
private fun PaceChip(pace: Pace, usualByNow: Int?) {
    val colors = MaterialTheme.colorScheme
    val (text, container, content) = when (pace) {
        Pace.AHEAD -> Triple("↑ Ahead", colors.secondaryContainer, colors.onSecondaryContainer)
        Pace.ON_TRACK -> Triple("✓ On track", colors.secondaryContainer, colors.onSecondaryContainer)
        Pace.BEHIND -> Triple("↓ Behind" + (usualByNow?.let { " · usually $it by now" } ?: ""), colors.tertiaryContainer, colors.onTertiaryContainer)
    }
    androidx.compose.material3.Surface(shape = androidx.compose.foundation.shape.CircleShape, color = container, contentColor = content) {
        Text(text, Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = MaterialTheme.typography.labelLarge)
    }
}

/** One bar split by how logs were made, with a legend underneath. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun SourceBar(shares: List<Pair<HabitLogSource, Float>>) {
    val colors = MaterialTheme.colorScheme
    val palette = listOf(colors.primary, colors.tertiary, colors.secondary, colors.outline)
    val shown = shares.take(4)
    val description = shown.joinToString(", ") { (source, share) -> "${source.label} ${percent(share)}" }
    Column(Modifier.semantics { contentDescription = "How you log: $description" }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().height(12.dp).clip(androidx.compose.foundation.shape.CircleShape),
            horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            shown.forEachIndexed { i, (_, share) ->
                androidx.compose.foundation.layout.Box(Modifier.weight(share.coerceAtLeast(.02f)).fillMaxHeight()
                    .background(palette[i % palette.size]))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            shown.forEachIndexed { i, (source, share) ->
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    androidx.compose.foundation.layout.Box(Modifier.size(10.dp).clip(androidx.compose.foundation.shape.CircleShape)
                        .background(palette[i % palette.size]))
                    Text("${source.label} ${percent(share)}", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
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
        // Each label starts under its own hour's bar, so the axis matches the data (6 PM sits at 75%, not the end).
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
            listOf(0, 6, 12, 18).forEach {
                Text(clockText(context, it * 60).replace(":00", ""), Modifier.padding(start = maxWidth * it / 24),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Offers a reminder interval that matches the usual gap between logs; nothing changes until the user confirms. */
@Composable
private fun IntervalSuggestion(activity: MainActivity, habit: Habit, insights: HabitInsights) {
    val store = activity.store
    val settings = store.habitSettings(habit)
    // With reminders off the suggestion still shows, as an offer to turn them on at a pace that fits.
    // NFC habits can only remind once a tag is paired, the same rule as the habit's settings.
    val canRemind = !settings.needsNfc || store.hasTags(habit.tagSlot)
    if (!settings.enabled && !canRemind) return
    val current = (settings.intervalMillis / 60_000).toInt()
    val suggested = suggestedIntervalMinutes(insights, current) ?: return
    val suggestedText = durationText(suggested * 60_000L)
    var confirming by rememberSaveable(habit.id) { mutableStateOf(false) }
    Heading("Suggested reminder")
    StatRow {
        StatTile(if (settings.enabled) durationText(settings.intervalMillis) else "Off", null, "reminders now", null)
        StatTile(suggestedText, null, "suggested", 1f)
    }
    Caption("Matches how often you usually log")
    OutlinedButton(onClick = { confirming = true }) {
        Text(if (settings.enabled) "Remind every $suggestedText" else "Turn on, every $suggestedText")
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(if (settings.enabled) "Change ${habit.title} reminders?" else "Turn on ${habit.title} reminders?") },
            text = {
                Text(if (settings.enabled) "Reminders will come every $suggestedText instead of every ${durationText(settings.intervalMillis)}."
                    else "Tapwell will remind you every $suggestedText. Quiet hours, meal breaks and busy times still pause them." +
                    " You can change this any time in the habit’s settings.")
            },
            confirmButton = {
                TextButton(onClick = {
                    store.saveHabit(habit, habit.title, settings.copy(enabled = true, minutes = suggested, intervalSeconds = suggested * 60))
                    Reminders.reconcile(activity)
                    activity.notice("${habit.title} reminders every $suggestedText")
                    confirming = false
                }) { Text(if (settings.enabled) "Change" else "Turn on") }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("Cancel") } }
        )
    }
}
