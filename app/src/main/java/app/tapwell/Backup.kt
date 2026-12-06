package app.tapwell

import java.time.Instant
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

/**
 * Explicit, user-started backups. A backup is a typed copy of an allowlisted set of Tapwell's own preferences;
 * nothing is pushed or applied automatically. Sleep preferences are stored under a `sleep:` prefix.
 */
internal enum class BackupPart(val title: String, val detail: String) {
    TAGS("Tags", "Paired NFC and QR tags and their names"),
    SETTINGS("Settings", "Focus apps, habits, reminders, quiet hours, meal times, busy times, work break, units and sleep preferences"),
    HISTORY("History", "Habit logs, today’s progress, streaks and badges, a year of insights, logged meals, water history, activity counts and the sleep diary")
}

internal enum class RestoreMode { MERGE, REPLACE }

internal enum class ConflictChoice(val title: String) { PHONE("This phone"), BACKUP("Backup"), COMBINE("Combine") }

internal enum class ConflictKind { SETTING, TAG }

internal data class RestoreConflict(val group: String, val kind: ConflictKind, val title: String) {
    val choices get() = if (kind == ConflictKind.TAG) listOf(ConflictChoice.COMBINE, ConflictChoice.PHONE, ConflictChoice.BACKUP)
        else listOf(ConflictChoice.PHONE, ConflictChoice.BACKUP)
    val default get() = if (kind == ConflictKind.TAG) ConflictChoice.COMBINE else ConflictChoice.PHONE
}

internal data class BackupFile(val created: Long, val device: String, val appVersion: String, val values: Map<String, Any>)

/** Key → new value; null removes the key. Only backup-managed keys are ever touched. */
internal data class RestorePlan(val edits: Map<String, Any?>, val summary: List<String>)

internal const val BACKUP_FORMAT = "tapwell-backup"
internal const val MAX_BACKUP_BYTES = 8 * 1024 * 1024
internal const val SLEEP_PREFIX = "sleep:"

private const val UUID = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"
private const val HABIT = "(?:WATER|STAND|$UUID)"
private val tagKey = Regex("tag_(?:FOCUS|WATER|STAND)(?:_list)?|${UUID}_tag(?:_list)?")
private val historyKey = Regex("habit_logs|habit_progress|habit_days|meal_log|water_events|activity_\\d{4}-\\d{2}-\\d{2}|${HABIT}_(?:day|logged|due)|sleep:nights")
private val settingKey = Regex(
    "locks|unlock_minutes|wallpaper_colors|reminder_chime|custom_habits|" +
        "work_(?:enabled|days|start|end|minutes|radius|latitude|longitude)|quiet_hours_(?:enabled|start|end)|" +
        "snooze_[A-Z]{1,20}_(?:enabled|start|end|off_start|off_end)|meal_(?:prompts|water_wait|extend|dismissed)|busy_pauses|units_(?:country|system)|clock_format|daily_limit_[A-Za-z0-9._-]{1,250}|" +
        "${HABIT}_(?:enabled|minutes|goal|serving|needs_nfc|repeats|retry_minutes|interval_seconds|repeat_seconds)|" +
        "${UUID}_title|sleep:(?:age|wake)"
)

internal fun backupPart(key: String): BackupPart? = when {
    tagKey.matches(key) -> BackupPart.TAGS
    historyKey.matches(key) -> BackupPart.HISTORY
    settingKey.matches(key) -> BackupPart.SETTINGS
    else -> null
}

/** Only allowlisted keys are copied: identity, sync state, active unlocks and removal timers never are. */
internal fun backupValues(main: Map<String, *>, sleep: Map<String, *>): Map<String, Any> = buildMap {
    for ((key, value) in main) if (value != null && backupPart(key) != null) put(key, normalize(value))
    for ((key, value) in sleep) if (value != null && backupPart(SLEEP_PREFIX + key) != null) put(SLEEP_PREFIX + key, normalize(value))
}

private fun normalize(value: Any): Any = if (value is Set<*>) value.filterIsInstance<String>().toSet() else value

// ---------- Encoding ----------

