package com.enve.hearth.journal

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.core.data.local.ReadingGoalMedia
import com.enve.core.data.local.ReadingGoalPeriod
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.hearthDisplay
import com.enve.hearth.shell.profileViewModel

@Composable
fun HearthGoalRing(modifier: Modifier = Modifier, size: Dp = 72.dp) {
    val vm: ReadingGoalViewModel = profileViewModel()
    val progress by vm.progress.collectAsStateWithLifecycle()
    progress?.takeIf { it.goal.enabled && it.scheduledToday }?.let { ReadingGoalRing(it, modifier, size) }
}

@Composable
fun ReadingGoalRing(progress: DailyGoalProgress, modifier: Modifier = Modifier, size: Dp = 72.dp) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val still = Hearth.reduceMotion || eink.suppressAnimations
    val sweep by animateFloatAsState(
        targetValue = progress.fraction,
        animationSpec = if (still) snap() else tween(600),
        label = "goalRing",
    )
    val accent = if (eink.active) palette.text else palette.ember
    val track = if (eink.active) palette.textTertiary else palette.hairline
    val span = ringSpan(progress.goal.period)
    val activity = ringActivity(progress.goal.media)
    val description = if (progress.complete) {
        "$activity goal met $span"
    } else {
        "$activity goal: ${progress.remainingMinutes} minutes left $span of ${progress.goal.targetMinutes}"
    }
    Column(
        modifier.clearAndSetSemantics {
            contentDescription = description
            progressBarRangeInfo = ProgressBarRangeInfo(progress.fraction, 0f..1f)
        },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XXS),
    ) {
        Box(Modifier.size(size), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val stroke = (if (eink.active) 5.dp else 6.dp).toPx()
                val inset = stroke / 2f
                val arcSize = Size(this.size.width - stroke, this.size.height - stroke)
                drawArc(track, 0f, 360f, useCenter = false, topLeft = Offset(inset, inset), size = arcSize, style = Stroke(stroke))
                if (sweep > 0f) {
                    drawArc(
                        accent,
                        -90f,
                        sweep * 360f,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(stroke, cap = if (eink.sharpCorners) StrokeCap.Butt else StrokeCap.Round),
                    )
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    if (progress.complete) "Done" else progress.remainingMinutes.toString(),
                    style = hearthDisplay(if (progress.complete) 15.sp else 20.sp, FontWeight.SemiBold),
                    color = palette.text,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                )
                if (!progress.complete) {
                    Text("min left", style = HearthText.Caption.copy(fontSize = 10.sp), color = palette.textSecondary, maxLines = 1)
                }
            }
        }
        Text("$activity $span", style = HearthText.Caption, color = palette.textTertiary, maxLines = 1)
    }
}

private fun ringSpan(period: ReadingGoalPeriod): String = when (period) {
    ReadingGoalPeriod.DAILY -> "today"
    ReadingGoalPeriod.WEEKLY -> "this week"
    ReadingGoalPeriod.MONTHLY -> "this month"
}

private fun ringActivity(media: ReadingGoalMedia): String = when (media) {
    ReadingGoalMedia.READING -> "Reading"
    ReadingGoalMedia.LISTENING -> "Listening"
    ReadingGoalMedia.BOTH -> "Reading + listening"
}
