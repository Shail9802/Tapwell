package app.tapwell

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
internal fun AboutDialog(activity: MainActivity, dismiss: () -> Unit) {
    val version = remember(activity) {
        activity.packageManager.getPackageInfo(activity.packageName, 0).versionName
    }
    fun openGitHub(path: String) {
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/$path")))
        } catch (_: ActivityNotFoundException) {
            activity.notice("A browser is needed to open GitHub.")
        }
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.Start) {
                TapIcon(Symbol.BRAND)
                Text("About Tapwell")
            }
        },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.Start) {
                Text("Developed with love ❤️ by Shail")
                version?.let { Text("Version $it", style = MaterialTheme.typography.bodySmall) }
                ActionList {
                    ActionRow("Shail on GitHub", "The developer’s profile") { openGitHub("Shail9802") }
                    ActionRow("View source code", "Tapwell is open source on GitHub") { openGitHub("Shail9802/Tapwell") }
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("Close") } }
    )
}

@Composable
internal fun DurationDialog(value: Int, dismiss: () -> Unit, save: (Int) -> Unit) {
    var input by rememberSaveable { mutableStateOf(value.toString()) }
    val minutes = input.toIntOrNull()?.takeIf { it in 1..120 }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Unlock time") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Each Focus tag scan opens a locked app for this long.")
                NumberField(input, { input = it }, "Minutes", if (minutes == null) "Enter 1 to 120 minutes" else "1 to 120 minutes",
                    error = minutes == null)
                Text("You’ll scan your Focus tag to save.", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = { minutes?.let(save) }, enabled = minutes != null) { Text("Scan tag to save") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } }
    )
}

@Composable
internal fun DailyLimitDialog(activity: MainActivity, target: String, dismiss: () -> Unit) {
    val store = activity.store
    var value by rememberSaveable(target) { mutableStateOf(store.dailyLimit(target).toString()) }
    val minutes = value.toIntOrNull()?.takeIf { it in 0..1440 }
    val revision = activity.permissionRevision
    val allowed = remember(revision) { FocusUsage.allowed(activity) }
    val needsScan = store.hasTags(TagRole.FOCUS.slot) && minutes != null && minutes != store.dailyLimit(target)
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Daily limit for ${targetLabel(activity, target)}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Once you’ve used the app this long today, Tapwell keeps it locked until tomorrow, even with your Focus tag.")
                if (target == SHORTS) Text("Shorts counts all of your YouTube time.", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                NumberField(value, { value = it }, "Minutes a day",
                    if (minutes == null) "Enter 0 to 1,440 minutes" else "0 turns the limit off", error = minutes == null)
                if (!allowed) {
                    Text("Tapwell needs Usage access to count your time.", style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(onClick = { activity.openSettings(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }) {
                        Text("Allow Usage access")
                    }
                }
                Text("Android’s own app timers are separate. To match them, enter the same number of minutes.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(enabled = minutes != null && (minutes == 0 || allowed), onClick = {
                dismiss()
                if (minutes != null && minutes != store.dailyLimit(target)) {
                    if (store.hasTags(TagRole.FOCUS.slot)) {
                        activity.scanRole(TagRole.FOCUS, "Scan your Focus tag", "Scan your tag to change this daily limit.") {
                            store.saveDailyLimit(target, minutes)
                        }
                    } else store.saveDailyLimit(target, minutes)
                }
            }) { Text(if (needsScan) "Scan tag to save" else "Save") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } }
    )
}

@Composable
internal fun QuietHoursDialog(activity: MainActivity, dismiss: () -> Unit) {
    val store = activity.store
    var hours by remember { mutableStateOf(store.quietHours()) }
    var editingStart by remember { mutableStateOf<Boolean?>(null) }
    val valid = hours.startMinute != hours.endMinute
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Quiet hours") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Reminders, pop-ups and repeats pause overnight. Anything due waits, then reminds you once when quiet hours end.")
                SwitchRow("Pause reminders overnight", hours.enabled) { hours = hours.copy(enabled = it) }
                if (hours.enabled) {
                    TimeRangeFields(clockLabel(hours.startMinute), clockLabel(hours.endMinute),
                        onStart = { editingStart = true }, onEnd = { editingStart = false })
                    if (hours.endMinute < hours.startMinute) Text("Ends the next morning.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (!valid) Text("Choose different start and end times.", color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                store.saveQuietHours(hours)
                Reminders.reconcile(activity)
                dismiss()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } }
    )
    editingStart?.let { start ->
        ClockDialog(
            if (start) "Quiet hours start" else "Quiet hours end",
            if (start) hours.startMinute else hours.endMinute,
            dismiss = { editingStart = null }
        ) { minute ->
            hours = if (start) hours.copy(startMinute = minute) else hours.copy(endMinute = minute)
            editingStart = null
        }
    }
}