internal fun encodeBackup(file: BackupFile): String = JSONObject()
    .put("format", BACKUP_FORMAT).put("version", 1)
    .put("created", file.created).put("device", file.device).put("app", file.appVersion)
    .put("values", JSONObject().apply {
        for ((key, value) in file.values.toSortedMap()) {
            val (type, encoded) = when (value) {
                is Boolean -> "boolean" to value
                is Int -> "int" to value
                is Long -> "long" to value
                is Float -> "float" to value.toDouble()
                is String -> "string" to value
                is Set<*> -> "set" to JSONArray(value.filterIsInstance<String>().sorted())
                else -> continue
            }
            put(key, JSONObject().put("type", type).put("value", encoded))
        }
    }).toString(1)

/** Rejects unknown formats, keys outside the allowlist, wrong types and out-of-range values. */
internal fun decodeBackup(text: String): BackupFile {
    require(text.length <= MAX_BACKUP_BYTES) { "This backup is too large." }
    val json = JSONObject(text)
    require(json.optString("format") == BACKUP_FORMAT) { "This isn’t a Tapwell backup." }
    require(json.optInt("version") == 1) { "This backup needs a newer version of Tapwell." }
    val raw = json.getJSONObject("values")
    val values = buildMap {
        for (key in raw.keys()) {
            if (backupPart(key) == null) continue // Tolerate keys from future versions; never apply them.
            val entry = raw.getJSONObject(key)
            val value: Any = when (entry.getString("type")) {
                "boolean" -> entry.getBoolean("value")
                "int" -> entry.getInt("value")
                "long" -> entry.getLong("value")
                "float" -> entry.getDouble("value").toFloat()
                "string" -> entry.getString("value")
                "set" -> entry.getJSONArray("value").let { array -> (0 until array.length()).map(array::getString).toSet() }
                else -> throw IllegalArgumentException("Unknown value type")
            }
            validate(key, value)
            put(key, value)
        }
    }
    return BackupFile(json.getLong("created"), json.optString("device").take(80), json.optString("app").take(20), values)
}

private fun validate(key: String, value: Any) {
    fun ints(range: IntRange) = require(value is Int && value in range) { "Invalid value for $key" }
    when {
        key == "locks" || key == "custom_habits" -> require(value is Set<*> && value.size <= 5000 &&
            value.all { it is String && it.length in 1..250 } && (key == "locks" || value.all { Regex(UUID).matches(it as String) }))
        key.startsWith("daily_limit_") -> ints(1..1440)
        key.endsWith("_enabled") || key.endsWith("_needs_nfc") || key.endsWith("_repeats") ||
            key == "wallpaper_colors" || key == "reminder_chime" -> require(value is Boolean)
        key.endsWith("_due") -> require(value is Long && value >= 0)
        key.endsWith("_day") -> require(value is String && runCatching { java.time.LocalDate.parse(value) }.isSuccess)
        key == "work_latitude" || key == "work_longitude" -> {
            val limit = if (key == "work_latitude") 90.0 else 180.0
            require(value is String && (value.toDoubleOrNull() ?: Double.NaN) in -limit..limit)
        }
        key.endsWith("_title") -> require(value is String && value.isNotBlank() && value.length <= 60)
        key.endsWith("_list") -> require(value is String && decodeTagList(value) != null) { "Invalid tag list" }
        tagKey.matches(key) -> require(value is String && value.length in 1..256)
        key.startsWith("units_") || key == "clock_format" -> require(value is String && value.length <= 40)
        key == "habit_logs" -> require(value is String && runCatching { JSONArray(value) }.isSuccess)
        key == "meal_log" -> require(value is String && runCatching { decodeMealLog(value) }.isSuccess) { "Invalid meal log" }
        key == "busy_pauses" -> require(value is String && runCatching { decodeBusyPauses(value) }.isSuccess) { "Invalid busy times" }
        key == "meal_prompts" -> require(value is Boolean)
        key == "meal_water_wait" -> ints(0..120)
        key == "meal_extend" -> ints(1..60)
        key == "meal_dismissed" -> require(value is Set<*> && value.size <= 200 && value.all { it is String && it.length <= 40 })
        key == "habit_days" -> require(value is String && runCatching { decodeHabitDays(value) }.isSuccess) { "Invalid insights record" }
        key == "habit_progress" -> require(value is String && runCatching { decodeProgress(value) }.isSuccess) { "Invalid streak record" }
        key == "water_events" -> require(value is String && runCatching { decodeWaterEvents(value) }.isSuccess)
        key.startsWith("activity_") -> require(value is String && runCatching { JSONObject(value) }.isSuccess)
        key == "sleep:nights" -> require(value is String && decodeNights(value) != null)
        key == "sleep:age" -> ints(1..120)
        key == "sleep:wake" -> ints(0..1439)
        key == "unlock_minutes" || key == "work_minutes" -> ints(1..120)
        key == "work_days" -> ints(0..127)
        key == "work_radius" -> ints(100..5000)
        key.endsWith("_start") || key.endsWith("_end") -> ints(0..1439)
        key.endsWith("_logged") -> ints(0..1_000_000)
        key.endsWith("_seconds") -> ints(1..604800)
        key.endsWith("_retry_minutes") -> ints(1..1440)
        key.endsWith("_goal") -> ints(1..20000)
        key.endsWith("_serving") -> ints(1..10000)
        else -> ints(1..10080)
    }
}

