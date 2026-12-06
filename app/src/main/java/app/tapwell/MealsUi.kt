package app.tapwell

import androidx.compose.foundation.layout.padding

import androidx.compose.foundation.layout.heightIn

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

private fun minuteAt(time: Long, zone: ZoneId) = Instant.ofEpochMilli(time).atZone(zone).let { it.hour * 60 + it.minute }

/** The meal that fits the time of day: lunch from 10 AM, dinner from 4 PM, and neither overnight or early morning. */
internal fun mealNow(minute: Int): Meal? = when {
    minute < 10 * 60 -> null
    minute < 16 * 60 -> Meal.LUNCH
    else -> Meal.DINNER
}

/** Habits → Meals: start and finish a meal so reminders wait while you eat. */
@Composable
internal fun MealCard(activity: MainActivity, now: Long) {
    val store = activity.store
    val revision by store.revision.collectAsState()
    val zone = ZoneId.systemDefault()
    val today = localDay(now, zone)
    val active = remember(revision) { store.activeMeal() }
    val eaten = remember(revision, today) { store.mealLog().filter { it.date(zone) == today } }
    val waterWait = remember(revision, now / 60_000) { store.waterWaitUntil(now) }
    fun clock(time: Long) = clockText(activity, minuteAt(time, zone))
    UiSection("Meals") {
        if (active != null) {
            val name = active.meal.title.lowercase()
            Text("${active.meal.title} since ${clock(active.start)}", style = MaterialTheme.typography.bodyLarge)
            val canAsk = remember(revision) { Reminders.notificationsAllowed(activity) }
            Text(
                when {
                    active.askedAt > 0 && canAsk -> "Tapwell asked if you’ve finished. If you don’t answer, it’s logged as finished at ${clock(active.askedAt)}."
                    active.askedAt > 0 -> "Still eating? Notifications are off, so Tapwell can’t ask. It’s logged as finished at ${clock(active.askedAt)} unless you choose Not yet."
                    canAsk -> "Reminders are paused while you eat. Tapwell checks in at ${clock(active.askAt)}."
                    else -> "Reminders are paused while you eat. Notifications are off, so finish it here; otherwise it’s logged as finished around ${clock(active.askAt)}."
                },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            ExpressiveAction(onClick = {
                store.finishMeal(System.currentTimeMillis(), auto = false)
                Reminders.reconcile(activity)
                activity.notice("${active.meal.title} logged")
            }, modifier = Modifier.fillMaxWidth()) { Text("Finish $name") }
            ActionList {
                if (active.askedAt > 0) ActionRow("Not finished yet", "Tapwell checks again in ${store.mealExtend()} min") {
                    store.extendMeal(System.currentTimeMillis()); Reminders.reconcile(activity)
                }
                ActionRow("Cancel this meal", "Started by mistake? Nothing is logged.") {
                    store.cancelMeal(); Reminders.reconcile(activity)
                }
            }
        } else {
            Text(
                when {
                    eaten.isEmpty() -> "Log when you start and finish eating. Reminders wait while you eat, and your meal breaks learn your real meal times."
                    eaten.map { it.meal }.toSet().size == Meal.entries.size -> "Lunch and dinner logged for today: " +
                        eaten.joinToString(" · ") { "${it.meal.title} ${clock(it.start)}–${clock(it.end)}" }
                    else -> "Today: " + eaten.joinToString(" · ") { "${it.meal.title} ${clock(it.start)}–${clock(it.end)}" }
                },
                style = MaterialTheme.typography.bodyMedium
            )
            if (waterWait > 0) Text("Water reminders resume at ${clock(waterWait)}, ${store.mealWaterWait()} minutes after your meal. You can still log water before then.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            // Only the meal that fits the time of day, and only once a day.
            val next = mealNow(minuteAt(now, zone))?.takeIf { meal -> eaten.none { it.meal == meal } }
            if (next != null) ExpressiveAction(onClick = {
                store.startMeal(next, System.currentTimeMillis())
                Reminders.reconcile(activity)
            }, modifier = Modifier.fillMaxWidth()) { Text("Start ${next.title.lowercase()}") }
        }
    }
}

private data class MealDraft(val enabled: Boolean, val workStart: Int, val workEnd: Int, val offStart: Int, val offEnd: Int) {
    val valid get() = !enabled || (workEnd > workStart && offEnd > offStart)
}

/** Settings → Reminders → Meal breaks. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MealBreaksDialog(activity: MainActivity, dismiss: () -> Unit) {
    val store = activity.store
    val work = store.workDays()
    var drafts by remember {
        mutableStateOf(Meal.entries.associateWith { meal ->
            val w = store.mealSnooze(meal, DayType.WORK)
            val o = store.mealSnooze(meal, DayType.OFF)
            MealDraft(w.enabled, w.startMinute, w.endMinute, o.startMinute, o.endMinute)
        })
    }
    var prompts by remember { mutableStateOf(store.mealPrompts()) }
    var waterWait by remember { mutableStateOf(store.mealWaterWait()) }
    var extend by remember { mutableStateOf(store.mealExtend()) }
    // Meal, day type and whether the start time is being edited.
    var editing by remember { mutableStateOf<Triple<Meal, DayType, Boolean>?>(null) }
    val valid = drafts.values.all { it.valid }
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Meal breaks") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Reminders that come due during a meal break wait until it ends. You can still log a habit while you eat.")
                for (meal in Meal.entries) {
                    val draft = drafts.getValue(meal)
                    HorizontalDivider()
                    SwitchRow(meal.title, draft.enabled) { drafts = drafts + (meal to draft.copy(enabled = it)) }
                    if (draft.enabled) for (type in DayType.entries) {
                        val days = if (type == DayType.WORK) work else ALL_DAYS and work.inv()
                        if (days == 0) continue
                        val (start, end) = if (type == DayType.WORK) draft.workStart to draft.workEnd else draft.offStart to draft.offEnd
                        Text("${type.label} · ${daysText(days)}", style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TimeRangeFields(clockText(context, start), clockText(context, end),
                            onStart = { editing = Triple(meal, type, true) }, onEnd = { editing = Triple(meal, type, false) })
                    }
                }
                if (!valid) Text("End time must be after start time.", color = MaterialTheme.colorScheme.error)
                HorizontalDivider()
                SwitchRow("Ask when it’s meal time", prompts,
                    detail = "A notification when a meal break starts lets you log when you start and finish eating.") { prompts = it }
                GroupLabel("Wait before Water reminders")
                Text("How long Water reminders wait after you finish a logged meal.", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0, 15, 30, 45, 60).forEach { m -> FilterChip(waterWait == m, { waterWait = m }, label = { Text(if (m == 0) "Don’t wait" else "$m min") }) }
                }
                GroupLabel("“Not yet” adds")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(5, 10, 15).forEach { m -> FilterChip(extend == m, { extend = m }, label = { Text("$m min") }) }
                }
                Text("Tapwell asks if you’ve finished after your usual meal length (1 hr 30 min until you’ve logged $MEAL_MIN_LOGGED meals). " +
                    "Workdays follow the days set in Work break.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                for ((meal, d) in drafts) {
                    store.saveMealWindow(meal, DayType.WORK, d.enabled, d.workStart, d.workEnd)
                    store.saveMealWindow(meal, DayType.OFF, d.enabled, d.offStart, d.offEnd)
                }
                store.saveMealOptions(prompts, waterWait, extend)
                Reminders.reconcile(activity)
                dismiss()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } }
    )
    editing?.let { (meal, type, start) ->
        val d = drafts.getValue(meal)
        val minute = when {
            type == DayType.WORK && start -> d.workStart
            type == DayType.WORK -> d.workEnd
            start -> d.offStart
            else -> d.offEnd
        }
        ClockDialog("${meal.title} ${if (start) "starts" else "ends"} · ${type.label.lowercase()}", minute, dismiss = { editing = null }) { m ->
            val updated = when {
                type == DayType.WORK && start -> d.copy(workStart = m)
                type == DayType.WORK -> d.copy(workEnd = m)
                start -> d.copy(offStart = m)
                else -> d.copy(offEnd = m)
            }
            drafts = drafts + (meal to updated)
            editing = null
        }
    }
}

/**
 * Habits → Busy today. A reminder setting, not a habit: an outlined panel with a settings mark, a short summary and a
 * chevron, so it reads as something to adjust rather than something to log. It asks each day for that day's
 * meetings or classes, and the list starts empty every day.
 */
@Composable
internal fun BusyTodayCard(activity: MainActivity, now: Long) {
    val store = activity.store
    val revision by store.revision.collectAsState()
    val zone = ZoneId.systemDefault()
    val today = localDay(now, zone)
    val busy = remember(revision, today) { busyToday(store.busyPauses(), today) }
    var open by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val minute = minuteAt(now, zone)
    val summary = if (busy.isEmpty()) "Any meetings or classes today? Add them so reminders wait." else busy.joinToString(" · ") { pause ->
        val mark = if (minute in pause.startMinute until pause.endMinute) " (now)" else ""
        "${pause.name} ${clockText(activity, pause.startMinute)}–${clockText(activity, pause.endMinute)}$mark"
    }
    androidx.compose.material3.Surface(
        onClick = { open = true },
        shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
        color = androidx.compose.ui.graphics.Color.Transparent,
        border = androidx.compose.foundation.BorderStroke(1.dp, colors.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(Modifier.heightIn(min = 72.dp).padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            TapIcon(Symbol.SETTINGS, tint = colors.onSurfaceVariant)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Reminder setting · all habits", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                Text("Busy today", style = MaterialTheme.typography.titleMedium)
                Text(summary, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
            TapIcon(Symbol.CHEVRON, tint = colors.onSurfaceVariant)
        }
    }
    if (open) BusyTimesDialog(activity, dismiss = { open = false })
}

/** Today's busy times. Each day starts with none; add as many as the day has, including once it's under way. */
@Composable
internal fun BusyTimesDialog(activity: MainActivity, dismiss: () -> Unit) {
    val store = activity.store
    val now = System.currentTimeMillis()
    val today = localDay(now, ZoneId.systemDefault())
    var pauses by remember { mutableStateOf(busyToday(store.busyPauses(), today)) }
    var editing by remember { mutableStateOf<BusyPause?>(null) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Busy today") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Reminders wait during each busy time and come back once it ends. Tomorrow starts with none.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (pauses.isNotEmpty()) ActionList {
                    pauses.forEach { pause ->
                        ActionRow(pause.name, "${clockText(activity, pause.startMinute)}–${clockText(activity, pause.endMinute)} · tap to change") {
                            editing = pause
                        }
                    }
                }
                if (pauses.size < 20) OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
                    // Starts at the current quarter hour, so a meeting that's under way or about to begin takes one tap.
                    val start = (minuteAt(now, ZoneId.systemDefault()) / 15 * 15).coerceAtMost(1438)
                    editing = BusyPause(UUID.randomUUID().toString(), "Meeting", start, (start + 60).coerceAtMost(1439), today)
                }) { Text(if (pauses.isEmpty()) "Add busy time" else "Add another") }
            }
        },
        confirmButton = {
            TextButton(onClick = { store.saveBusyPauses(pauses); Reminders.reconcile(activity); dismiss() }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } }
    )
    editing?.let { pause ->
        val isNew = pauses.none { it.id == pause.id }
        BusyTimeEditor(pause, isNew, dismiss = { editing = null },
            remove = { pauses = pauses.filterNot { it.id == pause.id }; editing = null }) { saved ->
            pauses = (if (isNew) pauses + saved else pauses.map { if (it.id == saved.id) saved else it }).sortedBy { it.startMinute }
            editing = null
        }
    }
}