@Composable
internal fun HabitDialog(
    habit: Habit?,
    settings: HabitSettings,
    paired: Boolean,
    dismiss: () -> Unit,
    delete: () -> Unit,
    test: () -> Unit,
    systemReminders: Map<String, () -> Unit>,
    save: (String, HabitSettings) -> Unit
) {
    val custom = habit?.role == null
    var title by rememberSaveable { mutableStateOf(habit?.title.orEmpty()) }
    var enabled by rememberSaveable { mutableStateOf(settings.enabled) }
    var needsNfc by rememberSaveable { mutableStateOf(settings.needsNfc) }
    var repeats by rememberSaveable { mutableStateOf(settings.repeats) }
    var repeatSeconds by rememberSaveable { mutableStateOf<Int?>((settings.repeatMillis / 1000).toInt()) }
    var intervalSeconds by rememberSaveable { mutableStateOf<Int?>((settings.intervalMillis / 1000).toInt()) }
    var goalMl by rememberSaveable { mutableStateOf<Int?>(settings.goalMl) }
    var servingMl by rememberSaveable { mutableStateOf<Int?>(settings.servingMl) }
    val unitContext = androidx.compose.ui.platform.LocalContext.current
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var extraReminder by remember { mutableStateOf(false) }
    val valid = title.isNotBlank() && intervalSeconds != null && goalMl != null && servingMl != null &&
        (!repeats || repeatSeconds != null)
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${habit?.title}?") },
            text = { Text("This removes the habit, its reminders and its paired tags.") },
            confirmButton = { TextButton(onClick = delete) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } }
        )
        return
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(if (habit == null) "New habit" else "${habit.title} settings") },
        text = {
            Column(
                Modifier.animateContentSize(TapMotion.calm()).heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (custom) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it.take(60) },
                        label = { Text("Habit name") },
                        placeholder = { Text("Skin care") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    SwitchRow("Log with an NFC tag", needsNfc,
                        detail = if (needsNfc) "Scan a paired tag to log it" else "Tap Mark done to log it") { needsNfc = it }
                }
                if (needsNfc && !paired) {
                    Text(
                        if (custom) "After saving, tap Pair tag on the habit card to start reminders."
                        else "Pair your ${habit?.tagLabel} tag to turn on reminders.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (habit == Habit.WATER) {
                    GroupLabel("Daily goal")
                    QuantityInput(settings.goalMl, "Water a day", volumeUnits(unitContext), 1, 20000) { goalMl = it }
                    QuantityInput(settings.servingMl, "Each drink", volumeUnits(unitContext), 1, 10000) { servingMl = it }
                }
                GroupLabel("Reminders")
                SwitchRow("Remind me", enabled, enabled = custom || paired) { enabled = it }
                DurationInput((settings.intervalMillis / 1000).toInt(), if (habit == Habit.WATER) "Time between drinks" else "Remind every") { intervalSeconds = it }
                SwitchRow("Repeat until done", repeats,
                    detail = if (repeats) null else "Sends one alert, then waits for you") { repeats = it }
                if (repeats) {
                    DurationInput((settings.repeatMillis / 1000).toInt(), "Repeat every") { repeatSeconds = it }
                }
                if (habit != null || systemReminders.isNotEmpty()) {
                    GroupLabel("More")
                    ActionList {
                        if (habit != null) ActionRow("Send a test alert", "Logs nothing and keeps your timer", onClick = test)
                        if (systemReminders.isNotEmpty()) {
                            Box {
                                ActionRow("Also remind me in another app", "Add it to your clock or reminders app") { extraReminder = true }
                                DropdownMenu(extraReminder, { extraReminder = false }) {
                                    for ((label, open) in systemReminders) DropdownMenuItem(text = { Text(label) }, onClick = { extraReminder = false; open() })
                                }
                            }
                        }
                        if (custom && habit != null) {
                            ActionRow("Delete habit", "You’ll confirm first", destructive = true) { confirmDelete = true }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (intervalSeconds != null && goalMl != null && servingMl != null) {
                    save(title.trim(), HabitSettings(
                        enabled = enabled, minutes = ((intervalSeconds ?: 3600) / 60).coerceAtLeast(1), goalMl = goalMl!!, servingMl = servingMl!!,
                        needsNfc = needsNfc, repeats = repeats, retryMinutes = ((repeatSeconds ?: 300) / 60).coerceIn(1, 1440),
                        intervalSeconds = intervalSeconds, repeatSeconds = repeatSeconds
                    ))
                }
            }, enabled = valid) { Text(if (habit == null) "Add" else "Save") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } }
    )
}

