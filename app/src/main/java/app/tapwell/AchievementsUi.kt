package app.tapwell

import android.app.Activity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun shareCardColors(): CardColors = MaterialTheme.colorScheme.let {
    CardColors(it.primaryContainer.toArgb(), it.onPrimaryContainer.toArgb(), it.primary.toArgb())
}

/** Decorative emoji: TalkBack reads the text next to it instead. */
@Composable
private fun Emoji(emoji: String, size: Int, modifier: Modifier = Modifier) {
    Text(emoji, modifier.clearAndSetSemantics { }, fontSize = size.sp)
}

/** The streak line on a habit card, with a share link while a streak is alive. */
@Composable
internal fun HabitStreak(activity: Activity, habit: Habit, stats: HabitStats, today: LocalDate) {
    val current = stats.current(today)
    if (current == 0 && stats.best == 0) return
    val colors = shareCardColors()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Emoji(if (current > 0) "🔥" else "💤", 28)
        Column(Modifier.weight(1f)) {
            Text(if (current > 0) streakText(current) else "Streak paused", style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold)
            Text(
                when {
                    current > 0 && stats.atRisk(today) ->
                        if (habit == Habit.WATER) "Reach today’s goal to keep it going" else "Log it today to keep it going"
                    current > 0 -> "Done for today · best ${stats.best} ${if (stats.best == 1) "day" else "days"}"
                    else -> "Best ${stats.best} ${if (stats.best == 1) "day" else "days"} · start a new one today"
                },
                style = MaterialTheme.typography.bodySmall
            )
        }
        if (current > 0) {
            TextButton(onClick = {
                shareMoment(activity, ShareMoment.Streak(habit.title, current, stats.best, stats.completions), colors)
            }) { Text("Share") }
        }
    }
}

