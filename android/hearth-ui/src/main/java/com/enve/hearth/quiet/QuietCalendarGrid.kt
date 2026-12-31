package com.enve.hearth.quiet

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import java.util.Locale

@Composable
internal fun QuietCalendarGrid(month: QuietCalendarMonth, locale: Locale, modifier: Modifier = Modifier) {
    val palette = Hearth.palette
    Column(
        modifier.fillMaxWidth().testTag("quiet-calendar-grid"),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
    ) {
        Row(Modifier.fillMaxWidth().clearAndSetSemantics { }) {
            month.weekdays.forEach { weekday ->
                Text(
                    weekday.getDisplayName(java.time.format.TextStyle.NARROW, locale),
                    style = HearthText.Overline,
                    color = palette.textSecondary,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        month.weeks.forEach { week ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.XXS)) {
                week.forEach { day ->
                    if (day == null) {
                        Spacer(Modifier.weight(1f))
                    } else {
                        QuietCalendarCell(day, locale, Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun QuietCalendarCell(day: QuietCalendarDay, locale: Locale, modifier: Modifier = Modifier) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else 6.dp)
    val description = QuietCalendar.dayDescription(day, locale)
    Column(
        modifier
            .heightIn(min = 40.dp)
            .then(if (day.today) Modifier.border(2.dp, palette.text, shape) else Modifier)
            .clearAndSetSemantics { contentDescription = description }
            .padding(vertical = Hearth.Spacing.XS),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            day.date.dayOfMonth.toString(),
            style = HearthText.Caption.copy(fontWeight = if (day.read) FontWeight.Bold else FontWeight.Normal),
            color = if (day.read) palette.text else palette.textSecondary,
            maxLines = 1,
            softWrap = false,
        )
        if (day.read) {
            Box(Modifier.padding(top = Hearth.Spacing.XXS).size(width = 14.dp, height = 2.dp).background(palette.text))
        } else {
            Spacer(Modifier.padding(top = Hearth.Spacing.XXS).size(width = 14.dp, height = 2.dp))
        }
    }
}
