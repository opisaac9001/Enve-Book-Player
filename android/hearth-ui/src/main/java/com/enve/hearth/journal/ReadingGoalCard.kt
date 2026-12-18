package com.enve.hearth.journal

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.enve.core.data.local.DailyReadingGoal
import com.enve.core.data.local.ReadingGoalMedia
import com.enve.core.data.local.ReadingGoalPeriod
import com.enve.core.data.local.ReadingGoalReminder
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.HearthToggleRow
import com.enve.hearth.design.Overline
import com.enve.hearth.design.hearthDisplay
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

private const val REMINDER_STEP_MINUTES = 15

@Composable
internal fun ReadingGoalSection(
    progress: DailyGoalProgress,
    reminder: ReadingGoalReminder,
    onSave: (DailyReadingGoal, Boolean, Int) -> Unit,
    onDisable: () -> Unit,
    onPauseReminders: () -> Unit,
    onResumeReminders: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var editing by rememberSaveable { mutableStateOf(false) }

    ReadingGoalCard(progress, reminder, onEdit = { editing = true }, modifier = modifier)
    if (editing) {
        ReadingGoalEditor(
            goal = progress.goal,
            reminder = reminder,
            onDismiss = { editing = false },
            onSave = { goal, remind, minute ->
                onSave(goal, remind, minute)
                editing = false
            },
            onDisable = {
                onDisable()
                editing = false
            },
            onPauseReminders = onPauseReminders,
            onResumeReminders = onResumeReminders,
        )
    }
}

@Composable
private fun ReadingGoalCard(
    progress: DailyGoalProgress,
    reminder: ReadingGoalReminder,
    onEdit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = if (eink.sharpCorners) RectangleShape else RoundedCornerShape(Hearth.Radius.Card)
    val goal = progress.goal
    val enabled = goal.enabled
    val title = if (enabled) goalTitle(goal.period, goal.media) else "Reading goal"
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(palette.bgElevated)
            .border(if (eink.active) 1.5.dp else 1.dp, if (eink.active) palette.text else palette.hairline, shape)
            .clickable(
                role = Role.Button,
                onClickLabel = if (enabled) "Edit ${title.lowercase()}" else "Set a reading goal",
                onClick = onEdit,
            )
            .padding(Hearth.Spacing.L),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
    ) {
        Overline(title)
        if (enabled) {
            Text(
                when {
                    !progress.scheduledToday || progress.complete ->"${progress.readMinutes} min ${loggedVerb(goal.media)}"
                    else -> "${progress.readMinutes} of ${goal.targetMinutes} min"
                },
                style = hearthDisplay(28.sp, FontWeight.SemiBold),
                color = palette.text,
            )
            if (progress.scheduledToday) GoalBar(progress.fraction, progress.complete)
            Text(
                statusLine(progress),
                style = HearthText.Caption,
                color = palette.textSecondary,
            )
            if (goal.media == ReadingGoalMedia.BOTH) {
                Text(
                    breakdownLine(progress),
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
            }
            if (goal.period == ReadingGoalPeriod.DAILY) {
                WeekStrip(progress.week)
                val rest = progress.week.firstOrNull { it.state == ReadingGoalDay.State.REST }
                Text(
                    when {
                        progress.streak <= 0 -> "No streak yet."
                        rest != null ->
                            "${progress.streak}-day streak · rest day used " +
                                rest.date.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())
                        else -> "${progress.streak}-day streak"
                    },
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
            }
            Text(
                "${compactDuration(progress.weekSeconds)} this week · " +
                    "${compactDuration(progress.monthSeconds)} this month · " +
                    "${compactDuration(progress.yearSeconds)} this year",
                style = HearthText.Caption,
                color = palette.textTertiary,
            )
            if (reminder.enabled) {
                Text(reminderLine(reminder, LocalDate.now()), style = HearthText.Caption, color = palette.textTertiary)
            }
        } else {
            Text(
                "Pick a daily, weekly or monthly time to aim for, for reading, listening or both.",
                style = HearthText.Body,
                color = palette.textSecondary,
            )
            Text("Set a goal", style = HearthText.Label.copy(fontWeight = FontWeight.SemiBold), color = palette.ember)
        }
    }
}

