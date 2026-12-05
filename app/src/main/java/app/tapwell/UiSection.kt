package app.tapwell

import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind

import androidx.compose.foundation.layout.ColumnScope

import androidx.compose.ui.draw.alpha

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** Shared content edge and rhythm for settings, summaries, charts and editable sections. */
@Composable
internal fun UiSection(
    title: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
    /** Progress toward something (0–1), shown by filling the section from the start edge instead of a thin bar. */
    fill: Float? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(modifier.fillMaxWidth().animateContentSize(TapMotion.calm()), shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.then(if (fill != null) Modifier.progressFill(fill, MaterialTheme.colorScheme.primaryContainer.copy(alpha = .6f)) else Modifier)
            .padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (action == null) Text(title, style = MaterialTheme.typography.titleMedium)
            else Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                // Pull a trailing icon button into the corner so its icon, not its touch area, meets the edge.
                Box(Modifier.offset(x = 12.dp, y = (-4).dp)) { action() }
            }
            content()
        }
    }
}

/** A small heading that names a group of settings, rows or controls. */
@Composable
internal fun GroupLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

@Composable
internal fun PreferenceValue(label: String, value: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick).padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodyLarge)
        }
        TapIcon(Symbol.EXPAND, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A setting with a switch: the whole row toggles, as Material lists do, not just the small switch. */
@Composable
internal fun SwitchRow(
    label: String,
    checked: Boolean,
    detail: String? = null,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val content = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = .38f)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, color = content)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else content)
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** A tappable time value, shaped like an outlined field so it reads as something you can change. */
@Composable
internal fun TimeField(label: String, time: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 64.dp).semantics { contentDescription = "$label, $time. Change" },
        shape = RoundedCornerShape(16.dp),
        color = Color.Transparent,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(time, style = MaterialTheme.typography.titleMedium)
            }
            TapIcon(Symbol.CLOCK, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Start and end of a daily window, side by side. */
@Composable
internal fun TimeRangeFields(
    start: String, end: String, onStart: () -> Unit, onEnd: () -> Unit,
    startLabel: String = "Starts", endLabel: String = "Ends"
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TimeField(startLabel, start, Modifier.weight(1f), onStart)
        TimeField(endLabel, end, Modifier.weight(1f), onEnd)
    }
}

private val DAY_NAMES = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

/** Weekday selection as a bit mask, Monday first. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DayChips(days: Int, onChange: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DAY_NAMES.forEachIndexed { index, name ->
            val bit = 1 shl index
            FilterChip(selected = days and bit != 0, onClick = { onChange(days xor bit) }, label = { Text(name) })
        }
    }
}

/** A single choice among a few short options, as a connected segmented row. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun <T> ChoiceSegments(options: List<Pair<T, String>>, selected: T, modifier: Modifier = Modifier, onSelect: (T) -> Unit) {
    SingleChoiceSegmentedButtonRow(modifier.fillMaxWidth()) {
        options.forEachIndexed { index, (value, label) ->
            SegmentedButton(
                selected = value == selected,
                onClick = { onSelect(value) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
                label = { Text(label, maxLines = 1) }
            )
        }
    }
}

/** Where a settings row sits in its group, which decides its corner shape. */
internal enum class GroupPosition { ONLY, FIRST, MIDDLE, LAST }

internal fun groupPosition(index: Int, size: Int) = when {
    size == 1 -> GroupPosition.ONLY
    index == 0 -> GroupPosition.FIRST
    index == size - 1 -> GroupPosition.LAST
    else -> GroupPosition.MIDDLE
}

/** Status shown on a settings row whose state matters, such as an Android permission. */
internal enum class RowStatus { NONE, READY, NEEDED }

/**
 * A tappable settings row. Rows in one group touch with small gaps and share rounded outer corners,
 * so related settings read as one list rather than a stack of separate cards.
 */
@Composable
internal fun SettingsRow(
    title: String,
    detail: String,
    position: GroupPosition = GroupPosition.ONLY,
    status: RowStatus = RowStatus.NONE,
    onClick: () -> Unit
) {
    val outer = 28.dp
    val inner = 6.dp
    val shape = when (position) {
        GroupPosition.ONLY -> RoundedCornerShape(outer)
        GroupPosition.FIRST -> RoundedCornerShape(outer, outer, inner, inner)
        GroupPosition.MIDDLE -> RoundedCornerShape(inner)
        GroupPosition.LAST -> RoundedCornerShape(inner, inner, outer, outer)
    }
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onClick, shape = shape, color = colors.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.heightIn(min = 72.dp).padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                when (status) {
                    RowStatus.READY -> StatusLabel(Symbol.DONE, "On", colors.primary)
                    RowStatus.NEEDED -> StatusLabel(Symbol.WARNING, "Off", colors.error)
                    RowStatus.NONE -> Unit
                }
            }
            TapIcon(Symbol.CHEVRON, tint = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun StatusLabel(symbol: Symbol, text: String, color: Color) {
    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        TapIcon(symbol, Modifier.size(16.dp), tint = color)
        Text(text, style = MaterialTheme.typography.labelLarge, color = color)
    }
}

