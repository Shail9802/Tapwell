package app.tapwell

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.core.content.IntentCompat
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity

/**
 * Knows when you're driving, from a paired car's Bluetooth connection or Android's in-vehicle activity detection.
 * Each source works on its own: refusing Physical activity access leaves car Bluetooth working, and vice versa.
 * Nothing leaves the phone; Tapwell keeps only the start time of the current drive.
 */
internal object Driving {
    const val ACTIVITY = Manifest.permission.ACTIVITY_RECOGNITION
    const val BLUETOOTH = Manifest.permission.BLUETOOTH_CONNECT
    const val TRANSITIONS = "app.tapwell.DRIVING_TRANSITIONS"

    fun granted(context: Context, permission: String) =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    data class Car(val address: String, val name: String)

    /** Bluetooth devices already paired with the phone, for choosing cars. Empty without Nearby devices access. */
    @SuppressLint("MissingPermission")
    fun pairedDevices(context: Context): List<Car> {
        if (!granted(context, BLUETOOTH)) return emptyList()
        return try {
            context.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty()
                .map { Car(it.address, it.name?.takeIf(String::isNotBlank) ?: it.address) }
                .sortedBy { it.name.lowercase() }
        } catch (_: SecurityException) { emptyList() }
    }

    /** Registers or removes in-vehicle detection to match the settings. Called on save, app start, boot and update. */
    fun sync(context: Context) {
        val store = Store.get(context)
        val settings = store.drivingSettings()
        val client = ActivityRecognition.getClient(context)
        val intent = transitionsIntent(context)
        if (settings.enabled && settings.motion && granted(context, ACTIVITY)) {
            val transitions = listOf(ActivityTransition.ACTIVITY_TRANSITION_ENTER, ActivityTransition.ACTIVITY_TRANSITION_EXIT).map {
                ActivityTransition.Builder().setActivityType(DetectedActivity.IN_VEHICLE).setActivityTransition(it).build()
            }
            try {
                client.requestActivityTransitionUpdates(ActivityTransitionRequest(transitions), intent)
            } catch (_: SecurityException) { store.setMotionDriving(null) }
        } else {
            try { client.removeActivityTransitionUpdates(intent) } catch (_: SecurityException) { }
            store.setMotionDriving(null)
        }
    }

    // Play services adds the detected transitions to this explicit intent, so it must be mutable.
    private fun transitionsIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, DrivingReceiver::class.java).setAction(TRANSITIONS),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
    )

    internal fun handle(context: Context, intent: Intent) {
        val store = Store.get(context)
        val now = System.currentTimeMillis()
        val before = store.drivingSince(now)
        when (intent.action) {
            TRANSITIONS -> {
                val result = ActivityTransitionResult.extractResult(intent) ?: return
                val event = result.transitionEvents.lastOrNull { it.activityType == DetectedActivity.IN_VEHICLE } ?: return
                if (event.transitionType == ActivityTransition.ACTIVITY_TRANSITION_ENTER) {
                    val ago = (SystemClock.elapsedRealtimeNanos() - event.elapsedRealTimeNanos) / 1_000_000
                    store.setMotionDriving(now - ago.coerceIn(0, 10 * MINUTE))
                } else store.setMotionDriving(null)
            }
            BluetoothDevice.ACTION_ACL_CONNECTED, BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                val device = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
                store.setCarConnected(device.address, intent.action == BluetoothDevice.ACTION_ACL_CONNECTED, now)
            }
            else -> return
        }
        // Starting a drive holds reminders; stopping resumes anything due, once.
        if ((before == 0L) != (store.drivingSince(now) == 0L)) Reminders.reconcile(context)
    }
}

/** Activity transitions from Play services, through Tapwell's own explicit intent. Not exported. */
class DrivingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Driving.TRANSITIONS) Driving.handle(context, intent)
    }
}

/** System Bluetooth connection broadcasts. Exported for Android to deliver them; both actions are protected. */
class CarBluetoothReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == BluetoothDevice.ACTION_ACL_CONNECTED || intent.action == BluetoothDevice.ACTION_ACL_DISCONNECTED)
            Driving.handle(context, intent)
    }
}