private fun statusLine(progress: DailyGoalProgress): String {
    val goal = progress.goal
    return when (goal.period) {
        ReadingGoalPeriod.DAILY -> when {
            !progress.scheduledToday -> "Today is a day off. Your streak is safe."
            progress.complete -> "${goal.minutes}-minute goal reached."
            else -> "${progress.remainingMinutes} min to go today."
        }
        ReadingGoalPeriod.WEEKLY, ReadingGoalPeriod.MONTHLY -> {
            val span = if (goal.period == ReadingGoalPeriod.WEEKLY) "week" else "month"
            when {
                progress.complete -> "Goal reached for this $span."
                progress.dailyPaceMinutes != null ->
                    "${compactDuration(progress.remainingSeconds)} to go this $span · " +
                        "about ${progress.dailyPaceMinutes} min on each chosen day left."
                else -> "${compactDuration(progress.remainingSeconds)} to go this $span."
            }
        }
    }
}

private fun reminderTime(minuteOfDay: Int): String =
    LocalTime.of(minuteOfDay / 60, minuteOfDay % 60).format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))

private fun reminderLine(reminder: ReadingGoalReminder, today: LocalDate): String {
    val pausedThrough = reminder.pausedThrough?.takeIf { !today.isAfter(it) }
    return if (pausedThrough != null) {
        "Reminders paused through ${pausedThrough.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))}."
    } else {
        "Reminder at ${reminderTime(reminder.minuteOfDay)} on goal days, skipped once you reach the target."
    }
}

private fun breakdownLine(progress: DailyGoalProgress): String {
    val parts = listOf(
        "${compactDuration(progress.periodReadingSeconds)} reading",
        "${compactDuration(progress.periodListeningSeconds)} listening",
    )
    val overlap = if (progress.overlapSeconds >= 60L) {
        listOf("${compactDuration(progress.overlapSeconds)} together, counted once")
    } else {
        emptyList()
    }
    return (parts + overlap).joinToString(" · ")
}

private fun goalTitle(period: ReadingGoalPeriod, media: ReadingGoalMedia): String {
    val cadence = when (period) {
        ReadingGoalPeriod.DAILY -> "Daily"
        ReadingGoalPeriod.WEEKLY -> "Weekly"
        ReadingGoalPeriod.MONTHLY -> "Monthly"
    }
    val activity = when (media) {
        ReadingGoalMedia.READING -> "reading"
        ReadingGoalMedia.LISTENING -> "listening"
        ReadingGoalMedia.BOTH -> "reading and listening"
    }
    return "$cadence $activity goal"
}

private fun loggedVerb(media: ReadingGoalMedia): String = when (media) {
    ReadingGoalMedia.READING -> "read"
    ReadingGoalMedia.LISTENING -> "listened"
    ReadingGoalMedia.BOTH -> "logged"
}

@Composable
private fun GoalBar(fraction: Float, complete: Boolean) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val track = if (eink.sharpCorners) RectangleShape else RoundedCornerShape(50)
    Box(
        Modifier
            .fillMaxWidth()
            .height(8.dp)
            .clip(track)
            .background(if (eink.active) palette.bg else palette.hairline)
            .then(if (eink.active) Modifier.border(1.dp, palette.text, track) else Modifier)
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                stateDescription = if (complete) "Goal met" else "${(fraction * 100).roundToInt()} percent"
            },
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction)
                .fillMaxHeight()
                .clip(track)
                .background(if (eink.active) palette.text else palette.ember),
        )
    }
}

@Composable
private fun WeekStrip(week: List<ReadingGoalDay>) {
    val palette = Hearth.palette
    val locale = Locale.getDefault()
    val description = week.joinToString(prefix = "This week: ") { day ->
        "${day.date.dayOfWeek.getDisplayName(TextStyle.FULL, locale)} ${stateLabel(day.state)}"
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clearAndSetSemantics { contentDescription = description },
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        week.forEach { day ->
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
            ) {
                Text(
                    day.date.dayOfWeek.getDisplayName(TextStyle.NARROW, locale),
                    style = HearthText.Caption,
                    color = if (day.state == ReadingGoalDay.State.PENDING) palette.text else palette.textTertiary,
                )
                DayMark(day.state)
            }
        }
    }
}

