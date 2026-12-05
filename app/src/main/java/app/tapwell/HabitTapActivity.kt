package app.tapwell

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/** Confirms an early or manual log, with a scanned tag when the habit requires one. */
class HabitTapActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = Store.get(this)
        val habit = intent.getStringExtra("habit")?.let(store::habit)
        val manualTracking = intent.getBooleanExtra("manual_tracking", false)
        val tag = ScannedTag(intent.getStringExtra("uid"), intent.getStringExtra("code")).takeIf { it.identity != null }
        if (habit == null || !validRequest() || !store.canConfirmHabitLog(habit, tag, manualTracking = manualTracking)) {
            finish()
            return
        }
        val settings = store.habitSettings(habit)
        val title = when (habit) {
            Habit.WATER -> "Log a drink?"
            Habit.STAND -> "Log a stand break?"
            else -> "Mark ${habit.title} done?"
        }
        val detail = when {
            !settings.enabled && habit == Habit.WATER -> "Add ${waterAmount(this, settings.servingMl)} to today’s total with reminders off."
            !settings.enabled -> "This logs it now. Its reminders stay off."
            habit != Habit.WATER -> "This logs it now and restarts its reminder timer."
            store.habitState(habit).loggedMl + settings.servingMl >= settings.goalMl -> "Add ${waterAmount(this, settings.servingMl)} to today’s total."
            else -> "Add ${waterAmount(this, settings.servingMl)} and restart your water reminder timer."
        }
        setContent {
            TapTheme {
                var celebrating by remember { mutableStateOf(false) }
                if (celebrating) {
                    Celebration(this, store, onDone = ::finish)
                    return@TapTheme
                }
                AlertDialog(
                    onDismissRequest = ::finish,
                    title = { Text(title) },
                    text = { Text(detail) },
                    confirmButton = {
                        TextButton(onClick = {
                            if (isFinishing) return@TextButton
                            if (validRequest() && store.logHabit(
                                    habit, tag, confirmedOutsideReminder = true, manualTracking = manualTracking,
                                    source = if (tag != null) HabitLogSource.NFC else HabitLogSource.APP
                                )) {
                                Reminders.reconcile(this)
                                Toast.makeText(this, (if (habit == Habit.WATER) "Drink logged" else "${habit.title} logged") +
                                    streakNotice(store, habit), Toast.LENGTH_SHORT).show()
                                // A goal reached or badge earned is celebrated here before the prompt closes.
                                if (store.progress().hasCelebration(localDay(System.currentTimeMillis(), java.time.ZoneId.systemDefault()))) {
                                    celebrating = true
                                    return@TextButton
                                }
                            } else {
                                Toast.makeText(this, "This request can no longer log the habit.", Toast.LENGTH_SHORT).show()
                            }
                            finish()
                        }) { Text(when (habit) { Habit.WATER -> "Log drink"; Habit.STAND -> "Log break"; else -> "Mark done" }) }
                    },
                    dismissButton = { TextButton(onClick = ::finish) { Text("Cancel") } }
                )
            }
        }
    }

    private fun validRequest(): Boolean =
        SystemClock.elapsedRealtime() - intent.getLongExtra("scanned_at", -MINUTE) in 0 until MINUTE

    companion object {
        internal fun prompt(context: Context, habit: Habit, tag: ScannedTag?, manualTracking: Boolean = false) {
            context.startActivity(Intent(context, HabitTapActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("habit", habit.id)
                .putExtra("manual_tracking", manualTracking)
                .putExtra("uid", tag?.uid)
                .putExtra("code", tag?.code)
                .putExtra("scanned_at", SystemClock.elapsedRealtime()))
        }
    }
}
