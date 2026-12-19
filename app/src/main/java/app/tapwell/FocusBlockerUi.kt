package app.tapwell

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId

/** The Access row's summary of app blocking: the chosen method, and Usage access standing in when it isn't working. */
internal fun blockerSummary(chosen: FocusBlocker, running: FocusBlocker?): String = when {
    running == null -> when (chosen) {
        FocusBlocker.ACCESSIBILITY -> "Lets Tapwell stop locked apps from opening. Turn on Tapwell in Accessibility."
        FocusBlocker.ON_DEMAND -> "Needs Usage access and a one-time permission from a computer."
        FocusBlocker.USAGE -> "Allow Usage access and Display over other apps so Tapwell can stop locked apps."
    }
    running != chosen -> "${chosen.title} isn’t working, so Usage access is blocking apps for now. YouTube Shorts isn’t blocked."
    chosen == FocusBlocker.ACCESSIBILITY -> "Accessibility is on. Google Pay and some bank apps may refuse to open while it’s on."
    chosen == FocusBlocker.ON_DEMAND -> "Accessibility turns on only while a locked app is open."
    else -> "Uses Usage access. Locks whole apps; YouTube Shorts isn’t blocked this way."
}

/** Chooses how Tapwell notices locked apps. The gate and Focus tag unlock are the same for every method. */
@Composable
internal fun FocusBlockerDialog(activity: MainActivity, dismiss: () -> Unit) {
    val store = activity.store
    val current = remember { store.focusBlocker() }
    var choice by rememberSaveable { mutableStateOf(current) }
    val revision = activity.permissionRevision
    val accessibility = remember(revision) { FocusService.enabled(activity) }
    val usage = remember(revision) { FocusUsage.allowed(activity) }
    val overlays = remember(revision) { Settings.canDrawOverlays(activity) }
    val granted = remember(revision) { FocusBlocking.secureSettingsGranted(activity) }
    val needsScan = choice != current && blockerChangeNeedsTag(current, choice, store.locks()) &&
        store.hasTags(TagRole.FOCUS.slot)
    fun openAccessibility() = activity.openSettings(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("App blocking") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Choose how Tapwell notices a locked app. The lock screen and Focus tag unlock are the same for each. " +
                    "You can change this at any time.")
                ModeOption(choice == FocusBlocker.ACCESSIBILITY, FocusBlocker.ACCESSIBILITY.title,
                    "Blocks apps and the YouTube Shorts player. Google Pay and some bank apps may refuse to open while it’s on.") {
                    choice = FocusBlocker.ACCESSIBILITY
                }
                ModeOption(choice == FocusBlocker.ON_DEMAND, FocusBlocker.ON_DEMAND.title,
                    "Blocks apps and Shorts. Tapwell turns Accessibility on only while a locked app is in front. Needs a one-time permission from a computer.") {
                    choice = FocusBlocker.ON_DEMAND
                }
                ModeOption(choice == FocusBlocker.USAGE, FocusBlocker.USAGE.title,
                    "Blocks whole apps within about a second, without Accessibility. Doesn’t block YouTube Shorts.") {
                    choice = FocusBlocker.USAGE
                }
                val hint = MaterialTheme.typography.bodyMedium
                @Composable fun usageAccess() {
                    if (usage) return
                    Text("Find Tapwell in Usage access and turn it on.", style = hint)
                    OutlinedButton(onClick = { activity.openSettings(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }) {
                        Text("Allow Usage access")
                    }
                }
                when (choice) {
                    FocusBlocker.ACCESSIBILITY -> if (!accessibility && !granted) {
                        Text("Turn on Tapwell app blocker in Accessibility.", style = hint)
                        OutlinedButton(onClick = ::openAccessibility) { Text("Open Accessibility") }
                    }
                    FocusBlocker.ON_DEMAND -> {
                        if (!granted) {
                            Text("Connect the phone to a computer with USB debugging on and run this once:", style = hint)
                            Text("adb shell pm grant ${activity.packageName} android.permission.WRITE_SECURE_SETTINGS",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                            Text("Then turn USB debugging off. The permission stays after restarts.", style = hint)
                        }
                        usageAccess()
                    }
                    FocusBlocker.USAGE -> {
                        usageAccess()
                        if (!overlays) {
                            Text("Allow Display over other apps so the lock screen can open.", style = hint)
                            OutlinedButton(onClick = {
                                activity.openSettings(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${activity.packageName}")))
                            }) { Text("Allow display over apps") }
                        }
                        if (accessibility && !granted) {
                            Text("Then turn off Tapwell app blocker in Accessibility, so payment apps can open.", style = hint)
                            OutlinedButton(onClick = ::openAccessibility) { Text("Open Accessibility") }
                        }
                    }
                }
                if (choice != FocusBlocker.USAGE) Text("If this method stops working, Usage access blocks whole apps until it’s back, and Tapwell shows a notification.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                dismiss()
                if (choice == current) return@TextButton
                if (needsScan) {
                    activity.scanRole(TagRole.FOCUS, "Scan your Focus tag", "Scan your tag to change how apps are blocked.") {
                        FocusBlocking.choose(activity, choice)
                    }
                } else FocusBlocking.choose(activity, choice)
            }) { Text(if (needsScan) "Scan tag to save" else "Save") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } }
    )
}

/**
 * The app screens Android reported in front during the last hour. It shows whether YouTube Shorts runs as its own
 * screen, which decides whether Usage access alone could block Shorts.
 */
@Composable
internal fun RecentScreensDialog(activity: MainActivity, dismiss: () -> Unit) {
    var refreshed by remember { mutableStateOf(System.currentTimeMillis()) }
    val revision = activity.permissionRevision
    val screens = remember(refreshed, revision) { FocusWatcher.recentScreens(activity, System.currentTimeMillis()) }
    val zone = ZoneId.systemDefault()
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Recent app screens") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Screens Android reported in front during the last hour, newest first. Open YouTube Shorts and a normal video, then come back to compare them.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                when {
                    screens == null -> {
                        Text("Tapwell needs Usage access to read this list.")
                        OutlinedButton(onClick = { activity.openSettings(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }) {
                            Text("Allow Usage access")
                        }
                    }
                    screens.isEmpty() -> Text("No app screens in the last hour.")
                    else -> screens.forEach { screen ->
                        Column {
                            Text(screen.className.substringAfterLast('.').ifEmpty { "Unknown screen" },
                                style = MaterialTheme.typography.bodyLarge)
                            Text("${clockText(activity, Instant.ofEpochMilli(screen.at).atZone(zone))} · ${screen.packageName}",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (screen.className.isNotEmpty()) Text(screen.className,
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("Close") } },
        dismissButton = { TextButton(onClick = { refreshed = System.currentTimeMillis() }) { Text("Refresh") } }
    )
}