@Composable
private fun DayMark(state: ReadingGoalDay.State) {
    val palette = Hearth.palette
    val accent = if (Hearth.eink.active) palette.text else palette.ember
    Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
        when (state) {
            ReadingGoalDay.State.MET -> Box(Modifier.size(12.dp).clip(CircleShape).background(accent))
            ReadingGoalDay.State.PENDING -> Box(Modifier.size(12.dp).border(2.dp, accent, CircleShape))
            ReadingGoalDay.State.REST -> Box(Modifier.size(10.dp).border(1.dp, palette.textSecondary, CircleShape))
            ReadingGoalDay.State.MISSED -> Box(Modifier.size(8.dp, 2.dp).background(palette.textTertiary))
            ReadingGoalDay.State.INACTIVE -> Box(Modifier.size(4.dp).clip(CircleShape).background(palette.textTertiary))
            ReadingGoalDay.State.FUTURE -> Box(Modifier.size(4.dp).border(1.dp, palette.textTertiary, CircleShape))
            ReadingGoalDay.State.OFF -> Box(Modifier.size(8.dp, 1.dp).background(palette.hairline))
        }
    }
}

private fun stateLabel(state: ReadingGoalDay.State): String = when (state) {
    ReadingGoalDay.State.MET -> "goal met"
    ReadingGoalDay.State.REST -> "rest day"
    ReadingGoalDay.State.MISSED -> "missed"
    ReadingGoalDay.State.PENDING -> "in progress"
    ReadingGoalDay.State.INACTIVE -> "no goal"
    ReadingGoalDay.State.FUTURE -> "upcoming"
    ReadingGoalDay.State.OFF -> "day off"
}

private fun compactDuration(seconds: Long): String {
    val minutes = seconds / 60
    val hours = minutes / 60
    val rest = minutes % 60
    return when {
        hours > 0 && rest > 0 -> "$hours h $rest min"
        hours > 0 -> "$hours h"
        else -> "$rest min"
    }
}

private fun targetRange(period: ReadingGoalPeriod): IntRange = when (period) {
    ReadingGoalPeriod.DAILY -> DailyReadingGoal.MIN_MINUTES..DailyReadingGoal.MAX_MINUTES
    ReadingGoalPeriod.WEEKLY -> DailyReadingGoal.MIN_WEEKLY_MINUTES..DailyReadingGoal.MAX_WEEKLY_MINUTES
    ReadingGoalPeriod.MONTHLY -> DailyReadingGoal.MIN_MONTHLY_MINUTES..DailyReadingGoal.MAX_MONTHLY_MINUTES
}

private fun targetStep(period: ReadingGoalPeriod): Int = when (period) {
    ReadingGoalPeriod.DAILY -> 1
    ReadingGoalPeriod.WEEKLY -> 10
    ReadingGoalPeriod.MONTHLY -> 30
}

private fun weekdayMask(days: Set<DayOfWeek>): Int = days.fold(0) { mask, day -> mask or (1 shl (day.value - 1)) }

private fun weekdays(mask: Int): Set<DayOfWeek> = DayOfWeek.entries.filter { mask and (1 shl (it.value - 1)) != 0 }.toSet()

