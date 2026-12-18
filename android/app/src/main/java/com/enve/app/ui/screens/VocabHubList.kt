package com.enve.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.app.ui.theme.DS
import com.enve.app.ui.theme.EnveTheme
import com.enve.app.ui.theme.eink
import com.enve.core.data.model.VocabEntry
import com.enve.hearth.design.hearthDisplay
import java.text.DateFormat
import java.util.Date
import java.util.Locale

internal fun vocabDaysUntil(now: Long, at: Long): Int {
    val zone = java.time.ZoneId.systemDefault()
    val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val due = java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
    return (due.toEpochDay() - today.toEpochDay()).toInt().coerceAtLeast(0)
}

internal fun vocabLanguageLabel(code: String): String {
    val display = Locale.forLanguageTag(code).displayLanguage
    return if (display.isBlank() || display.equals(code, ignoreCase = true)) {
        code.replaceFirstChar(Char::uppercaseChar)
    } else {
        display.replaceFirstChar(Char::uppercaseChar)
    }
}

private data class VocabStage(val label: String, val emphasized: Boolean)

private fun vocabStage(entry: VocabEntry, now: Long): VocabStage = when {
    entry.isMastered -> VocabStage("Mastered", false)
    entry.isNew -> VocabStage("New", true)
    entry.isDue(now) -> VocabStage("Due", true)
    else -> VocabStage("In ${vocabDaysUntil(now, entry.nextReviewAt ?: now)}d", false)
}

@Composable
internal fun VocabFilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = EnveTheme.colors
    val eink = EnveTheme.eink
    val shape = if (eink.sharpCorners) RoundedCornerShape(4.dp) else RoundedCornerShape(999.dp)
    val background = when {
        eink.suppressGradients && selected -> colors.primaryText
        eink.suppressGradients -> Color.Transparent
        selected -> colors.accent.copy(alpha = 0.18f)
        else -> colors.cardBackground
    }
    val border = when {
        eink.suppressGradients -> BorderStroke(1.dp, colors.primaryText)
        selected -> BorderStroke(1.dp, colors.accent)
        else -> BorderStroke(0.5.dp, colors.separator)
    }
    val textColor = when {
        eink.suppressGradients && selected -> colors.background
        selected -> colors.accent
        else -> colors.secondaryText
    }
    Box(
        modifier = Modifier
            .heightIn(min = 44.dp)
            .clip(shape)
            .background(background)
            .border(border, shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = DS.Spacing.LG),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = textColor,
        )
    }
}

@Composable
internal fun VocabBookHeader(
    title: String,
    count: Int,
    onPracticeAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        VocabOverline(
            text = "$title · $count",
            modifier = Modifier
                .weight(1f)
                .padding(end = DS.Spacing.SM),
        )
        TextButton(
            onClick = onPracticeAll,
            modifier = Modifier.semantics { contentDescription = "Practice these words from $title" },
        ) {
            Text(
                text = "Practice",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = EnveTheme.colors.accent,
            )
        }
    }
}

@Composable
internal fun VocabEntryRow(
    entry: VocabEntry,
    now: Long,
    showDivider: Boolean,
    onPractice: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = EnveTheme.colors
    val stage = vocabStage(entry, now)
    val savedOn = remember(entry.lookedUpAt) {
        DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(entry.lookedUpAt))
    }
    val snippet = entry.definitionSnapshot?.takeIf { it.isNotBlank() }
        ?: entry.sentence.takeIf { it.isNotBlank() }?.let { "“$it”" }
    val meta = listOfNotNull(entry.chapterTitle?.takeIf { it.isNotBlank() }, savedOn).joinToString("  ·  ")

    Column(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = "Practice ${entry.word}", onClick = onPractice)
                .padding(vertical = DS.Spacing.MD),
            verticalAlignment = Alignment.Top,
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = entry.word,
                        style = hearthDisplay(19.sp, FontWeight.SemiBold),
                        color = colors.primaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(DS.Spacing.SM))
                    Text(
                        text = stage.label,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (stage.emphasized) colors.accent else colors.tertiaryText,
                    )
                }
                if (snippet != null) {
                    Text(
                        text = snippet,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        color = colors.secondaryText,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = DS.Spacing.XXS),
                    )
                }
                Text(
                    text = meta,
                    fontSize = 11.sp,
                    color = colors.tertiaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = DS.Spacing.XXS),
                )
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(44.dp)) {
                Icon(
                    imageVector = Icons.Outlined.Delete,
                    contentDescription = "Delete ${entry.word}",
                    tint = colors.tertiaryText,
                    modifier = Modifier.size(DS.IconSize.Large),
                )
            }
        }
        if (showDivider) {
            HorizontalDivider(thickness = 0.5.dp, color = colors.separator.copy(alpha = 0.6f))
        }
    }
}
