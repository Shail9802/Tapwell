package app.tapwell

import android.Manifest
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.nfc.NfcAdapter
import android.os.Bundle
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.IntentSenderRequest
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.auth.api.identity.Identity
import java.time.ZoneId
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private class ScanRequest(
    val slot: TagSlot,
    val title: String,
    val detail: String,
    val inlinePrompt: Boolean,
    val label: String?,
    /** Runs on the NFC thread before [onTag], for tag I/O; a non-null result is shown as the scan error. */
    val onRawTag: ((android.nfc.Tag, ScannedTag) -> String?)? = null,
    val doneMessage: String? = null,
    val onTag: (ScannedTag) -> String?
)

private val NFC_DISPATCH_ACTIONS = setOf(
    NfcAdapter.ACTION_NDEF_DISCOVERED, NfcAdapter.ACTION_TECH_DISCOVERED, NfcAdapter.ACTION_TAG_DISCOVERED
)

/**
 * In-process handoff from a validated widget tap to the main app. An intent extra could be forged by another
 * app; this can't, so the widget's no-second-confirmation scan stays limited to real widget taps.
 */
internal object WidgetHandoff {
    private var pending: Pair<String, Long>? = null

    fun offer(habitId: String) {
        pending = habitId to android.os.SystemClock.elapsedRealtime()
    }

    fun take(): String? {
        val offered = pending
        pending = null
        return offered?.takeIf { android.os.SystemClock.elapsedRealtime() - it.second < 10_000 }?.first
    }
}