@Composable
private fun ReadingGoalEditor(
    goal: DailyReadingGoal,
    reminder: ReadingGoalReminder,
    onDismiss: () -> Unit,
    onSave: (DailyReadingGoal, Boolean, Int) -> Unit,
    onDisable: () -> Unit,
    onPauseReminders: () -> Unit,
    onResumeReminders: () -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val context = LocalContext.current
    var remind by rememberSaveable { mutableStateOf(reminder.enabled) }
    var reminderMinute by rememberSaveable { mutableIntStateOf(reminder.minuteOfDay) }
    var notificationsDenied by rememberSaveable { mutableStateOf(false) }
    val requestNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        remind = granted
        notificationsDenied = !granted
    }
    var period by rememberSaveable { mutableStateOf(goal.period) }
    var media by rememberSaveable { mutableStateOf(goal.media) }
    var mask by rememberSaveable { mutableIntStateOf(weekdayMask(goal.weekdays)) }
    var dailyMinutes by rememberSaveable { mutableIntStateOf(goal.minutes) }
    var weeklyMinutes by rememberSaveable { mutableIntStateOf(goal.weeklyMinutes) }
    var monthlyMinutes by rememberSaveable { mutableIntStateOf(goal.monthlyMinutes) }
    val minutes = when (period) {
        ReadingGoalPeriod.DAILY -> dailyMinutes
        ReadingGoalPeriod.WEEKLY -> weeklyMinutes
        ReadingGoalPeriod.MONTHLY -> monthlyMinutes
    }
    val range = targetRange(period)
    val step = targetStep(period)
    fun update(value: Int) {
        val clamped = value.coerceIn(range)
        when (period) {
            ReadingGoalPeriod.DAILY -> dailyMinutes = clamped
            ReadingGoalPeriod.WEEKLY -> weeklyMinutes = clamped
            ReadingGoalPeriod.MONTHLY -> monthlyMinutes = clamped
        }
    }
    val span = when (period) {
        ReadingGoalPeriod.DAILY -> "a day"
        ReadingGoalPeriod.WEEKLY -> "a week"
        ReadingGoalPeriod.MONTHLY -> "a month"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Reading goal", style = HearthText.BookTitle) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
            ) {
                EditorHeading("Goal period")
                ChoiceRow(
                    options = ReadingGoalPeriod.entries,
                    selected = period,
                    label = {
                        when (it) {
                            ReadingGoalPeriod.DAILY -> "Daily"
                            ReadingGoalPeriod.WEEKLY -> "Weekly"
                            ReadingGoalPeriod.MONTHLY -> "Monthly"
                        }
                    },
                    onSelect = { period = it },
                )
                EditorHeading("What counts")
                ChoiceRow(
                    options = ReadingGoalMedia.entries,
                    selected = media,
                    label = {
                        when (it) {
                            ReadingGoalMedia.READING -> "Reading"
                            ReadingGoalMedia.LISTENING -> "Listening"
                            ReadingGoalMedia.BOTH -> "Both"
                        }
                    },
                    onSelect = { media = it },
                )
                Text(
                    when (media) {
                        ReadingGoalMedia.READING -> "Ebook reading time counts. Listening doesn't."
                        ReadingGoalMedia.LISTENING -> "Audiobook listening time counts. Ebook reading doesn't."
                        ReadingGoalMedia.BOTH -> "Ebook and audiobook time both count. Time spent reading along while listening counts once."
                    },
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
                EditorHeading(if (period == ReadingGoalPeriod.DAILY) "Goal days" else "Days you plan to read")
                WeekdayPicker(mask) { mask = it }
                Text(
                    if (period == ReadingGoalPeriod.DAILY) {
                        "Days you leave out are days off and never break your streak. " +
                            "Each Monday through Sunday, one rest day keeps your streak going. Changes start today."
                    } else {
                        "Time on any day counts toward the total. Your chosen days set the daily pace shown in Journal."
                    },
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    StepButton(Icons.Outlined.Remove, "Decrease goal", minutes > range.first) { update(minutes - step) }
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            "$minutes min",
                            style = hearthDisplay(28.sp, FontWeight.SemiBold),
                            color = palette.text,
                            textAlign = TextAlign.Center,
                        )
                        Text(span, style = HearthText.Caption, color = palette.textTertiary)
                    }
                    StepButton(Icons.Outlined.Add, "Increase goal", minutes < range.last) { update(minutes + step) }
                }
                Slider(
                    value = minutes.toFloat(),
                    onValueChange = { update((it / step).roundToInt() * step) },
                    valueRange = range.first.toFloat()..range.last.toFloat(),
                    colors = SliderDefaults.colors(
                        thumbColor = if (eink.active) palette.text else palette.ember,
                        activeTrackColor = if (eink.active) palette.text else palette.ember,
                        inactiveTrackColor = palette.hairline,
                    ),
                    modifier = Modifier.semantics { stateDescription = "$minutes minutes $span" },
                )
                EditorHeading("Reminder")
                HearthToggleRow("Remind me on goal days", remind) { enabled ->
                    notificationsDenied = false
                    val needsPermission = enabled && Build.VERSION.SDK_INT >= 33 &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    if (needsPermission) requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) else remind = enabled
                }
                if (notificationsDenied) {
                    Text(
                        "Allow notifications for Enve in system settings to get reminders.",
                        style = HearthText.Caption,
                        color = palette.statusError,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                if (remind) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        StepButton(Icons.Outlined.Remove, "Earlier reminder", true) {
                            reminderMinute = Math.floorMod(reminderMinute - REMINDER_STEP_MINUTES, ReadingGoalReminder.MINUTES_PER_DAY)
                        }
                        Text(
                            reminderTime(reminderMinute),
                            style = hearthDisplay(24.sp, FontWeight.SemiBold),
                            color = palette.text,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .weight(1f)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        StepButton(Icons.Outlined.Add, "Later reminder", true) {
                            reminderMinute = Math.floorMod(reminderMinute + REMINDER_STEP_MINUTES, ReadingGoalReminder.MINUTES_PER_DAY)
                        }
                    }
                    Text(
                        "One alert on each goal day at this time. No alert once the target is met.",
                        style = HearthText.Caption,
                        color = palette.textSecondary,
                    )
                }
                if (goal.enabled && reminder.enabled) {
                    val pausedThrough = reminder.pausedThrough?.takeIf { !LocalDate.now().isAfter(it) }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (pausedThrough != null) reminderLine(reminder, LocalDate.now()) else "Taking a break?",
                            style = HearthText.Caption,
                            color = palette.textSecondary,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = if (pausedThrough != null) onResumeReminders else onPauseReminders) {
                            Text(
                                if (pausedThrough != null) "Resume" else "Pause for a week",
                                style = HearthText.Label.copy(fontWeight = FontWeight.SemiBold),
                                color = if (eink.active) palette.text else palette.ember,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = mask != 0,
                onClick = {
                    onSave(
                        goal.copy(
                            enabled = true,
                            minutes = dailyMinutes,
                            period = period,
                            weeklyMinutes = weeklyMinutes,
                            monthlyMinutes = monthlyMinutes,
                            weekdays = weekdays(mask),
                            media = media,
                        ),
                        remind,
                        reminderMinute,
                    )
                },
            ) {
                Text(
                    "Save",
                    style = HearthText.Label.copy(fontWeight = FontWeight.SemiBold),
                    color = if (mask != 0) palette.ember else palette.textTertiary,
                )
            }
        },
        dismissButton = {
            Row {
                if (goal.enabled) {
                    TextButton(onClick = onDisable) {
                        Text("Turn off", style = HearthText.Label, color = palette.textSecondary)
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("Cancel", style = HearthText.Label, color = palette.text)
                }
            }
        },
        containerColor = palette.bgElevated,
        titleContentColor = palette.text,
        textContentColor = palette.textSecondary,
        shape = if (eink.sharpCorners) RectangleShape else RoundedCornerShape(Hearth.Radius.Card),
    )
}

