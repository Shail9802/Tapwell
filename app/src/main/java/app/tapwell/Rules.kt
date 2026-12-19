package app.tapwell

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal const val MINUTE = 60_000L
internal const val DEFAULT_RETRY_MINUTES = 5
internal const val REMOVAL_DELAY = 120 * MINUTE
internal const val YOUTUBE = "com.google.android.youtube"
internal const val SHORTS = "youtube-shorts"
internal const val INSTAGRAM = "com.instagram.android"

internal enum class TagRole(val title: String) {
    FOCUS("Focus"), WATER("Water"), STAND("Stand");

    val slot: TagSlot get() = TagSlot("tag_$name", title)
}

internal data class TagSlot(val key: String, val title: String, val habitId: String? = null)
internal data class PairedTag(val id: String, val label: String)

internal const val TAG_NAME_MAX = 40

/** Renames one paired tag; null when the tag is no longer paired or the name is blank. Pairing ids never change. */
internal fun renamedTags(entries: Map<String, String>, id: String, name: String): Map<String, String>? {
    val label = name.trim().take(TAG_NAME_MAX)
    if (id !in entries || label.isEmpty()) return null
    return entries + (id to label)
}

private val unnamedTag = Regex("Tag [0-9]+")

internal fun tagScanMessage(slot: TagSlot, label: String?): String {
    val name = label?.trim()?.takeUnless { it.isEmpty() || it == "Original tag" || unnamedTag.matches(it) }
        ?: slot.title
    return if (name.endsWith(" tag", ignoreCase = true)) "$name Scanned" else "$name Tag Scanned"
}

internal data class ScannedTag(val uid: String?, val code: String? = null) {
    val identity: String? get() = code ?: uid

    fun matches(ids: Set<String>): Boolean = uid in ids || code in ids
}

internal const val TAGFOLD_PREFIX = "tapwell-tag:"
private val tagfoldCode = Regex("tapwell-tag:([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})")

internal fun tagfoldIdentity(text: String): String? =
    tagfoldCode.matchEntire(text)?.groupValues?.get(1)?.lowercase()?.let { TAGFOLD_PREFIX + it }

internal data class Habit(val id: String, val title: String, val role: TagRole? = null) {
    val tagLabel: String get() = role?.title ?: title
    val tagSlot: TagSlot get() = role?.slot ?: TagSlot("${id}_tag", title, id)

    companion object {
        val WATER = Habit("WATER", "Water", TagRole.WATER)
        val STAND = Habit("STAND", "Stand up", TagRole.STAND)
        val builtIns = listOf(WATER, STAND)
    }
}

internal data class HabitSettings(
    val enabled: Boolean = false,
    val minutes: Int = 60,
    val goalMl: Int = 1000,
    val servingMl: Int = 250,
    val needsNfc: Boolean = true,
    val repeats: Boolean = true,
    val retryMinutes: Int = DEFAULT_RETRY_MINUTES,
    val intervalSeconds: Int? = null,
    val repeatSeconds: Int? = null
) {
    val intervalMillis: Long get() = (intervalSeconds ?: minutes * 60) * 1000L
    val repeatMillis: Long get() = (repeatSeconds ?: retryMinutes * 60) * 1000L
}

internal data class HabitState(
    val day: LocalDate,
    val loggedMl: Int = 0,
    val dueAt: Long = 0,
    val sentAt: Long = 0
)

internal data class WorkSettings(
    val enabled: Boolean = false,
    val days: Int = 31,
    val startMinute: Int = 9 * 60,
    val endMinute: Int = 17 * 60,
    val minutes: Int = 10,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val radiusMeters: Int = 250
)

internal data class WorkWindow(val day: LocalDate, val endsAt: Long)

internal fun workWindow(settings: WorkSettings, now: Long, zone: ZoneId): WorkWindow? {
    if (!settings.enabled || settings.startMinute == settings.endMinute) return null
    val instant = Instant.ofEpochMilli(now)
    val today = instant.atZone(zone).toLocalDate()
    for (day in listOf(today, today.minusDays(1))) {
        if (settings.days and (1 shl (day.dayOfWeek.value - 1)) == 0) continue
        val endDay = if (settings.endMinute < settings.startMinute) day.plusDays(1) else day
        val start = day.atStartOfDay().plusMinutes(settings.startMinute.toLong()).atZone(zone).toInstant()
        val end = endDay.atStartOfDay().plusMinutes(settings.endMinute.toLong()).atZone(zone).toInstant()
        if (instant >= start && instant < end) return WorkWindow(day, end.toEpochMilli())
    }
    return null
}

internal fun localDay(now: Long, zone: ZoneId): LocalDate =
    Instant.ofEpochMilli(now).atZone(zone).toLocalDate()

