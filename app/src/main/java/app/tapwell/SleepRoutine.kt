package app.tapwell

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.Canvas
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

internal class SleepStore(context: Context) {
    private val prefs = context.getSharedPreferences("tapwell_sleep", Context.MODE_PRIVATE)
    fun configured() = prefs.contains("age")
    fun age() = prefs.getInt("age", 25)
    fun wake() = prefs.getInt("wake", 7 * 60)
    fun start() = prefs.getLong("start", 0)
    fun quietUntil() = prefs.getLong("quiet_until", 0)
    fun save(age: Int, wake: Int) { prefs.edit().putInt("age", age).putInt("wake", wake).apply() }
    fun nights(): List<SleepNight> = runCatching {
        val array = JSONArray(prefs.getString("nights", "[]"))
        (0 until array.length()).map { array.getJSONObject(it).let { row ->
            SleepNight(row.getLong("start"), row.getLong("end"), row.getInt("rested"))
        } }
    }.getOrDefault(emptyList())
    fun begin(now: Long, zone: ZoneId) {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        var end = today.atStartOfDay().plusMinutes(wake().toLong()).atZone(zone).toInstant().toEpochMilli()
        if (end <= now) end = today.plusDays(1).atStartOfDay().plusMinutes(wake().toLong()).atZone(zone).toInstant().toEpochMilli()
        prefs.edit().putLong("start", now).putLong("quiet_until", end).apply()
    }
    fun extend(now: Long) { prefs.edit().putLong("quiet_until", maxOf(now, quietUntil()) + 60 * MINUTE).apply() }
    fun finish(start: Long, end: Long, rested: Int) {
        require(end > start && end - start <= 24 * 60 * MINUTE && rested in 0..5)
        val array = JSONArray()
        (nights() + SleepNight(start, end, rested)).takeLast(90).forEach {
            array.put(JSONObject().put("start", it.start).put("end", it.end).put("rested", it.rested))
        }
        prefs.edit().putString("nights", array.toString()).remove("start").remove("quiet_until").apply()
    }
    /** Rates a night that ended on its own. */
    fun rate(start: Long, rested: Int) {
        require(rested in 1..5)
        val array = JSONArray()
        nights().map { if (it.start == start) it.copy(rested = rested) else it }.forEach {
            array.put(JSONObject().put("start", it.start).put("end", it.end).put("rested", it.rested))
        }
        prefs.edit().putString("nights", array.toString()).apply()
    }
    fun cancel() { prefs.edit().remove("start").remove("quiet_until").apply() }
    fun clear() { prefs.edit().clear().apply() }
}

