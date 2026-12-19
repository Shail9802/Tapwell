package app.tapwell

import androidx.compose.foundation.relocation.bringIntoViewRequester

import androidx.compose.ui.semantics.onClick

import androidx.compose.ui.semantics.role

import androidx.compose.ui.semantics.contentDescription

import androidx.compose.ui.semantics.clearAndSetSemantics

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.size
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

private enum class Tab(val title: String, val subtitle: String, val symbol: Symbol) {
    FOCUS("Focus", "A little space from your apps", Symbol.LOCK),
    HABITS("Habits", "Small routines, one tap at a time", Symbol.HABITS),
    SLEEP("Sleep", "A steadier bedtime routine", Symbol.SLEEP),
    STATS("Activity", "Your day at a glance", Symbol.CHART),
    SETUP("Settings", "Reminders, tags and permissions", Symbol.SETTINGS)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Dashboard(activity: MainActivity) {
    val store = activity.store
    val now = liveNow(store)
    var tab by rememberSaveable {
        mutableStateOf(when (activity.intent.getStringExtra("open_tab")) { "STATS" -> Tab.STATS; "HABITS" -> Tab.HABITS; else -> Tab.FOCUS })
    }
    var setupSection by rememberSaveable { mutableStateOf("Reminders") }
    val requestedTab = activity.requestedTab
    LaunchedEffect(requestedTab) {
        if (requestedTab == "HABITS") tab = Tab.HABITS
        activity.requestedTab = null
    }
    var tagSlot by remember { mutableStateOf<TagSlot?>(null) }
    val revision = activity.permissionRevision
    val storeRevision by store.revision.collectAsState()
    val blockerMode = remember(storeRevision) { store.focusBlocker() }
    // Android binds or drops the Accessibility service a moment after a change, without telling the app; look again every 2 s.
    val runningBlocker = remember(revision, blockerMode, now / 2_000) { FocusBlocking.running(activity) }
    val blocker = runningBlocker != null
    // Adding the first lock, removing the last one or changing the method starts or stops the Usage access blocker.
    val watcherWanted = remember(storeRevision, revision) { FocusWatcher.wanted(activity) }
    LaunchedEffect(watcherWanted) { FocusWatcher.sync(activity) }
    val nfc = remember(revision) { activity.nfcReady() }
    val notify = remember(revision) { Reminders.notificationsAllowed(activity) }
    val alarms = remember(revision) { Reminders.exactAllowed(activity) }
    val popups = remember(revision) { Settings.canDrawOverlays(activity) }
    var editingHabit by rememberSaveable { mutableStateOf<String?>(null) }
    val topBar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    // Each destination starts with its full title, even if the previous one was scrolled.
    LaunchedEffect(tab) {
        topBar.state.heightOffset = 0f
        topBar.state.contentOffset = 0f
    }

    Scaffold(
        modifier = Modifier.nestedScroll(topBar.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(tab.title) },
                subtitle = { Text(tab.subtitle) },
                scrollBehavior = topBar
            )
        },
        floatingActionButton = {
            if (tab == Tab.HABITS) {
                // The Expressive FAB doesn't expose its text to accessibility services, so name it explicitly.
                ExtendedFloatingActionButton(
                    onClick = { editingHabit = "" },
                    modifier = Modifier.clearAndSetSemantics {
                        contentDescription = "Add habit"
                        role = Role.Button
                        onClick(label = "Add habit") { editingHabit = ""; true }
                    },
                    icon = { TapIcon(Symbol.PLUS) },
                    text = { Text("Add habit") }
                )
            }
        },
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { item ->
                    val iconScale by animateFloatAsState(if (tab == item) 1.08f else 1f,
                        TapMotion.fastSpatial(), label = "navigation icon")
                    NavigationBarItem(
                        selected = tab == item,
                        onClick = { tab = item },
                        icon = { TapIcon(item.symbol, Modifier.graphicsLayer { scaleX = iconScale; scaleY = iconScale }) },
                        label = { Text(item.title) }
                    )
                }
            }
        }
    ) { insets ->
        val effectsIn = TapMotion.effects<Float>()
        val effectsOut = TapMotion.fastEffects<Float>()
        val slideIn = TapMotion.calm<androidx.compose.ui.unit.IntOffset>()
        AnimatedContent(targetState = tab, transitionSpec = {
            (fadeIn(effectsIn) + slideInVertically(slideIn) { it / 24 }) togetherWith fadeOut(effectsOut)
        }, label = "destination") { destination ->
            Column(
                Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                when (destination) {
                    Tab.FOCUS -> FocusPage(activity, now, blocker, runningBlocker,
                        onSetup = { setupSection = "Access"; tab = Tab.SETUP }, manageTags = { tagSlot = it })
                    Tab.HABITS -> HabitsPage(
                        activity, now, notify, alarms, editingId = editingHabit, onEdit = { editingHabit = it },
                        onSetup = { setupSection = "Access"; tab = Tab.SETUP }, manageTags = { tagSlot = it }
                    )
                    Tab.STATS -> ActivityPage(activity, now)
                    Tab.SLEEP -> SleepRoutine(activity, now)
                    Tab.SETUP -> SetupPage(
                        activity, blocker, blockerMode, runningBlocker, nfc, notify, alarms, popups,
                        section = setupSection, onSectionChange = { setupSection = it }, manageTags = { tagSlot = it }
                    )
                }
                // Room to scroll the last card clear of the floating Add habit button.
                if (destination == Tab.HABITS) Spacer(Modifier.height(72.dp))
            }
        }
    }
    tagSlot?.let { ManageTagsDialog(activity, it, dismiss = { tagSlot = null }) }
    activity.Scanner()
    activity.pendingRestore?.let { file -> RestoreDialog(activity, file, dismiss = { activity.pendingRestore = null }) }
    if (activity.pendingRestore == null) Celebration(activity, store)
}