internal fun nextMidnight(now: Long, zone: ZoneId): Long =
    localDay(now, zone).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

internal fun refreshHabit(
    habit: Habit,
    settings: HabitSettings,
    state: HabitState,
    now: Long,
    zone: ZoneId
): HabitState {
    val today = localDay(now, zone)
    if (!settings.enabled) return HabitState(today, if (state.day == today) state.loggedMl else 0)
    val reset = if (habit == Habit.WATER && today != state.day) {
        val midnight = today.atStartOfDay(zone).toInstant().toEpochMilli()
        HabitState(today, dueAt = midnight + settings.intervalMillis)
    } else state
    if (habit == Habit.WATER && reset.loggedMl >= settings.goalMl) {
        return reset.copy(dueAt = 0, sentAt = 0)
    }
    return if (reset.dueAt == 0L) reset.copy(dueAt = now + settings.intervalMillis) else reset
}

internal fun completeHabit(
    habit: Habit, settings: HabitSettings, state: HabitState, now: Long, manualTracking: Boolean = false
): HabitState {
    val logged = if (habit == Habit.WATER) state.loggedMl + settings.servingMl else 0
    val due = if ((manualTracking && !settings.enabled) || (habit == Habit.WATER && logged >= settings.goalMl)) 0
        else now + settings.intervalMillis
    return state.copy(loggedMl = logged, dueAt = due, sentAt = 0)
}

internal fun acceptsCompletion(settings: HabitSettings, pairedTags: Set<String>, scannedTag: ScannedTag?): Boolean =
    if (settings.needsNfc) scannedTag?.matches(pairedTags) == true else scannedTag == null

internal fun reminderTrigger(settings: HabitSettings, state: HabitState): Long = when {
    state.sentAt == 0L -> state.dueAt
    settings.repeats -> state.sentAt + settings.repeatMillis
    else -> 0
}

internal enum class Meal(val title: String, val startMinute: Int, val endMinute: Int) {
    LUNCH("Lunch", 12 * 60 + 30, 14 * 60),
    DINNER("Dinner", 19 * 60 + 30, 21 * 60 + 30)
}

internal const val ALL_DAYS = 127

/** True when [days], a Monday-first bit mask, includes the date's weekday. */
internal fun Int.hasDay(date: java.time.LocalDate): Boolean = this and (1 shl (date.dayOfWeek.value - 1)) != 0

/**
 * A local-time reminder pause. A lower end time means the pause continues into the next day. [days] is a
 * Monday-first bit mask of the days a pause can start on; [except] skips one day, such as a meal already finished.
 */
internal data class ReminderSnooze(
    val enabled: Boolean, val startMinute: Int, val endMinute: Int,
    val days: Int = ALL_DAYS, val except: java.time.LocalDate? = null,
    /** When set, the window applies on this date only (a one-day busy time). */
    val only: java.time.LocalDate? = null
)

internal typealias MealSnooze = ReminderSnooze

internal data class QuietHours(
    val enabled: Boolean = true,
    val startMinute: Int = 22 * 60 + 30,
    val endMinute: Int = 7 * 60
)

internal fun snoozedUntil(windows: List<ReminderSnooze>, at: Long, zone: ZoneId): Long {
    val date = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
    return windows.filter { it.enabled && it.startMinute != it.endMinute }.mapNotNull { window ->
        val startDays = if (window.endMinute < window.startMinute) listOf(date.minusDays(1), date) else listOf(date)
        startDays.filter { window.days.hasDay(it) && it != window.except && (window.only == null || it == window.only) }.mapNotNull { startDay ->
            val start = startDay.atStartOfDay().plusMinutes(window.startMinute.toLong()).atZone(zone).toInstant().toEpochMilli()
            val endDay = if (window.endMinute < window.startMinute) startDay.plusDays(1) else startDay
            val end = endDay.atStartOfDay().plusMinutes(window.endMinute.toLong()).atZone(zone).toInstant().toEpochMilli()
            end.takeIf { at >= start && at < end }
        }.maxOrNull()
    }.maxOrNull() ?: 0L
}

internal fun quietUntil(hours: QuietHours, at: Long, zone: ZoneId): Long =
    snoozedUntil(listOf(ReminderSnooze(hours.enabled, hours.startMinute, hours.endMinute)), at, zone)

/**
 * When a reminder due at [dueAt] could actually reach you: pushed past quiet hours, meal breaks and busy times,
 * following back-to-back windows. Early/late timing is measured from here, so a reminder due at 1:39 AM inside
 * quiet hours that end at 7:30 AM counts from 7:30.
 */
