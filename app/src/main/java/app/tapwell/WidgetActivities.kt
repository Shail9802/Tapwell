package app.tapwell

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class HabitWidgetConfiguration : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(Activity.RESULT_CANCELED)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val manager = AppWidgetManager.getInstance(this)
        if (manager.getAppWidgetInfo(id)?.provider?.className != HabitWidgetProvider::class.java.name) {
            finish()
            return
        }
        val habits = Store.get(this).habits()
        val settings = HabitWidgetSettings(this)
        val available = habits.map { it.id }.toSet()
        val initial = settings.selected(id)?.filter { it in available } ?: habits.map { it.id }
        setContent {
            TapTheme {
                var selected by rememberSaveable { mutableStateOf(ArrayList(initial)) }
                var saving by remember { mutableStateOf(false) }
                var preview by remember { mutableStateOf(false) }
                Surface {
                    Column(
                        Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Text("Choose widget habits", style = MaterialTheme.typography.headlineSmall)
                        Text("NFC habits log after a paired scan. Direct scans ask for confirmation.", style = MaterialTheme.typography.bodyMedium)
                        Text("Tracking works with reminders off.", style = MaterialTheme.typography.bodyMedium)
                        ActionRow("Preview water motion", "See the widget animate. Nothing is logged.") { preview = true }
                        LazyColumn(Modifier.weight(1f)) {
                            items(habits, key = { it.id }) { habit ->
                                val checked = habit.id in selected
                                val needsNfc = Store.get(this@HabitWidgetConfiguration).habitSettings(habit).needsNfc
                                Row(
                                    Modifier.toggleable(checked, role = Role.Checkbox) {
                                        selected = ArrayList(if (checked) selected - habit.id else selected + habit.id)
                                    }.padding(vertical = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Checkbox(checked, onCheckedChange = null)
                                    Column {
                                        Text(habit.title, style = MaterialTheme.typography.titleMedium)
                                        Text(if (needsNfc) "Scan a paired tag to log" else "Tap to log")
                                    }
                                }
                            }
                        }
                        Button(
                            enabled = selected.isNotEmpty() && !saving,
                            onClick = {
                                saving = true
                                settings.save(id, selected, manager.getAppWidgetOptions(id))
                                lifecycleScope.launch {
                                    TapwellWidgets.updateAll(this@HabitWidgetConfiguration)
                                    setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
                                    finish()
                                }
                            }
                        ) { Text("Save widget") }
                        TextButton(onClick = ::finish) { Text("Cancel") }
                        if (preview) AlertDialog(onDismissRequest = { preview = false }, title = { Text("Water widget preview") }, text = {
                            androidx.compose.ui.viewinterop.AndroidView(modifier = Modifier.fillMaxWidth().height(160.dp), factory = { context ->
                                android.widget.FrameLayout(context).apply {
                                    val tile = TapwellWidgets.waterMotionPreview(context).apply(context, this)
                                    addView(tile, android.widget.FrameLayout.LayoutParams(-1, (160 * context.resources.displayMetrics.density).toInt()))
                                }
                            })
                        }, confirmButton = { TextButton(onClick = { preview = false }) { Text("Done") } })
                    }
                }
            }
        }
    }
}

internal class WidgetHabitActivity : TapActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val habitId = intent.getStringExtra("habit")
        val manager = AppWidgetManager.getInstance(this)
        if (manager.getAppWidgetInfo(id)?.provider?.className != HabitWidgetProvider::class.java.name ||
            habitId !in HabitWidgetSettings(this).selected(id).orEmpty()) {
            finish()
            return
        }
        val habit = habitId?.let(store::habit)
        if (habit == null) {
            notice("This habit was removed. Edit the widget to choose another.")
            finish()
            return
        }
        // Open the habit in the app, with today's log in view, and start the scan there.
        WidgetHandoff.offer(habit.id)
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        finish()
    }
}
