package app.tapwell

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings

/** Which blocking method is chosen, whether each one works on this phone, and which one runs. */
internal object FocusBlocking {
    fun chosen(context: Context): FocusBlocker = Store.get(context).focusBlocker()

    /** Whether [blocker] can work right now: its permissions are in place. */
    fun ready(context: Context, blocker: FocusBlocker): Boolean = when (blocker) {
        FocusBlocker.ACCESSIBILITY -> FocusService.enabled(context)
        // Tapwell switches its own service on, and an Accessibility service may open the gate from the background.
        FocusBlocker.ON_DEMAND -> secureSettingsGranted(context) && FocusUsage.allowed(context)
        FocusBlocker.USAGE -> FocusUsage.allowed(context) && Settings.canDrawOverlays(context)
    }

    /** The method blocking apps now: the chosen one, or Usage access while the chosen one doesn't work. */
    fun running(context: Context): FocusBlocker? {
        val chosen = chosen(context)
        return runningBlocker(chosen, ready(context, chosen),
            if (chosen == FocusBlocker.USAGE) ready(context, chosen) else ready(context, FocusBlocker.USAGE))
    }

    /** Saves [blocker] and puts the phone in step: one blocker runs, and the Accessibility service follows the choice. */
    fun choose(context: Context, blocker: FocusBlocker) {
        Store.get(context).saveFocusBlocker(blocker)
        // With the one-time grant Tapwell can switch its own service; without it, the user does that in Settings.
        setServiceEnabled(context, blocker == FocusBlocker.ACCESSIBILITY)
        FocusWatcher.sync(context)
    }

    /** The one-time grant for the on-demand method: `adb shell pm grant app.tapwell android.permission.WRITE_SECURE_SETTINGS`. */
    fun secureSettingsGranted(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /** Turns Tapwell's Accessibility service on or off, leaving other apps' services alone. Needs the grant. */
    fun setServiceEnabled(context: Context, enabled: Boolean) {
        if (!secureSettingsGranted(context)) return
        val resolver = context.contentResolver
        val component = ComponentName(context, FocusService::class.java)
        val forms = listOf(component.flattenToString(), component.flattenToShortString())
        val current = Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        val next = accessibilityServicesWith(current, forms, enabled)
        if (next == current.orEmpty()) return
        try {
            Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, next)
            // Some apps read this switch directly, so it goes off when no service is left.
            Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, if (next.isEmpty()) 0 else 1)
        } catch (_: SecurityException) {
            // The grant was revoked; ready() reports the on-demand method as not working and Usage access takes over.
        }
    }
}
