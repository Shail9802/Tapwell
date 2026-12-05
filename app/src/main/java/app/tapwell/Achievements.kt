package app.tapwell

import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONObject

/**
 * Lifetime habit progress: streaks, totals and earned badges. Habit logs are only kept for 90 days, so this compact
 * record carries what long streaks and lifetime badges need. It only ever grows from real, confirmed completions;
 * test alerts, previews and pairing scans never touch it.
 *
 * A habit's day counts toward its streak once its daily target is met: Water when the day's total reaches the
 * goal, every other habit with its first completion of the day. A streak is still alive until the end of the day
 * after its last counted day, so the card can say "log today to keep it".
 */
internal data class HabitStats(
    val streak: Int = 0,
    val streakEnd: LocalDate? = null,
    val best: Int = 0,
    val days: Int = 0,
    val completions: Int = 0,
    val millilitres: Long = 0,
    val tagScans: Int = 0
) {
    fun current(today: LocalDate): Int = if (streakEnd != null && !streakEnd.isBefore(today.minusDays(1))) streak else 0

    /** True when the streak is alive but today hasn't counted yet. */
    fun atRisk(today: LocalDate): Boolean = current(today) > 0 && streakEnd != today
}

internal data class HabitProgress(
    val habits: Map<String, HabitStats> = emptyMap(),
    val perfectDays: Int = 0,
    val lastPerfectDay: LocalDate? = null,
    /** Badge id → time earned. */
    val badges: Map<String, Long> = emptyMap(),
    /** Earned badges not celebrated yet. */
    val unseen: Set<String> = emptySet(),
    /** Habit id → day its daily goal was reached, waiting for its one-time celebration. */
    val goalsReached: Map<String, LocalDate> = emptyMap()
) {
    val completions get() = habits.values.sumOf { it.completions }
    val millilitres get() = habits.values.sumOf { it.millilitres }
    val tagScans get() = habits.values.sumOf { it.tagScans }
    val bestStreak get() = habits.values.maxOfOrNull { it.best } ?: 0
    val goalDays get() = habits.values.sumOf { it.days }
    fun stats(habitId: String) = habits[habitId] ?: HabitStats()

    /** Goals reached today that haven't been celebrated; older ones are simply dropped. */
    fun goalsToCelebrate(today: LocalDate): List<String> = goalsReached.filterValues { it == today }.keys.sorted()

    fun hasCelebration(today: LocalDate) = unseen.isNotEmpty() || goalsToCelebrate(today).isNotEmpty()

    fun celebrated() = copy(unseen = emptySet(), goalsReached = emptyMap())
}

internal enum class BadgeKind { STREAK, COMPLETIONS, GOAL_DAYS, WATER, TAGS, PERFECT }

/** Badges are earned once and kept. [target] is measured in the unit of [kind]. */
internal enum class Badge(val emoji: String, val title: String, val detail: String, val kind: BadgeKind, val target: Long) {
    FIRST_STEP("👣", "First step", "Log your first habit.", BadgeKind.COMPLETIONS, 1),
    STREAK_3("🌱", "Warming up", "Keep a habit going 3 days in a row.", BadgeKind.STREAK, 3),
    STREAK_7("🔥", "One week strong", "Keep a habit going 7 days in a row.", BadgeKind.STREAK, 7),
    STREAK_14("⚡", "Fortnight", "Keep a habit going 14 days in a row.", BadgeKind.STREAK, 14),
    STREAK_30("🏅", "Monthly ritual", "Keep a habit going 30 days in a row.", BadgeKind.STREAK, 30),
    STREAK_100("💯", "Century", "Keep a habit going 100 days in a row.", BadgeKind.STREAK, 100),
    STREAK_365("🌍", "Full orbit", "Keep a habit going for a whole year.", BadgeKind.STREAK, 365),
    DONE_10("✅", "Getting started", "Log habits 10 times.", BadgeKind.COMPLETIONS, 10),
    DONE_50("🎯", "Regular", "Log habits 50 times.", BadgeKind.COMPLETIONS, 50),
    DONE_100("🏆", "Hundred club", "Log habits 100 times.", BadgeKind.COMPLETIONS, 100),
    DONE_500("🚀", "Unstoppable", "Log habits 500 times.", BadgeKind.COMPLETIONS, 500),
    DONE_1000("👑", "Thousand taps", "Log habits 1,000 times.", BadgeKind.COMPLETIONS, 1000),
    GOALS_10("🎉", "Ten good days", "Reach a habit’s daily goal on 10 days.", BadgeKind.GOAL_DAYS, 10),
    GOALS_50("🎊", "Goal getter", "Reach a habit’s daily goal on 50 days.", BadgeKind.GOAL_DAYS, 50),
    GOALS_100("🥇", "Hundred goals", "Reach a habit’s daily goal on 100 days.", BadgeKind.GOAL_DAYS, 100),
    GOALS_365("🗓️", "Year of goals", "Reach a habit’s daily goal on 365 days.", BadgeKind.GOAL_DAYS, 365),
    WATER_10L("💧", "Ten litres", "Drink 10 litres logged with Tapwell.", BadgeKind.WATER, 10_000),
    WATER_100L("🌊", "Hundred litres", "Drink 100 litres logged with Tapwell.", BadgeKind.WATER, 100_000),
    WATER_1000L("🐋", "Ocean", "Drink 1,000 litres logged with Tapwell.", BadgeKind.WATER, 1_000_000),
    TAGS_25("📳", "Tap tap", "Complete habits with a tag 25 times.", BadgeKind.TAGS, 25),
    TAGS_250("🪄", "Tag master", "Complete habits with a tag 250 times.", BadgeKind.TAGS, 250),
    PERFECT_1("⭐", "Perfect day", "Complete every active habit in one day.", BadgeKind.PERFECT, 1),
    PERFECT_7("🌟", "Perfect week", "Have 7 perfect days.", BadgeKind.PERFECT, 7);

