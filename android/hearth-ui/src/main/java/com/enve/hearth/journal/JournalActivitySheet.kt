package com.enve.hearth.journal

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.enve.core.data.model.Book
import com.enve.core.data.model.HistorySession
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun JournalActivitySheet(
    activity: Map<LocalDate, List<HistorySession>>,
    books: List<Book>,
    onDismiss: () -> Unit,
    calendar: JournalCalendar = JournalCalendar(ZoneId.systemDefault(), LocalDate.now()),
    completions: Map<LocalDate, Set<String>> = emptyMap(),
    goalDays: Map<LocalDate, ReadingGoalDay.State> = emptyMap(),
    clubDates: List<JournalClubDate> = emptyList(),
) {
    val locale = Locale.getDefault()
    val zone = calendar.zone
    val today = calendar.today
    val latest = activity.keys.maxOrNull()
    val firstMonth = YearMonth.from(activity.keys.minOrNull() ?: today)
    val currentMonth = YearMonth.from(today)
    var selectedEpochDay by rememberSaveable { mutableStateOf<Long?>(null) }
    val day = selectedEpochDay?.let(LocalDate::ofEpochDay) ?: latest ?: today
    val month = YearMonth.from(day)
    val summary = remember(day, activity, completions) { JournalDayPolicy.summary(day, activity, completions) }
    val firstWeekday = WeekFields.of(locale).firstDayOfWeek
    val week = remember(day, today, firstWeekday, activity) { JournalDayPolicy.week(day, today, firstWeekday, activity) }
    val streaks = remember(activity, today) { JournalDayPolicy.streaks(activity.keys, today) }
    val clubsByDay = remember(clubDates) { clubDates.groupBy(JournalClubDate::day) }
    val goalMetDays = remember(goalDays) { goalDays.filterValues { it == ReadingGoalDay.State.MET }.keys }
    val booksByKey = remember(books) { books.associateBy(Book::uniqueKey) }
    var expandedBook by rememberSaveable(day.toEpochDay()) { mutableStateOf<String?>(null) }
    val palette = Hearth.palette

    val lastMonth = maxOf(currentMonth, clubDates.maxOfOrNull { YearMonth.from(it.day) } ?: currentMonth)

    fun selectMonth(target: YearMonth) {
        val lastActive = activity.keys.filter { YearMonth.from(it) == target }.maxOrNull()
        val firstClub = clubDates.map(JournalClubDate::day).filter { YearMonth.from(it) == target && it.isAfter(today) }.minOrNull()
        selectedEpochDay = (lastActive ?: firstClub ?: target.atDay(1)).toEpochDay()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.bgElevated,
        contentColor = palette.text,
    ) {
        LazyColumn(
            Modifier.fillMaxWidth().navigationBarsPadding().testTag("journal-activity"),
            contentPadding = PaddingValues(
                start = Hearth.Spacing.L,
                end = Hearth.Spacing.L,
                bottom = Hearth.Spacing.XXL,
            ),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
        ) {
            item {
                Text("Activity by day", style = HearthText.BookTitle)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(enabled = month > firstMonth, onClick = { selectMonth(month.minusMonths(1)) }) {
                        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, contentDescription = "Previous month")
                    }
                    Text(
                        month.format(DateTimeFormatter.ofPattern("LLLL yyyy", locale)),
                        Modifier.weight(1f),
                        style = HearthText.Label,
                        textAlign = TextAlign.Center,
                    )
                    IconButton(enabled = month < lastMonth, onClick = { selectMonth(month.plusMonths(1)) }) {
                        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = "Next month")
                    }
                }
                ActivityCalendar(month, day, today, activity.keys, clubsByDay.keys, goalMetDays, locale) {
                    selectedEpochDay = it.toEpochDay()
                }
            }
            item {
                Column(
                    Modifier.padding(top = Hearth.Spacing.M).testTag("journal-day-summary"),
                    verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XXS),
                ) {
                    Text(ReadingRecapFormat.day(day, locale), style = HearthText.Label)
                    val total = if (summary.isEmpty) "No sessions recorded" else
                        "${ReadingRecapFormat.duration(summary.totalSeconds)} · ${summary.sessionCount} ${if (summary.sessionCount == 1) "session" else "sessions"}"
                    Text(total, style = HearthText.Caption, color = palette.textSecondary)
                    if (!summary.isEmpty) {
                        Text(
                            "Reading ${ReadingRecapFormat.duration(summary.readingSeconds)}, listening ${ReadingRecapFormat.duration(summary.listeningSeconds)}",
                            style = HearthText.Caption,
                            color = palette.textSecondary,
                        )
                    }
                    if (summary.completedKeys.isNotEmpty()) {
                        val count = summary.completedKeys.size
                        Text(
                            if (count == 1) "1 book finished" else "$count books finished",
                            style = HearthText.Caption,
                            color = palette.text,
                        )
                    }
                    goalDays[day]?.let(::goalDayLabel)?.let { label ->
                        Text(label, style = HearthText.Caption, color = palette.textSecondary)
                    }
                    clubsByDay[day].orEmpty().forEach { club ->
                        Text(
                            "Book club · ${club.title}: ${club.label}",
                            style = HearthText.Caption,
                            color = palette.text,
                        )
                    }
                }
            }
            item {
                WeekHabits(week, streaks, day, locale)
            }
            items(summary.titles, key = { it.bookKey }) { entry ->
                val key = entry.bookKey
                val entries = entry.sessions
                val expanded = key == expandedBook
                val title = booksByKey[key]?.title ?: "Unavailable title"
                Column {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(
                            onClickLabel = if (expanded) "Hide sessions" else "Show sessions",
                        ) { expandedBook = if (expanded) null else key },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(title, style = HearthText.Label)
                            Text(
                                titleDetail(entry),
                                style = HearthText.Caption,
                                color = palette.textSecondary,
                            )
                        }
                        Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null)
                    }
                    if (expanded) {
                        val timeFormat = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)
                        entries.forEach { session ->
                            val end = Instant.ofEpochMilli(session.endTimeMs).atZone(zone).format(timeFormat)
                            val duration = ReadingRecapFormat.duration(session.activeDurationSeconds)
                            val activityLabel = if (JournalDayPolicy.isReading(session)) "Reading" else "Listening"
                            Text(
                                "$end · $duration · $activityLabel",
                                Modifier.padding(start = Hearth.Spacing.M, bottom = Hearth.Spacing.S),
                                style = HearthText.Caption,
                                color = palette.textSecondary,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun titleDetail(entry: JournalDayTitle): String = listOfNotNull(
    entry.readingSeconds.takeIf { it > 0L }?.let { "Reading ${ReadingRecapFormat.duration(it)}" },
    entry.listeningSeconds.takeIf { it > 0L }?.let { "Listening ${ReadingRecapFormat.duration(it)}" },
    "Finished".takeIf { entry.completed },
).joinToString(", ")

private fun goalDayLabel(state: ReadingGoalDay.State): String? = when (state) {
    ReadingGoalDay.State.MET -> "Daily goal met"
    ReadingGoalDay.State.REST -> "Daily goal: rest day kept the streak"
    ReadingGoalDay.State.MISSED -> "Daily goal missed"
    ReadingGoalDay.State.PENDING -> "Daily goal in progress"
    ReadingGoalDay.State.OFF -> "Daily goal: day off"
    ReadingGoalDay.State.INACTIVE, ReadingGoalDay.State.FUTURE -> null
}

private fun dayCount(days: Int): String = if (days == 1) "1 day" else "$days days"

@Composable
private fun WeekHabits(week: JournalWeekHabit, streaks: JournalStreaks, selected: LocalDate, locale: Locale) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = if (eink.sharpCorners) RectangleShape else RoundedCornerShape(Hearth.Radius.Card)
    val fill = if (eink.active) palette.text else palette.ember
    val habit = "${week.activeDays} of ${week.elapsedDays} ${if (week.elapsedDays == 1) "day" else "days"} active"
    val split = "Reading ${ReadingRecapFormat.duration(week.readingSeconds)}, listening ${ReadingRecapFormat.duration(week.listeningSeconds)}"
    val streak = "Current streak ${dayCount(streaks.current)} · Longest ${dayCount(streaks.longest)}"
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = Hearth.Spacing.S)
            .clip(shape)
            .border(1.dp, if (eink.active) palette.text else palette.hairline, shape)
            .padding(Hearth.Spacing.M)
            .testTag("journal-week-habits")
            .clearAndSetSemantics { contentDescription = "Week habits. $habit. $split. $streak" },
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        Text("Week habits", style = HearthText.Label)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS)) {
            week.days.forEach { entry ->
                Column(
                    Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XXS),
                ) {
                    Text(
                        entry.date.dayOfWeek.getDisplayName(TextStyle.NARROW_STANDALONE, locale),
                        style = HearthText.Caption,
                        color = if (entry.date == selected) palette.text else palette.textSecondary,
                    )
                    Box(
                        Modifier
                            .size(14.dp)
                            .clip(CircleShape)
                            .then(if (entry.active) Modifier.background(fill) else Modifier)
                            .border(1.dp, if (entry.future) palette.hairline else palette.textSecondary, CircleShape),
                    )
                }
            }
        }
        Text(habit, style = HearthText.Caption, color = palette.textSecondary)
        Text(split, style = HearthText.Caption, color = palette.textSecondary)
        Text(streak, style = HearthText.Caption, color = palette.textSecondary)
    }
}