internal fun effectiveDue(dueAt: Long, windows: List<ReminderSnooze>, zone: ZoneId): Long {
    var due = dueAt
    repeat(6) {
        val until = snoozedUntil(windows, due, zone)
        if (until <= due) return due
        due = until
    }
    return due
}

/**
 * The time a log at [logTime] is measured against. Before the due time it's early, from the due time. After the
 * reminder could reach you ([effectiveDue]) it's late, from then, so quiet hours or a break don't count as delay.
 * In between, the reminder was being held, so the log counts as on time.
 */
internal fun timingReference(dueAt: Long, logTime: Long, windows: List<ReminderSnooze>, zone: ZoneId): Long {
    val effective = effectiveDue(dueAt, windows, zone)
    return when {
        logTime < dueAt -> dueAt
        logTime >= effective -> effective
        else -> logTime
    }
}

internal fun deferReminder(trigger: Long, now: Long, windows: List<ReminderSnooze>, zone: ZoneId): Long =
    if (trigger == 0L) 0L else maxOf(trigger, snoozedUntil(windows, maxOf(trigger, now), zone))

/**
 * How reminders behave while driving. [cars] holds the Bluetooth addresses of the user's cars; [motion] uses
 * Android's in-vehicle activity detection. Either source alone counts as driving.
 */
internal data class DrivingSettings(
    val enabled: Boolean = false,
    val motion: Boolean = false,
    val cars: Set<String> = emptySet(),
    val waterAfterMinutes: Int = 60
)

internal const val DRIVING_MIN_MINUTES = 15
internal const val DRIVING_MAX_MINUTES = 12 * 60
/** A drive older than this is treated as a missed "stopped" signal rather than holding reminders forever. */
internal const val DRIVING_MAX_MILLIS = 16 * 60 * MINUTE

/**
 * The start of the current drive, or 0. The earliest active source wins, so switching from motion to the car's
 * Bluetooth mid-drive keeps one continuous drive. A stale start (missed "stopped" signal) is ignored.
 */
internal fun drivingSince(motionSince: Long, carSince: Long, now: Long): Long {
    val since = listOf(motionSince, carSince).filter { it in 1..now }.minOrNull() ?: return 0L
    return if (now - since > DRIVING_MAX_MILLIS) 0L else since
}

/**
 * Holds a reminder while driving. Only Water may still reach you, and only at each full [waterAfterMillis] of the
 * drive: the first checkpoint at or after its normal trigger. Other habits wait (0) until the drive ends, when
 * the normal schedule resumes and anything due reminds you once.
 */
internal fun drivingTrigger(habit: Habit, trigger: Long, drivingSince: Long, waterAfterMillis: Long): Long = when {
    trigger == 0L || drivingSince == 0L -> trigger
    habit != Habit.WATER -> 0L
    else -> {
        val elapsed = trigger - drivingSince
        val checkpoints = if (elapsed <= waterAfterMillis) 1L else (elapsed + waterAfterMillis - 1) / waterAfterMillis
        drivingSince + checkpoints * waterAfterMillis
    }
}

internal enum class ActivityCount {
    FOCUS_PROMPT, FOCUS_LEFT, FOCUS_OPENED, HABIT_REMINDER, HABIT_DONE, HABIT_EARLY, HABIT_NFC_SCAN
}

internal fun hasPendingAlert(state: HabitState, now: Long): Boolean =
    state.sentAt > 0 && state.dueAt in 1..now

internal fun startsReminderCycle(state: HabitState, posted: Boolean): Boolean =
    posted && state.sentAt == 0L

internal fun reminderWake(habit: Habit, trigger: Long, now: Long, zone: ZoneId): Long {
    if (habit != Habit.WATER) return trigger
    val midnight = nextMidnight(now, zone)
    return if (trigger == 0L) midnight else minOf(midnight, trigger)
}

internal data class Deadline(val wall: Long, val elapsed: Long, val boot: Int) {
    fun remaining(now: Long, uptime: Long, bootCount: Int, surviveReboot: Boolean): Long =
        when {
            boot == bootCount -> (elapsed - uptime).coerceAtLeast(0)
            surviveReboot -> (wall - now).coerceIn(0, REMOVAL_DELAY)
            else -> 0
        }
}

internal fun isShortsPlayerId(id: String): Boolean = id in shortsPlayerIds

private val shortsPlayerIds = setOf(
    "reel_watch_fragment",
    "reel_watch_fragment_root",
    "reel_player_page",
    "reel_player_page_container",
    "reel_player_view",
    "reel_player_view_container",
    "reel_player_view_overlay",
    "reel_recycler",
    "reel_recycler_view",
    "reel_player",
    "shorts_player_page_container",
    "shorts_player"
)