internal fun sleepClock(minute: Int) = "%02d:%02d".format(minute / 60, minute % 60)
@Composable
internal fun SleepRoutine(activity: MainActivity, now: Long) {
    val sleep = remember { SleepStore(activity) }
    var revision by remember { mutableStateOf(0) }
    var configure by remember { mutableStateOf(false) }
    var checkIn by remember { mutableStateOf(false) }
    var clear by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf(false) }
    var options by remember { mutableStateOf(false) }
    // A Water log elsewhere in the app can end the night, so the diary also follows the store's revision.
    val storeRevision by activity.store.revision.collectAsState()
    val nights = remember(revision, storeRevision) { sleep.nights() }
    val configured = remember(revision) { sleep.configured() }
    val zone = ZoneId.systemDefault()
    val suggestion = remember(revision) { suggestSleep(sleep.age(), sleep.wake(), nights, zone) }
    val colors = MaterialTheme.colorScheme
    fun refresh() { revision++; Reminders.reconcile(activity) }
    fun clockAt(time: Long) = clockText(activity, Instant.ofEpochMilli(time).atZone(zone).let { it.hour * 60 + it.minute })

    UiSection("Tonight’s plan", action = {
        Box {
            IconButton(onClick = { options = true }) {
                Icon(androidx.compose.ui.res.painterResource(Symbol.MORE.drawable), contentDescription = "Sleep plan options")
            }
            DropdownMenu(options, { options = false }) {
                DropdownMenuItem(text = { Text("Edit plan") }, onClick = { configure = true; options = false })
                DropdownMenuItem(text = { Text("Use as quiet hours") }, onClick = {
                    activity.store.saveQuietHours(QuietHours(true, suggestion.bedtime, suggestion.wake))
                    Reminders.reconcile(activity); options = false
                    activity.notice("Quiet hours set to ${clockText(activity, suggestion.bedtime)}–${clockText(activity, suggestion.wake)}")
                })
                DropdownMenuItem(text = { Text("How this plan works") }, onClick = { details = true; options = false })
                DropdownMenuItem(text = { Text("Delete sleep data") }, onClick = { clear = true; options = false })
            }
        }
    }) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            SleepTime("Bedtime", clockText(activity, suggestion.bedtime), Modifier.weight(1f))
            SleepTime("Wake up", clockText(activity, suggestion.wake), Modifier.weight(1f))
        }
        Text("Wind down at ${clockText(activity, Math.floorMod(suggestion.bedtime - 30, 1440))} · aim for ${spanText(suggestion.duration)} in bed",
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        if (!configured) {
            Text("This starting plan assumes age 25 and a 7:00 AM wake-up. Set your own to make it fit you.",
                style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = { configure = true }) { Text("Set your wake-up time") }
        }
        if (sleep.start() == 0L) {
            ExpressiveAction(onClick = { sleep.begin(now, zone); refresh() }, modifier = Modifier.fillMaxWidth()) { Text("Start bedtime") }
            if (activity.store.hasTags(TagRole.FOCUS.slot)) ActionRow("Start with your Focus tag", "Scan it as your bedtime cue") {
                activity.scanRole(TagRole.FOCUS, "Scan your Focus tag", "Scan a paired Focus tag to start bedtime.") {
                    sleep.begin(System.currentTimeMillis(), zone); refresh()
                }
            }
            Text("Reminders stay quiet until your wake-up time. After that, your first Water log is when you woke up.",
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        } else {
            Surface(color = colors.secondaryContainer, shape = MaterialTheme.shapes.medium) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Bedtime since ${clockAt(sleep.start())}", style = MaterialTheme.typography.titleMedium)
                    Text("Reminders are quiet until ${clockAt(sleep.quietUntil())}. Your first Water log after that is " +
                        "your wake-up time, or check in below.", style = MaterialTheme.typography.bodyMedium)
                }
            }
            ExpressiveAction(onClick = { checkIn = true }, modifier = Modifier.fillMaxWidth()) { Text("I’m up · check in") }
            ActionList {
                ActionRow("Quiet 1 more hour", "Keep reminders paused a little longer") { sleep.extend(now); refresh() }
                ActionRow("Cancel bedtime", "Started by mistake? Nothing is logged.") { sleep.cancel(); refresh() }
            }
        }
    }
    // A night that ended on the first Water log asks how rested you feel, once, the same day.
    nights.lastOrNull()?.takeIf { it.rested == 0 && now - it.end < 18 * 60 * MINUTE }?.let { night ->
        UiSection("Good morning") {
            Text("Woke up at ${clockAt(night.end)}, from your first Water log · ${spanText(night.minutes)} in bed",
                style = MaterialTheme.typography.bodyMedium)
            GroupLabel("How rested do you feel?")
            ChoiceSegments((1..5).map { it to "$it" }, 0) { sleep.rate(night.start, it); refresh() }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Exhausted", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                Text("Fully rested", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
        }
    }
    UiSection("Last 7 nights") {
        val recent = nights.takeLast(7)
        if (recent.isEmpty()) {
            Text("No nights logged yet. Start bedtime tonight; your first Water log in the morning ends the night.",
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        } else {
            SleepBars(recent, zone)
            recent.reversed().forEachIndexed { index, night ->
                if (index > 0) HorizontalDivider(color = colors.outlineVariant)
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    // Named by the evening it began, so a 1 AM bedtime stays with the night before.
                    Text(nightOf(night.start, zone).format(nightDate), Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyLarge)
                    Column(horizontalAlignment = Alignment.End) {
                        Text(spanText(night.minutes), style = MaterialTheme.typography.titleSmall)
                        Text(if (night.rested == 0) "Not rated" else "Rested ${night.rested} of 5",
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
    if (details) AlertDialog(onDismissRequest = { details = false }, title = { Text("How this plan works") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (suggestion.samples < 3) "Your plan starts from a target for your age. After three well-rested nights, it learns from your own diary."
                else "Your plan uses ${suggestion.samples} well-rested nights near your wake-up time.")
            Text("When it moves your bedtime earlier, it does so by up to 15 minutes at a time, so the first night of a change may be a little short.")
            Text("This is a routine suggestion. It doesn’t measure sleep or diagnose anything.",
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
    }, confirmButton = { TextButton(onClick = { details = false }) { Text("Got it") } })
    if (configure) {
        var age by remember { mutableStateOf(sleep.age().toString()) }
        var wake by remember { mutableStateOf(sleep.wake()) }
        var pickWake by remember { mutableStateOf(false) }
        val validAge = age.toIntOrNull()?.takeIf { it in 13..100 }
        AlertDialog(onDismissRequest = { configure = false }, title = { Text("Your sleep plan") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Tapwell suggests a bedtime from your age and wake-up time, then adjusts it from nights you log.")
                OutlinedTextField(
                    age, { input -> if (input.length <= 3 && input.all(Char::isDigit)) age = input },
                    label = { Text("Age") }, singleLine = true, isError = validAge == null,
                    supportingText = { Text(if (validAge == null) "Enter an age from 13 to 100" else "Sets your starting sleep target") },
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                TimeField("Wake up", clockText(activity, wake), Modifier.fillMaxWidth()) { pickWake = true }
            }
        }, confirmButton = { TextButton(enabled = validAge != null, onClick = {
            sleep.save(validAge!!, wake); revision++; configure = false
        }) { Text("Save") } }, dismissButton = { TextButton(onClick = { configure = false }) { Text("Cancel") } })
        if (pickWake) ClockDialog("Wake-up time", wake, { pickWake = false }) { wake = it; pickWake = false }
    }
    if (checkIn) {
        var start by remember { mutableStateOf(Instant.ofEpochMilli(sleep.start()).atZone(zone).let { it.hour * 60 + it.minute }) }
        var end by remember { mutableStateOf(Instant.ofEpochMilli(now).atZone(zone).let { it.hour * 60 + it.minute }) }
        var rested by remember { mutableStateOf(3) }
        var pickTime by remember { mutableStateOf<String?>(null) }
        val endDay = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val endAt = endDay.atStartOfDay().plusMinutes(end.toLong()).atZone(zone).toInstant().toEpochMilli()
        val startAt = endDay.minusDays(if (start >= end) 1 else 0).atStartOfDay().plusMinutes(start.toLong()).atZone(zone).toInstant().toEpochMilli()
        val valid = start != end && endAt > startAt && endAt <= now
        AlertDialog(onDismissRequest = { checkIn = false }, title = { Text("Good morning") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Check the times, then say how rested you feel.")
                TimeRangeFields(clockText(activity, start), clockText(activity, end),
                    onStart = { pickTime = "start" }, onEnd = { pickTime = "end" }, startLabel = "In bed", endLabel = "Woke up")
                if (!valid) Text(if (start == end) "Bed and wake-up times need to differ." else "Wake-up time can’t be later than now.",
                    color = colors.error, style = MaterialTheme.typography.bodyMedium)
                GroupLabel("How rested do you feel?")
                ChoiceSegments((1..5).map { it to "$it" }, rested) { rested = it }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Exhausted", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                    Text("Fully rested", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                }
            }
        }, confirmButton = { TextButton(enabled = valid, onClick = {
            sleep.finish(startAt, endAt, rested); revision++; checkIn = false; Reminders.reconcile(activity)
        }) { Text("Save night") } }, dismissButton = { TextButton(onClick = { checkIn = false }) { Text("Cancel") } })
        pickTime?.let { field -> ClockDialog(if (field == "start") "Went to bed" else "Woke up", if (field == "start") start else end, { pickTime = null }) {
            if (field == "start") start = it else end = it
            pickTime = null
        } }
    }
    if (clear) AlertDialog(onDismissRequest = { clear = false }, title = { Text("Delete sleep data?") }, text = {
        Text("This removes your sleep diary, any bedtime in progress and your plan from this phone. Quiet hours in Settings stay as they are.")
    }, confirmButton = {
        TextButton(onClick = { sleep.clear(); revision++; clear = false; Reminders.reconcile(activity) }) { Text("Delete", color = colors.error) }
    }, dismissButton = { TextButton(onClick = { clear = false }) { Text("Cancel") } })
}

private val nightDate = ShortDate

@Composable
private fun SleepTime(label: String, time: String, modifier: Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // The AM/PM marker is set smaller so "11:00 PM" fits half a card on a narrow phone instead of being cut off.
        val split = time.lastIndexOf(' ').takeIf { it > 0 && time.drop(it + 1).none(Char::isDigit) }
        val text = androidx.compose.ui.text.buildAnnotatedString {
            append(if (split == null) time else time.substring(0, split))
            if (split != null) {
                pushStyle(MaterialTheme.typography.titleMedium.toSpanStyle())
                append(time.substring(split))
                pop()
            }
        }
        Text(text, style = MaterialTheme.typography.displaySmall, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
            maxLines = 1, softWrap = false)
    }
}

/** Hours in bed per night, on a 12-hour scale, with the weekday under each bar. */
@Composable
private fun SleepBars(nights: List<SleepNight>, zone: ZoneId) {
    val colors = MaterialTheme.colorScheme
    val day = remember { java.time.format.DateTimeFormatter.ofPattern("EEE") }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        nights.forEach { night ->
            val date = nightOf(night.start, zone)
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {
                contentDescription = "Night of ${date.format(nightDate)}, ${spanText(night.minutes)}, " +
                    if (night.rested == 0) "not rated" else "rested ${night.rested} of 5"
            }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.fillMaxWidth().height(96.dp), contentAlignment = Alignment.BottomCenter) {
                    Box(Modifier.fillMaxWidth(.7f).fillMaxHeight((night.minutes / 720f).coerceIn(.04f, 1f))
                        .background(colors.primary, MaterialTheme.shapes.small))
                }
                Text(date.format(day), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}