/** Rows of one settings group with an optional heading, spaced as a single list. */
@Composable
internal fun SettingsGroup(label: String?, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (label != null) GroupLabel(label, Modifier.padding(start = 20.dp, bottom = 6.dp))
        content()
    }
}

/**
 * Material time picker in a dialog: the clock dial by default, with a keyboard toggle for typing,
 * and the action row the guidelines describe (mode toggle on the left, Cancel and OK on the right).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ClockDialog(label: String, minute: Int, dismiss: () -> Unit, save: (Int) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val time = rememberTimePickerState(minute / 60, minute % 60, is24Hour = uses24Hours(context))
    var typing by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            // 16 dp outside keeps the 280 dp clock face inside 24 dp padding on 360 dp-wide phones.
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp).widthIn(max = 360.dp)
        ) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (typing) TimeInput(state = time) else TimePicker(state = time)
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { typing = !typing }) {
                        Icon(
                            androidx.compose.ui.res.painterResource(if (typing) Symbol.CLOCK.drawable else Symbol.KEYBOARD.drawable),
                            contentDescription = if (typing) "Use the clock dial" else "Type the time"
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = dismiss) { Text("Cancel") }
                    TextButton(onClick = { save(time.hour * 60 + time.minute) }) { Text("OK") }
                }
            }
        }
    }
}

/** The unit picker beside a number field, shaped and sized like the field so the pair reads as one input. */
@Composable
internal fun UnitMenuButton(label: String, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        // Outlined text fields reserve 8 dp above their box for the floating label.
        modifier = Modifier.padding(top = 8.dp).heightIn(min = 56.dp),
        shape = MaterialTheme.shapes.extraSmall,
        contentPadding = PaddingValues(start = 16.dp, end = 8.dp)
    ) {
        Text(label, maxLines = 1)
        TapIcon(Symbol.EXPAND, Modifier.padding(start = 4.dp).size(20.dp))
    }
}

/**
 * A secondary action inside a dialog, card or settings page: a tinted, tappable row with a short title, an
 * optional line saying what happens, and a chevron. Unlike plain text links, it can't be mistaken for a heading.
 * Destructive actions use the error colour and should still confirm before changing anything.
 */
@Composable
internal fun ActionRow(
    title: String, detail: String? = null, enabled: Boolean = true, destructive: Boolean = false, onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    // Inside an ActionList the list clips the outer corners, so each row keeps only a small inner radius.
    Surface(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(if (LocalInActionList.current) 4.dp else 16.dp),
        color = colors.surfaceContainerHighest,
        modifier = Modifier.fillMaxWidth().alpha(if (enabled) 1f else .5f)) {
        Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = if (destructive) colors.error else colors.primary)
                if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            TapIcon(Symbol.CHEVRON, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
        }
    }
}

private val LocalInActionList = androidx.compose.runtime.staticCompositionLocalOf { false }

/**
 * Joins related [ActionRow]s into one grouped list: 2 dp gaps and rounded outer corners, like Settings rows,
 * so several actions read as one set rather than a stack of separate cards.
 */
@Composable
internal fun ActionList(content: @Composable ColumnScope.() -> Unit) {
    androidx.compose.runtime.CompositionLocalProvider(LocalInActionList provides true) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)), verticalArrangement = Arrangement.spacedBy(2.dp),
            content = content)
    }
}

/**
 * Fills the surface behind the content from the start edge in proportion to [fraction], so progress reads as
 * the card itself filling up. Animates toward new values; text stays put on top.
 */
@Composable
internal fun Modifier.progressFill(fraction: Float, color: androidx.compose.ui.graphics.Color): Modifier {
    val shown by androidx.compose.animation.core.animateFloatAsState(
        fraction.coerceIn(0f, 1f), TapMotion.calmSlow(), label = "progress fill"
    )
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    return drawBehind {
        if (shown <= 0f) return@drawBehind
        val width = size.width * shown
        drawRect(color, topLeft = androidx.compose.ui.geometry.Offset(if (rtl) size.width - width else 0f, 0f),
            size = androidx.compose.ui.geometry.Size(width, size.height))
    }
}