internal fun decodeTagList(encoded: String): Map<String, String>? = runCatching {
    val json = JSONObject(encoded)
    json.keys().asSequence().associateWith { id ->
        require(id.length in 1..256)
        json.getString(id).also { require(it.length <= 100) }
    }
}.getOrNull()

private fun decodeNights(encoded: String): List<JSONObject>? = runCatching {
    val array = JSONArray(encoded)
    require(array.length() <= 1000)
    (0 until array.length()).map { array.getJSONObject(it).also { night ->
        require(night.getLong("end") > night.getLong("start") && night.getInt("rested") in 0..5)
    } }
}.getOrNull()

// ---------- Describing a backup ----------

internal data class BackupSummary(
    val parts: Set<BackupPart>, val tags: Int, val habits: Int, val logEntries: Int, val waterEvents: Int,
    val todayProgress: Boolean, val focusApps: Int
)

internal fun summarizeBackup(values: Map<String, Any>, today: String): BackupSummary = BackupSummary(
    parts = values.keys.mapNotNull(::backupPart).toSet(),
    tags = tagSlots(values).sumOf { slotTags(values, it).size },
    habits = 2 + ((values["custom_habits"] as? Set<*>)?.size ?: 0),
    logEntries = (values["habit_logs"] as? String)?.let { decodeHabitLogs(it).size } ?: 0,
    waterEvents = (values["water_events"] as? String)?.let { runCatching { decodeWaterEvents(it).size }.getOrDefault(0) } ?: 0,
    todayProgress = values.any { (key, value) -> key.endsWith("_day") && value == today },
    focusApps = (values["locks"] as? Set<*>)?.size ?: 0
)

// ---------- Conflicts ----------

/** Settings are compared per group so one choice covers related keys, such as all of a habit's options. */
internal fun settingGroup(key: String): String = when {
    key == "locks" -> "locks"
    key == "unlock_minutes" -> "unlock"
    key == "wallpaper_colors" -> "appearance"
    key == "reminder_chime" -> "sound"
    key.startsWith("work_") -> "work"
    key.startsWith("quiet_hours_") -> "quiet"
    key.startsWith("snooze_") || key.startsWith("meal_") -> "meals"
    key == "busy_pauses" -> "busy"
    key.startsWith("units_") || key == "clock_format" -> "region"
    key.startsWith("daily_limit_") -> "limits"
    key.startsWith(SLEEP_PREFIX) -> "sleep"
    key == "custom_habits" -> "custom_habits"
    else -> "habit:" + key.substringBefore('_')
}

