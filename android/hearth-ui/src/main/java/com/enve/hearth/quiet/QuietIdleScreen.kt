package com.enve.hearth.quiet

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.engine.eink.QuietIdleContent
import com.enve.engine.eink.QuietPassage
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.hearthDisplay
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

@Composable
internal fun QuietIdleScreen(
    content: QuietIdleContent,
    today: LocalDate,
    month: QuietCalendarMonth,
    passage: QuietPassage?,
    locale: Locale,
    onDismiss: () -> Unit,
) {
    val palette = Hearth.palette
    val dateLabel = today.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale))
    val summary = when (content) {
        QuietIdleContent.ART -> "Idle screen, $dateLabel"
        QuietIdleContent.CALENDAR -> "Idle screen, calendar, $dateLabel"
        QuietIdleContent.PASSAGE -> "Idle screen, passage"
    }
    Column(
        Modifier
            .fillMaxSize()
            .background(palette.bg)
            .testTag("quiet-idle-screen")
            .clickable(role = Role.Button, onClickLabel = "Return to the quiet display", onClick = onDismiss)
            .semantics { contentDescription = summary }
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(Hearth.Spacing.XXL),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XL, Alignment.CenterVertically),
    ) {
        when (content) {
            QuietIdleContent.ART -> {
                QuietIdleArt(Modifier.widthIn(max = 420.dp).fillMaxWidth())
                Text(dateLabel, style = HearthText.BookTitle, color = palette.text, textAlign = TextAlign.Center)
            }
            QuietIdleContent.CALENDAR -> {
                Overline(today.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, locale))
                Text(today.dayOfMonth.toString(), style = hearthDisplay(72.sp), color = palette.text)
                Text(
                    QuietCalendar.title(month.month, locale),
                    style = HearthText.BookTitle,
                    color = palette.text,
                    textAlign = TextAlign.Center,
                )
                QuietCalendarGrid(month, locale, Modifier.widthIn(max = 420.dp))
            }
            QuietIdleContent.PASSAGE -> {
                Text(
                    passage?.text.orEmpty(),
                    style = hearthDisplay(22.sp, androidx.compose.ui.text.font.FontWeight.Normal),
                    color = palette.text,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.widthIn(max = 520.dp),
                )
                passage?.attribution?.takeIf(String::isNotBlank)?.let { attribution ->
                    Text(attribution, style = HearthText.Caption, color = palette.textSecondary, textAlign = TextAlign.Center)
                }
            }
        }
        Text(
            "Tap anywhere to return",
            style = HearthText.Caption,
            color = palette.textSecondary,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun QuietIdleArt(modifier: Modifier = Modifier) {
    val ink = Hearth.palette.text
    Canvas(modifier.aspectRatio(1.4f)) {
        val line = 2.dp.toPx()
        val width = size.width
        val height = size.height
        val horizon = height * 0.72f
        for (ring in 1..4) {
            val radius = width * 0.09f * ring
            drawArc(
                color = ink,
                startAngle = 180f,
                sweepAngle = 180f,
                useCenter = false,
                topLeft = Offset(width / 2f - radius, horizon - radius),
                size = Size(radius * 2f, radius * 2f),
                style = Stroke(width = line),
            )
        }
        drawLine(ink, Offset(width * 0.08f, horizon), Offset(width * 0.92f, horizon), strokeWidth = line)
        for (ripple in 1..3) {
            val half = width * (0.30f - 0.08f * ripple)
            val y = horizon + height * 0.07f * ripple
            drawLine(ink, Offset(width / 2f - half, y), Offset(width / 2f + half, y), strokeWidth = line)
        }
    }
}
