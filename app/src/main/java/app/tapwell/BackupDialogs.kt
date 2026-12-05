package app.tapwell

import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.launch

/** Settings → App → Backup & restore. Every action here is explicit; nothing syncs in the background. */
@Composable
internal fun BackupDialog(activity: MainActivity, dismiss: () -> Unit) {
    val revision by activity.store.revision.collectAsState()
    val center = activity.backups
    val status by center.status.collectAsState()
    val user = remember(revision, status) { center.user() }
    val last = remember(revision, status) { center.lastDriveBackup() }
    val available = remember { center.available() }
    var choosingDrive by remember { mutableStateOf(false) }
    val busy = status.busy

    if (choosingDrive && status.driveBackups != null) {
        DriveBackupPicker(activity, status.driveBackups!!, back = { choosingDrive = false })
        return
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Backup & restore") },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Backups include your tags, settings, habit logs, today’s progress, streaks and badges, insights, logged meals, water history, activity counts and sleep diary. Nothing is backed up or restored unless you tap a button here.")
                Text("Google Drive", style = MaterialTheme.typography.titleSmall)
                if (user == null) {
                    Text("Sign in to keep private backups in your Google Drive’s hidden Tapwell folder. You can still use backup files without an account.",
                        style = MaterialTheme.typography.bodyMedium)
                    FilledTonalButton(enabled = available && !busy, onClick = activity::signInWithGoogle) { Text("Sign in with Google") }
                } else {
                    Text(user.email, style = MaterialTheme.typography.bodyMedium)
                    Text(if (last > 0) "Last Drive backup ${timeAgo(last)}" else "No Drive backup from this phone yet.",
                        style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(enabled = !busy, onClick = { activity.driveAction(DriveOperation.BACKUP) }) { Text("Back up now") }
                        OutlinedButton(enabled = !busy, onClick = {
                            choosingDrive = true
                            activity.driveAction(DriveOperation.LIST)
                        }) { Text("Restore") }
                    }
                    Text("Drive keeps your 10 newest backups.", style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider()
                Text("Backup file", style = MaterialTheme.typography.titleSmall)
                Text("Save a copy anywhere you like, such as Downloads or another cloud app. Backup files aren’t encrypted: they contain your habits, water history and saved work location, so keep them private.",
                    style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(enabled = !busy, onClick = activity::saveBackupFile) { Text("Save to file") }
                    OutlinedButton(enabled = !busy, onClick = activity::openBackupFile) { Text("Restore file") }
                }
                if (busy) Text(status.operation)
                status.message?.let {
                    Text(it, color = if (status.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                }
                if (!available) Text("Google Play services is unavailable, so Drive backups can’t be used on this phone.",
                    style = MaterialTheme.typography.bodySmall)
                Text("Active unlocks, removal timers, widgets and Android permissions stay on each phone and aren’t restored.",
                    style = MaterialTheme.typography.bodySmall)
                if (user != null) TextButton(enabled = !busy, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp), onClick = {
                    activity.lifecycleScope.launch { center.signOut() }
                }) { Text("Sign out of Google") }
                TextButton(contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp), onClick = {
                    activity.openSettings(Intent(Intent.ACTION_VIEW, Uri.parse("https://shail9802.github.io/Tapwell/privacy.html")))
                }) { Text("Privacy policy") }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("Close") } }
    )
}