@Composable
internal fun ReminderAlertsDialog(activity: MainActivity, dismiss: () -> Unit) {
    var chime by remember { mutableStateOf(activity.store.reminderChime()) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Sound & vibration") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SwitchRow("Gentle chime", chime,
                    detail = if (chime) "Chime plus a strong three-pulse vibration" else "Vibration only: a strong three-pulse buzz") {
                    chime = it
                    activity.store.setReminderChime(it)
                }
                Text("Your phone’s Silent and Do Not Disturb modes can still mute reminders.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("Done") } },
        dismissButton = {
            TextButton(onClick = {
                dismiss()
                activity.testReminder()
            }) { Text("Send a test") }
        }
    )
}

@Composable
internal fun WorkDialog(activity: MainActivity, settings: WorkSettings, dismiss: () -> Unit, save: (WorkSettings) -> Unit) {
    var enabled by rememberSaveable { mutableStateOf(settings.enabled) }
    var days by rememberSaveable { mutableStateOf(settings.days) }
    var start by rememberSaveable { mutableStateOf(settings.startMinute) }
    var end by rememberSaveable { mutableStateOf(settings.endMinute) }
    var minutesText by rememberSaveable { mutableStateOf(settings.minutes.toString()) }
    var radius by rememberSaveable { mutableStateOf<Int?>(settings.radiusMeters) }
    val unitContext = androidx.compose.ui.platform.LocalContext.current
    var latitude by rememberSaveable { mutableStateOf(settings.latitude) }
    var longitude by rememberSaveable { mutableStateOf(settings.longitude) }
    var working by remember { mutableStateOf(false) }
    var locationError by remember { mutableStateOf<String?>(null) }
    var editingTime by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val minutes = minutesText.toIntOrNull()?.takeIf { it in 1..120 }
    val areaReady = latitude != null && longitude != null
    val valid = minutes != null && radius != null && (!enabled || (days != 0 && start != end && areaReady))
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Work break") },
        text = {
            Column(
                Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Get one timed break from Focus during each work window. Tapwell checks you’re at work when you start it.")
                SwitchRow("Allow work breaks", enabled) { enabled = it }
                GroupLabel("Work hours")
                DayChips(days) { days = it }
                TimeRangeFields(clockLabel(start), clockLabel(end), onStart = { editingTime = "Start" }, onEnd = { editingTime = "End" })
                if (end < start) Text("Ends the next day.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (start == end) Text("Choose different start and end times.", color = MaterialTheme.colorScheme.error)
                NumberField(minutesText, { minutesText = it }, "Break length (minutes)",
                    if (minutes == null) "Enter 1 to 120 minutes" else "Ends early if your work hours end first", error = minutes == null)
                GroupLabel("Work location")
                Text(if (areaReady) "Work location saved. Update it while you’re at work if it changes."
                    else "Set this while you’re at work.", style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(
                    onClick = {
                        activity.withPreciseLocation {
                            scope.launch {
                                working = true
                                locationError = null
                                try {
                                    val fix = locate(activity)
                                    if (fix == null || fix.accuracy > 100) {
                                        locationError = "Couldn’t get a precise location. Check location settings and try again."
                                    } else {
                                        latitude = fix.latitude
                                        longitude = fix.longitude
                                    }
                                } finally {
                                    working = false
                                }
                            }
                        }
                    },
                    enabled = !working,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (working) "Finding your location…" else if (areaReady) "Update to current location" else "Use current location") }
                locationError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                QuantityInput(settings.radiusMeters, "Work area radius", distanceUnits(unitContext), 100, 5000) { radius = it }
                if (enabled && !valid && minutes != null && start != end) {
                    Text(if (days == 0) "Choose at least one workday." else "Set your work location to save.",
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (minutes != null && radius != null) {
                    save(WorkSettings(enabled, days, start, end, minutes, latitude, longitude, radius!!))
                }
            }, enabled = valid && !working) { Text("Scan tag to save") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } }
    )
    editingTime?.let { label ->
        ClockDialog(if (label == "Start") "Work starts" else "Work ends", if (label == "Start") start else end, dismiss = { editingTime = null }) {
            if (label == "Start") start = it else end = it
            editingTime = null
        }
    }
}

@Composable
private fun NumberField(value: String, change: (String) -> Unit, label: String, detail: String, error: Boolean = false) {
    OutlinedTextField(
        value = value,
        onValueChange = { input -> if (input.length <= 5 && input.all(Char::isDigit)) change(input) },
        label = { Text(label) },
        supportingText = { Text(detail) },
        isError = error,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun clockLabel(minutes: Int): String = clockText(androidx.compose.ui.platform.LocalContext.current, minutes)