internal fun groupTitle(group: String, phone: Map<String, Any>, backup: Map<String, Any>): String = when (group) {
    "locks" -> "Focus apps"
    "unlock" -> "NFC unlock duration"
    "appearance" -> "Appearance"
    "sound" -> "Reminder sound"
    "work" -> "Work break"
    "quiet" -> "Quiet hours"
    "meals" -> "Meal times"
    "busy" -> "Busy times"
    "region" -> "Region, units and clock"
    "limits" -> "Daily app limits"
    "sleep" -> "Sleep preferences"
    "focus" -> "Focus tags"
    else -> {
        val id = group.removePrefix("habit:").removePrefix("tags:")
        val name = when (id) {
            "WATER" -> "Water"
            "STAND" -> "Stand"
            else -> (phone["${id}_title"] ?: backup["${id}_title"]) as? String ?: "Custom habit"
        }
        if (group.startsWith("tags:")) "$name tags" else name
    }
}

private fun settingGroups(values: Map<String, Any>): Map<String, Map<String, Any>> =
    values.filterKeys { backupPart(it) == BackupPart.SETTINGS && it != "custom_habits" }
        .entries.groupBy({ settingGroup(it.key) }, { it.key to it.value }).mapValues { it.value.toMap() }

/** A tag slot: "focus", "WATER", "STAND" or a custom habit id. */
private fun tagSlots(values: Map<String, Any>): Set<String> = values.keys.filter { backupPart(it) == BackupPart.TAGS }
    .map { key -> if (key.startsWith("tag_")) key.removePrefix("tag_").removeSuffix("_list").let { if (it == "FOCUS") "focus" else it }
        else key.substringBefore("_tag") }.toSet()

private fun slotKey(slot: String) = when (slot) {
    "focus" -> "tag_FOCUS"
    "WATER", "STAND" -> "tag_$slot"
    else -> "${slot}_tag"
}

/** Paired tags of a slot, reading the older single-tag key the same way Store does. */
internal fun slotTags(values: Map<String, Any>, slot: String): Map<String, String> {
    val key = slotKey(slot)
    (values["${key}_list"] as? String)?.let { return decodeTagList(it).orEmpty() }
    return (values[key] as? String)?.let { mapOf(it to "Original tag") }.orEmpty()
}

internal fun restoreConflicts(phone: Map<String, Any>, backup: Map<String, Any>, parts: Set<BackupPart>): List<RestoreConflict> = buildList {
    if (BackupPart.SETTINGS in parts) {
        val mine = settingGroups(phone)
        val theirs = settingGroups(backup)
        for (group in (mine.keys intersect theirs.keys).sorted()) {
            // Focus apps are only ever added by a restore, so they never conflict.
            if (group != "locks" && mine[group] != theirs[group]) {
                add(RestoreConflict(group, ConflictKind.SETTING, groupTitle(group, phone, backup)))
            }
        }
    }
    if (BackupPart.TAGS in parts) {
        for (slot in (tagSlots(phone) intersect tagSlots(backup)).sorted()) {
            val mine = slotTags(phone, slot)
            val theirs = slotTags(backup, slot)
            if (mine.isNotEmpty() && theirs.isNotEmpty() && mine != theirs) {
                val group = if (slot == "focus") "focus" else "tags:$slot"
                add(RestoreConflict(group, ConflictKind.TAG, groupTitle(group, phone, backup)))
            }
        }
    }
}

// ---------- Planning a restore ----------