    fun value(progress: HabitProgress): Long = when (kind) {
        BadgeKind.STREAK -> progress.bestStreak.toLong()
        BadgeKind.COMPLETIONS -> progress.completions.toLong()
        BadgeKind.GOAL_DAYS -> progress.goalDays.toLong()
        BadgeKind.WATER -> progress.millilitres
        BadgeKind.TAGS -> progress.tagScans.toLong()
        BadgeKind.PERFECT -> progress.perfectDays.toLong()
    }

    fun earned(progress: HabitProgress) = value(progress) >= target

    companion object {
        fun byId(id: String) = entries.firstOrNull { it.name == id }
    }
}

/** Counts [day] toward a habit's streak; a repeated day changes nothing. */
internal fun HabitStats.countDay(day: LocalDate): HabitStats = when {
    streakEnd == day || (streakEnd != null && day.isBefore(streakEnd)) -> this
    streakEnd == day.minusDays(1) -> (streak + 1).let { copy(streak = it, streakEnd = day, best = maxOf(best, it), days = days + 1) }
    else -> copy(streak = 1, streakEnd = day, best = maxOf(best, 1), days = days + 1)
}

private fun HabitProgress.award(now: Long, celebrate: Boolean): HabitProgress {
    val fresh = Badge.entries.filter { it.name !in badges && it.earned(this) }.map { it.name }
    if (fresh.isEmpty()) return this
    return copy(badges = badges + fresh.associateWith { now }, unseen = if (celebrate) unseen + fresh else unseen)
}

/**
 * Records one confirmed completion. [dayComplete] says whether the habit's daily target is now met;
 * [activeHabits] are the habits with reminders on, used for perfect days.
 */
internal fun HabitProgress.recordCompletion(
    habitId: String, day: LocalDate, millilitres: Int?, withTag: Boolean, dayComplete: Boolean,
    activeHabits: Set<String>, now: Long
): HabitProgress {
    var stats = stats(habitId).let {
        it.copy(completions = it.completions + 1, millilitres = it.millilitres + (millilitres ?: 0),
            tagScans = it.tagScans + if (withTag) 1 else 0)
    }
    val newGoal = dayComplete && stats.countDay(day) != stats
    if (dayComplete) stats = stats.countDay(day)
    var next = copy(habits = habits + (habitId to stats))
    // The goal is celebrated once, on the completion that first meets it today.
    if (newGoal) next = next.copy(goalsReached = next.goalsReached.filterValues { it == day } + (habitId to day))
    if (dayComplete && next.lastPerfectDay != day && activeHabits.isNotEmpty() &&
        activeHabits.all { next.stats(it).streakEnd == day }) {
        next = next.copy(perfectDays = next.perfectDays + 1, lastPerfectDay = day)
    }
    return next.award(now, celebrate = true)
}

/**
 * Builds a starting record from the logs this phone still keeps, so existing users see their recent streaks.
 * Water days use the current goal. Badges earned this way are not celebrated.
 */
internal fun progressFromLogs(
    logs: List<HabitLogEntry>, waterGoalMl: Int, now: Long, zone: ZoneId = ZoneId.systemDefault()
): HabitProgress {
    val habits = logs.groupBy { it.habitId }.mapValues { (habitId, entries) ->
        var stats = HabitStats(
            completions = entries.size,
            millilitres = entries.sumOf { (it.millilitres ?: 0).toLong() },
            tagScans = entries.count { it.tagLabel != null }
        )
        entries.groupBy { it.localDate(zone) }.toSortedMap().forEach { (day, dayEntries) ->
            val complete = habitId != Habit.WATER.id || dayEntries.sumOf { it.millilitres ?: 0 } >= waterGoalMl
            if (complete) stats = stats.countDay(day)
        }
        stats
    }
    return HabitProgress(habits).award(now, celebrate = false)
}

