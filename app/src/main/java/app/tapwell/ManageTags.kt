package app.tapwell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.res.painterResource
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Composable
internal fun ManageTagsDialog(activity: MainActivity, slot: TagSlot, dismiss: () -> Unit) {
    val revision by activity.store.revision.collectAsState()
    val tags = remember(revision, slot) { activity.store.tags(slot) }
    var label by rememberSaveable(slot.key) { mutableStateOf("") }
    var recovery by rememberSaveable(slot.key) { mutableStateOf(false) }
    var creatingQr by rememberSaveable(slot.key) { mutableStateOf(false) }
    if (creatingQr) {
        QrTagWizard(activity, slot, dismiss = { creatingQr = false })
        return
    }
    LaunchedEffect(tags.size) { label = "" }
    var renaming by remember(slot.key) { mutableStateOf<PairedTag?>(null) }
    var newName by rememberSaveable(slot.key) { mutableStateOf("") }
    renaming?.let { tag ->
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename tag") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("New log entries use this name. Earlier entries keep the old one.")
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
            text = { Text("Confirm your phone’s screen lock, then scan a replacement tag. All ${slot.title} tags are replaced only after the new scan works, and your habit progress is kept.") },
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
    var menuFor by remember(slot.key) { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("${slot.title} tags") },
        text = {
            Column(
                Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(if (tags.isEmpty()) "Pair an NFC sticker or a QR code. Scanning it will ${slot.action}."
                    else "Scan any of these to ${slot.action}.")
                if (tags.isNotEmpty()) Column {
                    tags.forEachIndexed { index, tag ->
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(tag.label, style = MaterialTheme.typography.bodyLarge)
                                Text(if (tag.id.startsWith(TAGFOLD_PREFIX)) "QR code or Tapwell code" else "NFC tag",
                                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Box {
                                IconButton(onClick = { menuFor = tag.id }) {
                                    Icon(painterResource(Symbol.MORE.drawable), contentDescription = "Options for ${tag.label}")
                                }
                                DropdownMenu(menuFor == tag.id, { menuFor = null }) {
                                    DropdownMenuItem(text = { Text("Rename") }, onClick = {
                                        menuFor = null
                                        newName = tag.label
                                        renaming = tag
                                    })
                                    DropdownMenuItem(
                                        text = { Text(if (tags.size == 1) "Replace with a new tag" else "Remove") },
                                        onClick = {
                                            menuFor = null
                                            if (tags.size == 1) activity.addTag(slot, label.ifBlank { tag.label }, replace = tag)
                                            else activity.removeTag(slot, tag)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
                GroupLabel(if (tags.isEmpty()) "Pair a tag" else "Add another tag")
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it.take(TAG_NAME_MAX) },
                    label = { Text("Name (optional)") },
                    placeholder = { Text("Kitchen or desk") },
                    supportingText = { Text("Then tap Scan new tag and hold the tag to your phone’s back.") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                GroupLabel("Other options")
                ActionList {
                    ActionRow("Make a QR code tag", "No NFC sticker? Print a code or show it on a screen.") { creatingQr = true }
                    if (tags.any { !it.id.startsWith(TAGFOLD_PREFIX) }) {
                        ActionRow("Open Tapwell straight away", "Stops Android asking which app should open your tag.") {
                            activity.linkTag(slot)
                        }
                    }
                    if (tags.isNotEmpty() && supportsHabitTagRecovery(slot)) {
                        ActionRow("Replace lost tags", "Confirm your screen lock, then scan a new tag.") { recovery = true }
                    }
                }
                if (tags.isNotEmpty()) Text("To remove a tag, you’ll scan one you still have.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = { activity.addTag(slot, label) }) { Text("Scan new tag") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Close") } }
    )
}

/** What a scan of this slot's tags does, for the tag manager's explanation. */
private val TagSlot.action: String
    get() = if (this == TagRole.FOCUS.slot) "unlock your Focus apps" else "log this habit"