internal fun planRestore(
    phone: Map<String, Any>, backup: Map<String, Any>, parts: Set<BackupPart>, mode: RestoreMode,
    choices: Map<String, ConflictChoice>, now: Long, zone: ZoneId
): RestorePlan {
    val edits = linkedMapOf<String, Any?>()
    val summary = mutableListOf<String>()
    val result = phone.toMutableMap()
    fun set(key: String, value: Any?) {
        if (result[key] == value) return
        edits[key] = value
        if (value == null) result.remove(key) else result[key] = value
    }
    val merge = mode == RestoreMode.MERGE
    fun choice(group: String, kind: ConflictKind) =
        if (!merge) ConflictChoice.BACKUP else choices[group] ?: RestoreConflict(group, kind, "").default

    if (BackupPart.SETTINGS in parts) {
        val mine = settingGroups(phone)
        val theirs = settingGroups(backup)
        var changed = 0
        for (group in (mine.keys + theirs.keys).sorted()) {
            val local = mine[group].orEmpty()
            val incoming = theirs[group]
            if (group == "locks") {
                @Suppress("UNCHECKED_CAST")
                val locks = (local["locks"] as? Set<String>).orEmpty() + (incoming?.get("locks") as? Set<String>).orEmpty()
                if (incoming != null) {
                    val added = locks.size - (local["locks"] as? Set<*>).orEmpty().size
                    set("locks", locks)
                    if (added > 0) summary += "Added $added Focus ${if (added == 1) "app" else "apps"}"
                }
                continue
            }
            val target = when {
                incoming == null -> if (merge) local else emptyMap() // Replace removes settings the backup doesn't have.
                local.isEmpty() -> incoming
                local == incoming -> local
                choice(group, ConflictKind.SETTING) == ConflictChoice.BACKUP -> incoming
                else -> local
            }
            if (target == local) continue
            changed++
            for (key in local.keys - target.keys) set(key, null)
            for ((key, value) in target) set(key, value)
        }
        // Custom habits exist when their title does.
        val custom = result.keys.filter { it.endsWith("_title") }.map { it.removeSuffix("_title") }.toSet()
        if (custom != (phone["custom_habits"] as? Set<*>).orEmpty()) {
            set("custom_habits", custom)
            val removed = (phone["custom_habits"] as? Set<*>).orEmpty().filterIsInstance<String>() - custom
            for (id in removed) listOf("day", "logged", "due").forEach { set("${id}_$it", null) }
        }
        if (changed > 0) summary += "Updated $changed ${if (changed == 1) "setting group" else "setting groups"}"
    }

    if (BackupPart.TAGS in parts) {
        val habits = setOf("focus", "WATER", "STAND") + (result["custom_habits"] as? Set<*>).orEmpty().filterIsInstance<String>()
        var skipped = 0
        for (slot in tagSlots(backup).sorted()) {
            if (slot !in habits) { skipped++; continue }
            val mine = slotTags(result, slot)
            val theirs = slotTags(backup, slot)
            val group = if (slot == "focus") "focus" else "tags:$slot"
            // A tag can belong to only one task, so incoming tags already used elsewhere are dropped.
            val elsewhere = (habits - slot).flatMap { slotTags(result, it).keys }.toSet()
            val usable = theirs.filterKeys { it !in elsewhere }
            val target = when {
                mine.isEmpty() -> usable
                mine == theirs -> mine
                else -> when (choice(group, ConflictKind.TAG)) {
                    ConflictChoice.COMBINE -> usable + mine
                    ConflictChoice.BACKUP -> usable.ifEmpty { mine }
                    ConflictChoice.PHONE -> mine
                }
            }
            if (target == mine) continue
            val key = slotKey(slot)
            set(key, null)
            set("${key}_list", JSONObject(target).toString())
            val name = groupTitle(group, result, backup)
            summary += "$name: ${target.size} paired"
        }
        if (skipped > 0) summary += "Skipped tags for $skipped ${if (skipped == 1) "habit" else "habits"} not on this phone"
    }

    if (BackupPart.HISTORY in parts) {
        // Log entries this restore adds; the day counters below are raised to cover them.
        var addedLogs = emptyList<HabitLogEntry>()
        // Habit logs and water history combine by entry id; this phone's copy wins on a shared id.
        (backup["habit_logs"] as? String)?.let { encoded ->
            val local = decodeHabitLogs(phone["habit_logs"] as? String ?: "[]")
            val incoming = decodeHabitLogs(encoded)
            val combined = if (merge) local + incoming.filter { entry -> local.none { it.id == entry.id } } else incoming
            val kept = retainHabitLogs(combined, now)
            addedLogs = kept.filter { entry -> local.none { it.id == entry.id } }
            val added = addedLogs.size
            if (kept.toSet() != local.toSet()) set("habit_logs", encodeHabitLogs(kept))
            if (added > 0) summary += "Added $added habit log ${if (added == 1) "entry" else "entries"}"
        }
        // Meals combine by entry id; this phone's copy wins on a shared id.
        (backup["meal_log"] as? String)?.let { encoded ->
            val local = runCatching { decodeMealLog(phone["meal_log"] as? String ?: "[]") }.getOrDefault(emptyList())
            val incoming = decodeMealLog(encoded)
            val kept = retainMeals(if (merge) mergeMealLogs(local, incoming) else incoming, now)
            val added = kept.count { entry -> local.none { it.id == entry.id } }
            if (kept.toSet() != local.toSet()) set("meal_log", encodeMealLog(kept))
            if (added > 0) summary += "Added $added logged ${if (added == 1) "meal" else "meals"}"
        }
        // Insights summaries: for a day both copies have, the one with more logs wins.
        (backup["habit_days"] as? String)?.let { encoded ->
            val incoming = decodeHabitDays(encoded)
            val saved = (phone["habit_days"] as? String)?.let { runCatching { decodeHabitDays(it) }.getOrNull() }
            val local = saved ?: habitDaysFromLogs(decodeHabitLogs(phone["habit_logs"] as? String ?: "[]"),
                phone["WATER_goal"] as? Int ?: 1000, Instant.ofEpochMilli(now).atZone(zone).toLocalDate(), zone)
            val target = if (merge) mergeHabitDays(local, incoming) else incoming
            val before = saved?.let(::encodeHabitDays)
            if (encodeHabitDays(target) != before) {
                set("habit_days", encodeHabitDays(target))
                val added = target.values.sumOf { it.size } - local.values.sumOf { it.size }
                if (added > 0) summary += "Added $added ${if (added == 1) "day" else "days"} of insights history"
            }
        }
        // Streaks and badges: totals and bests take the larger value, badges are kept, the later streak wins.
        (backup["habit_progress"] as? String)?.let { encoded ->
            val incoming = decodeProgress(encoded).celebrated()
            val saved = (phone["habit_progress"] as? String)?.let { runCatching { decodeProgress(it) }.getOrNull() }
            // A phone that hasn't opened its streaks yet still has its own logs to count.
            val local = saved ?: progressFromLogs(decodeHabitLogs(phone["habit_logs"] as? String ?: "[]"),
                phone["WATER_goal"] as? Int ?: 1000, now, zone).takeIf { it.habits.isNotEmpty() }
            val target = if (merge && local != null) mergeProgress(local, incoming) else incoming
            if (saved == null || encodeProgress(target) != encodeProgress(saved)) {
                set("habit_progress", encodeProgress(target))
                val gained = target.badges.size - (local?.badges?.size ?: 0)
                summary += if (gained > 0) "Restored streaks and $gained ${if (gained == 1) "badge" else "badges"}" else "Updated streaks"
            }
        }
        (backup["water_events"] as? String)?.let { encoded ->
            val local = runCatching { decodeWaterEvents(phone["water_events"] as? String ?: "[]") }.getOrDefault(emptyList())
            // Restored drinks are history: they are never queued for another health export.
            val incoming = decodeWaterEvents(encoded).map { if (it.pending) it.copy(pending = false) else it }
            val base = if (merge) local else local.filter { it.pending }
            val combined = (base + incoming.filter { event -> base.none { it.id == event.id } }).sortedBy { it.time }
            val kept = retainWaterEvents(combined, now)
            if (kept.toSet() != local.toSet()) set("water_events", encodeWaterEvents(kept))
            val added = kept.count { event -> local.none { it.id == event.id } }
            if (added > 0) summary += "Added $added water history ${if (added == 1) "drink" else "drinks"}"
        }
        val activityKeys = backup.keys.filter { it.startsWith("activity_") }
        if (!merge) phone.keys.filter { it.startsWith("activity_") && it !in backup }.forEach { set(it, null) }
        var changedDays = 0
        for (key in activityKeys) {
            val incoming = backup[key] as String
            val target = if (merge) maxCounts(phone[key] as? String, incoming) else incoming
            val before = (phone[key] as? String)?.let { runCatching { JSONObject(it).toString() }.getOrNull() }
            if (before == runCatching { JSONObject(target).toString() }.getOrNull()) continue
            set(key, target)
            changedDays++
        }
        if (changedDays > 0) summary += "Updated activity counts for $changedDays ${if (changedDays == 1) "day" else "days"}"
        // Today's progress only means something on the same day; counts are never added together.
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toString()
        for (dayKey in backup.keys.filter { it.endsWith("_day") && backup[it] == today }) {
            val id = dayKey.removeSuffix("_day")
            if (id != "WATER" && id != "STAND" && "${id}_title" !in result) continue
            val theirs = backup["${id}_logged"] as? Int ?: 0
            val mine = if (phone[dayKey] == today) phone["${id}_logged"] as? Int ?: 0 else -1
            if (merge && mine >= theirs) continue
            val before = edits.size
            set(dayKey, today)
            set("${id}_logged", theirs)
            set("${id}_due", backup["${id}_due"])
            if (edits.size > before) summary += "Restored today’s ${groupTitle("habit:$id", result, backup)} progress"
        }
        if (addedLogs.isNotEmpty()) reconcileCountsWithLogs(result, addedLogs, today, zone, ::set)
        (backup["sleep:nights"] as? String)?.let { encoded ->
            val local = (phone["sleep:nights"] as? String)?.let(::decodeNights).orEmpty()
            val incoming = decodeNights(encoded).orEmpty()
            val all = (if (merge) local + incoming else incoming).distinctBy { it.getLong("start") }
                .sortedBy { it.getLong("start") }.takeLast(90)
            val encodedAll = JSONArray(all).toString()
            if (all.size != local.size || encodedAll != (phone["sleep:nights"] as? String)) set("sleep:nights", encodedAll)
        }
    }
    if (summary.isEmpty()) summary += "Nothing needed to change."
    return RestorePlan(edits, summary)
}

