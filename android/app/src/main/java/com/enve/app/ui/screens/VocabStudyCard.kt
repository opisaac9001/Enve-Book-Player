package com.enve.app.ui.screens

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.app.ui.theme.DS
import com.enve.app.ui.theme.EnveTheme
import com.enve.app.ui.theme.eink
import com.enve.core.data.model.VocabEntry
import com.enve.hearth.design.hearthDisplay

@Composable
internal fun VocabStudyCard(
    card: VocabEntry,
    revealed: Boolean,
    showSentenceFirst: Boolean,
    saving: Boolean,
    suppressAnimations: Boolean,
    onReveal: () -> Unit,
    onSaveDefinition: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = EnveTheme.colors
    val eink = EnveTheme.eink
    val shape = if (eink.sharpCorners) RoundedCornerShape(6.dp) else RoundedCornerShape(24.dp)
    var editing by remember(card.id) { mutableStateOf(false) }

    Box(
        modifier = modifier
            .clip(shape)
            .then(
                if (eink.suppressGradients) {
                    Modifier.border(1.dp, colors.primaryText, shape)
                } else {
                    Modifier
                        .background(colors.cardBackground)
                        .border(0.5.dp, colors.separator, shape)
                }
            )
            .then(
                if (revealed) Modifier
                else Modifier.clickable(onClickLabel = "Reveal the meaning", onClick = onReveal)
            ),
    ) {
        key(card.id) {
            if (suppressAnimations) {
                if (revealed) {
                    CardBack(card, saving, onEdit = { editing = true })
                } else {
                    CardFront(card, showSentenceFirst)
                }
            } else {
                Crossfade(targetState = revealed, animationSpec = tween(220), label = "reveal") { shown ->
                    if (shown) {
                        CardBack(card, saving, onEdit = { editing = true })
                    } else {
                        CardFront(card, showSentenceFirst)
                    }
                }
            }
        }
    }

    if (editing) {
        EditDefinitionDialog(
            card = card,
            saving = saving,
            onSave = onSaveDefinition,
            onDismiss = { editing = false },
        )
    }
}

@Composable
private fun CardFront(card: VocabEntry, showSentenceFirst: Boolean) {
    val colors = EnveTheme.colors
    val masked = if (showSentenceFirst) card.maskedSentence else null
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(DS.Spacing.XXL),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (masked != null) {
            VocabOverline("Recall the word")
            Spacer(Modifier.height(DS.Spacing.LG))
            Text(
                text = masked,
                style = hearthDisplay(22.sp, FontWeight.Normal).copy(lineHeight = 34.sp),
                color = colors.primaryText,
                textAlign = TextAlign.Center,
            )
        } else {
            Text(
                text = card.word,
                style = hearthDisplay(38.sp),
                color = colors.primaryText,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun CardBack(card: VocabEntry, saving: Boolean, onEdit: () -> Unit) {
    val colors = EnveTheme.colors
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(DS.Spacing.XL),
    ) {
        Text(
            text = card.word,
            style = hearthDisplay(26.sp),
            color = colors.primaryText,
        )
        Spacer(Modifier.height(DS.Spacing.MD))
        Row(verticalAlignment = Alignment.CenterVertically) {
            VocabOverline("Meaning", Modifier.weight(1f))
            IconButton(onClick = onEdit, enabled = !saving, modifier = Modifier.size(40.dp)) {
                Icon(
                    imageVector = Icons.Outlined.Edit,
                    contentDescription = "Edit definition",
                    tint = colors.tertiaryText,
                    modifier = Modifier.size(DS.IconSize.Large),
                )
            }
        }
        val definition = card.definitionSnapshot?.takeIf { it.isNotBlank() }
        Text(
            text = definition ?: "Use the pencil to add a definition.",
            fontSize = 17.sp,
            lineHeight = 24.sp,
            color = if (definition == null) colors.tertiaryText else colors.primaryText,
        )
        val sentence = card.sentence.trim()
        if (sentence.isNotEmpty()) {
            Spacer(Modifier.height(DS.Spacing.LG))
            VocabOverline("From the book")
            Spacer(Modifier.height(DS.Spacing.XS))
            Text(
                text = "“$sentence”",
                fontSize = 15.sp,
                lineHeight = 24.sp,
                fontFamily = FontFamily.Serif,
                color = colors.primaryText,
            )
        }
        com.enve.app.ui.screens.reader.WordListeningControls(card.word, sentence, card.sourceLanguage)
        val note = card.userNote?.takeIf { it.isNotBlank() }
        if (note != null) {
            Spacer(Modifier.height(DS.Spacing.LG))
            VocabOverline("Your note")
            Spacer(Modifier.height(DS.Spacing.XS))
            Text(
                text = note,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                color = colors.secondaryText,
            )
        }
    }
}

@Composable
private fun EditDefinitionDialog(
    card: VocabEntry,
    saving: Boolean,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = EnveTheme.colors
    var text by remember(card.id) { mutableStateOf(card.definitionSnapshot.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.cardBackground,
        titleContentColor = colors.primaryText,
        title = { Text("Edit definition", style = hearthDisplay(20.sp)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                minLines = 3,
                placeholder = { Text("What does “${card.word}” mean here?", color = colors.placeholderText) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = colors.primaryText,
                    unfocusedTextColor = colors.primaryText,
                    cursorColor = colors.accent,
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.separator,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                enabled = !saving,
                onClick = {
                    onSave(text)
                    onDismiss()
                },
            ) {
                Text("Save", color = colors.accent, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = colors.secondaryText)
            }
        },
    )
}