/** Combines two records: totals and bests take the larger value, the later streak wins and badges are kept. */
internal fun mergeProgress(phone: HabitProgress, backup: HabitProgress): HabitProgress {
    val habits = (phone.habits.keys + backup.habits.keys).associateWith { id ->
        val a = phone.stats(id)
        val b = backup.stats(id)
        val later = when {
            a.streakEnd == null -> b
            b.streakEnd == null -> a
            b.streakEnd.isAfter(a.streakEnd) || (b.streakEnd == a.streakEnd && b.streak > a.streak) -> b
            else -> a
        }
        HabitStats(
            streak = later.streak, streakEnd = later.streakEnd, best = maxOf(a.best, b.best, later.streak),
            days = maxOf(a.days, b.days), completions = maxOf(a.completions, b.completions),
            millilitres = maxOf(a.millilitres, b.millilitres), tagScans = maxOf(a.tagScans, b.tagScans)
        )
    }
    val badges = (phone.badges.keys + backup.badges.keys).associateWith { id ->
        listOfNotNull(phone.badges[id], backup.badges[id]).min()
    }
    val lastPerfect = listOfNotNull(phone.lastPerfectDay, backup.lastPerfectDay).maxOrNull()
    return HabitProgress(habits, maxOf(phone.perfectDays, backup.perfectDays), lastPerfect, badges, phone.unseen, phone.goalsReached)
}

internal fun encodeProgress(progress: HabitProgress): String = JSONObject().apply {
    put("habits", JSONObject().apply {
        for ((id, stats) in progress.habits.toSortedMap()) put(id, JSONObject().apply {
            put("streak", stats.streak)
            stats.streakEnd?.let { put("streakEnd", it.toString()) }
            put("best", stats.best)
            put("days", stats.days)
            put("completions", stats.completions)
            put("ml", stats.millilitres)
            put("tagScans", stats.tagScans)
        })
    })
    put("perfectDays", progress.perfectDays)
    progress.lastPerfectDay?.let { put("lastPerfectDay", it.toString()) }
    put("badges", JSONObject().apply { for ((id, time) in progress.badges.toSortedMap()) put(id, time) })
    put("unseen", org.json.JSONArray(progress.unseen.sorted()))
    put("goalsReached", JSONObject().apply { for ((id, day) in progress.goalsReached.toSortedMap()) put(id, day.toString()) })
}.toString()

/** Strict decoder used for backups; unknown badge ids from newer versions are dropped. */
internal fun decodeProgress(encoded: String): HabitProgress {
    require(encoded.length <= 256 * 1024)
    val json = JSONObject(encoded)
    fun count(value: Long, max: Long) = value.also { require(it in 0..max) }
    val habitsJson = json.getJSONObject("habits")
    require(habitsJson.length() <= 500)
    val habits = habitsJson.keys().asSequence().associateWith { id ->
        require(id.length in 1..64)
        val h = habitsJson.getJSONObject(id)
        val stats = HabitStats(
            streak = count(h.getLong("streak"), 100_000).toInt(),
            streakEnd = h.optString("streakEnd").takeIf { it.isNotEmpty() }?.let(LocalDate::parse),
            best = count(h.getLong("best"), 100_000).toInt(),
            days = count(h.getLong("days"), 100_000).toInt(),
            completions = count(h.getLong("completions"), 10_000_000).toInt(),
            millilitres = count(h.getLong("ml"), 10_000_000_000),
            tagScans = count(h.getLong("tagScans"), 10_000_000).toInt()
        )
        require(stats.streak <= stats.best && (stats.streak == 0 || stats.streakEnd != null))
        stats
    }
    val badgesJson = json.optJSONObject("badges") ?: JSONObject()
    val badges = badgesJson.keys().asSequence().filter { Badge.byId(it) != null }
        .associateWith { count(badgesJson.getLong(it), Long.MAX_VALUE) }
    val unseenJson = json.optJSONArray("unseen")
    val unseen = (0 until (unseenJson?.length() ?: 0)).map { unseenJson!!.getString(it) }.filter { it in badges }.toSet()
    return HabitProgress(
        habits = habits,
        perfectDays = count(json.optLong("perfectDays"), 100_000).toInt(),
        lastPerfectDay = json.optString("lastPerfectDay").takeIf { it.isNotEmpty() }?.let(LocalDate::parse),
        badges = badges,
        unseen = unseen,
        goalsReached = json.optJSONObject("goalsReached")?.let { goals ->
            goals.keys().asSequence().filter { it.length in 1..64 }.take(500)
                .associateWith { LocalDate.parse(goals.getString(it)) }
        }.orEmpty()
    )
}

/** "5-day streak", "1 day" etc. */
internal fun streakText(days: Int) = if (days == 1) "1-day streak" else "$days-day streak"
