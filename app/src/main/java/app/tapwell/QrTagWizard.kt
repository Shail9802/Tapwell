package app.tapwell

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp

private enum class QrStep(val number: Int, val title: String) {
    NAME(1, "Name your QR tag"), SAVE(2, "Save or print it"), CHECK(3, "Scan it to pair")
}

/**
 * Creates a QR tag in three steps: name it, save or print the code, then scan the printed code so only a
 * readable code gets paired. The code is generated on the phone and holds only a random Tapwell tag ID.
 */
@Composable
internal fun QrTagWizard(activity: MainActivity, slot: TagSlot, dismiss: () -> Unit) {
    var step by rememberSaveable(slot.key) { mutableStateOf(QrStep.NAME) }
    var name by rememberSaveable(slot.key) { mutableStateOf("${slot.title} QR") }
    val code by rememberSaveable(slot.key) { mutableStateOf(newQrTagCode()) }
    var saved by remember { mutableStateOf<android.net.Uri?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val image = remember(code, name, step) { if (step == QrStep.NAME) null else qrTagImage(code, name, slot.title) }

    fun pair(tag: ScannedTag) {
        error = activity.store.enroll(slot, tag, name, null)
        if (error == null) {
            Reminders.reconcile(activity)
            activity.notice("$name paired")
            dismiss()
        }
    }

    AlertDialog(
        onDismissRequest = dismiss,
        title = {
            Column {
                Text("Step ${step.number} of 3", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(step.title)
            }
        },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (step) {
                    QrStep.NAME -> {
                        Text("A QR tag works like an NFC tag for ${slot.title}: scan it with Tapwell’s QR scanner to complete the task. No NFC sticker or NFC hardware needed.")
                        OutlinedTextField(
                            value = name, onValueChange = { name = it.take(TAG_NAME_MAX) },
                            label = { Text("Tag name") }, placeholder = { Text("Kitchen fridge") },
                            singleLine = true, modifier = Modifier.fillMaxWidth()
                        )
                        Text("Anyone with a copy or photo of the code can use it, just like a copied NFC tag. Keep Focus codes somewhere you have to walk to.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    QrStep.SAVE -> {
                        image?.let {
                            Image(it.asImageBitmap(), contentDescription = "QR code for $name",
                                modifier = Modifier.size(220.dp).align(Alignment.CenterHorizontally))
                        }
                        Text("Save the image, then print it or show it on another screen. Stick it where you do the habit, such as next to your water bottle.")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(onClick = {
                                saved = saved ?: image?.let { saveQrTagImage(activity, it, name) }
                                activity.notice(if (saved != null) "Saved to Pictures/Tapwell" else "Couldn’t save the image")
                            }) { Text("Save image") }
                            OutlinedButton(onClick = {
                                val uri = saved ?: image?.let { saveQrTagImage(activity, it, name) }
                                saved = uri
                                if (uri != null) shareQrTagImage(activity, uri) else activity.notice("Couldn’t save the image")
                            }) { Text("Print or share") }
                        }
                        ActionRow("Copy code for a Tagfold tag", "Paste it into the Tagfold app") {
                            activity.getSystemService(ClipboardManager::class.java)
                                .setPrimaryClip(ClipData.newPlainText("Tapwell tag", code))
                            activity.notice("Code copied for Tagfold")
                        }
                    }
                    QrStep.CHECK -> {
                        Text("Scan the printed or displayed code with Tapwell. This checks it’s readable, then pairs it.")
                        Text("Can’t scan it yet? Pair now and test it later from any “Scan tag” button.",
                            style = MaterialTheme.typography.bodySmall)
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        FilledTonalButton(onClick = {
                            error = null
                            scanQrTag(activity) { result ->
                                when (result) {
                                    is QrScanResult.Tag ->
                                        if (result.tag.code == code) pair(result.tag)
                                        else error = "That’s a different Tapwell code. Scan the one you just made."
                                    QrScanResult.NotTapwell -> error = "That QR code isn’t a Tapwell tag."
                                    QrScanResult.Cancelled -> Unit
                                    is QrScanResult.Failed -> error = result.message
                                }
                            }
                        }) { Text("Scan QR code") }
                        ActionRow("Pair without scanning", "Test the code later from any Scan tag button") { pair(ScannedTag(null, code)) }
                    }
                }
            }
        },
        confirmButton = {
            when (step) {
                QrStep.NAME -> TextButton(enabled = name.isNotBlank(), onClick = { step = QrStep.SAVE }) { Text("Next") }
                QrStep.SAVE -> TextButton(onClick = { step = QrStep.CHECK }) { Text("Next") }
                QrStep.CHECK -> Unit
            }
        },
        dismissButton = {
            when (step) {
                QrStep.NAME -> TextButton(onClick = dismiss) { Text("Cancel") }
                QrStep.SAVE -> TextButton(onClick = { step = QrStep.NAME }) { Text("Back") }
                QrStep.CHECK -> TextButton(onClick = { step = QrStep.SAVE }) { Text("Back") }
            }
        }
    )
}