@Composable
private fun BusyTimeEditor(initial: BusyPause, isNew: Boolean, dismiss: () -> Unit, remove: () -> Unit, save: (BusyPause) -> Unit) {
    var name by remember { mutableStateOf(initial.name) }
    var start by remember { mutableStateOf(initial.startMinute) }
    var end by remember { mutableStateOf(initial.endMinute) }
    var picking by remember { mutableStateOf<Boolean?>(null) }
    val context = LocalContext.current
    val valid = name.isNotBlank() && end > start
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(if (isNew) "New busy time" else "Change busy time") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(name, { if (it.length <= 40) name = it }, label = { Text("What is it?") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
                TimeRangeFields(clockText(context, start), clockText(context, end), onStart = { picking = true }, onEnd = { picking = false })
                if (end <= start) Text("End time must be after start time, today.", color = MaterialTheme.colorScheme.error)
                if (!isNew) ActionRow("Remove", "Reminders won’t wait for it", destructive = true, onClick = remove)
            }
        },
        confirmButton = { TextButton(enabled = valid, onClick = { save(initial.copy(name = name.trim(), startMinute = start, endMinute = end)) }) { Text("Done") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } }
    )
    picking?.let { isStart ->
        ClockDialog(if (isStart) "Busy time starts" else "Busy time ends", if (isStart) start else end, dismiss = { picking = null }) { m ->
            if (isStart) start = m else end = m
            picking = null
        }
    }
}