@Composable
private fun DriveBackupPicker(activity: MainActivity, backups: List<DriveBackupInfo>, back: () -> Unit) {
    val status by activity.backups.status.collectAsState()
    AlertDialog(
        onDismissRequest = back,
        title = { Text("Choose a backup") },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (backups.isEmpty()) Text("No Google Drive backups yet. Tap Back up now on the phone you want to copy from.")
                backups.forEach { info ->
                    TextButton(enabled = !status.busy, modifier = Modifier.fillMaxWidth(),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp),
                        onClick = { activity.restoreFromDrive(info) }) {
                        Column(Modifier.fillMaxWidth()) {
                            Text(backupDate(activity, info.created), style = MaterialTheme.typography.bodyLarge)
                            Text("${timeAgo(info.created).replaceFirstChar { it.uppercase() }} · ${(info.size + 1023) / 1024} KB",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (status.busy) Text(status.operation)
                status.message?.let { Text(it, color = if (status.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) }
            }
        },
        confirmButton = { TextButton(onClick = back) { Text("Back") } }
    )
}

private fun backupDate(activity: MainActivity, time: Long): String =
    DateUtils.formatDateTime(activity, time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_YEAR)

private enum class RestoreStep { CHOOSE, CONFLICTS, DONE }

/** Step by step: what to restore and how → resolve conflicts → result. */
@Composable
internal fun RestoreDialog(activity: MainActivity, file: BackupFile, dismiss: () -> Unit) {
    val today = remember { Instant.now().atZone(ZoneId.systemDefault()).toLocalDate().toString() }
    val summary = remember(file) { summarizeBackup(file.values, today) }
    var step by remember { mutableStateOf(RestoreStep.CHOOSE) }
    val parts = remember(file) { mutableStateMapOf<BackupPart, Boolean>().apply { summary.parts.forEach { put(it, true) } } }
    var mode by remember { mutableStateOf(RestoreMode.MERGE) }
    val choices = remember { mutableStateMapOf<String, ConflictChoice>() }
    var result by remember { mutableStateOf<RestorePlan?>(null) }
    val selected = parts.filterValues { it }.keys
    val conflicts = remember(step, selected, mode) {
        if (mode == RestoreMode.MERGE) restoreConflicts(activity.backups.phoneValues(), file.values, selected) else emptyList()
    }
    fun apply() {
        result = activity.backups.restore(file, selected, mode, choices.toMap())
        step = RestoreStep.DONE
    }
    AlertDialog(
        onDismissRequest = { if (step != RestoreStep.DONE) dismiss() },
        title = { Text(when (step) {
            RestoreStep.CHOOSE -> "Restore backup"
            RestoreStep.CONFLICTS -> "Resolve differences"
            RestoreStep.DONE -> "Restore complete"
        }) },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (step) {
                    RestoreStep.CHOOSE -> {
                        Text("${file.device.ifBlank { "Unknown phone" }} · Tapwell ${file.appVersion.ifBlank { "?" }}",
                            style = MaterialTheme.typography.titleSmall)
                        Text("Made ${backupDate(activity, file.created)}", style = MaterialTheme.typography.bodySmall)
                        Text(listOfNotNull(
                            "${summary.tags} ${if (summary.tags == 1) "tag" else "tags"}",
                            "${summary.focusApps} Focus ${if (summary.focusApps == 1) "app" else "apps"}",
                            "${summary.logEntries} log ${if (summary.logEntries == 1) "entry" else "entries"}",
                            "${summary.waterEvents} water ${if (summary.waterEvents == 1) "drink" else "drinks"}",
                            if (summary.todayProgress) "today’s progress" else null
                        ).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                        Text("1. What to restore", style = MaterialTheme.typography.titleSmall)
                        BackupPart.entries.forEach { part ->
                            val present = part in summary.parts
                            Row(Modifier.fillMaxWidth().toggleable(parts[part] == true, enabled = present, role = Role.Checkbox) { parts[part] = it },
                                verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(parts[part] == true, onCheckedChange = null, enabled = present)
                                Column(Modifier.padding(start = 8.dp)) {
                                    Text(part.title, style = MaterialTheme.typography.bodyLarge)
                                    Text(if (present) part.detail else "Not in this backup", style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        Text("2. How to restore", style = MaterialTheme.typography.titleSmall)
                        ModeOption(mode == RestoreMode.MERGE, "Merge (recommended)",
                            "Adds what’s missing and combines history. You choose where this phone and the backup differ.") { mode = RestoreMode.MERGE }
                        ModeOption(mode == RestoreMode.REPLACE, "Replace",
                            "The backup overwrites the selected parts on this phone. Logs and history not in the backup are removed.") { mode = RestoreMode.REPLACE }
                        Text("Focus apps are only ever added by a restore, never removed. Today’s progress is restored only from a backup made today, and is never added on top of this phone’s count.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    RestoreStep.CONFLICTS -> {
                        Text("This phone and the backup differ here. Choose which to keep.", style = MaterialTheme.typography.bodyMedium)
                        conflicts.forEach { conflict ->
                            Text(conflict.title, style = MaterialTheme.typography.titleSmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                conflict.choices.forEach { choice ->
                                    FilterChip(selected = (choices[conflict.group] ?: conflict.default) == choice,
                                        onClick = { choices[conflict.group] = choice }, label = { Text(choice.title) })
                                }
                            }
                        }
                        Text("Combine keeps every tag from both, so any of them works.", style = MaterialTheme.typography.bodySmall)
                    }
                    RestoreStep.DONE -> result?.summary?.forEach { Text("• $it") }
                }
            }
        },
        confirmButton = {
            when (step) {
                RestoreStep.CHOOSE -> TextButton(enabled = selected.isNotEmpty(), onClick = {
                    if (conflicts.isNotEmpty()) step = RestoreStep.CONFLICTS else apply()
                }) { Text(if (conflicts.isNotEmpty()) "Next" else "Restore") }
                RestoreStep.CONFLICTS -> TextButton(onClick = ::apply) { Text("Restore") }
                RestoreStep.DONE -> TextButton(onClick = dismiss) { Text("Done") }
            }
        },
        dismissButton = {
            when (step) {
                RestoreStep.CHOOSE -> TextButton(onClick = dismiss) { Text("Cancel") }
                RestoreStep.CONFLICTS -> TextButton(onClick = { step = RestoreStep.CHOOSE }) { Text("Back") }
                RestoreStep.DONE -> Unit
            }
        }
    )
}

@Composable
private fun ModeOption(selected: Boolean, title: String, detail: String, onSelect: () -> Unit) {
    Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick = null)
        Column(Modifier.padding(start = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** "just now" for the first minute, where Android would say "0 minutes ago". */
internal fun timeAgo(time: Long, now: Long = System.currentTimeMillis()): String =
    if (now - time in 0 until DateUtils.MINUTE_IN_MILLIS) "just now"
    else DateUtils.getRelativeTimeSpanString(time, now, DateUtils.MINUTE_IN_MILLIS).toString()