/** A compact Achievements entry for the Habits page. */
@Composable
internal fun AchievementsSummary(progress: HabitProgress, onOpen: () -> Unit) {
    val earned = Badge.entries.filter { it.name in progress.badges }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(28.dp)) {
        Row(
            Modifier.fillMaxWidth().progressFill(earned.size.toFloat() / Badge.entries.size, MaterialTheme.colorScheme.primaryContainer)
                .clickable(onClickLabel = "Open achievements", role = Role.Button, onClick = onOpen)
                .padding(20.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Emoji(earned.lastOrNull()?.emoji ?: "🏆", 36, Modifier.alpha(if (earned.isEmpty()) .4f else 1f))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Achievements", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (earned.isEmpty()) "Log a habit to earn your first badge"
                    else "${earned.size} of ${Badge.entries.size} badges · best streak ${progress.bestStreak} " +
                        if (progress.bestStreak == 1) "day" else "days",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            TapIcon(Symbol.CHEVRON, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun earnedDate(time: Long) = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
    .format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))

private fun badgeProgressText(badge: Badge, value: Long): String = when (badge.kind) {
    BadgeKind.WATER -> "%.1f of %,d L".format(value / 1000.0, badge.target / 1000)
    else -> "${"%,d".format(minOf(value, badge.target))} of ${"%,d".format(badge.target)}"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AchievementsSheet(activity: Activity, store: Store, now: Long, dismiss: () -> Unit) {
    val revision by store.revision.collectAsState()
    val progress = remember(revision) { store.progress() }
    val today = localDay(now, ZoneId.systemDefault())
    val colors = shareCardColors()
    ModalBottomSheet(onDismissRequest = dismiss) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("Achievements", style = MaterialTheme.typography.headlineSmall)
            Text("Streaks count a day once its goal is met: Water when you reach your daily goal, other habits with their first log. Everything here stays on this phone unless you share it.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Stat("${progress.bestStreak}", "best streak", Modifier.weight(1f))
                Stat("%,d".format(progress.completions), "logged", Modifier.weight(1f))
                Stat("${progress.perfectDays}", "perfect days", Modifier.weight(1f))
            }

            Text("Streaks", style = MaterialTheme.typography.titleMedium)
            store.habits().forEach { habit ->
                val stats = progress.stats(habit.id)
                val current = stats.current(today)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(habit.title, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            if (stats.completions == 0) "Not logged yet"
                            else "${if (current > 0) "🔥 ${streakText(current)}" else "No current streak"} · best ${stats.best} · logged ${"%,d".format(stats.completions)}×",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (current > 0) TextButton(onClick = {
                        shareMoment(activity, ShareMoment.Streak(habit.title, current, stats.best, stats.completions), colors)
                    }) { Text("Share") }
                }
            }

            Text("Badges", style = MaterialTheme.typography.titleMedium)
            Badge.entries.chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { badge ->
                        BadgeTile(badge, progress, Modifier.weight(1f)) { earnedAt ->
                            shareMoment(activity, ShareMoment.BadgeEarned(badge, earnedAt), colors)
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun Stat(value: String, label: String, modifier: Modifier) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(20.dp), modifier = modifier) {
        Column(Modifier.padding(vertical = 14.dp, horizontal = 8.dp).semantics(mergeDescendants = true) { },
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(label, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun BadgeTile(badge: Badge, progress: HabitProgress, modifier: Modifier, share: (Long) -> Unit) {
    val earnedAt = progress.badges[badge.name]
    val value = badge.value(progress)
    val earned = earnedAt != null
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (earned) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(20.dp), modifier = modifier
    ) {
        val fraction = if (earned) 1f else (value.toFloat() / badge.target).coerceIn(0f, 1f)
        Column(
            Modifier.heightIn(min = 152.dp)
                .progressFill(fraction, MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (earned) 1f else .6f))
                .then(if (earned) Modifier.clickable(onClickLabel = "Share badge", role = Role.Button) { share(earnedAt!!) } else Modifier)
                .padding(14.dp)
                .semantics(mergeDescendants = true) {
                    contentDescription = "${badge.title}. ${badge.detail} " +
                        if (earned) "Earned ${earnedDate(earnedAt!!)}." else "Locked, ${badgeProgressText(badge, value)}."
                },
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Emoji(badge.emoji, 30, Modifier.alpha(if (earned) 1f else .35f))
            Text(badge.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(badge.detail, style = MaterialTheme.typography.bodySmall)
            if (earned) {
                Text("Earned ${earnedDate(earnedAt!!)} · Share", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary)
            } else {
                Text("${badgeProgressText(badge, value)} · ${(fraction * 100).toInt()}%", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * Celebrates, once, a daily goal reached today and any newly earned badges, wherever the completion happened.
 * [onDone] runs when it closes, or straight away when there's nothing to celebrate.
 */
@Composable
internal fun Celebration(activity: Activity, store: Store, onDone: () -> Unit = {}) {
    val revision by store.revision.collectAsState()
    val progress = remember(revision) { store.progress() }
    val today = localDay(System.currentTimeMillis(), ZoneId.systemDefault())
    val goals = progress.goalsToCelebrate(today).mapNotNull(store::habit)
    val fresh = Badge.entries.filter { it.name in progress.unseen }
    if (goals.isEmpty() && fresh.isEmpty()) {
        if (progress.goalsReached.isNotEmpty()) LaunchedEffect(Unit) { store.markCelebrated() } // Stale goals from earlier days.
        LaunchedEffect(Unit) { onDone() }
        return
    }
    val colors = shareCardColors()
    val goal = goals.firstOrNull()
    val goalMoment = goal?.let { habit ->
        val stats = progress.stats(habit.id)
        val detail = if (habit == Habit.WATER) {
            val settings = store.habitSettings(habit)
            "${waterAmount(activity, store.habitState(habit).loggedMl)} of ${waterAmount(activity, settings.goalMl)}"
        } else "Done today"
        ShareMoment.GoalReached(habit.title, detail, stats.current(today))
    }
    val badge = fresh.lastOrNull()
    val heroEmoji = if (goalMoment != null) "🎉" else badge!!.emoji
    val pop = remember(heroEmoji) { Animatable(.6f) }
    val popSpec = TapMotion.spatial<Float>()
    LaunchedEffect(heroEmoji) { pop.animateTo(1f, popSpec) }
    fun close() {
        store.markCelebrated()
        onDone()
    }
    AlertDialog(
        onDismissRequest = ::close,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Emoji(heroEmoji, 56, Modifier.graphicsLayer { scaleX = pop.value; scaleY = pop.value })
                Text(when {
                    goalMoment != null -> "Daily goal reached!"
                    fresh.size == 1 -> "Badge unlocked!"
                    else -> "${fresh.size} badges unlocked!"
                })
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                goalMoment?.let { moment ->
                    Column {
                        Text(goals.joinToString(" · ") { it.title }, style = MaterialTheme.typography.titleMedium)
                        Text(moment.detail + if (moment.streak >= 2) " · 🔥 ${streakText(moment.streak)}" else "",
                            style = MaterialTheme.typography.bodyMedium)
                    }
                    if (fresh.isNotEmpty()) Text(if (fresh.size == 1) "Also unlocked" else "Also unlocked ${fresh.size} badges",
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
                fresh.reversed().forEach { item ->
                    Column {
                        Text("${item.emoji} ${item.title}", style = MaterialTheme.typography.titleMedium)
                        Text(item.detail, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = ::close) { Text("Nice!") } },
        dismissButton = {
            TextButton(onClick = {
                shareMoment(activity, goalMoment
                    ?: ShareMoment.BadgeEarned(badge!!, progress.badges[badge.name] ?: System.currentTimeMillis()), colors)
                close()
            }) { Text("Share") }
        }
    )
}

/** A short streak suffix for completion notices, once today has counted. */
internal fun streakNotice(store: Store, habit: Habit, now: Long = System.currentTimeMillis()): String {
    val today = localDay(now, ZoneId.systemDefault())
    val stats = store.progress().stats(habit.id)
    val current = stats.current(today)
    return if (current >= 2 && stats.streakEnd == today) " · 🔥 ${streakText(current)}" else ""
}
