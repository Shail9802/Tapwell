package app.tapwell

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBar
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant

private const val WATER_PRIVACY = "When you enable export, Tapwell writes the amount and original timestamp of each newly confirmed Water drink to Health Connect on this phone. NFC pairing, reminder previews, and stand breaks are not exported. Tapwell requests only permission to write water intake; it does not read other apps’ health records. Other apps can access exported drinks only if you grant them Health Connect permissions."
private const val WATER_RETENTION = "Water-event history is included in backups you make in Backup & restore; its export queue and connection are not, and restored drinks are never exported again. Export is independent of your Google account. Disconnecting stops future and queued exports without deleting records already in your chosen health app. Local events older than 90 days are pruned when you log another drink; unsent events remain until sent or disconnected. You can export or delete local water-event history below. Daily habit totals are separate; clearing Android app storage removes all local Tapwell data."

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun WaterHealthDialog(activity: MainActivity, dismiss: () -> Unit) {
    val revision by activity.store.revision.collectAsState()
    val health = activity.waterHealth
    val status by health.status.collectAsState()
    val enabled = remember(revision) { activity.store.waterExportEnabled() }
    val pending = remember(revision) { activity.store.waterEvents().count { it.pending } }
    val lastExport = remember(revision) { activity.store.lastWaterExport() }
    val destination = remember(revision) { activity.store.waterDestination() }
    val name = destination.title
    val permissionRevision = activity.permissionRevision
    val on = enabled && status.permitted
    val colors = MaterialTheme.colorScheme
    LaunchedEffect(permissionRevision) { health.refreshStatus() }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Water sync") },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(color = if (on) colors.secondaryContainer else colors.surfaceContainerHighest, shape = MaterialTheme.shapes.medium) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(if (on) "On · sending to $name" else "Off", style = MaterialTheme.typography.titleMedium)
                        Text(when {
                            status.busy -> "Working with $name…"
                            pending > 0 -> "$pending ${if (pending == 1) "drink" else "drinks"} waiting to send"
                            lastExport > 0 -> "Last sent ${timeAgo(lastExport)}"
                            on -> "New drinks are sent after you confirm them."
                            else -> "Connect to send each new confirmed drink."
                        }, style = MaterialTheme.typography.bodyMedium)
                        status.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.primary) }
                    }
                }
                Text("Tapwell sends the amount and time of each Water drink you confirm, and nothing else. Drinks from before you connect aren’t sent.")
                GroupLabel("Send drinks to")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    WaterDestination.entries.forEach { option ->
                        FilterChip(selected = destination == option, enabled = !enabled && !status.busy,
                            onClick = { activity.lifecycleScope.launch { health.selectDestination(option) } },
                            label = { Text(option.title) })
                    }
                }
                Text(
                    when {
                        enabled -> "Disconnect to switch. Drinks already sent stay where they are."
                        destination == WaterDestination.SAMSUNG && !health.samsungAvailable ->
                            "Samsung Health isn’t available in this version of Tapwell yet. It’s waiting for Samsung’s approval."
                        destination == WaterDestination.SAMSUNG ->
                            "Writes your drinks to Samsung Health. Tapwell reads back only its own entries, to avoid duplicates."
                        else -> "Asks only to write water intake. Tapwell can’t read your other health data."
                    },
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant
                )
                GroupLabel("Samsung Health")
                Text(health.samsungHydrationSupport(), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                GroupLabel("More")
                ActionList {
                    ActionRow("Open Samsung Health") {
                        activity.packageManager.getLaunchIntentForPackage("com.sec.android.app.shealth")?.let(activity::openSettings)
                            ?: activity.notice("Samsung Health isn’t installed.")
                    }
                    ActionRow("Health Connect settings", "Choose which apps can use your data") { activity.openSettings(health.settingsIntent()) }
                    ActionRow("Your water data & privacy", "See, export or delete what Tapwell recorded") {
                        activity.openSettings(Intent(activity, WaterPrivacyActivity::class.java))
                    }
                    if (enabled) ActionRow("Disconnect", "Stops sending drinks. Entries already sent stay.", enabled = !status.busy, destructive = true) {
                        activity.lifecycleScope.launch { health.disconnect() }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !status.busy && (destination != WaterDestination.SAMSUNG || health.samsungAvailable), onClick = {
                if (on) activity.lifecycleScope.launch {
                    if (!health.flush()) WaterHealth.schedule(activity)
                } else activity.connectWaterHealth()
            }) { Text(if (on) "Send now" else "Connect") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Close") } }
    )
}


@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
class WaterPrivacyActivity : ComponentActivity() {
    private val exportHistory = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) lifecycleScope.launch {
            val data = Store.get(this@WaterPrivacyActivity).waterHistoryJson()
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    requireNotNull(contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(data) }
                }.isSuccess
            }
            Toast.makeText(this@WaterPrivacyActivity, if (saved) "Water history exported" else "Couldn’t save water history", Toast.LENGTH_LONG).show()
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val store = Store.get(this)
            val revision by store.revision.collectAsState()
            val events = remember(revision) { store.waterEvents() }
            var confirmDelete by remember { mutableStateOf(false) }
            var showHistory by remember { mutableStateOf(false) }
            val context = androidx.compose.ui.platform.LocalContext.current
            TapTheme {
                Scaffold(topBar = {
                    TopAppBar(
                        title = { Text("Your water data") },
                        navigationIcon = {
                            IconButton(onClick = ::finish) {
                                Icon(androidx.compose.ui.res.painterResource(Symbol.BACK.drawable), contentDescription = "Back")
                            }
                        }
                    )
                }) { insets ->
                    Column(Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        UiSection("What Tapwell sends") {
                            Text(WATER_PRIVACY)
                            Text("Samsung Health (when available) is a separate opt-in. It writes Water intake and checks only Tapwell’s own water entries before retrying. Stand and custom habits are never sent as water. Choose one destination to avoid sending drinks twice.",
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        UiSection("What stays on this phone") {
                            Text(WATER_RETENTION)
                        }
                        UiSection("Water history on this phone") {
                            Text("${events.size} ${if (events.size == 1) "drink" else "drinks"} recorded. The exported file contains your private drink history, so save it somewhere you trust.",
                                style = MaterialTheme.typography.bodyMedium)
                            OutlinedButton(onClick = { showHistory = !showHistory }) {
                                Text(if (showHistory) "Hide history" else "Show history")
                            }
                            if (showHistory) {
                                if (events.isEmpty()) Text("No drinks recorded yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                else Text("Most recent 100. Export for the full history.", style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                events.takeLast(100).asReversed().forEach {
                                    val time = Instant.ofEpochMilli(it.time).atOffset(java.time.ZoneOffset.ofTotalSeconds(it.offsetSeconds))
                                    Column {
                                        Text("${waterAmount(context, it.millilitres)} · ${time.format(ShortDate)} · ${clockText(context, time)}", style = MaterialTheme.typography.bodyLarge)
                                        Text(if (it.exported) "Sent to ${it.destination.title}" else if (it.pending) "Waiting to send to ${it.destination.title}" else "Kept on this phone only",
                                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                            ActionList {
                                ActionRow("Export history", "Save it as a JSON file") { exportHistory.launch("Tapwell-water-history.json") }
                                ActionRow("Delete history", "You’ll confirm first", destructive = true) { confirmDelete = true }
                            }
                        }
                        UiSection("Questions or requests") {
                            Text("Ask for access, correction or deletion, or report a concern privately. Please don’t post health data in public issues.")
                            Text("Privacy contact: Shail Shah · shailmshah.ss@gmail.com", style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            ActionList {
                                ActionRow("Email privately", "Opens your email app") {
                                    runCatching { startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:shailmshah.ss@gmail.com?subject=Tapwell%20privacy%20request"))) }
                                }
                                ActionRow("Privacy policy", "Opens in your browser") {
                                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://shail9802.github.io/Tapwell/privacy.html"))) }
                                }
                            }
                        }
                    }
                }
                if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false },
                    title = { Text("Delete water history?") },
                    text = { Text("This stops sending drinks and permanently deletes this phone’s water history and anything waiting to send. Your daily habit totals and drinks already in Health Connect or Samsung Health stay.") },
                    confirmButton = { TextButton(onClick = {
                        lifecycleScope.launch { WaterHealth.get(this@WaterPrivacyActivity).clearLocalHistory() }
                        confirmDelete = false
                    }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
                    dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } })
            }
        }
    }
}