internal abstract class TapActivity : ComponentActivity() {
    val store by lazy { Store.get(this) }
    var permissionRevision by mutableStateOf(0)
        private set
    private val nfc by lazy { NfcAdapter.getDefaultAdapter(this) }
    private var request by mutableStateOf<ScanRequest?>(null)
    protected var scanError by mutableStateOf<String?>(null)
        private set
    private var resumed = false
    private var readerEnabled = false
    private var dispatchEnabled = false
    private val nfcStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != NfcAdapter.ACTION_ADAPTER_STATE_CHANGED) return
            permissionRevision++
            syncReader()
        }
    }
    private var nextLocation: (() -> Unit)? = null
    private val precisePermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val next = nextLocation
        nextLocation = null
        permissionRevision++
        if (hasPreciseLocation(this)) next?.invoke()
        else notice("A work break needs precise location to check you’re at work.")
    }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        permissionRevision++
        Reminders.reconcile(this)
    }
    private var afterDrivingPermission: ((Boolean) -> Unit)? = null
    private val drivingPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionRevision++
        afterDrivingPermission?.invoke(granted)
        afterDrivingPermission = null
    }

    /** Asks for Physical activity or Nearby devices access for the driving pause; [then] receives the answer. */
    fun requestDrivingPermission(permission: String, then: (Boolean) -> Unit) {
        if (Driving.granted(this, permission)) return then(true)
        val asked = store.drivingPermissionAsked(permission)
        // After two refusals Android stops asking; the only way back is Tapwell's app settings.
        if (asked && !shouldShowRequestPermissionRationale(permission)) {
            openSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null)))
            return
        }
        store.markDrivingPermissionAsked(permission)
        afterDrivingPermission = then
        drivingPermission.launch(permission)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Detection registrations don't survive Play services data resets; renewing them is cheap and idempotent.
        Driving.sync(this)
        androidx.core.content.ContextCompat.registerReceiver(
            this, nfcStateReceiver, IntentFilter(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED),
            androidx.core.content.ContextCompat.RECEIVER_EXPORTED
        )
    }

    override fun onDestroy() {
        unregisterReceiver(nfcStateReceiver)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        permissionRevision++
        syncReader()
        Reminders.reconcile(this)
        FocusWatcher.sync(this)
    }

    override fun onPause() {
        resumed = false
        syncReader()
        super.onPause()
    }

    final override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action in NFC_DISPATCH_ACTIONS) {
            handleForegroundTag(intent)
            return
        }
        onAppIntent(intent)
    }

    /** Non-NFC intents delivered to an already open screen. NFC dispatches never reach this. */
    protected open fun onAppIntent(intent: Intent) = Unit

    /** A tag scanned while a Tapwell screen is visible but no scanner is waiting for it. */
    private fun handleForegroundTag(intent: Intent) {
        val tag = try {
            androidx.core.content.IntentCompat.getParcelableExtra(intent, NfcAdapter.EXTRA_TAG, android.nfc.Tag::class.java)
        } catch (_: android.os.BadParcelableException) {
            null
        } ?: return
        if (!handlePassiveTag(this, tag, dispatchedNdefMessage(intent, tag))) notice("This tag isn’t paired with Tapwell.")
    }

    fun requestNotifications() {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        else openSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
    }

    fun withPreciseLocation(action: () -> Unit) {
        if (hasPreciseLocation(this)) action()
        else {
            nextLocation = action
            precisePermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }

    fun nfcReady(): Boolean = nfc?.isEnabled == true

    fun openSettings(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: android.content.ActivityNotFoundException) {
            notice("Open this permission from Android Settings.")
        }
    }

    fun notice(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    protected fun scan(
        slot: TagSlot,
        title: String,
        detail: String,
        inlinePrompt: Boolean = false,
        label: String? = null,
        onRawTag: ((android.nfc.Tag, ScannedTag) -> String?)? = null,
        doneMessage: String? = null,
        onTag: (ScannedTag) -> String?
    ) {
        scanError = null
        request = ScanRequest(slot, title, detail, inlinePrompt, label, onRawTag, doneMessage, onTag)
        syncReader()
    }

    fun scanRole(role: TagRole, title: String, detail: String, onMatch: () -> Unit) {
        if (!store.hasTags(role.slot)) {
            notice("Pair a ${role.title} tag first, in Settings → Tags.")
            return
        }
        verifyTag(role.slot, title, detail) {
            onMatch()
            null
        }
    }

    fun addTag(slot: TagSlot, label: String, replace: PairedTag? = null) {
        scan(slot, "Pair ${slot.title} tag", "Hold the back of your phone near the new tag.", label = label) { tag ->
            val error = store.enroll(slot, tag, label, replace)
            if (error == null) Reminders.reconcile(this)
            error
        }
    }

    /** Widget-initiated logging: an intentional NFC scan logs a matching tag without a second confirmation. */
    fun widgetLog(habit: Habit) {
        if (!store.habitSettings(habit).needsNfc) {
            // A one-tap manual tile still gets a confirmation to avoid accidental logs.
            if (store.canConfirmHabitLog(habit, null, manualTracking = true)) {
                HabitTapActivity.prompt(this, habit, null, manualTracking = true)
            }
            return
        }
        if (!store.hasTags(habit.tagSlot)) {
            notice("Pair a ${habit.tagLabel} tag in Tapwell first.")
            return
        }
        var logged = false
        scan(habit.tagSlot, "Scan ${habit.tagLabel} tag", "Scan any tag paired to this habit to log it.") { tag ->
            when {
                logged -> null
                !store.matches(habit.tagSlot, tag) -> "This tag is not paired to ${habit.title}."
                !store.logHabit(habit, tag, confirmedOutsideReminder = true, manualTracking = true, source = HabitLogSource.WIDGET) ->
                    "This tag can no longer log this habit."
                else -> {
                    logged = true
                    Reminders.reconcile(this)
                    null
                }
            }
        }
    }

    /** Writes Tapwell's app link to one paired sticker so scans outside Tapwell skip Android's app chooser. */
    fun linkTag(slot: TagSlot) {
        scan(
            slot, "Make a ${slot.title} tag open Tapwell",
            "Hold one paired ${slot.title} tag still against your phone. Tapwell adds a small app link to it; the pairing stays the same.",
            onRawTag = { tag, reading ->
                when {
                    !store.matches(slot, reading) -> "This tag isn’t paired to ${slot.title}."
                    // Code-paired tags are identified by their text, so rewriting them would break the pairing.
                    reading.uid == null || !store.matches(slot, ScannedTag(reading.uid)) ->
                        "This tag is paired by its Tapwell code, so Tapwell won’t rewrite it."
                    else -> writeTapwellLink(tag, packageName)
                }
            },
            doneMessage = "Tag now opens Tapwell"
        ) { null }
    }

    fun removeTag(slot: TagSlot, tag: PairedTag) {
        verifyTag(slot, "Remove ${tag.label}?", "Scan any paired ${slot.title} tag to remove ${tag.label}.") {
            if (!store.removeTag(slot, tag, it)) "Keep at least one tag paired to this task."
            else null
        }
    }

    private fun verifyTag(slot: TagSlot, title: String, detail: String, onMatch: (ScannedTag) -> String?) {
        scan(slot, title, detail) { tag ->
            if (store.matches(slot, tag)) onMatch(tag) else "This tag isn’t paired to ${slot.title}."
        }
    }

    fun testReminder(habit: Habit = Habit.WATER) {
        if (!Reminders.notificationsAllowed(this)) {
            requestNotifications()
            notice("Allow notifications, then send the test again.")
        } else if (Reminders.test(this, habit)) {
            notice("Test alert sent")
        } else {
            notice("Enable this reminder’s notification channel in Android Settings.")
        }
    }

    fun log(habit: Habit, fromReminder: Boolean = false, test: Boolean = false, onSuccess: () -> Unit = {}) {
        fun complete(tag: ScannedTag?): String? {
            if (test) {
                if (tag == null) notice("Test scan matched")
                onSuccess()
                return null
            }
            if (!store.logHabit(
                    habit, tag,
                    source = if (tag != null) HabitLogSource.NFC else if (fromReminder) HabitLogSource.REMINDER else HabitLogSource.APP
                )) return "This reminder is paused, unavailable, or complete for today."
            Reminders.reconcile(this)
            if (tag == null) {
                notice(when (habit) {
                    Habit.WATER -> "${waterAmount(this, store.habitSettings(habit).servingMl)} logged"
                    Habit.STAND -> "Stand break logged"
                    else -> "${habit.title} marked done"
                } + streakNotice(store, habit))
            }
            onSuccess()
            return null
        }

        // With reminders off, logging from the app is manual tracking, the same confirmed path the widget uses.
        val manual = !fromReminder && !test && !store.habitSettings(habit).enabled
        fun confirm(tag: ScannedTag?): String? {
            if (!store.canConfirmHabitLog(habit, tag, manualTracking = manual)) return "This habit can’t be logged right now."
            HabitTapActivity.prompt(this, habit, tag, manualTracking = manual)
            return null
        }

        if (!store.habitSettings(habit).needsNfc) {
            val error = if (fromReminder || test) complete(null) else confirm(null)
            error?.let(::notice)
            return
        }
        scan(habit.tagSlot, "Scan ${habit.tagLabel} tag", "Hold your phone near any tag paired to this habit.", fromReminder) { tag ->
            when {
                !store.matches(habit.tagSlot, tag) -> "This tag isn’t paired to ${habit.tagLabel}."
                !test && !fromReminder -> confirm(tag)
                !test && store.habitState(habit).dueAt > System.currentTimeMillis() -> "This reminder is no longer due."
                else -> complete(tag)
            }
        }
    }

    /** Completes the waiting scan with a tag read over NFC or from a QR code. */
    private fun deliver(active: ScanRequest, reading: ScannedTag, prepared: String?) {
        val label = active.label ?: store.pairedLabel(active.slot, reading)
        val error = prepared ?: active.onTag(reading)
        if (error == null) {
            TagScanFeedback.show(this, reading, active.doneMessage ?: tagScanMessage(active.slot, label))
            window.decorView.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            if (request === active) cancelScan()
        } else scanError = error
    }


    val hasNfc get() = nfc != null

    /** Scans a Tapwell QR code for the waiting request, through Google's code scanner. */
    fun scanQrCode() {
        val active = request ?: return
        if (active.onRawTag != null) return
        scanError = null
        scanQrTag(this) { result ->
            if (request !== active) return@scanQrTag
            when (result) {
                is QrScanResult.Tag -> deliver(active, result.tag, null)
                QrScanResult.NotTapwell -> scanError = "That QR code isn’t a Tapwell tag."
                QrScanResult.Cancelled -> Unit
                is QrScanResult.Failed -> scanError = result.message
            }
        }
    }

    protected fun cancelScan() {
        request = null
        syncReader()
    }

    private fun syncReader() {
        val active = request
        if (resumed && active != null) NfcAutomation.enableIfNeeded(this)
        if (resumed && active != null && nfcReady()) {
            setForegroundDispatch(false)
            if (readerEnabled) nfc?.disableReaderMode(this)
            readerEnabled = true
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            nfc?.enableReaderMode(this, { tag ->
                val reading = readNfcTag(tag)
                val prepared = if (reading.identity != null) active.onRawTag?.invoke(tag, reading) else null
                runOnUiThread {
                    if (request !== active || !resumed) return@runOnUiThread
                    if (reading.identity == null) {
                        scanError = "This tag doesn’t provide an ID. Try another NFC tag."
                        return@runOnUiThread
                    }
                    // The action can close the scanner before Android sees the tag leave the field.
                    nfc?.ignore(tag, TAG_REMOVAL_DEBOUNCE_MS, null, null)
                    deliver(active, reading, prepared)
                }
            }, NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
                NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V or
                NfcAdapter.FLAG_READER_NFC_BARCODE or
                NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS, null)
        } else {
            if (readerEnabled) {
                nfc?.disableReaderMode(this)
                readerEnabled = false
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            // With a Tapwell screen in view, take tags directly so Android doesn't ask which app should
            // open them. Foreground dispatch (unlike reader mode) leaves tap-to-pay card emulation alone.
            setForegroundDispatch(resumed && nfcReady())
        }
    }

    private fun setForegroundDispatch(enabled: Boolean) {
        if (enabled == dispatchEnabled) return
        val adapter = nfc ?: return
        try {
            if (enabled) {
                val self = Intent(this, javaClass).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                val pending = android.app.PendingIntent.getActivity(
                    this, 0, self, android.app.PendingIntent.FLAG_MUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
                )
                adapter.enableForegroundDispatch(this, pending, null, null)
            } else {
                adapter.disableForegroundDispatch(this)
            }
            dispatchEnabled = enabled
        } catch (_: IllegalStateException) {
            // Only allowed while resumed; onResume tries again.
            dispatchEnabled = false
        }
    }

    @Composable
    fun Scanner() {
        val active = request ?: return
        if (active.inlinePrompt) return
        val revision = permissionRevision
        val ready = androidx.compose.runtime.remember(revision, active) { nfcReady() }
        // QR scanning is offered when pairing a new tag, or when this task already has a QR code tag paired.
        val qr = active.onRawTag == null && (active.label != null || store.hasQrTag(active.slot))
        AlertDialog(
            onDismissRequest = ::cancelScan,
            icon = {
                if (ready) NfcTapAnimation(Modifier.size(width = 144.dp, height = 94.dp))
                else TapIcon(Symbol.TAP)
            },
            title = { Text(active.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(when {
                        ready -> active.detail
                        !hasNfc && qr -> "This phone doesn’t have NFC. Scan a Tapwell QR code instead."
                        !hasNfc -> "This needs an NFC tag, and this phone doesn’t have NFC."
                        qr -> "Turn on NFC to scan a tag, or scan a Tapwell QR code."
                        else -> "Turn on NFC to scan a tag."
                    })
                    scanError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (qr) androidx.compose.material3.OutlinedButton(onClick = ::scanQrCode) { Text("Scan QR code") }
                }
            },
            confirmButton = {
                if (ready || !hasNfc) TextButton(onClick = ::cancelScan) { Text("Cancel") }
                else TextButton(onClick = { openSettings(Intent(Settings.ACTION_NFC_SETTINGS)) }) { Text("NFC settings") }
            },
            dismissButton = { if (!ready && hasNfc) TextButton(onClick = ::cancelScan) { Text("Cancel") } }
        )
    }
}

internal class MainActivity : TapActivity() {
    val backups by lazy { BackupCenter.get(this) }
    /** A backup the user picked, waiting for them to choose what to restore. */
    var pendingRestore by mutableStateOf<BackupFile?>(null)
    val waterHealth by lazy { WaterHealth.get(this) }
    private val waterPermission = registerForActivityResult(
        androidx.health.connect.client.PermissionController.createRequestPermissionResultContract()
    ) { granted -> lifecycleScope.launch { waterHealth.connect(granted) } }

    fun connectWaterHealth() {
        lifecycleScope.launch {
            if (store.waterDestination() == WaterDestination.SAMSUNG) {
                waterHealth.connectSamsung(this@MainActivity)
                return@launch
            }
            if (waterHealth.availability() != androidx.health.connect.client.HealthConnectClient.SDK_AVAILABLE) {
                openSettings(waterHealth.installIntent())
                return@launch
            }
            try {
                val health = androidx.health.connect.client.HealthConnectClient.getOrCreate(this@MainActivity)
                val granted = health.permissionController.getGrantedPermissions()
                if (granted.containsAll(WaterHealth.permissions)) waterHealth.connect(granted)
                else waterPermission.launch(WaterHealth.permissions)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notice("Couldn’t open Health Connect. Update it in Android Settings and try again.")
            }
        }
    }
    private data class HabitRecovery(
        val slot: TagSlot, val label: String, val expected: Set<String>, val account: GoogleUser?
    )
    private var habitRecovery: HabitRecovery? = null
    private val recoveryCredential = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val recovery = habitRecovery
        habitRecovery = null
        if (result.resultCode == RESULT_OK && recovery != null) {
            if (store.googleUser() != recovery.account) {
                notice("Your Google account changed. Start tag recovery again.")
            } else {
                scan(recovery.slot, "Scan new ${recovery.slot.title} tag",
                    "Scan the tag you want to use. Your old tags stay paired until this scan succeeds.",
                    label = recovery.label.ifBlank { recovery.slot.title }) { tag ->
                    val error = store.recoverHabitTag(recovery.slot, recovery.expected, recovery.account, tag, recovery.label)
                    if (error == null) Reminders.reconcile(this)
                    error
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    fun recoverHabitTags(slot: TagSlot, label: String) {
        if (!supportsHabitTagRecovery(slot) || !store.hasTags(slot)) return
        val keyguard = getSystemService(android.app.KeyguardManager::class.java)
        val intent = keyguard.createConfirmDeviceCredentialIntent(
            "Recover ${slot.title} tags", "Confirm your phone’s screen lock to replace unavailable habit tags."
        )
        if (intent == null) {
            notice("Set a screen-lock PIN, pattern or password in Android Settings before recovering habit tags.")
            return
        }
        habitRecovery = HabitRecovery(slot, label, store.tags(slot).map { it.id }.toSet(), store.googleUser())
        try {
            recoveryCredential.launch(intent)
        } catch (_: android.content.ActivityNotFoundException) {
            habitRecovery = null
            notice("Screen-lock verification is unavailable on this phone.")
        }
    }

    private var driveOperation: DriveOperation? = null
    private val googleAuthorization = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val operation = driveOperation
        driveOperation = null
        if (result.resultCode != RESULT_OK || operation == null) {
            backups.authorizationCancelled()
            return@registerForActivityResult
        }
        lifecycleScope.launch {
            try {
                val authorized = Identity.getAuthorizationClient(this@MainActivity)
                    .getAuthorizationResultFromIntent(result.data)
                backups.run(operation, authorized)
            } catch (error: com.google.android.gms.common.api.ApiException) {
                backups.authorizationFailed(error)
            }
        }
    }
    private val saveBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            try {
                val text = encodeBackup(backups.createBackup())
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                }
                backups.show("Backup saved.")
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                backups.show("Couldn’t save the backup there. Try another location.", error = true)
            }
        }
    }
    private val openBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            try {
                val text = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    contentResolver.openInputStream(uri)!!.use { input ->
                        val output = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = input.read(buffer)
                            if (count == -1) break
                            require(output.size() + count <= MAX_BACKUP_BYTES) { "This backup is too large." }
                            output.write(buffer, 0, count)
                        }
                        output.toString(Charsets.UTF_8.name())
                    }
                }
                pendingRestore = decodeBackup(text)
                backups.clearMessage()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                backups.show(error.message?.takeIf { error is IllegalArgumentException && it.endsWith(".") }
                    ?: "This file isn’t a Tapwell backup.", error = true)
            }
        }
    }

    fun saveBackupFile() {
        val stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm"))
        try {
            saveBackup.launch("Tapwell-backup-$stamp.json")
        } catch (_: android.content.ActivityNotFoundException) {
            notice("No file app is available to save the backup.")
        }
    }

    fun openBackupFile() {
        try {
            openBackup.launch(arrayOf("application/json", "application/octet-stream", "text/plain"))
        } catch (_: android.content.ActivityNotFoundException) {
            notice("No file app is available to open a backup.")
        }
    }

    fun restoreFromDrive(info: DriveBackupInfo) {
        lifecycleScope.launch { backups.download(info)?.let { pendingRestore = it } }
    }

    /** Runs a Drive action, asking for Drive access first when Google needs the user's consent. */
    fun driveAction(operation: DriveOperation) {
        if (backups.status.value.busy) return
        lifecycleScope.launch {
            try {
                val result = backups.authorize()
                val resolution = result.pendingIntent
                if (result.hasResolution() && resolution != null) {
                    driveOperation = operation
                    googleAuthorization.launch(IntentSenderRequest.Builder(resolution).build())
                } else {
                    backups.run(operation, result)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                backups.authorizationCancelled()
                throw cancelled
            } catch (error: Exception) {
                backups.authorizationFailed(error)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        migrateLauncherAppearance(this)
        backups.prepare()
        setContent { TapTheme { Dashboard(this) } }
    }

    /** A destination the Dashboard should switch to, set by a widget handoff. */
    var requestedTab by mutableStateOf<String?>(null)

    /** A habit to bring into view on the Habits tab, set by a widget handoff. */
    var requestedHabit by mutableStateOf<String?>(null)

    override fun onResume() {
        super.onResume()
        WidgetHandoff.take()?.let(store::habit)?.let { habit ->
            requestedTab = "HABITS"
            // NFC habits: open the habit and let the tag do the logging, since a paired tag now logs straight
            // from the Habits screen. Manual habits still confirm, so a tap on the tile can't log by accident.
            if (!store.habitSettings(habit).needsNfc) widgetLog(habit) else requestedHabit = habit.id
        }
        lifecycleScope.launch { waterHealth.refreshStatus() }
        if (store.waterExportEnabled()) WaterHealth.schedule(this)
    }

    fun signInWithGoogle() {
        if (backups.status.value.busy) return
        backups.signingIn()
        lifecycleScope.launch {
            try {
                store.saveGoogleUser(GoogleSignIn.signIn(this@MainActivity))
                backups.signedIn()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                backups.signedIn()
                throw cancelled
            } catch (error: Exception) {
                backups.signInFailed(error)
            }
        }
    }
}

internal class GateActivity : TapActivity() {
    private var target by mutableStateOf("")
    private var working by mutableStateOf(false)
    private var error by mutableStateOf<String?>(null)
    private var locateJob: Job? = null
    private var attemptRecorded = false
    private var attemptPending = false
    private var openingUsageSettings = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        target = intent.getStringExtra(EXTRA_TARGET).orEmpty()
        attemptRecorded = savedInstanceState?.getBoolean("attempt_recorded") == true
        attemptPending = savedInstanceState?.getBoolean("attempt_pending") == true
        setContent { TapTheme { key(target) { Gate() } } }
    }

    override fun onResume() {
        super.onResume()
        openingUsageSettings = false
        recordAttempt()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("attempt_recorded", attemptRecorded)
        outState.putBoolean("attempt_pending", attemptPending)
        super.onSaveInstanceState(outState)
    }

    override fun onUserLeaveHint() {
        if (!openingUsageSettings) finishAttempt(ActivityCount.FOCUS_LEFT)
        super.onUserLeaveHint()
    }

    override fun onAppIntent(intent: Intent) {
        setIntent(intent)
        val incoming = intent.getStringExtra(EXTRA_TARGET).orEmpty()
        if (incoming == target && attemptPending) return
        finishAttempt(ActivityCount.FOCUS_LEFT)
        cancelScan()
        locateJob?.cancel()
        working = false
        error = null
        target = incoming
        attemptRecorded = false
    }

    private fun recordAttempt() {
        if (attemptRecorded || target !in store.locks()) return
        store.recordFocus(target, ActivityCount.FOCUS_PROMPT)
        attemptRecorded = true
        attemptPending = true
    }

    private fun finishAttempt(outcome: ActivityCount) {
        if (!attemptPending) return
        attemptPending = false
        store.recordFocus(target, outcome)
    }

    @Composable
    private fun Gate() {
        val now = liveNow(store)
        val activeTarget = target
        val work = store.work()
        val window = workWindow(work, now, ZoneId.systemDefault())
        val ruleActive = activeTarget in store.locks(now)
        val budget = if (ruleActive) FocusUsage.budget(this, activeTarget, store.dailyLimit(activeTarget), now)
            else FocusBudget(Long.MAX_VALUE)
        val locked = ruleActive && (budget.blocked != null || store.accessLeft(activeTarget, now) == 0L)
        val focusPaired = store.hasTags(TagRole.FOCUS.slot)
        val name = targetLabel(this, activeTarget)
        BackHandler { leaveTarget() }
        FullPage(
            symbol = Symbol.LOCK,
            eyebrow = "Focus lock",
            title = if (locked) "$name is locked" else "$name is available",
            body = budget.blocked ?: if (locked) "Scan your Focus tag to open a ${store.unlockMinutes()}-minute session."
                else "You can continue to the app now."
        ) {
            if (budget.blocked == null && budget.remaining != Long.MAX_VALUE) {
                Text("${timeLeft(budget.remaining)} left of today’s limit", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button(
                modifier = Modifier.fillMaxWidth(),
                enabled = budget.blocked == null || budget.needsPermission,
                onClick = {
                    when {
                        budget.needsPermission -> {
                            openingUsageSettings = true
                            openSettings(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                        }
                        !locked -> openTarget()
                        !focusPaired -> {
                            finishAttempt(ActivityCount.FOCUS_LEFT)
                            startActivity(Intent(this, MainActivity::class.java))
                            finishAndRemoveTask()
                        }
                        else -> scanRole(TagRole.FOCUS, "Scan Focus tag", "Hold your phone against your Focus tag.") {
                            if (canOpenWithinBudget()) {
                                store.unlock(activeTarget)
                                openTarget()
                            }
                        }
                    }
                }
            ) {
                Text(when {
                    budget.needsPermission -> "Open Usage access"
                    budget.blocked != null -> "App unavailable"
                    !locked -> "Open $name"
                    focusPaired -> "Scan Focus tag"
                    else -> "Pair a Focus tag in Tapwell"
                })
            }
            if (locked && budget.blocked == null && work.enabled && window != null) {
                val used = store.workBreakUsed(window)
                OutlinedButton(
                    onClick = { requestBreak(activeTarget, work) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !used && !working
                ) {
                    if (working) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(
                        if (used) "Work break used for today" else if (working) "Checking you’re at work…" else "Start work break",
                        modifier = Modifier.padding(start = if (working) 8.dp else 0.dp)
                    )
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            TextButton(onClick = ::leaveTarget, modifier = Modifier.fillMaxWidth()) {
                Text(if (activeTarget == SHORTS) "Leave Shorts" else "Go home")
            }
        }
        Scanner()
    }

    private fun requestBreak(activeTarget: String, work: WorkSettings) {
        withPreciseLocation {
            working = true
            error = null
            locateJob = lifecycleScope.launch {
                try {
                    val fix = locate(this@GateActivity)
                    if (target != activeTarget || activeTarget !in store.locks()) return@launch
                    error = when {
                        fix == null -> "Couldn’t get a precise location. Check location settings and try again."
                        !atWork(work, fix) -> "Tapwell couldn’t verify that you’re within the saved work area."
                        !canOpenWithinBudget() -> error
                        !store.startWorkBreak(work, System.currentTimeMillis()) -> "This work break is no longer available."
                        else -> {
                            openTarget()
                            null
                        }
                    }
                } finally {
                    working = false
                }
            }
        }
    }

    private fun canOpenWithinBudget(): Boolean {
        if (target !in store.locks()) return true
        val budget = FocusUsage.budget(this, target, store.dailyLimit(target), System.currentTimeMillis(), fresh = true)
        if (budget.blocked == null) return true
        error = budget.blocked
        return false
    }

    private fun openTarget() {
        if (!canOpenWithinBudget()) return
        val launch = packageManager.getLaunchIntentForPackage(focusPackage(target))
        if (launch == null) {
            error = "This app is unavailable."
            return
        }
        try {
            startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: android.content.ActivityNotFoundException) {
            error = "This app is unavailable."
            return
        }
        finishAttempt(ActivityCount.FOCUS_OPENED)
        finishAndRemoveTask()
    }

    private fun leaveTarget() {
        finishAttempt(ActivityCount.FOCUS_LEFT)
        if (target != SHORTS) {
            startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        finishAndRemoveTask()
    }

    companion object { const val EXTRA_TARGET = "blocked_target" }
}

@Composable
private fun FullPage(
    symbol: Symbol,
    eyebrow: String,
    title: String,
    body: String,
    content: @Composable () -> Unit
) {
    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
        Box(Modifier.safeDrawingPadding().fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                IconBadge(symbol, prominent = true)
                Text(eyebrow, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Text(title, style = MaterialTheme.typography.headlineLarge)
                Text(body, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(bottom = 10.dp))
                content()
            }
        }
    }
}