/**
 * A merge keeps both copies' log entries but takes the larger of two day counters, so a day logged partly on each
 * copy could show every drink in its log while the counters show one side. For each habit and day that gained
 * entries, raise the day's counters to at least what its logs hold: today's Water total, and the Activity counts
 * for logged, early and tag-scan entries. Counters are only ever raised, never lowered or added twice.
 */
internal fun reconcileCountsWithLogs(
    result: Map<String, Any>, added: List<HabitLogEntry>, today: String, zone: ZoneId, set: (String, Any?) -> Unit
) {
    val logs = decodeHabitLogs(result["habit_logs"] as? String ?: "[]")
    val touched = added.map { it.habitId to it.localDate(zone).toString() }.toSet()
    for ((habitId, day) in touched) {
        val dayLogs = logs.filter { it.habitId == habitId && it.localDate(zone).toString() == day }
        val key = "activity_$day"
        val counts = (result[key] as? String)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
        val habit = counts.optJSONObject(habitId) ?: JSONObject()
        var changed = false
        fun atLeast(count: ActivityCount, value: Int) {
            if (value > habit.optInt(count.name)) { habit.put(count.name, value); changed = true }
        }
        atLeast(ActivityCount.HABIT_DONE, dayLogs.size)
        atLeast(ActivityCount.HABIT_EARLY, dayLogs.count { it.early })
        atLeast(ActivityCount.HABIT_NFC_SCAN, dayLogs.count { it.source == HabitLogSource.NFC })
        if (changed) set(key, counts.put(habitId, habit).toString())
        if (habitId == Habit.WATER.id && day == today) {
            val total = dayLogs.sumOf { it.millilitres ?: 0 }
            val mine = if (result["${habitId}_day"] == today) result["${habitId}_logged"] as? Int ?: 0 else 0
            if (total > mine) {
                set("${habitId}_day", today)
                set("${habitId}_logged", total)
            }
        }
    }
}

private fun maxCounts(local: String?, incoming: String): String {
    val mine = local?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return incoming
    val theirs = JSONObject(incoming)
    for (target in theirs.keys()) {
        val counts = theirs.getJSONObject(target)
        val into = mine.optJSONObject(target) ?: JSONObject().also { mine.put(target, it) }
        for (count in counts.keys()) into.put(count, maxOf(into.optInt(count), counts.optInt(count)))
    }
    return mine.toString()
}