@Composable
private fun ActivityCalendar(
    month: YearMonth,
    selected: LocalDate,
    today: LocalDate,
    activeDays: Set<LocalDate>,
    clubDays: Set<LocalDate>,
    goalMetDays: Set<LocalDate>,
    locale: Locale,
    onSelect: (LocalDate) -> Unit,
) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(8.dp)
    val firstWeekday = WeekFields.of(locale).firstDayOfWeek
    val offset = (month.atDay(1).dayOfWeek.value - firstWeekday.value + 7) % 7
    val weekCount = (offset + month.lengthOfMonth() + 6) / 7

    Row {
        repeat(7) { day ->
            val weekday = DayOfWeek.of((firstWeekday.value - 1 + day) % 7 + 1)
            Text(
                weekday.getDisplayName(TextStyle.NARROW_STANDALONE, locale),
                Modifier.weight(1f).clearAndSetSemantics {},
                style = HearthText.Caption,
                color = palette.textSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
    repeat(weekCount) { week ->
        Row {
            repeat(7) { weekday ->
                val number = week * 7 + weekday - offset + 1
                if (number !in 1..month.lengthOfMonth()) {
                    Spacer(Modifier.weight(1f))
                } else {
                    val date = month.atDay(number)
                    val active = date in activeDays
                    val isSelected = date == selected
                    val label = ReadingRecapFormat.day(date, locale) + if (active) ", has activity" else ""
                    val marks = listOfNotNull(
                        "Goal met".takeIf { date in goalMetDays },
                        "Book club date".takeIf { date in clubDays },
                    ).joinToString(", ")
                    Box(
                        Modifier.weight(1f).heightIn(min = 48.dp).padding(2.dp)
                            .clip(shape)
                            .then(when {
                                isSelected -> Modifier.background(palette.text)
                                active -> Modifier.border(1.dp, palette.textSecondary, shape)
                                else -> Modifier
                            })
                            .selectable(
                                isSelected,
                                enabled = !date.isAfter(today) || date in clubDays,
                                role = Role.Button,
                            ) { onSelect(date) }
                            .semantics {
                                contentDescription = label
                                if (marks.isNotEmpty()) stateDescription = marks
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            number.toString(),
                            Modifier.clearAndSetSemantics {},
                            style = HearthText.Body,
                            color = when {
                                isSelected -> palette.bg
                                date.isAfter(today) -> palette.textTertiary
                                else -> palette.text
                            },
                        )
                        if (date in clubDays) {
                            Box(
                                Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = Hearth.Spacing.XXS)
                                    .size(4.dp)
                                    .clip(CircleShape)
                                    .background(if (isSelected) palette.bg else palette.text),
                            )
                        }
                    }
                }
            }
        }
    }
}
