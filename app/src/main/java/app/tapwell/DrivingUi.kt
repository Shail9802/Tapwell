package app.tapwell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal fun drivingSummary(settings: DrivingSettings): String = when {
    !settings.enabled -> "Off · hold reminders while you drive"
    else -> {
        val sources = listOfNotNull("motion".takeIf { settings.motion },
            when (settings.cars.size) { 0 -> null; 1 -> "1 car"; else -> "${settings.cars.size} cars" })
        "On · ${sources.joinToString(" and ")} · Water after ${durationText(settings.waterAfterMinutes)}"
    }
}

private fun durationText(minutes: Int): String = when {
    minutes % 60 == 0 -> if (minutes == 60) "1 hour" else "${minutes / 60} hours"
    minutes > 60 -> "${minutes / 60} hr ${minutes % 60} min"
    else -> "$minutes min"
}

@Composable
internal fun DrivingDialog(activity: MainActivity, dismiss: () -> Unit) {
    val store = activity.store
    var settings by remember { mutableStateOf(store.drivingSettings()) }
    var afterSeconds by remember { mutableStateOf<Int?>(settings.waterAfterMinutes * 60) }
    // Re-read permissions and paired devices whenever a permission answer comes back.
    val revision = activity.permissionRevision
    val motionAllowed = remember(revision) { Driving.granted(activity, Driving.ACTIVITY) }
    val bluetoothAllowed = remember(revision) { Driving.granted(activity, Driving.BLUETOOTH) }
    val paired = remember(revision) { Driving.pairedDevices(activity) }
    val minutes = afterSeconds?.let { it / 60 }?.takeIf { afterSeconds!! % 60 == 0 && it in DRIVING_MIN_MINUTES..DRIVING_MAX_MINUTES }
    val motion = settings.motion && motionAllowed
    val hasSource = motion || settings.cars.isNotEmpty()
    val valid = !settings.enabled || (hasSource && minutes != null)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("While driving") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Reminders wait while you drive and remind you once when you stop. On a long drive, Water still reminds you, so you can drink at your next safe stop. Pop-ups never cover your screen while driving.")
                SwitchRow("Pause reminders while driving", settings.enabled) { settings = settings.copy(enabled = it) }
                if (settings.enabled) {
                    GroupLabel("How Tapwell knows you’re driving")
                    SwitchRow("Motion detection", motion,
                        if (motionAllowed) "Notices when you’re in a vehicle, within a minute or two. It also pauses when you’re a passenger."
                        else "Needs Physical activity access. Car Bluetooth works without it.") { on ->
                        if (!on) settings = settings.copy(motion = false)
                        else activity.requestDrivingPermission(Driving.ACTIVITY) { granted ->
                            if (granted) settings = settings.copy(motion = true)
                            else activity.notice("Physical activity access is off.")
                        }
                    }
                    if (!bluetoothAllowed) {
                        ActionRow("Choose your cars", "Allow Nearby devices to pick your cars’ Bluetooth. Driving starts when one connects.") {
                            activity.requestDrivingPermission(Driving.BLUETOOTH) { granted ->
                                if (!granted) activity.notice("Nearby devices access is off.")
                            }
                        }
                    } else {
                        GroupLabel("Your cars")
                        if (paired.isEmpty()) Text("No paired Bluetooth devices. Pair your car in Android’s Bluetooth settings first.",
                            style = MaterialTheme.typography.bodyMedium, color = muted)
                        else Text("Driving starts when any selected device connects, and ends when it disconnects.",
                            style = MaterialTheme.typography.bodyMedium, color = muted)
                        paired.forEach { car ->
                            SwitchRow(car.name, car.address in settings.cars) { on ->
                                settings = settings.copy(cars = if (on) settings.cars + car.address else settings.cars - car.address)
                            }
                        }
                    }
                    GroupLabel("Water on long drives")
                    DurationInput(settings.waterAfterMinutes * 60, "Remind to drink after driving for") { afterSeconds = it }
                    Text(minutes?.let { "Then again every ${durationText(it)} while you keep driving. Other habits wait until you stop." }
                        ?: "Enter 15 minutes to 12 hours, in whole minutes.",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (minutes == null) MaterialTheme.colorScheme.error else muted)
                    if (!hasSource) Text("Turn on motion detection or choose a car.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                store.saveDrivingSettings(settings.copy(motion = motion,
                    waterAfterMinutes = minutes ?: settings.waterAfterMinutes))
                Driving.sync(activity)
                Reminders.reconcile(activity)
                dismiss()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } }
    )
}
