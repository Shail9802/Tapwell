package app.tapwell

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

/** The meal that fits the time of day: lunch until 4 PM, then dinner. */
private fun mealNow(minute: Int) = if (minute < 16 * 60) Meal.LUNCH else Meal.DINNER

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
            if (active.askedAt > 0) TextButton(onClick = { store.extendMeal(System.currentTimeMillis()); Reminders.reconcile(activity) },
                contentPadding = PaddingValues(0.dp)) { Text("Not yet (+${store.mealExtend()} min)") }
            TextButton(onClick = { store.cancelMeal(); Reminders.reconcile(activity) }, contentPadding = PaddingValues(0.dp)) {
                Text("Started by mistake? Cancel")
            }
        } else {
            Text(
                if (eaten.isEmpty()) "Log when you start and finish eating. Reminders wait while you eat, and your meal breaks learn your real meal times."
                else "Today: " + eaten.joinToString(" · ") { "${it.meal.title} ${clock(it.start)}–${clock(it.end)}" },
                style = MaterialTheme.typography.bodyMedium
            )
            if (waterWait > 0) Text("Water reminders resume at ${clock(waterWait)}, ${store.mealWaterWait()} minutes after your meal. You can still log water before then.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val suggested = mealNow(minuteAt(now, zone))
            fun start(meal: Meal) {
                store.startMeal(meal, System.currentTimeMillis())
                Reminders.reconcile(activity)
            }
            ExpressiveAction(onClick = { start(suggested) }, modifier = Modifier.fillMaxWidth()) { Text("Start ${suggested.title.lowercase()}") }
            val other = Meal.entries.first { it != suggested }
            TextButton(onClick = { start(other) }, contentPadding = PaddingValues(0.dp)) { Text("Start ${other.title.lowercase()} instead") }
        }
    }
}

@Composable
private fun SwitchRow(label: String, detail: String?, value: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = value, onCheckedChange = change)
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
                Text("Due reminders wait until the meal ends. You can still log a habit during a meal.")
                for (meal in Meal.entries) {
                    val draft = drafts.getValue(meal)
                    HorizontalDivider()
                    SwitchRow(meal.title, null, draft.enabled) { drafts = drafts + (meal to draft.copy(enabled = it)) }
                    if (draft.enabled) for (type in DayType.entries) {
                        val days = if (type == DayType.WORK) work else ALL_DAYS and work.inv()
                        if (days == 0) continue
                        val (start, end) = if (type == DayType.WORK) draft.workStart to draft.workEnd else draft.offStart to draft.offEnd
                        Text("${type.label} · ${daysText(days)}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { editing = Triple(meal, type, true) }) { Text("Starts ${clockText(context, start)}") }
                            TextButton(onClick = { editing = Triple(meal, type, false) }) { Text("Ends ${clockText(context, end)}") }
                        }
                    }
                }
                if (!valid) Text("End time must be after start time.", color = MaterialTheme.colorScheme.error)
                HorizontalDivider()
                SwitchRow("Ask when it’s meal time", "A notification at the start of a meal break lets you log when you start and finish eating.", prompts) { prompts = it }
                Text("Water after a meal", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Text("Water reminders wait this long after you finish a logged meal.", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0, 15, 30, 45, 60).forEach { m -> FilterChip(waterWait == m, { waterWait = m }, label = { Text(if (m == 0) "Don’t wait" else "$m min") }) }
                }
                Text("Not finished yet adds", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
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

/** Settings → Reminders → Busy times: named pauses for regular non-meal busy periods. */
@Composable
internal fun BusyTimesDialog(activity: MainActivity, dismiss: () -> Unit) {
    val store = activity.store
    var pauses by remember { mutableStateOf(store.busyPauses()) }
    var editing by remember { mutableStateOf<BusyPause?>(null) }
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Busy times") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Reminders wait during regular busy times, such as a daily meeting or class, and come back once when they end.")
                if (pauses.isEmpty()) Text("No busy times yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                pauses.forEach { pause ->
                    HorizontalDivider()
                    SwitchRow(pause.name, "${clockText(context, pause.startMinute)}–${clockText(context, pause.endMinute)} · ${daysText(pause.days)}", pause.enabled) { on ->
                        pauses = pauses.map { if (it.id == pause.id) it.copy(enabled = on) else it }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { editing = pause }, contentPadding = PaddingValues(0.dp)) { Text("Edit") }
                        TextButton(onClick = { pauses = pauses.filterNot { it.id == pause.id } }) { Text("Remove") }
                    }
                }
                if (pauses.size < 20) OutlinedButton(onClick = {
                    editing = BusyPause(UUID.randomUUID().toString(), "Busy time", 10 * 60, 11 * 60, store.workDays())
                }) { Text("Add busy time") }
            }
        },
        confirmButton = {
            TextButton(onClick = { store.saveBusyPauses(pauses); Reminders.reconcile(activity); dismiss() }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } }
    )
    editing?.let { pause ->
        BusyTimeEditor(pause, dismiss = { editing = null }) { saved ->
            pauses = if (pauses.any { it.id == saved.id }) pauses.map { if (it.id == saved.id) saved else it } else pauses + saved
            editing = null
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BusyTimeEditor(initial: BusyPause, dismiss: () -> Unit, save: (BusyPause) -> Unit) {
    var name by remember { mutableStateOf(initial.name) }
    var start by remember { mutableStateOf(initial.startMinute) }
    var end by remember { mutableStateOf(initial.endMinute) }
    var days by remember { mutableStateOf(initial.days) }
    var picking by remember { mutableStateOf<Boolean?>(null) }
    val context = LocalContext.current
    val valid = name.isNotBlank() && name.length <= 40 && start != end && days != 0
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Busy time") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { if (it.length <= 40) name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { picking = true }) { Text("Starts ${clockText(context, start)}") }
                    TextButton(onClick = { picking = false }) { Text("Ends ${clockText(context, end)}") }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun").forEachIndexed { index, label ->
                        val bit = 1 shl index
                        FilterChip(days and bit != 0, { days = days xor bit }, label = { Text(label) })
                    }
                }
                if (start == end) Text("Start and end must differ.", color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton(enabled = valid, onClick = { save(initial.copy(name = name.trim(), startMinute = start, endMinute = end, days = days)) }) { Text("Done") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } }
    )
    picking?.let { isStart ->
        ClockDialog(if (isStart) "Busy time starts" else "Busy time ends", if (isStart) start else end, dismiss = { picking = null }) { m ->
            if (isStart) start = m else end = m
            picking = null
        }
    }
}
