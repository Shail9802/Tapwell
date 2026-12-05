package app.tapwell

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.nfc.NfcAdapter
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal object NfcAutomation {
    private fun prefs(context: Context) = context.getSharedPreferences("nfc_automation", Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean = prefs(context).getBoolean("direct", false)

    fun save(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("direct", enabled).apply()
    }

    fun unavailableReason(context: Context): String? {
        if (NfcAdapter.getDefaultAdapter(context) == null) return "Not available: this phone has no NFC"
        if (Build.VERSION.SDK_INT < 36) return "Not available: needs Android 16 or later"
        val policy = context.getSystemService(DevicePolicyManager::class.java)
        val systemApp = context.applicationInfo.flags and
            (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
        if (!systemApp && !policy.isDeviceOwnerApp(context.packageName) && !policy.isProfileOwnerApp(context.packageName)) {
            return "Not available on this phone"
        }
        if (context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) {
            return "Not available: your phone’s administrator must allow it"
        }
        return null
    }

    fun enableIfNeeded(context: Context): Boolean {
        val adapter = NfcAdapter.getDefaultAdapter(context) ?: return false
        if (adapter.isEnabled) return true
        if (!enabled(context) || Build.VERSION.SDK_INT < 36 || unavailableReason(context) != null) return false
        return try {
            adapter.enable()
        } catch (_: SecurityException) {
            false
        } catch (_: UnsupportedOperationException) {
            false
        }
    }
}

@Composable
internal fun NfcAutomationDialog(activity: MainActivity, dismiss: () -> Unit) {
    val revision = activity.permissionRevision
    val reason = remember(revision) { NfcAutomation.unavailableReason(activity) }
    var enabled by remember { mutableStateOf(NfcAutomation.enabled(activity)) }
    var result by remember { mutableStateOf<String?>(null) }
    val routines = remember {
        activity.packageManager.getLaunchIntentForPackage("com.samsung.android.app.routines")
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("NFC automation") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Tapwell can’t switch NFC on by itself on most phones. A Samsung routine can do it for you.",
                    style = MaterialTheme.typography.bodyMedium)
                GroupLabel("Samsung routine")
                Text("In Modes and Routines, add a routine:\n" +
                    "1. If: Notification received → Tapwell\n" +
                    "2. Then: NFC → On\n" +
                    "Add App opened → Tapwell too, for scans you start in the app. Options vary by One UI version.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                ActionList {
                    ActionRow(if (routines != null) "Open Modes and Routines" else "Open Android settings", "Create the routine there") {
                        activity.openSettings(routines ?: Intent(Settings.ACTION_SETTINGS))
                    }
                    ActionRow("Tapwell notifications", "The routine needs them turned on", onClick = activity::requestNotifications)
                }
                GroupLabel("Direct control")
                SwitchRow("Turn NFC on automatically", enabled,
                    detail = reason ?: "When an NFC reminder arrives or a scanner opens",
                    enabled = reason == null || enabled) {
                    enabled = it
                    NfcAutomation.save(activity, it)
                    result = null
                }
                if (reason != null) Text("Only system apps and company-managed phones get this. Use the Samsung routine instead.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (enabled && reason == null) {
                    ActionRow("Try turning NFC on") {
                        result = if (NfcAutomation.enableIfNeeded(activity)) "NFC is on or starting."
                            else "Android could not turn NFC on. Open NFC settings to enable it."
                    }
                }
                result?.let { Text(it) }
                ActionRow("NFC settings", "Turn NFC on yourself") { activity.openSettings(Intent(Settings.ACTION_NFC_SETTINGS)) }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("Done") } }
    )
}
