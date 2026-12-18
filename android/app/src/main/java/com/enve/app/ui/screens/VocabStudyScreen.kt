package com.enve.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.app.ui.components.ScreenBackButton
import com.enve.app.ui.components.SettingsScreenLayout
import com.enve.app.ui.theme.DS
import com.enve.app.ui.theme.EnveTheme
import com.enve.app.ui.theme.eink
import com.enve.app.ui.theme.rememberAdaptiveMetrics
import com.enve.app.ui.theme.scaled
import com.enve.app.viewmodel.StudySessionState
import com.enve.app.viewmodel.VocabSelection
import com.enve.app.viewmodel.VocabViewModel
import com.enve.core.data.model.VocabEntry
import com.enve.core.data.vocab.LeitnerScheduler
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.hearthDisplay
import com.enve.hearth.shell.profileViewModel

@Composable
fun VocabStudyScreen(
    onBack: () -> Unit,
    selection: VocabSelection? = null,
    viewModel: VocabViewModel = profileViewModel(),
) {
    val s by viewModel.session.collectAsStateWithLifecycle()
    val colors = EnveTheme.colors
    val metrics = rememberAdaptiveMetrics()
    val suppressAnimations = Hearth.reduceMotion || EnveTheme.eink.suppressAnimations

    val sessionId = androidx.compose.runtime.saveable.rememberSaveable(selection) { java.util.UUID.randomUUID().toString() }
    LaunchedEffect(sessionId) { viewModel.startSession(selection, sessionId) }

    SettingsScreenLayout(animatedBackground = EnveTheme.dynamicBackgroundEnabled) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = DS.Spacing.LG.scaled(metrics), vertical = DS.Spacing.SM.scaled(metrics)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ScreenBackButton(onClick = onBack)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = DS.Spacing.MD.scaled(metrics)),
            ) {
                Text(
                    text = if (s.practice) "Practice" else "Review",
                    style = hearthDisplay(22.sp),
                    color = colors.primaryText,
                )
                if (s.practice && !s.loading && !s.isEmpty) {
                    Text(
                        text = "Review dates stay the same",
                        fontSize = 11.sp,
                        color = colors.tertiaryText,
                    )
                }
            }
            if (!s.loading && !s.isEmpty && !s.finished) {
                Text(
                    text = "${s.index + 1} of ${s.queue.size}",
                    fontSize = 12.sp,
                    color = colors.secondaryText,
                )
            }
        }

        s.saveError?.let { message ->
            Text(message, color = VocabWine, modifier = Modifier.padding(horizontal = DS.Spacing.LG))
        }
        if (!s.loading && !s.isEmpty && !s.finished) {
            LinearProgressIndicator(
                progress = { (s.index.toFloat() / s.queue.size).coerceIn(0f, 1f) },
                color = colors.accent,
                trackColor = colors.secondaryBackground,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = DS.Spacing.LG.scaled(metrics)),
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            when {
                s.loading -> if (suppressAnimations) {
                    Text("Preparing session…", color = colors.secondaryText)
                } else {
                    CircularProgressIndicator(color = colors.accent)
                }
                s.isEmpty -> Text(
                    text = "Nothing to study right now.\nSave words while reading, or come back when reviews are due.",
                    color = colors.secondaryText,
                    textAlign = TextAlign.Center,
                    lineHeight = 20.sp,
                    modifier = Modifier.padding(horizontal = DS.Spacing.XXL),
                )
                s.finished -> StudySummary(
                    s = s,
                    onRetryMissed = viewModel::retryMissed,
                    onDone = onBack,
                    modifier = Modifier
                        .widthIn(max = 480.dp)
                        .fillMaxWidth(),
                )
                else -> s.current?.let { card ->
                    Column(
                        modifier = Modifier
                            .widthIn(max = 560.dp)
                            .fillMaxSize()
                            .padding(
                                horizontal = DS.Spacing.LG.scaled(metrics),
                                vertical = DS.Spacing.MD.scaled(metrics),
                            ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        val attribution = listOfNotNull(
                            s.bookTitles[card.bookStableId],
                            card.chapterTitle?.takeIf { it.isNotBlank() },
                        ).joinToString(" · ")
                        if (attribution.isNotEmpty()) {
                            Text(
                                text = attribution,
                                fontSize = 12.sp,
                                color = colors.tertiaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(bottom = DS.Spacing.SM),
                            )
                        }
                        VocabStudyCard(
                            card = card,
                            revealed = s.revealed,
                            showSentenceFirst = s.showSentenceFirst,
                            saving = s.saving,
                            suppressAnimations = suppressAnimations,
                            onReveal = viewModel::reveal,
                            onSaveDefinition = viewModel::updateDefinition,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        )
                        Spacer(Modifier.height(DS.Spacing.MD))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 104.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            when {
                                !s.revealed -> Text(
                                    text = "Tap the card to reveal",
                                    fontSize = 13.sp,
                                    color = colors.secondaryText,
                                )
                                s.practice -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    VocabPrimaryButton(
                                        text = if (s.index == s.queue.lastIndex) "Finish practice" else "Next card",
                                        onClick = viewModel::nextPractice,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                else -> GradeBar(
                                    card = card,
                                    saving = s.saving,
                                    onGrade = viewModel::grade,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GradeBar(
    card: VocabEntry,
    saving: Boolean,
    onGrade: (LeitnerScheduler.Action) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = EnveTheme.colors
    val gotItCaption = if (card.reviewStreak >= 3 && card.studyBox >= 4) {
        "Done"
    } else {
        LeitnerScheduler.intervalLabel(minOf(card.studyBox + 1, 4))
    }
    val gotItDescription = if (gotItCaption == "Done") {
        "Got it — graduates, no more reviews"
    } else {
        "Got it — next review in ${expandInterval(gotItCaption)}"
    }
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(DS.Spacing.SM)) {
        GradeButton(
            label = "Again",
            caption = "1d",
            tint = VocabWine,
            filled = false,
            enabled = !saving,
            description = "Again — see it again tomorrow",
            modifier = Modifier.weight(1f),
        ) { onGrade(LeitnerScheduler.Action.AGAIN) }
        GradeButton(
            label = "Got it",
            caption = gotItCaption,
            tint = colors.accent,
            filled = true,
            enabled = !saving,
            description = gotItDescription,
            modifier = Modifier.weight(1f),
        ) { onGrade(LeitnerScheduler.Action.GOT_IT) }
        GradeButton(
            label = "Mastered",
            caption = "Done",
            tint = VocabSage,
            filled = false,
            enabled = !saving,
            description = "Mastered — retired from reviews",
            modifier = Modifier.weight(1f),
        ) { onGrade(LeitnerScheduler.Action.MASTERED) }
    }
}

private fun expandInterval(label: String): String = when (label) {
    "1d" -> "one day"
    "3d" -> "three days"
    "1w" -> "one week"
    "2w" -> "two weeks"
    else -> "done"
}

@Composable
private fun GradeButton(
    label: String,
    caption: String,
    tint: Color,
    filled: Boolean,
    enabled: Boolean,
    description: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = EnveTheme.colors
    val eink = EnveTheme.eink
    val shape = if (eink.sharpCorners) RoundedCornerShape(6.dp) else RoundedCornerShape(18.dp)
    val buttonColors = when {
        eink.suppressGradients -> ButtonDefaults.buttonColors(
            containerColor = Color.Transparent,
            contentColor = colors.primaryText,
            disabledContainerColor = Color.Transparent,
            disabledContentColor = colors.tertiaryText,
        )
        filled -> ButtonDefaults.buttonColors(
            containerColor = tint,
            contentColor = colors.onAccent,
            disabledContainerColor = tint.copy(alpha = 0.4f),
            disabledContentColor = colors.onAccent.copy(alpha = 0.5f),
        )
        else -> ButtonDefaults.buttonColors(
            containerColor = Color.Transparent,
            contentColor = tint,
            disabledContainerColor = Color.Transparent,
            disabledContentColor = tint.copy(alpha = 0.4f),
        )
    }
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = shape,
        colors = buttonColors,
        border = when {
            eink.suppressGradients -> BorderStroke(1.dp, colors.primaryText)
            filled -> null
            else -> BorderStroke(1.dp, tint.copy(alpha = 0.7f))
        },
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp),
        modifier = modifier
            .heightIn(min = 64.dp)
            .semantics { contentDescription = description },
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(caption, fontSize = 11.sp, color = LocalContentColor.current.copy(alpha = 0.8f))
        }
    }
}

@Composable
private fun StudySummary(
    s: StudySessionState,
    onRetryMissed: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = EnveTheme.colors
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(DS.Spacing.XL),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        VocabOverline(if (s.practice) "Practice" else "Review")
        Spacer(Modifier.height(DS.Spacing.SM))
        Text(
            text = if (s.practice) "Practice complete" else "Session complete",
            style = hearthDisplay(26.sp),
            color = colors.primaryText,
        )
        Spacer(Modifier.height(DS.Spacing.LG))
        if (s.practice) {
            val cards = if (s.queue.size == 1) "card" else "cards"
            Text(
                text = "You went through ${s.queue.size} $cards.",
                fontSize = 14.sp,
                color = colors.secondaryText,
            )
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(DS.Spacing.XXL)) {
                SummaryStat("Got it", s.gotIt)
                SummaryStat("Again", s.again)
                SummaryStat("Mastered", s.mastered)
            }
        }
        if (s.missed.isNotEmpty()) {
            Spacer(Modifier.height(DS.Spacing.XL))
            val words = if (s.missed.size == 1) "word" else "words"
            VocabQuietButton(
                text = "Practice ${s.missed.size} missed $words",
                onClick = onRetryMissed,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(DS.Spacing.XXS))
            Text(
                text = "Practice keeps your review dates unchanged.",
                fontSize = 11.sp,
                color = colors.tertiaryText,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(Modifier.height(DS.Spacing.XL))
        VocabPrimaryButton(
            text = "Done",
            onClick = onDone,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun SummaryStat(label: String, value: Int) {
    val colors = EnveTheme.colors
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text("$value", style = hearthDisplay(28.sp), color = colors.primaryText)
        Text(label, fontSize = 12.sp, color = colors.secondaryText)
    }
}
