package app.tapwell

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.util.UUID

@Composable
internal fun ManageTagsDialog(activity: MainActivity, slot: TagSlot, dismiss: () -> Unit) {
    val revision by activity.store.revision.collectAsState()
    val tags = remember(revision, slot) { activity.store.tags(slot) }
    var label by rememberSaveable(slot.key) { mutableStateOf("") }
    var testCode by rememberSaveable(slot.key) { mutableStateOf<String?>(null) }
    var recovery by rememberSaveable(slot.key) { mutableStateOf(false) }
    LaunchedEffect(tags.size) { label = "" }
    var renaming by remember(slot.key) { mutableStateOf<PairedTag?>(null) }
    var newName by rememberSaveable(slot.key) { mutableStateOf("") }
    renaming?.let { tag ->
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename tag") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("New scans and log entries use this name; earlier entries keep the old one. The tag stays paired.")
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it.take(TAG_NAME_MAX) },
                        label = { Text("Tag name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = newName.isNotBlank(), onClick = {
                    if (!activity.store.renameTag(slot, tag, newName)) activity.notice("This tag is no longer paired.")
                    renaming = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } }
        )
        return
    }
    if (recovery) {
        AlertDialog(
            onDismissRequest = { recovery = false },
            title = { Text("Recover ${slot.title} tags?") },
            text = { Text("If you lost your tags or restored an unfamiliar pairing, confirm your phone’s screen lock and scan your replacement tag. This replaces all ${slot.title} tags only after a valid new scan. Your habit progress is kept. If sync is enabled, the replacement also syncs to devices using this Google account.") },
            confirmButton = {
                TextButton(onClick = {
                    recovery = false
                    activity.recoverHabitTags(slot, label)
                }) { Text("Verify screen lock") }
            },
            dismissButton = { TextButton(onClick = { recovery = false }) { Text("Cancel") } }
        )
        return
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("${slot.title} tags") },
        text = {
            Column(
                Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(if (tags.isEmpty()) "Add a tag for this task." else "Any of these tags can complete this task.")
                tags.forEach { tag ->
                    ListItem(
                        headlineContent = { Text(tag.label) },
                        supportingContent = { Text(if (tag.id.startsWith(TAGFOLD_PREFIX)) "Tapwell code" else "Physical tag") },
                        trailingContent = {
                            Row {
                                TextButton(onClick = {
                                    newName = tag.label
                                    renaming = tag
                                }) { Text("Rename") }
                                TextButton(onClick = {
                                    if (tags.size == 1) activity.addTag(slot, label.ifBlank { tag.label }, replace = tag)
                                    else activity.removeTag(slot, tag)
                                }) { Text(if (tags.size == 1) "Replace" else "Remove") }
                            }
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                    )
                    HorizontalDivider()
                }
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it.take(TAG_NAME_MAX) },
                    label = { Text("Tag name (optional)") },
                    placeholder = { Text("Home or work") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (tags.isNotEmpty()) {
                    Text("Add or replace a tag by scanning the new tag. Removing a tag still asks for a paired tag.", style = MaterialTheme.typography.bodySmall)
                    if (tags.any { !it.id.startsWith(TAGFOLD_PREFIX) }) {
                        Text(
                            "If Android asks which app should open a tag, add Tapwell’s app link to the sticker. " +
                                "Works with empty, writable stickers; Tapwell never overwrites other data.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        TextButton(onClick = { activity.linkTag(slot) }) { Text("Make a tag open Tapwell") }
                    }
                    if (supportsHabitTagRecovery(slot)) {
                        TextButton(onClick = { recovery = true }) { Text("Lost access to these tags?") }
                    }
                }
                val code = testCode
                if (code == null) {
                    TextButton(onClick = { testCode = TAGFOLD_PREFIX + UUID.randomUUID().toString() }) {
                        Text("Generate Tagfold code")
                    }
                } else {
                    Text("On another phone, paste this into a Tagfold Text tag and start emulating it.")
                    SelectionContainer { Text(code, style = MaterialTheme.typography.bodyMedium) }
                    TextButton(onClick = {
                        val clipboard = activity.getSystemService(ClipboardManager::class.java)
                        clipboard.setPrimaryClip(ClipData.newPlainText("Tapwell tag", code))
                        activity.notice("Tagfold code copied")
                    }) { Text("Copy code") }
                }
            }
        },
        confirmButton = { TextButton(onClick = { activity.addTag(slot, label) }) { Text("Add tag") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Close") } }
    )
}
