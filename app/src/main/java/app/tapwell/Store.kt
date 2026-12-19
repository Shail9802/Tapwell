package app.tapwell

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

internal class Store private constructor(context: Context) {
    private val application = context.applicationContext
    private val prefs = context.getSharedPreferences("tapwell", Context.MODE_PRIVATE)
    val portableSetup = PortableSetup(prefs)
    private val boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    private val changes = MutableStateFlow(0L)
    val revision = changes.asStateFlow()
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        changes.value++
        TapwellWidgets.scheduleUpdate(context)
    }

    init { prefs.registerOnSharedPreferenceChangeListener(listener) }

    fun googleUser(): GoogleUser? {
        val encoded = prefs.getString("google_user", null) ?: return null
        val json = JSONObject(encoded)
        return GoogleUser(json.getString("subject"), json.getString("email"),
            json.optString("name").takeIf(String::isNotBlank), json.getString("project"))
    }

    fun saveGoogleUser(user: GoogleUser) {
        prefs.edit().putString("google_user", JSONObject().put("subject", user.subject)
            .put("email", user.email).put("name", user.name).put("project", user.project).toString()).apply()
    }

    fun clearGoogleUser() {
        prefs.edit().remove("google_user").apply()
    }

    fun reminderChime(): Boolean = prefs.getBoolean("reminder_chime", true)

    fun setReminderChime(enabled: Boolean) {
        prefs.edit().putBoolean("reminder_chime", enabled).apply()
    }

    fun mealSnooze(meal: Meal): MealSnooze {
        val key = "snooze_${meal.name}"
        return MealSnooze(
            prefs.getBoolean("${key}_enabled", false),
            prefs.getInt("${key}_start", meal.startMinute),
            prefs.getInt("${key}_end", meal.endMinute)
        )
    }

    fun mealSnoozes(): List<MealSnooze> = Meal.entries.map(::mealSnooze)

    /** The meal break on workdays ([DayType.WORK], the main window) or days off, which default to the same times. */
    fun mealSnooze(meal: Meal, type: DayType): MealSnooze {
        val main = mealSnooze(meal)
        if (type == DayType.WORK) return main
        val key = "snooze_${meal.name}_off"
        return main.copy(startMinute = prefs.getInt("${key}_start", main.startMinute), endMinute = prefs.getInt("${key}_end", main.endMinute))
    }

    /** Saves a meal break; [type] null keeps days off on the same times as workdays. */
    fun saveMealWindow(meal: Meal, type: DayType?, enabled: Boolean, startMinute: Int, endMinute: Int) {
        if (startMinute !in 0..1439 || endMinute !in 0..1439 || endMinute <= startMinute) return
        val key = "snooze_${meal.name}"
        prefs.edit().apply {
            putBoolean("${key}_enabled", enabled)
            if (type != DayType.OFF) putInt("${key}_start", startMinute).putInt("${key}_end", endMinute)
            if (type != DayType.WORK) putInt("${key}_off_start", startMinute).putInt("${key}_off_end", endMinute)
        }.apply()
    }

    fun workDays(): Int = prefs.getInt("work_days", 31).takeIf { it in 1..ALL_DAYS } ?: 31

    fun mealPrompts(): Boolean = prefs.getBoolean("meal_prompts", true)
    /** Minutes Water reminders wait after a logged meal ends; 0 turns the wait off. */
    fun mealWaterWait(): Int = prefs.getInt("meal_water_wait", 30).coerceIn(0, 120)
    /** Minutes added when you're not done yet. */
    fun mealExtend(): Int = prefs.getInt("meal_extend", 5).coerceIn(1, 60)

    fun saveMealOptions(prompts: Boolean, waterWait: Int, extend: Int) {
        prefs.edit().putBoolean("meal_prompts", prompts).putInt("meal_water_wait", waterWait.coerceIn(0, 120))
            .putInt("meal_extend", extend.coerceIn(1, 60)).apply()
    }

    fun busyPauses(): List<BusyPause> = runCatching { decodeBusyPauses(prefs.getString("busy_pauses", "[]")!!) }.getOrDefault(emptyList())

    fun saveBusyPauses(pauses: List<BusyPause>) {
        val today = localDay(System.currentTimeMillis(), ZoneId.systemDefault())
        prefs.edit().putString("busy_pauses", encodeBusyPauses(busyToday(pauses, today).take(20))).apply()
    }

    fun mealDismissed(): Set<String> = prefs.getStringSet("meal_dismissed", emptySet()).orEmpty()

    fun dismissMealHours(keys: Collection<String>) {
        prefs.edit().putStringSet("meal_dismissed", (mealDismissed() + keys).toSet()).apply()
    }

    fun mealLog(): List<MealEntry> = runCatching { decodeMealLog(prefs.getString(MEAL_LOG_KEY, "[]")!!) }.getOrDefault(emptyList())

    fun activeMeal(): ActiveMeal? = prefs.getString("meal_active", null)?.let(::decodeActiveMeal)

    fun startMeal(meal: Meal, now: Long): ActiveMeal {
        activeMeal()?.let { return it }
        val active = ActiveMeal(meal, now, now + expectedMealMinutes(mealLog(), meal) * MINUTE)
        prefs.edit().putString("meal_active", encodeActiveMeal(active)).remove("meal_prompt_shown").apply()
        return active
    }

    fun markMealAsked(now: Long) {
        val active = activeMeal() ?: return
        prefs.edit().putString("meal_active", encodeActiveMeal(active.copy(askedAt = now))).apply()
    }

    /** "Not yet": ask again after the configured extension. */
    fun extendMeal(now: Long) {
        val active = activeMeal() ?: return
        prefs.edit().putString("meal_active", encodeActiveMeal(active.copy(askAt = now + mealExtend() * MINUTE, askedAt = 0))).apply()
    }

    /** Ends the meal in progress at [end], logs it, and holds Water reminders for the after-meal wait. */
    fun finishMeal(end: Long, auto: Boolean): MealEntry? {
        val active = activeMeal() ?: return null
        val entry = runCatching { newMealEntry(active.meal, active.start, maxOf(end, active.start + MINUTE), auto) }.getOrNull()
        prefs.edit().apply {
            remove("meal_active")
            if (entry != null) {
                putString(MEAL_LOG_KEY, encodeMealLog(retainMeals(mealLog() + entry, end)))
                val wait = mealWaterWait()
                if (wait > 0) putLong("meal_water_until", entry.end + wait * MINUTE) else remove("meal_water_until")
            }
        }.apply()
        return entry
    }

    fun cancelMeal() {
        prefs.edit().remove("meal_active").apply()
    }

    fun skipMealPrompt(key: String) {
        prefs.edit().putString("meal_prompt_skipped", key).apply()
    }

    fun mealPromptSkipped(): String? = prefs.getString("meal_prompt_skipped", null)
    fun mealPromptShown(): String? = prefs.getString("meal_prompt_shown", null)
    fun markMealPromptShown(key: String) { prefs.edit().putString("meal_prompt_shown", key).apply() }

    /** Until when reminders are paused by a meal in progress. */
    fun mealPauseUntil(now: Long): Long = activeMeal()?.pausedUntil()?.takeIf { it > now } ?: 0L

    /** Until when Water reminders wait after the last meal. */
    fun waterWaitUntil(now: Long): Long = prefs.getLong("meal_water_until", 0).takeIf { it > now } ?: 0L

    fun quietHours(): QuietHours = QuietHours(
        enabled = prefs.getBoolean("quiet_hours_enabled", true),
        startMinute = prefs.getInt("quiet_hours_start", 22 * 60 + 30).coerceIn(0, 1439),
        endMinute = prefs.getInt("quiet_hours_end", 7 * 60).coerceIn(0, 1439)
    )

    fun saveQuietHours(hours: QuietHours) {
        if (hours.startMinute !in 0..1439 || hours.endMinute !in 0..1439 || hours.startMinute == hours.endMinute) return
        prefs.edit()
            .putBoolean("quiet_hours_enabled", hours.enabled)
            .putInt("quiet_hours_start", hours.startMinute)
            .putInt("quiet_hours_end", hours.endMinute)
            .apply()
    }

    fun reminderSnoozes(): List<ReminderSnooze> {
        val work = workDays()
        val today = localDay(System.currentTimeMillis(), ZoneId.systemDefault())
        // A meal already logged today ends today's break for that meal; a break still waiting for the meal holds.
        val eatenToday = mealLog().filter { it.date(ZoneId.systemDefault()) == today }.map { it.meal }.toSet()
        val meals = Meal.entries.flatMap { meal ->
            val except = today.takeIf { meal in eatenToday }
            listOf(
                mealSnooze(meal, DayType.WORK).copy(days = work, except = except),
                mealSnooze(meal, DayType.OFF).copy(days = ALL_DAYS and work.inv(), except = except)
            )
        }
        return meals + busyToday(busyPauses(), today).map { it.snooze() } + quietHours().let { ReminderSnooze(it.enabled, it.startMinute, it.endMinute) }
    }

    fun sleepSessionUntil(): Long = SleepStore(application).quietUntil()

    fun drivingSettings(): DrivingSettings = DrivingSettings(
        enabled = prefs.getBoolean("driving_enabled", false),
        motion = prefs.getBoolean("driving_motion", false),
        cars = prefs.getStringSet("driving_cars", null).orEmpty().toSet(),
        waterAfterMinutes = prefs.getInt("driving_water_minutes", 60).coerceIn(DRIVING_MIN_MINUTES, DRIVING_MAX_MINUTES)
    )

    fun saveDrivingSettings(settings: DrivingSettings) {
        if (settings.waterAfterMinutes !in DRIVING_MIN_MINUTES..DRIVING_MAX_MINUTES) return
        val edit = prefs.edit()
            .putBoolean("driving_enabled", settings.enabled)
            .putBoolean("driving_motion", settings.motion)
            .putStringSet("driving_cars", settings.cars)
            .putInt("driving_water_minutes", settings.waterAfterMinutes)
        if (!settings.motion) edit.remove("driving_motion_since")
        val connected = prefs.getString("driving_car_connected", null)
        if (connected != null && connected !in settings.cars) edit.remove("driving_car_connected").remove("driving_car_since")
        edit.apply()
    }

    /** Start of the current drive, or 0 when not driving or the pause is off. */
    fun drivingSince(now: Long): Long {
        val settings = drivingSettings()
        if (!settings.enabled) return 0L
        val motion = if (settings.motion) prefs.getLong("driving_motion_since", 0) else 0L
        val car = if (prefs.getString("driving_car_connected", null) in settings.cars) prefs.getLong("driving_car_since", 0) else 0L
        return drivingSince(motion, car, now)
    }

    fun setMotionDriving(since: Long?) {
        if (since == null) prefs.edit().remove("driving_motion_since").apply()
        else if (prefs.getLong("driving_motion_since", 0) == 0L) prefs.edit().putLong("driving_motion_since", since).apply()
    }

    fun setCarConnected(address: String, connected: Boolean, at: Long) {
        if (connected) {
            if (address !in drivingSettings().cars) return
            if (prefs.getString("driving_car_connected", null) == address) return
            prefs.edit().putString("driving_car_connected", address).putLong("driving_car_since", at).apply()
        } else if (prefs.getString("driving_car_connected", null) == address) {
            prefs.edit().remove("driving_car_connected").remove("driving_car_since").apply()
        }
    }

    fun drivingPermissionAsked(permission: String) = permission in prefs.getStringSet("driving_asked", null).orEmpty()

    fun markDrivingPermissionAsked(permission: String) {
        prefs.edit().putStringSet("driving_asked", prefs.getStringSet("driving_asked", null).orEmpty() + permission).apply()
    }

    /** After a reboot no car is connected and the motion state is unknown until the next transition. */
    fun clearDrivingState() {
        prefs.edit().remove("driving_motion_since").remove("driving_car_connected").remove("driving_car_since").apply()
    }

    fun dailyLimit(target: String): Int = prefs.getInt("daily_limit_$target", 0)

    fun saveDailyLimit(target: String, minutes: Int) {
        if (target !in locks() || minutes !in 0..1440) return
        prefs.edit().putInt("daily_limit_$target", minutes).apply()
    }

    /** How this phone notices locked apps. Device-local: backups and sync never copy it. */
    fun focusBlocker(): FocusBlocker =
        FocusBlocker.entries.firstOrNull { it.name == prefs.getString("focus_blocker", null) } ?: FocusBlocker.ACCESSIBILITY

    fun saveFocusBlocker(blocker: FocusBlocker) {
        prefs.edit().putString("focus_blocker", blocker.name).apply()
    }

    /** Calls [action] whenever the lock list changes. Keep the returned listener to stop watching. */
    fun onLocksChanged(action: () -> Unit): SharedPreferences.OnSharedPreferenceChangeListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == "locks") action() }
            .also(prefs::registerOnSharedPreferenceChangeListener)

    fun stopWatching(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.unregisterOnSharedPreferenceChangeListener(listener)

    fun wallpaperColors(): Boolean = prefs.getBoolean("wallpaper_colors", true)

    fun setWallpaperColors(enabled: Boolean) {
        prefs.edit().putBoolean("wallpaper_colors", enabled).apply()
    }

    fun hasAutomaticLauncherDefault(): Boolean = prefs.getBoolean("automatic_launcher_default", false)

    fun markAutomaticLauncherDefault() {
        prefs.edit().putBoolean("automatic_launcher_default", true).apply()
    }

    fun tags(slot: TagSlot): List<PairedTag> =
        tagEntries(slot).map { PairedTag(it.key, it.value) }.sortedBy { it.label.lowercase() }

    fun hasTags(slot: TagSlot): Boolean = tagEntries(slot).isNotEmpty()

    /** Whether this task has a QR code (Tapwell code) paired, so offering a QR scan makes sense. */
    fun hasQrTag(slot: TagSlot): Boolean = tagEntries(slot).keys.any { it.startsWith(TAGFOLD_PREFIX) }

    fun matches(slot: TagSlot, tag: ScannedTag): Boolean = tag.matches(tagEntries(slot).keys)

    fun pairedLabel(slot: TagSlot, tag: ScannedTag): String? {
        val entries = tagEntries(slot)
        return entries[tag.code] ?: entries[tag.uid]
    }

    fun enroll(slot: TagSlot, tag: ScannedTag, label: String, replace: PairedTag?): String? {
        if (!slotAvailable(slot)) return "This task no longer accepts NFC tags."
        val id = tag.identity ?: return "This tag doesn’t provide an ID."
        val entries = tagEntries(slot)
        if (replace != null && replace.id !in entries) return "This tag is no longer paired."
        if (tag.matches(entries.keys)) return "This tag is already paired here. Tap a different tag."
        val otherSlots = TagRole.entries.map { it.slot } + customHabitIds().map { TagSlot("${it}_tag", "", it) }
        if (otherSlots.any { it.key != slot.key && matches(it, tag) }) return "This tag is paired to another task."
        val updated = entries.toMutableMap()
        replace?.let { updated.remove(it.id) }
        val name = label.trim().ifEmpty { generateSequence(1) { it + 1 }.map { "Tag $it" }.first { it !in updated.values } }
        updated[id] = name
        prefs.edit().putString("${slot.key}_list", JSONObject(updated).toString()).remove(slot.key).apply()
        return null
    }

    /** Nicknames are labels only, so renaming needs no scan; it syncs like other tag changes. */
    fun renameTag(slot: TagSlot, tag: PairedTag, name: String): Boolean {
        if (!slotAvailable(slot)) return false
        val updated = renamedTags(tagEntries(slot), tag.id, name) ?: return false
        prefs.edit().putString("${slot.key}_list", JSONObject(updated).toString()).remove(slot.key).apply()
        return true
    }

    fun removeTag(slot: TagSlot, tag: PairedTag, approval: ScannedTag): Boolean {
        val entries = tagEntries(slot)
        if (!slotAvailable(slot) || entries.size <= 1 || tag.id !in entries || !approval.matches(entries.keys)) return false
        prefs.edit().putString("${slot.key}_list", JSONObject(entries - tag.id).toString()).remove(slot.key).apply()
        return true
    }

    fun recoverHabitTag(slot: TagSlot, expected: Set<String>, account: GoogleUser?, tag: ScannedTag, label: String): String? {
        if (googleUser() != account) return "Your Google account changed. Start tag recovery again."
        if (!slotAvailable(slot)) return "This task no longer accepts NFC tags."
        val otherSlots = TagRole.entries.map { it.slot } + customHabitIds().map { TagSlot("${it}_tag", "", it) }
        val otherTags = otherSlots.filter { it.key != slot.key }.flatMap { tagEntries(it).keys }.toSet()
        val error = habitTagRecoveryError(slot, tagEntries(slot).keys, expected, tag, otherTags)
        if (error != null) return error
        val replacement = JSONObject().put(tag.identity!!, label.trim().ifEmpty { "${slot.title} tag" })
        // Replace atomically only after device authentication and a valid new scan. Progress is untouched.
        prefs.edit().putString("${slot.key}_list", replacement.toString()).remove(slot.key).apply()
        return null
    }

    private fun tagEntries(slot: TagSlot): Map<String, String> {
        val saved = prefs.getString("${slot.key}_list", null)
        if (saved != null) {
            val entries = JSONObject(saved)
            return entries.keys().asSequence().associateWith(entries::getString)
        }
        val original = prefs.getString(slot.key, null)
        return if (original == null) emptyMap() else mapOf(original to "Original tag")
    }

    private fun slotAvailable(slot: TagSlot): Boolean =
        slot.habitId == null || habit(slot.habitId)?.let { habitSettings(it).needsNfc } == true

    fun locks(now: Long = System.currentTimeMillis()): Set<String> {
        val configured = prefs.getStringSet("locks", setOf(INSTAGRAM, SHORTS)).orEmpty()
        val expired = configured.filter { target ->
            val deadline = deadline("remove_$target")
            deadline != null && remaining(deadline, now, true) == 0L
        }
        if (expired.isEmpty()) return configured.toSet()
        val active = configured - expired.toSet()
        prefs.edit().putStringSet("locks", active).apply {
            expired.forEach { clearDeadline("remove_$it").clearDeadline("pass_$it").remove("daily_limit_$it") }
        }.apply()
        return active
    }

    fun addLock(target: String) {
        val active = locks()
        if (target in active) return
        prefs.edit().putStringSet("locks", active + target)
            .clearDeadline("remove_$target").clearDeadline("pass_$target").remove("daily_limit_$target").apply()
    }

    fun queueRemoval(target: String): Boolean {
        if (target !in locks() || deadline("remove_$target") != null) return false
        prefs.edit().putDeadline("remove_$target", after(REMOVAL_DELAY)).apply()
        return true
    }

    fun cancelRemoval(target: String) {
        if (target in locks()) prefs.edit().clearDeadline("remove_$target").apply()
    }

    fun removalLeft(target: String, now: Long): Long =
        deadline("remove_$target")?.let { remaining(it, now, true) } ?: 0L

    fun unlockMinutes(): Int = prefs.getInt("unlock_minutes", 10)
    fun saveUnlockMinutes(minutes: Int) {
        prefs.edit().putInt("unlock_minutes", minutes).apply()
    }

    fun unlock(target: String) {
        if (target in locks()) {
            prefs.edit().putDeadline("pass_$target", after(unlockMinutes() * MINUTE)).apply()
        }
    }

    fun accessLeft(target: String, now: Long = System.currentTimeMillis()): Long {
        val nfc = deadline("pass_$target")?.let { remaining(it, now, false) } ?: 0L
        return maxOf(nfc, workAccessLeft(now))
    }

    fun work(): WorkSettings = WorkSettings(
        enabled = prefs.getBoolean("work_enabled", false),
        days = prefs.getInt("work_days", 31),
        startMinute = prefs.getInt("work_start", 540),
        endMinute = prefs.getInt("work_end", 1020),
        minutes = prefs.getInt("work_minutes", 10),
        latitude = prefs.getString("work_latitude", null)?.toDoubleOrNull(),
        longitude = prefs.getString("work_longitude", null)?.toDoubleOrNull(),
        radiusMeters = prefs.getInt("work_radius", 250)
    )

    fun saveWork(settings: WorkSettings) {
        prefs.edit()
            .putBoolean("work_enabled", settings.enabled)
            .putInt("work_days", settings.days)
            .putInt("work_start", settings.startMinute)
            .putInt("work_end", settings.endMinute)
            .putInt("work_minutes", settings.minutes)
            .putInt("work_radius", settings.radiusMeters)
            .putString("work_latitude", settings.latitude?.toString())
            .putString("work_longitude", settings.longitude?.toString())
            .clearDeadline("work_pass")
            .apply()
    }

    fun workAccessLeft(now: Long): Long {
        val window = workWindow(work(), now, ZoneId.systemDefault()) ?: return 0
        if (!workBreakUsed(window)) return 0
        val deadline = deadline("work_pass") ?: return 0
        return minOf(window.endsAt - now, remaining(deadline, now, false))
    }

    fun workBreakUsed(window: WorkWindow): Boolean =
        prefs.getString("work_used_day", null) == window.day.toString()

    fun startWorkBreak(verifiedSettings: WorkSettings, now: Long): Boolean {
        if (verifiedSettings != work()) return false
        val window = workWindow(verifiedSettings, now, ZoneId.systemDefault()) ?: return false
        if (workBreakUsed(window)) return false
        val length = minOf(verifiedSettings.minutes * MINUTE, window.endsAt - now)
        prefs.edit().putString("work_used_day", window.day.toString())
            .putDeadline("work_pass", after(length)).apply()
        return true
    }

    private fun customHabitIds(): Set<String> = prefs.getStringSet("custom_habits", emptySet()).orEmpty()

    fun habits(): List<Habit> = Habit.builtIns + customHabitIds().mapNotNull(::habit).sortedBy { it.title.lowercase() }

    fun habit(id: String): Habit? {
        Habit.builtIns.firstOrNull { it.id == id }?.let { return it }
        if (id !in customHabitIds()) return null
        val title = prefs.getString("${id}_title", null) ?: return null
        return Habit(id, title)
    }

    fun habitSettings(habit: Habit): HabitSettings {
        val key = habit.id
        return HabitSettings(
            enabled = prefs.getBoolean("${key}_enabled", false),
            minutes = prefs.getInt("${key}_minutes", 60),
            goalMl = prefs.getInt("${key}_goal", 1000),
            servingMl = prefs.getInt("${key}_serving", 250),
            needsNfc = habit.role != null || prefs.getBoolean("${key}_needs_nfc", false),
            repeats = prefs.getBoolean("${key}_repeats", true),
            retryMinutes = prefs.getInt("${key}_retry_minutes", DEFAULT_RETRY_MINUTES),
            intervalSeconds = if (prefs.contains("${key}_interval_seconds")) prefs.getInt("${key}_interval_seconds", 3600) else null,
            repeatSeconds = if (prefs.contains("${key}_repeat_seconds")) prefs.getInt("${key}_repeat_seconds", 300) else null
        )
    }

    fun habitReady(habit: Habit, settings: HabitSettings): Boolean =
        settings.enabled && (!settings.needsNfc || hasTags(habit.tagSlot))

    fun saveHabit(existing: Habit?, title: String, settings: HabitSettings, now: Long = System.currentTimeMillis()) {
        val habit = if (existing == null) Habit(UUID.randomUUID().toString(), title) else habit(existing.id) ?: return
        val savedSettings = if (habit.role != null) settings.copy(needsNfc = true) else settings
        val old = habitSettings(habit)
        val state = habitState(habit, now)
        val updated = if (state.dueAt > now && old.intervalMillis != settings.intervalMillis) {
            state.copy(dueAt = now + settings.intervalMillis)
        } else state
        val key = habit.id
        val effective = savedSettings.copy(enabled = habitReady(habit, savedSettings))
        prefs.edit().apply {
            if (habit.role == null) {
                putString("${key}_title", title)
                if (existing == null) putStringSet("custom_habits", customHabitIds() + key)
                if (!savedSettings.needsNfc) remove("${key}_tag").remove("${key}_tag_list")
            }
        }.putBoolean("${key}_enabled", savedSettings.enabled)
            .putInt("${key}_minutes", savedSettings.minutes)
            .putInt("${key}_goal", savedSettings.goalMl)
            .putInt("${key}_serving", savedSettings.servingMl)
            .putBoolean("${key}_needs_nfc", savedSettings.needsNfc)
            .putBoolean("${key}_repeats", savedSettings.repeats)
            .putInt("${key}_retry_minutes", savedSettings.retryMinutes)
            .apply {
                if (savedSettings.intervalSeconds == null) remove("${key}_interval_seconds") else putInt("${key}_interval_seconds", savedSettings.intervalSeconds)
                if (savedSettings.repeatSeconds == null) remove("${key}_repeat_seconds") else putInt("${key}_repeat_seconds", savedSettings.repeatSeconds)
            }
            .putHabit(habit, refreshHabit(habit, effective, updated, now, ZoneId.systemDefault()))
            .apply()
    }

    fun deleteHabit(habit: Habit) {
        if (habit.role != null) return
        val key = habit.id
        prefs.edit().putStringSet("custom_habits", customHabitIds() - key).apply {
            listOf("title", "tag", "tag_list", "enabled", "minutes", "goal", "serving", "needs_nfc", "repeats",
                "retry_minutes", "interval_seconds", "repeat_seconds", "day", "logged", "due", "sent", "retry").forEach { remove("${key}_$it") }
        }.apply()
    }

    fun habitState(habit: Habit, now: Long = System.currentTimeMillis()): HabitState {
        val zone = ZoneId.systemDefault()
        val key = habit.id
        val legacyRetry = prefs.getLong("${key}_retry", 0)
        val legacySentAt = (legacyRetry - DEFAULT_RETRY_MINUTES * MINUTE).coerceAtLeast(0)
        val stored = HabitState(
            day = prefs.getString("${key}_day", null)?.let(LocalDate::parse) ?: localDay(now, zone),
            loggedMl = prefs.getInt("${key}_logged", 0),
            dueAt = prefs.getLong("${key}_due", 0),
            sentAt = prefs.getLong("${key}_sent", legacySentAt)
        )
        val settings = habitSettings(habit)
        val state = refreshHabit(habit, settings.copy(enabled = habitReady(habit, settings)), stored, now, zone)
        if (state != stored) prefs.edit().putHabit(habit, state).apply()
        return state
    }

    fun canConfirmHabitLog(
        habit: Habit, tag: ScannedTag?, now: Long = System.currentTimeMillis(), manualTracking: Boolean = false
    ): Boolean {
        val settings = habitSettings(habit)
        if ((!settings.enabled && !manualTracking) || !acceptsCompletion(settings, tagEntries(habit.tagSlot).keys, tag)) return false
        val state = habitState(habit, now)
        return manualTracking || state.dueAt > 0 || habit == Habit.WATER && state.loggedMl >= settings.goalMl
    }

    fun logHabit(
        habit: Habit, tag: ScannedTag?, now: Long = System.currentTimeMillis(), confirmedOutsideReminder: Boolean = false,
        manualTracking: Boolean = false, source: HabitLogSource = if (tag != null) HabitLogSource.NFC else HabitLogSource.APP
    ): Boolean {
        val current = habit(habit.id) ?: return false
        val settings = habitSettings(current)
        if ((!settings.enabled && !manualTracking) || !acceptsCompletion(settings, tagEntries(current.tagSlot).keys, tag)) return false
        val state = habitState(current, now)
        if (state.dueAt == 0L && !manualTracking &&
            !(confirmedOutsideReminder && current == Habit.WATER && state.loggedMl >= settings.goalMl)) return false
        val early = now < state.dueAt
        val counts = buildList {
            add(ActivityCount.HABIT_DONE)
            if (early) add(ActivityCount.HABIT_EARLY)
            if (tag != null) add(ActivityCount.HABIT_NFC_SCAN)
        }
        val tagLabel = tag?.let { pairedLabel(current.tagSlot, it) }
        val logEntry = newHabitLogEntry(
            habit = current,
            time = now,
            millilitres = if (current == Habit.WATER) settings.servingMl else null,
            source = source,
            tagLabel = tagLabel,
            early = early,
            // Measured from when the reminder could reach you, not from a due time inside quiet hours or a break.
            dueAt = state.dueAt.takeIf { it > 0 }?.let { timingReference(it, now, reminderSnoozes(), ZoneId.systemDefault()) } ?: 0L
        )
        val next = completeHabit(current, settings, state, now, manualTracking)
        val active = habits().filter { habitReady(it, habitSettings(it)) }.mapTo(HashSet()) { it.id }
        val dayComplete = current != Habit.WATER || next.loggedMl >= settings.goalMl
        val progress = progress().recordCompletion(
            current.id, localDay(now, ZoneId.systemDefault()), logEntry.millilitres, withTag = tag != null,
            dayComplete = dayComplete, activeHabits = active, now = now
        )
        val logs = habitLogs()
        val today = localDay(now, ZoneId.systemDefault())
        val previousToday = logs.filter { it.habitId == current.id && it.localDate() == today }.maxOfOrNull { it.time }
        val known = habitDays()
        // A reminder due inside quiet hours or a meal break was meant to wait, so it doesn't suggest a new break.
        val duePaused = state.dueAt > 0 && (snoozedUntil(reminderSnoozes(), state.dueAt, ZoneId.systemDefault()) > 0 ||
            activeMeal()?.let { state.dueAt >= it.start } == true ||
            mealLog().any { state.dueAt in it.start..it.end })
        val days = known.record(logEntry, previousToday, dayComplete && known[current.id]?.get(today)?.goalMinute == null, today,
            duePaused = duePaused)
        val edit = prefs.edit().putHabit(current, next).putActivity(current.id, counts, now)
            .putString("habit_logs", encodeHabitLogs(retainHabitLogs(logs + logEntry, now)))
            .putString(PROGRESS_KEY, encodeProgress(progress))
            .putString(DAYS_KEY, encodeHabitDays(days))
        if (current == Habit.WATER) {
            val event = newWaterEvent(now, settings.servingMl, waterExportEnabled(), waterDestination())
            edit.putString("water_events", encodeWaterEvents(retainWaterEvents(waterEvents(), now) + event))
        }
        edit.apply()
        if (current == Habit.WATER) endSleepOnFirstWater(now)
        if (current == Habit.WATER && waterExportEnabled()) WaterHealth.schedule(application)
        return true
    }

    /** The first Water log after a bedtime's quiet time ends the night, with that log's time as the wake-up time. */
    private fun endSleepOnFirstWater(now: Long) {
        val sleep = SleepStore(application)
        val start = sleep.start()
        if (waterLogEndsSleep(start, sleep.quietUntil(), quietUntil(quietHours(), now, ZoneId.systemDefault()), now)) {
            sleep.finish(start, now, rested = 0)
        }
    }

    fun habitLogs(): List<HabitLogEntry> = decodeHabitLogs(prefs.getString("habit_logs", "[]")!!)

    /** Lifetime streaks and badges; started from the kept logs the first time it's read. */
    fun progress(): HabitProgress {
        prefs.getString(PROGRESS_KEY, null)?.let { encoded ->
            runCatching { decodeProgress(encoded) }.getOrNull()?.let { return it }
        }
        val built = progressFromLogs(habitLogs(), habitSettings(Habit.WATER).goalMl, System.currentTimeMillis())
        prefs.edit().putString(PROGRESS_KEY, encodeProgress(built)).apply()
        return built
    }

    /** A year of per-day habit summaries for Insights; started from the kept logs the first time it's read. */
    fun habitDays(): HabitDays {
        prefs.getString(DAYS_KEY, null)?.let { encoded ->
            runCatching { decodeHabitDays(encoded) }.getOrNull()?.let { return it }
        }
        val built = habitDaysFromLogs(habitLogs(), habitSettings(Habit.WATER).goalMl, localDay(System.currentTimeMillis(), ZoneId.systemDefault()))
        prefs.edit().putString(DAYS_KEY, encodeHabitDays(built)).apply()
        return built
    }

    fun markCelebrated() {
        val progress = progress()
        if (progress.unseen.isNotEmpty() || progress.goalsReached.isNotEmpty()) {
            prefs.edit().putString(PROGRESS_KEY, encodeProgress(progress.celebrated())).apply()
        }
    }

    fun waterEvents(): List<WaterEvent> = decodeWaterEvents(prefs.getString("water_events", "[]")!!)

    fun waterExportEnabled(): Boolean = prefs.getBoolean("water_export_enabled", false)

    fun waterDestination(): WaterDestination = WaterDestination.valueOf(
        prefs.getString("water_export_destination", "HEALTH_CONNECT")!!)

    fun selectWaterDestination(destination: WaterDestination) {
        check(!waterExportEnabled()) { "Disconnect before changing destination" }
        prefs.edit().putString("water_export_destination", destination.name).remove("water_export_last").apply()
    }

    fun waterHistoryJson(): String = encodeWaterEvents(waterEvents())

    fun clearWaterHistory() {
        check(!waterExportEnabled())
        prefs.edit().remove("water_events").remove("water_export_last").apply()
    }

    fun enableWaterExport() {
        prefs.edit().putBoolean("water_export_enabled", true).apply()
    }

    fun disconnectWaterExport() {
        prefs.edit().putBoolean("water_export_enabled", false)
            .putString("water_events", encodeWaterEvents(disconnectWaterEvents(waterEvents()))).apply()
    }

    fun markWaterExported(id: String) {
        prefs.edit().putString("water_events", encodeWaterEvents(markWaterEventExported(waterEvents(), id)))
            .putLong("water_export_last", System.currentTimeMillis()).apply()
    }

    fun lastWaterExport(): Long = prefs.getLong("water_export_last", 0)

    fun markReminderSent(habit: Habit, state: HabitState, now: Long, posted: Boolean) {
        prefs.edit().putHabit(habit, state.copy(sentAt = now)).apply {
            // A retry is delivery, not a new reminder cycle. This keeps Activity useful instead of
            // turning a missed night of sleep into hundreds of "alerts".
            if (startsReminderCycle(state, posted)) putActivity(habit.id, listOf(ActivityCount.HABIT_REMINDER), now)
        }.apply()
    }

    fun recordFocus(target: String, count: ActivityCount, now: Long = System.currentTimeMillis()) {
        prefs.edit().putActivity(target, listOf(count), now).apply()
    }

    fun activityCounts(date: LocalDate): Map<String, Map<ActivityCount, Int>> {
        val day = JSONObject(prefs.getString("activity_$date", null) ?: "{}")
        return buildMap {
            for (id in day.keys()) {
                val entry = day.optJSONObject(id) ?: continue
                put(id, buildMap {
                    for (count in ActivityCount.entries) {
                        if (entry.has(count.name)) put(count, entry.optInt(count.name))
                    }
                })
            }
        }
    }

    private fun SharedPreferences.Editor.putActivity(
        id: String, counts: List<ActivityCount>, now: Long
    ): SharedPreferences.Editor {
        val today = localDay(now, ZoneId.systemDefault())
        val key = "activity_$today"
        val json = JSONObject(prefs.getString(key, null) ?: "{}")
        val entry = json.optJSONObject(id) ?: JSONObject()
        for (count in counts) entry.put(count.name, entry.optInt(count.name) + 1)
        if (!prefs.contains(key)) {
            val oldest = "activity_${today.minusDays(6)}"
            prefs.all.keys.filter { it.startsWith("activity_") && it < oldest }.forEach(::remove)
        }
        return putString(key, json.put(id, entry).toString())
    }

    private fun SharedPreferences.Editor.putHabit(habit: Habit, state: HabitState): SharedPreferences.Editor {
        val key = habit.id
        return putString("${key}_day", state.day.toString())
            .putInt("${key}_logged", state.loggedMl)
            .putLong("${key}_due", state.dueAt)
            .putLong("${key}_sent", state.sentAt)
            .remove("${key}_retry")
    }

    private fun after(length: Long) = Deadline(System.currentTimeMillis() + length, SystemClock.elapsedRealtime() + length, boot)

    private fun remaining(deadline: Deadline, now: Long, surviveReboot: Boolean) =
        deadline.remaining(now, SystemClock.elapsedRealtime(), boot, surviveReboot)

    private fun deadline(key: String): Deadline? {
        val wall = prefs.getLong("${key}_wall", 0)
        if (wall == 0L) return null
        return Deadline(wall, prefs.getLong("${key}_elapsed", 0), prefs.getInt("${key}_boot", -1))
    }

    private fun SharedPreferences.Editor.putDeadline(key: String, deadline: Deadline): SharedPreferences.Editor =
        putLong("${key}_wall", deadline.wall).putLong("${key}_elapsed", deadline.elapsed).putInt("${key}_boot", deadline.boot)

    private fun SharedPreferences.Editor.clearDeadline(key: String): SharedPreferences.Editor =
        remove("${key}_wall").remove("${key}_elapsed").remove("${key}_boot")

    companion object {
        const val PROGRESS_KEY = "habit_progress"
        const val DAYS_KEY = "habit_days"
        const val MEAL_LOG_KEY = "meal_log"
        private var instance: Store? = null
        fun get(context: Context): Store = instance ?: Store(context.applicationContext).also { instance = it }
    }
}