@Composable
private fun FocusPage(activity: MainActivity, now: Long, blocker: Boolean, runningBlocker: FocusBlocker?, onSetup: () -> Unit, manageTags: (TagSlot) -> Unit) {
    val store = activity.store
    val locks = store.locks(now)
    val paired = store.hasTags(TagRole.FOCUS.slot)
    val ordered = remember(locks) { locks.map { it to targetLabel(activity, it) }.sortedBy { it.second.lowercase() } }
    val work = store.work()
    val workLeft = store.workAccessLeft(now)
    var showApps by remember { mutableStateOf(false) }
    var workDialog by remember { mutableStateOf(false) }
    var durationDialog by remember { mutableStateOf(false) }
    var removeTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var addTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var limitTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var menuTarget by remember { mutableStateOf<String?>(null) }
    val colors = MaterialTheme.colorScheme

    FeatureCard(
        Symbol.LOCK,
        when {
            !blocker -> "Turn on app blocking"
            !paired -> "Pair a Focus tag"
            locks.isEmpty() -> "Choose apps to lock"
            else -> "Focus lock is on"
        },
        when {
            !blocker -> when (store.focusBlocker()) {
                FocusBlocker.ACCESSIBILITY -> "Tapwell needs Accessibility access to stop locked apps from opening."
                FocusBlocker.ON_DEMAND -> "Tapwell needs Usage access and a one-time permission to stop locked apps from opening."
                FocusBlocker.USAGE -> "Tapwell needs Usage access and Display over other apps to stop locked apps from opening."
            }
            !paired -> "Locked apps open only after you scan your Focus tag. Pair one to finish setting up."
            locks.isEmpty() -> "Add an app below. It will open only after you scan your Focus tag."
            else -> "${locks.size} locked · each scan opens an app for ${store.unlockMinutes()} min"
        }
    ) {
        when {
            !blocker -> ExpressiveAction(onClick = onSetup, modifier = Modifier.fillMaxWidth()) { Text("Set up app blocking") }
            !paired -> ExpressiveAction(onClick = { manageTags(TagRole.FOCUS.slot) }, modifier = Modifier.fillMaxWidth()) { Text("Pair Focus tag") }
            else -> FilledTonalButton(onClick = { durationDialog = true }) { Text("Change unlock time") }
        }
    }

    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Locked apps", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        FilledTonalButton(onClick = { showApps = true }, contentPadding = PaddingValues(start = 12.dp, end = 16.dp)) {
            TapIcon(Symbol.PLUS, Modifier.size(18.dp))
            Text("Add app", Modifier.padding(start = 8.dp))
        }
    }
    Surface(color = colors.surfaceContainerLow, shape = MaterialTheme.shapes.large) {
        if (ordered.isEmpty()) {
            Text(
                "No apps locked yet. Add an app, or add YouTube Shorts to block only Shorts and keep the rest of YouTube.",
                Modifier.fillMaxWidth().padding(20.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant
            )
        } else Column(Modifier.padding(vertical = 8.dp)) {
            ordered.forEachIndexed { index, (target, name) ->
                if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = colors.outlineVariant)
                val removal = store.removalLeft(target, now)
                val access = store.accessLeft(target, now)
                val limit = store.dailyLimit(target)
                val status = when {
                    removal > 0 -> "Leaves Focus in ${timeLeft(removal)}"
                    access > 0 -> "Open now · ${timeLeft(access)} left"
                    target == SHORTS && runningBlocker == FocusBlocker.USAGE -> "Shorts only · not blocked with Usage access"
                    target == SHORTS -> "Shorts only"
                    else -> "Whole app"
                } + if (limit > 0) " · $limit min a day" else ""
                ListItem(
                    headlineContent = { Text(name) },
                    supportingContent = { Text(status, color = if (removal > 0) colors.tertiary else colors.onSurfaceVariant) },
                    trailingContent = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (removal > 0) TextButton(onClick = { store.cancelRemoval(target) }) { Text("Keep") }
                            Box {
                                IconButton(onClick = { menuTarget = target }) {
                                    Icon(painterResource(Symbol.MORE.drawable), contentDescription = "Options for $name")
                                }
                                DropdownMenu(expanded = menuTarget == target, onDismissRequest = { menuTarget = null }) {
                                    DropdownMenuItem(
                                        text = { Text(if (limit > 0) "Change daily limit" else "Set a daily limit") },
                                        onClick = { menuTarget = null; limitTarget = target }
                                    )
                                    if (removal > 0) DropdownMenuItem(
                                        text = { Text("Keep in Focus") },
                                        onClick = { menuTarget = null; store.cancelRemoval(target) }
                                    ) else DropdownMenuItem(
                                        text = { Text("Remove from Focus") },
                                        onClick = { menuTarget = null; removeTarget = target to name }
                                    )
                                }
                            }
                        }
                    },
                    colors = ListItemDefaults.colors(containerColor = colors.surfaceContainerLow),
                    modifier = Modifier.padding(start = 4.dp)
                )
            }
        }
    }
    FeatureCard(
        Symbol.PLACE, "Work break",
        when {
            workLeft > 0 -> "Your apps are open for ${timeLeft(workLeft)}."
            work.enabled -> "One ${work.minutes}-minute break per work window. Start it from a locked app while you’re at work."
            else -> "Allow one timed break during work hours, checked against your work location."
        },
        emphasized = false
    ) {
        FilledTonalButton(onClick = { workDialog = true }) { Text(if (work.enabled) "Edit work break" else "Set up work break") }
    }

    if (showApps) AppPicker(activity, locks, dismiss = { showApps = false }) { target ->
        showApps = false
        addTarget = target
    }
    addTarget?.let { target ->
        val name = targetLabel(activity, target)
        AlertDialog(
            onDismissRequest = { addTarget = null },
            title = { Text("Lock $name?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("$name will open only after you scan your Focus tag. Removing it later also needs your tag and a two-hour wait.")
                    Text("Keep apps you might need in an emergency, such as calls, messages, maps or payments, unlocked.",
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    store.addLock(target)
                    addTarget = null
                }) { Text("Lock app") }
            },
            dismissButton = { TextButton(onClick = { addTarget = null }) { Text("Cancel") } }
        )
    }
    limitTarget?.let { target ->
        DailyLimitDialog(activity, target, dismiss = { limitTarget = null })
    }
    if (durationDialog) DurationDialog(store.unlockMinutes(), dismiss = { durationDialog = false }) { minutes ->
        durationDialog = false
        activity.scanRole(TagRole.FOCUS, "Scan your Focus tag", "Scan your tag to change how long each unlock lasts.") {
            store.saveUnlockMinutes(minutes)
        }
    }
    if (workDialog) WorkDialog(activity, work, dismiss = { workDialog = false }) { settings ->
        workDialog = false
        activity.scanRole(TagRole.FOCUS, "Scan your Focus tag", "Scan your tag to save your work break.") {
            store.saveWork(settings)
        }
    }
    removeTarget?.let { (target, name) ->
        AlertDialog(
            onDismissRequest = { removeTarget = null },
            title = { Text("Remove $name from Focus?") },
            text = { Text("Scan your Focus tag to start a two-hour wait. $name stays locked until the wait ends, and you can keep it in Focus any time before then.") },
            confirmButton = {
                TextButton(onClick = {
                    removeTarget = null
                    activity.scanRole(TagRole.FOCUS, "Scan your Focus tag", "Scan your tag to start the two-hour wait.") {
                        store.queueRemoval(target)
                    }
                }) { Text("Scan Focus tag") }
            },
            dismissButton = { TextButton(onClick = { removeTarget = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ActivityPage(activity: MainActivity, now: Long) {
    val store = activity.store
    val revision by store.revision.collectAsState()
    var days by rememberSaveable { mutableStateOf(1) }
    val today = localDay(now, ZoneId.systemDefault())
    val history = remember(today, days, revision) {
        (days - 1 downTo 0).associate { offset ->
            val date = today.minusDays(offset.toLong())
            date to store.activityCounts(date)
        }
    }
    val totals = remember(history) {
        val counts = mutableMapOf<String, MutableMap<ActivityCount, Int>>()
        for (day in history.values) {
            for ((id, activity) in day) {
                val total = counts.getOrPut(id) { mutableMapOf() }
                for ((metric, count) in activity) total[metric] = (total[metric] ?: 0) + count
            }
        }
        counts
    }
    ChoiceSegments(listOf(1 to "Today", 7 to "Last 7 days"), days) { days = it }
    SectionTitle("Focus apps")
    val lockedTargets = store.locks(now)
    FocusUsageCharts(activity, lockedTargets, history.keys.toList(), now)
    val colors = MaterialTheme.colorScheme
    ActivityChart(
        title = "Focus activity",
        history = history,
        metrics = listOf(
            ChartMetric(ActivityCount.FOCUS_PROMPT, "Lock screens", colors.primary),
            ChartMetric(ActivityCount.FOCUS_LEFT, "Walked away", colors.tertiary),
            ChartMetric(ActivityCount.FOCUS_OPENED, "Opened", colors.secondary)
        )
    )
    val targets = (lockedTargets + totals.filterValues { ActivityCount.FOCUS_PROMPT in it }.keys)
        .sortedBy { targetLabel(activity, it).lowercase() }
    if (targets.isNotEmpty()) Surface(color = colors.surfaceContainerLow, shape = MaterialTheme.shapes.large) {
        Column(Modifier.padding(vertical = 8.dp)) {
            targets.forEachIndexed { index, target ->
                if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = colors.outlineVariant)
                val counts = totals[target].orEmpty()
                val prompts = counts[ActivityCount.FOCUS_PROMPT] ?: 0
                ListItem(
                    headlineContent = { Text(targetLabel(activity, target)) },
                    supportingContent = {
                        Text(if (prompts == 0) "Not opened ${if (days == 1) "today" else "this week"}"
                            else "$prompts ${if (prompts == 1) "lock screen" else "lock screens"} · " +
                                "${counts[ActivityCount.FOCUS_LEFT] ?: 0} walked away · ${counts[ActivityCount.FOCUS_OPENED] ?: 0} opened")
                    },
                    colors = ListItemDefaults.colors(containerColor = colors.surfaceContainerLow),
                    modifier = Modifier.padding(start = 4.dp)
                )
            }
        }
    }
    SectionTitle("Habits")
    ActivityChart(
        title = "Habit activity",
        history = history,
        metrics = listOf(
            ChartMetric(ActivityCount.HABIT_REMINDER, "Reminders", colors.primary),
            ChartMetric(ActivityCount.HABIT_DONE, "Logged", colors.tertiary),
            ChartMetric(ActivityCount.HABIT_EARLY, "Logged early", colors.secondary),
            ChartMetric(ActivityCount.HABIT_NFC_SCAN, "Tag scans", colors.outline)
        ),
        footnote = "A reminder counts once when a habit becomes due. Repeats and quiet hours don’t add to it. Counts stay on this phone."
    )
    val logGroups = remember(today, days, revision) {
        groupHabitLogs(habitLogsInRange(store.habitLogs(), today.minusDays((days - 1).toLong()), today), store.habits())
    }
    for (group in logGroups) {
        HabitLogSection(activity, group, totals[group.habitId].orEmpty(), today = days == 1)
    }
    HabitInsightsSection(activity, now)
}

/** A heading that starts a new part of a page, a step above the cards below it. */
@Composable
internal fun SectionTitle(text: String) {
    Text(text, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleLarge)
}

@Composable
private fun HabitsPage(
    activity: MainActivity, now: Long, notify: Boolean, alarms: Boolean,
    editingId: String?, onEdit: (String?) -> Unit, onSetup: () -> Unit,
    manageTags: (TagSlot) -> Unit
) {
    val store = activity.store
    var achievements by rememberSaveable { mutableStateOf(false) }
    val revision by store.revision.collectAsState()
    val progress = remember(revision) { store.progress() }
    if (!notify || !alarms) {
        Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = MaterialTheme.shapes.large) {
            ListItem(
                leadingContent = { TapIcon(Symbol.WARNING) },
                headlineContent = { Text(if (!notify) "Notifications are off" else "Reminders may arrive late") },
                supportingContent = {
                    Text(if (!notify) "Allow notifications so Tapwell can remind you." else "Allow Alarms & reminders so they arrive on time.")
                },
                trailingContent = { TextButton(onClick = onSetup) { Text("Fix") } },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)
            )
        }
    }
    store.habits().forEach { habit ->
        androidx.compose.runtime.key(habit.id) {
            // A widget tap opens this habit: scroll its card into view, ready for a tag scan.
            val bring = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
            val requested = activity.requestedHabit == habit.id
            LaunchedEffect(requested) {
                if (requested) {
                    kotlinx.coroutines.delay(300)
                    bring.bringIntoView()
                    activity.requestedHabit = null
                }
            }
            Box(Modifier.bringIntoViewRequester(bring)) {
                HabitCard(activity, habit, now, onConfigure = { onEdit(habit.id) }, onManageTags = { manageTags(habit.tagSlot) })
            }
        }
    }
    MealCard(activity, now)
    BusyTodayCard(activity, now)
    AchievementsSummary(progress, onOpen = { achievements = true })
    if (achievements) AchievementsSheet(activity, store, now, dismiss = { achievements = false })
    editingId?.let { id ->
        val habit = store.habit(id)
        if (id.isEmpty() || habit != null) {
            val settings = habit?.let(store::habitSettings) ?: HabitSettings(enabled = true, needsNfc = false)
            HabitDialog(
                habit, settings, paired = habit != null && store.hasTags(habit.tagSlot),
                dismiss = { onEdit(null) },
                test = {
                    onEdit(null)
                    if (habit != null) activity.testReminder(habit)
                },
                systemReminders = if (habit == null) emptyMap() else ReminderDestination.entries
                    .filter { it.available(activity) }
                    .associate { destination -> destination.label to { destination.open(activity, habit) } },
                delete = {
                    if (habit != null) {
                        store.deleteHabit(habit)
                        Reminders.cancel(activity, habit)
                    }
                    onEdit(null)
                }
            ) { title, updated ->
                store.saveHabit(habit, title, updated)
                onEdit(null)
                Reminders.reconcile(activity)
            }
        } else LaunchedEffect(id) { onEdit(null) }
    }
}

@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun HabitCard(activity: MainActivity, habit: Habit, now: Long, onConfigure: () -> Unit, onManageTags: () -> Unit) {
    val store = activity.store
    val settings = store.habitSettings(habit)
    val state = store.habitState(habit, now)
    val needsPairing = settings.needsNfc && !store.hasTags(habit.tagSlot)
    val zone = ZoneId.systemDefault()
    val meal = store.activeMeal()
    val waterWait = if (habit == Habit.WATER) store.waterWaitUntil(now) else 0L
    val pausedUntil = maxOf(snoozedUntil(store.reminderSnoozes(), now, zone), store.mealPauseUntil(now), waterWait)
    val sleepEnds = quietUntil(store.quietHours(), now, zone)
    val due = state.dueAt in 1..now
    val status = when {
        needsPairing -> "Pair a tag to start"
        !settings.enabled -> "Reminders off · log it any time"
        state.dueAt == 0L -> if (habit == Habit.WATER) "Goal reached for today" else "Done for today"
        due && sleepEnds > now -> "Due · quiet hours until ${formatReminderTime(sleepEnds, now)}"
        due && meal != null -> "Due · waiting while you have ${meal.meal.title.lowercase()}"
        due && waterWait > now && waterWait >= pausedUntil -> "Due · reminders resume after your meal, at ${formatReminderTime(waterWait, now)}"
        due && pausedUntil > now -> "Due · paused until ${formatReminderTime(pausedUntil, now)}"
        due && settings.repeats -> "Due now · reminding every ${durationText(settings.repeatMillis)}"
        due -> "Due now"
        else -> "Next reminder ${reminderWhen(state.dueAt, now)}"
    }
    val symbol = when (habit) {
        Habit.WATER -> Symbol.WATER
        Habit.STAND -> Symbol.STAND
        else -> Symbol.HABITS
    }
    // Every habit card looks the same; the primary container marks only the habit that needs you now.
    FeatureCard(symbol, habit.title, status, emphasized = due && settings.enabled && !needsPairing) {
        if (habit == Habit.WATER) {
            val waterProgress by animateFloatAsState((state.loggedMl.toFloat() / settings.goalMl).coerceIn(0f, 1f),
                TapMotion.calmSlow(), label = "water progress")
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(waterAmount(activity, state.loggedMl), style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Bold)
                Text("of ${waterAmount(activity, settings.goalMl)}", Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.titleMedium)
            }
            LinearWavyProgressIndicator(
                progress = { waterProgress },
                trackColor = androidx.compose.material3.LocalContentColor.current.copy(alpha = .18f),
                modifier = Modifier.fillMaxWidth()
            )
            val servings = (settings.goalMl + settings.servingMl - 1) / settings.servingMl
            Text("${waterAmount(activity, settings.servingMl)} per drink · $servings drinks a day",
                style = MaterialTheme.typography.bodyMedium)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            // With reminders off there is no due time, so only an active habit can be done for the day.
            val done = settings.enabled && state.dueAt == 0L && habit != Habit.WATER
            when {
                needsPairing -> ExpressiveAction(onClick = onManageTags, modifier = Modifier.weight(1f)) { Text("Pair tag") }
                else -> ExpressiveAction(
                    onClick = { activity.log(habit) },
                    enabled = !done,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(when {
                        done -> "Done for today"
                        settings.needsNfc -> "Scan tag"
                        else -> "Mark done"
                    })
                }
            }
            FilledTonalIconButton(
                onClick = onConfigure,
                modifier = Modifier.size(56.dp),
                shape = RoundedCornerShape(16.dp)
            ) {
                Icon(painterResource(Symbol.SETTINGS.drawable), contentDescription = "${habit.title} settings")
            }
        }
        val revision by store.revision.collectAsState()
        val today = localDay(now, zone)
        val stats = remember(revision, habit.id) { store.progress().stats(habit.id) }
        HabitStreak(activity, habit, stats, today)
        val todayEntries = remember(revision, today, habit.id) {
            habitLogDays(store.habitLogs().filter { it.habitId == habit.id }).firstOrNull { it.date == today }?.entries.orEmpty()
        }
        TodayHabitLog(activity, todayEntries, onManageTags = if (settings.needsNfc && !needsPairing) onManageTags else null)
    }
}

@Composable
private fun SetupPage(
    activity: MainActivity, blocker: Boolean, blockerMode: FocusBlocker, runningBlocker: FocusBlocker?,
    nfc: Boolean, notify: Boolean, alarms: Boolean, popups: Boolean,
    section: String, onSectionChange: (String) -> Unit, manageTags: (TagSlot) -> Unit
) {
    val revision by activity.store.revision.collectAsState()
    var appearance by rememberSaveable { mutableStateOf(false) }
    var alertSettings by rememberSaveable { mutableStateOf(false) }
    var nfcAutomation by rememberSaveable { mutableStateOf(false) }
    var googleSync by rememberSaveable { mutableStateOf(false) }
    var waterHealth by rememberSaveable { mutableStateOf(false) }
    var quietHours by rememberSaveable { mutableStateOf(false) }
    var mealSnoozes by rememberSaveable { mutableStateOf(false) }
    var driving by rememberSaveable { mutableStateOf(false) }
    var about by rememberSaveable { mutableStateOf(false) }
    var blockerDialog by rememberSaveable { mutableStateOf(false) }
    var recentScreens by rememberSaveable { mutableStateOf(false) }
    val sections = listOf("Reminders", "Tags", "Access", "App")
    val accessMissing = !blocker || !nfc || !notify || !alarms || !popups
    SecondaryTabRow(
        selectedTabIndex = sections.indexOf(section).coerceAtLeast(0),
        containerColor = Color.Transparent
    ) {
        sections.forEach { name ->
            // The content overload skips Tab's 16 dp side padding, so "Reminders" fits four tabs on a 360 dp phone.
            androidx.compose.material3.Tab(
                selected = section == name,
                onClick = { onSectionChange(name) },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                // Shrinks a little instead of clipping when the display size is large ("Reminders" on a narrow phone).
                val style = MaterialTheme.typography.titleSmall.copy(color = androidx.compose.material3.LocalContentColor.current)
                val label = @Composable {
                    androidx.compose.foundation.text.BasicText(name, style = style, maxLines = 1,
                        autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = androidx.compose.ui.unit.TextUnit(10f, androidx.compose.ui.unit.TextUnitType.Sp), maxFontSize = style.fontSize))
                }
                Box(Modifier.padding(horizontal = 4.dp, vertical = 14.dp)) {
                    if (name == "Access" && accessMissing) BadgedBox(badge = { androidx.compose.material3.Badge() }) { label() }
                    else label()
                }
            }
        }
    }
    Crossfade(section, animationSpec = TapMotion.effects(), label = "settings section") { visibleSection ->
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            when (visibleSection) {
                "Reminders" -> {
                    val store = activity.store
                    val hours = store.quietHours()
                    val meals = Meal.entries.filter { store.mealSnooze(it).enabled }
                    SettingsGroup("When reminders pause") {
                        SettingsRow("Quiet hours",
                            if (hours.enabled) "Paused ${clockText(activity, hours.startMinute)}–${clockText(activity, hours.endMinute)} every night"
                            else "Off · let reminders rest while you sleep", GroupPosition.FIRST) { quietHours = true }
                        SettingsRow("Meal breaks",
                            if (meals.isEmpty()) "Off · pause reminders during lunch and dinner"
                            else meals.joinToString(" · ") { meal ->
                                store.mealSnooze(meal).let { "${meal.title} ${clockText(activity, it.startMinute)}–${clockText(activity, it.endMinute)}" }
                            }, GroupPosition.MIDDLE) { mealSnoozes = true }
                        SettingsRow("While driving", drivingSummary(store.drivingSettings()), GroupPosition.LAST) { driving = true }
                    }
                    SettingsGroup("How reminders feel") {
                        SettingsRow("Sound & vibration",
                            if (store.reminderChime()) "Gentle chime and vibration" else "Vibration only") { alertSettings = true }
                    }
                }
                "Tags" -> SettingsGroup(null) {
                    TagRole.entries.forEachIndexed { index, role ->
                        val count = remember(revision, role) { activity.store.tags(role.slot).size }
                        val detail = when (role) {
                            TagRole.FOCUS -> "Unlocks Focus apps and approves lock changes"
                            TagRole.WATER -> "Logs one drink of water"
                            TagRole.STAND -> "Logs one stand break"
                        }
                        SettingsRow(
                            "${role.title} tags",
                            if (count == 0) "$detail · none paired yet" else "$detail · $count paired",
                            groupPosition(index, TagRole.entries.size)
                        ) { manageTags(role.slot) }
                    }
                }
                "Access" -> {
                    Text("Most of these open Android’s own setting. Tapwell works without the ones you don’t need.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp))
                    SettingsGroup(null) {
                        fun status(ready: Boolean) = if (ready) RowStatus.READY else RowStatus.NEEDED
                        SettingsRow("App blocking", blockerSummary(blockerMode, runningBlocker),
                            GroupPosition.FIRST, status(blocker)) { blockerDialog = true }
                        SettingsRow("NFC", if (nfc) "Ready to scan your tags." else "Turn on NFC to scan your habit and Focus tags.",
                            GroupPosition.MIDDLE, status(nfc)) {
                            activity.openSettings(Intent(Settings.ACTION_NFC_SETTINGS))
                        }
                        SettingsRow("Notifications", if (notify) "Habit reminders can appear." else "Allow notifications so habit reminders can appear.",
                            GroupPosition.MIDDLE, status(notify), activity::requestNotifications)
                        SettingsRow("Alarms & reminders", "Lets reminders arrive on time instead of a few minutes late.",
                            GroupPosition.MIDDLE, status(alarms)) {
                            activity.openSettings(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${activity.packageName}")))
                        }
                        SettingsRow("Pop-up reminders", "Shows the scan prompt over other apps and the lock screen.",
                            GroupPosition.LAST, status(popups)) {
                            activity.openSettings(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${activity.packageName}")))
                        }
                    }
                    SettingsGroup("Troubleshooting") {
                        SettingsRow("Recent app screens", "Which screens Android reports in front, such as whether YouTube Shorts has its own") {
                            recentScreens = true
                        }
                    }
                }
                else -> {
                    ClockFormatSetting()
                    RegionalUnitsSetting()
                    SettingsGroup("Look") {
                        SettingsRow("Colors & app icon", "Follow your wallpaper or use Tapwell’s colors") { appearance = true }
                    }
                    SettingsGroup("Your data") {
                        val googleUser = remember(revision) { activity.store.googleUser() }
                        val lastBackup = remember(revision, googleSync) { activity.backups.lastDriveBackup() }
                        SettingsRow("Backup & restore",
                            if (lastBackup > 0) "Last Drive backup ${timeAgo(lastBackup)}${googleUser?.let { " · ${it.email}" }.orEmpty()}"
                            else "Back up to Google Drive or a file, and restore when you choose", GroupPosition.FIRST) { googleSync = true }
                        SettingsRow("Water sync",
                            if (activity.store.waterExportEnabled()) "On · new drinks go to ${activity.store.waterDestination().title}"
                            else "Off · send confirmed drinks to a health app", GroupPosition.LAST) { waterHealth = true }
                    }
                    SettingsGroup("Tapwell") {
                        SettingsRow("About", "Version, developer and source code", GroupPosition.FIRST) { about = true }
                        SettingsRow("NFC automation", "Turn NFC on automatically with a Samsung routine", GroupPosition.LAST) { nfcAutomation = true }
                    }
                }
            }
        }
    }
    if (quietHours) QuietHoursDialog(activity, dismiss = { quietHours = false })
    if (mealSnoozes) MealBreaksDialog(activity, dismiss = { mealSnoozes = false })
    if (driving) DrivingDialog(activity, dismiss = { driving = false })
    if (alertSettings) ReminderAlertsDialog(activity, dismiss = { alertSettings = false })
    if (appearance) AppearanceDialog(activity, dismiss = { appearance = false })
    if (googleSync) BackupDialog(activity, dismiss = { googleSync = false })
    if (waterHealth) WaterHealthDialog(activity, dismiss = { waterHealth = false })
    if (about) AboutDialog(activity, dismiss = { about = false })
    if (blockerDialog) FocusBlockerDialog(activity, dismiss = { blockerDialog = false })
    if (recentScreens) RecentScreensDialog(activity, dismiss = { recentScreens = false })
    if (nfcAutomation) NfcAutomationDialog(activity, dismiss = { nfcAutomation = false })
}

@Composable
private fun FeatureCard(
    symbol: Symbol,
    title: String,
    description: String,
    emphasized: Boolean = true,
    content: @Composable () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    // Colour changes (a habit becoming due) cross-fade with the non-bouncing effects spring.
    val container by androidx.compose.animation.animateColorAsState(
        if (emphasized) colors.primaryContainer else colors.surfaceContainerLow, TapMotion.effects(), label = "card container")
    val content by androidx.compose.animation.animateColorAsState(
        if (emphasized) colors.onPrimaryContainer else colors.onSurface, TapMotion.effects(), label = "card content")
    Card(
        colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
        shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier.animateContentSize(TapMotion.calm())
    ) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                IconBadge(symbol, prominent = emphasized)
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            Text(description, style = MaterialTheme.typography.bodyMedium)
            content()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppPicker(activity: MainActivity, locks: Set<String>, dismiss: () -> Unit, add: (String) -> Unit) {
    val candidates = remember(locks) { selectableApps(activity).filterNot { it.first in locks } }
    var filter by rememberSaveable { mutableStateOf("") }
    val matches = candidates.filter { it.second.contains(filter.trim(), ignoreCase = true) }
    ModalBottomSheet(onDismissRequest = dismiss) {
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Lock an app", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(horizontal = 8.dp))
            OutlinedTextField(
                value = filter, onValueChange = { filter = it }, label = { Text("Search apps") },
                modifier = Modifier.fillMaxWidth(), singleLine = true
            )
            if (matches.isEmpty()) Text("No apps match “${filter.trim()}”.", Modifier.padding(horizontal = 8.dp, vertical = 16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(Modifier.heightIn(max = 420.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                items(matches, key = { it.first }) { (target, name) ->
                    ListItem(
                        modifier = Modifier.clip(MaterialTheme.shapes.medium)
                            .clickable(onClickLabel = "Lock $name", role = Role.Button) { add(target) },
                        headlineContent = { Text(name) },
                        supportingContent = if (target == SHORTS) {
                            { Text("Blocks only Shorts. The rest of YouTube stays available.") }
                        } else null,
                        trailingContent = { TapIcon(Symbol.PLUS, tint = MaterialTheme.colorScheme.primary) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                    )
                }
            }
        }
    }
}

@Suppress("DEPRECATION")
private fun selectableApps(context: Context): List<Pair<String, String>> {
    val packages = context.packageManager
    val homes = packages.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0
    ).map { it.activityInfo.packageName }.toSet()
    val dialer = context.getSystemService(android.telecom.TelecomManager::class.java).defaultDialerPackage
    val excluded = homes + setOf(context.packageName, YOUTUBE, "com.android.settings", "com.android.systemui", dialer)
    val apps = packages.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
    ).filter { it.activityInfo.packageName !in excluded }.map {
        it.activityInfo.packageName to it.loadLabel(packages).toString()
    }.distinctBy { it.first }
    return (apps + (SHORTS to "YouTube Shorts")).sortedBy { it.second.lowercase() }
}

internal fun targetLabel(context: Context, target: String): String {
    if (target == SHORTS) return "YouTube Shorts"
    if (target == INSTAGRAM) return "Instagram"
    return try {
        val manager = context.packageManager
        manager.getApplicationLabel(manager.getApplicationInfo(target, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        target
    }
}

internal fun timeLeft(millis: Long): String {
    val minutes = (millis + MINUTE - 1) / MINUTE
    return if (minutes >= 60) "${minutes / 60} hr ${minutes % 60} min" else "$minutes min"
}

@Composable
private fun formatReminderTime(millis: Long, now: Long): String {
    val zone = ZoneId.systemDefault()
    val due = Instant.ofEpochMilli(millis).atZone(zone)
    val clock = clockText(androidx.compose.ui.platform.LocalContext.current, due)
    return if (due.toLocalDate() == localDay(now, zone)) clock else "${due.format(ShortDate)} at $clock"
}

/** "at 3:00 PM", "tomorrow at 9:00 AM" or "on Tue, 9 Dec at 9:00 AM", to follow a phrase such as "Next reminder". */
@Composable
private fun reminderWhen(millis: Long, now: Long): String {
    val zone = ZoneId.systemDefault()
    val due = Instant.ofEpochMilli(millis).atZone(zone)
    val clock = clockText(androidx.compose.ui.platform.LocalContext.current, due)
    val today = localDay(now, zone)
    return when (due.toLocalDate()) {
        today -> "at $clock"
        today.plusDays(1) -> "tomorrow at $clock"
        else -> "on ${due.format(ShortDate)} at $clock"
    }
}

@Composable
private fun HabitLogSection(
    context: Context, group: HabitLogGroup, counts: Map<ActivityCount, Int>, today: Boolean
) {
    val days = remember(group.entries) { habitLogDays(group.entries) }
    val todayDate = localDay(System.currentTimeMillis(), ZoneId.systemDefault())
    // The newest day starts open; other days open on demand so a busy week stays scannable.
    var open by rememberSaveable(group.habitId) { mutableStateOf(setOf<String>()) }
    var closed by rememberSaveable(group.habitId) { mutableStateOf(setOf<String>()) }
    UiSection(group.title) {
        Text(
            (counts[ActivityCount.HABIT_REMINDER] ?: 0).let { "$it ${if (it == 1) "reminder" else "reminders"}" } +
                " · ${counts[ActivityCount.HABIT_DONE] ?: 0} logged · ${counts[ActivityCount.HABIT_EARLY] ?: 0} early · " +
                (counts[ActivityCount.HABIT_NFC_SCAN] ?: 0).let { "$it tag ${if (it == 1) "scan" else "scans"}" },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (days.isEmpty()) {
            Text(
                if (today) "Nothing logged today." else "Nothing logged in the last 7 days.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        days.forEachIndexed { index, day ->
            val key = day.date.toString()
            val expanded = if (index == 0) key !in closed else key in open
            HorizontalDivider()
            HabitLogDayHeader(context, day, todayDate, expanded) {
                if (index == 0) closed = if (expanded) closed + key else closed - key
                else open = if (expanded) open - key else open + key
            }
            AnimatedVisibility(expanded, enter = expandIn(), exit = collapseOut()) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    day.entries.forEach { HabitLogEntryRow(context, it) }
                }
            }
        }
    }
}

@Composable
private fun HabitLogDayHeader(
    context: Context, day: HabitLogDay, today: java.time.LocalDate, expanded: Boolean, onToggle: () -> Unit
) {
    val name = when (day.date) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> day.date.format(ShortDate)
    }
    val summary = habitLogDaySummary(context, day)
    Row(
        Modifier.fillMaxWidth()
            .clickable(onClickLabel = if (expanded) "Hide entries" else "Show entries", onClick = onToggle)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(name, style = MaterialTheme.typography.titleSmall)
            Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        ExpandChevron(expanded, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** One chevron that turns in place, so the row around it never shifts. */
@Composable
private fun ExpandChevron(expanded: Boolean, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    val turn by animateFloatAsState(if (expanded) 180f else 0f, TapMotion.fastSpatial(), label = "chevron")
    Icon(painterResource(Symbol.EXPAND.drawable), contentDescription = null, tint = tint,
        modifier = modifier.size(24.dp).rotate(turn))
}

private fun habitLogDaySummary(context: Context, day: HabitLogDay): String {
    val count = day.entries.size
    return if (day.totalMl > 0) "$count ${if (count == 1) "drink" else "drinks"} · ${waterAmount(context, day.totalMl)}"
    else "$count logged"
}

@Composable
private fun HabitLogEntryRow(context: Context, entry: HabitLogEntry) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val time = formatHabitLogTime(context, entry)
            Text(
                if (entry.millilitres != null) "$time · ${waterAmount(context, entry.millilitres)}" else time,
                style = MaterialTheme.typography.bodyLarge
            )
            Text(
                formatHabitLogSource(context, entry),
                style = MaterialTheme.typography.bodyMedium,
                color = LocalContentColor.current.copy(alpha = .72f)
            )
        }
        LogTimingChip(entry)
    }
}

/** How early or late a log was against its reminder, as a small pill the eye can find in a list of times. */
@Composable
private fun LogTimingChip(entry: HabitLogEntry) {
    val colors = MaterialTheme.colorScheme
    val offset = shownDue(entry)?.let { dueOffsetMinutes(entry.time, it) }
    val (text, container, content) = when {
        offset == null && entry.early -> Triple("Early", colors.secondaryContainer, colors.onSecondaryContainer)
        offset == null -> return
        offset == 0 -> Triple("On time", colors.primaryContainer, colors.onPrimaryContainer)
        offset < 0 -> Triple(dueOffsetText(offset), colors.secondaryContainer, colors.onSecondaryContainer)
        else -> Triple(dueOffsetText(offset), colors.tertiaryContainer, colors.onTertiaryContainer)
    }
    Surface(shape = androidx.compose.foundation.shape.CircleShape, color = container, contentColor = content) {
        Text(text, Modifier.padding(horizontal = 10.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

/** Today's entries for one habit, collapsed by default under the habit's own card, with the habit's tag link. */
@Composable
private fun TodayHabitLog(context: Context, entries: List<HabitLogEntry>, onManageTags: (() -> Unit)?) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val day = HabitLogDay(localDay(System.currentTimeMillis(), ZoneId.systemDefault()), entries)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (entries.isEmpty()) {
            Text("Nothing logged today", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                color = LocalContentColor.current.copy(alpha = .72f))
        } else {
            // A plain row keeps the label on the card's content edge; TextButton would add its own inset.
            Row(
                Modifier.weight(1f).heightIn(min = 48.dp)
                    .clickable(role = Role.Button, onClickLabel = if (expanded) "Hide today’s log" else "Show today’s log") { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Today · ${habitLogDaySummary(context, day)}", style = MaterialTheme.typography.labelLarge)
                ExpandChevron(expanded, Modifier.padding(start = 4.dp))
            }
        }
        if (onManageTags != null) TextButton(onClick = onManageTags) { Text("Tags") }
    }
    AnimatedVisibility(expanded && entries.isNotEmpty(), enter = expandIn(), exit = collapseOut()) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            entries.forEach { HabitLogEntryRow(context, it) }
        }
    }
}

private fun formatHabitLogTime(context: Context, entry: HabitLogEntry): String {
    val zone = runCatching { ZoneOffset.ofTotalSeconds(entry.offsetSeconds) }.getOrNull() ?: ZoneId.systemDefault()
    return clockText(context, Instant.ofEpochMilli(entry.time).atZone(zone))
}

@Composable
private fun formatHabitLogSource(context: Context, entry: HabitLogEntry): String {
    val source = if (entry.tagLabel != null) "${entry.source.label} (${entry.tagLabel})" else entry.source.label
    // The early/late amount is in the pill beside the row; this line names the reminder time it was measured against.
    val due = shownDue(entry) ?: return source
    // Logged while quiet hours or a break were holding the reminder: there's no reminder time to name.
    if (due == entry.time) return "$source · while reminders were paused"
    return "$source · reminder ${formatHabitLogTime(context, entry.copy(time = due))}"
}

/**
 * The reminder time a log is measured against. Logs saved before 3.8.1 kept the raw due time, so one due inside
 * quiet hours is moved to when quiet hours ended, using this phone's current quiet hours.
 */
@Composable
private fun shownDue(entry: HabitLogEntry): Long? {
    val due = entry.dueAt ?: return null
    val store = (androidx.compose.ui.platform.LocalContext.current as? TapActivity)?.store ?: return due
    val quiet = store.quietHours()
    return timingReference(due, entry.time, listOf(ReminderSnooze(quiet.enabled, quiet.startMinute, quiet.endMinute)), ZoneId.systemDefault())
}