@Composable
private fun EditorHeading(text: String) {
    Text(
        text,
        style = HearthText.Label.copy(fontWeight = FontWeight.SemiBold),
        color = Hearth.palette.text,
        modifier = Modifier.semantics { heading() },
    )
}

@Composable
private fun <T> ChoiceRow(
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        options.forEach { option ->
            val isSelected = option == selected
            ChoiceChip(
                text = label(option),
                selected = isSelected,
                modifier = Modifier
                    .weight(1f)
                    .selectable(selected = isSelected, role = Role.RadioButton, onClick = { onSelect(option) }),
            )
        }
    }
}

@Composable
private fun WeekdayPicker(mask: Int, onChange: (Int) -> Unit) {
    val locale = Locale.getDefault()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS)) {
        DayOfWeek.entries.forEach { day ->
            val bit = 1 shl (day.value - 1)
            val chosen = mask and bit != 0
            val name = day.getDisplayName(TextStyle.FULL, locale)
            ChoiceChip(
                text = day.getDisplayName(TextStyle.NARROW, locale),
                selected = chosen,
                modifier = Modifier
                    .weight(1f)
                    .toggleable(value = chosen, role = Role.Checkbox, onValueChange = { onChange(mask xor bit) })
                    .clearAndSetSemantics {
                        contentDescription = name
                        stateDescription = if (chosen) "Included" else "Day off"
                    },
            )
        }
    }
}

@Composable
private fun ChoiceChip(text: String, selected: Boolean, modifier: Modifier = Modifier) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = if (eink.sharpCorners) RectangleShape else RoundedCornerShape(50)
    val fill = if (eink.active) palette.text else palette.ember
    Box(
        modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(if (selected) fill else palette.bgElevated)
            .border(1.dp, if (selected) fill else palette.outline, shape)
            .padding(horizontal = Hearth.Spacing.XS),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = HearthText.Label.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal),
            color = if (selected) palette.bg else palette.text,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}

@Composable
private fun StepButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val palette = Hearth.palette
    Box(
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .border(1.dp, if (enabled) palette.outline else palette.hairline, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = if (enabled) palette.text else palette.textTertiary,
            modifier = Modifier.size(22.dp),
        )
    }
}
