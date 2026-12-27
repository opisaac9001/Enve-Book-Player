package com.enve.app.ui.screens.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.enve.app.readium.SpeechCues
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import java.text.NumberFormat

@Composable
internal fun ReaderSpeechCues(cues: SpeechCues, onSave: (SpeechCues) -> Unit) {
    val palette = Hearth.palette
    var editing by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { editing = true },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text("Speech cues", style = HearthText.Label, color = palette.text)
        val enabled = cues.boxes != SpeechCues.Mode.Off || cues.breaks != SpeechCues.Mode.Off
        Text(if (enabled) "Edit" else "Off", style = HearthText.Body, color = palette.ember)
    }
    if (!editing) return
    var draft by remember { mutableStateOf(cues) }
    AlertDialog(
        onDismissRequest = { editing = false },
        containerColor = palette.bgElevated,
        title = { Text("Speech cues", color = palette.text) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
            ) {
                Text("Add a phrase or a pause during read back. Your book stays unchanged.", style = HearthText.Caption, color = palette.textSecondary)
                CueChoices("Text boxes", SpeechCues.Mode.entries, draft.boxes, { it.name }) { draft = draft.copy(boxes = it) }
                when (draft.boxes) {
                    SpeechCues.Mode.Speak -> {
                        CueField("At the start", draft.opening) { draft = draft.copy(opening = it) }
                        CueField("At the end", draft.closing) { draft = draft.copy(closing = it) }
                        Text("Leave either phrase blank to skip it.", style = HearthText.Caption, color = palette.textSecondary)
                    }
                    SpeechCues.Mode.Pause -> CueDuration("Text box pause", draft.boxPauseMs) { draft = draft.copy(boxPauseMs = it) }
                    SpeechCues.Mode.Off -> Unit
                }
                CueChoices("Line breaks", SpeechCues.Mode.entries, draft.breaks, { it.name }) { draft = draft.copy(breaks = it) }
                if (draft.breaks != SpeechCues.Mode.Off) {
                    CueChoices("Announce", SpeechCues.Scope.entries, draft.scope, {
                        when (it) {
                            SpeechCues.Scope.All -> "All"
                            SpeechCues.Scope.Single -> "Lines"
                            SpeechCues.Scope.Paragraph -> "Paragraphs"
                        }
                    }) { draft = draft.copy(scope = it) }
                    if (draft.breaks == SpeechCues.Mode.Speak) {
                        CueField("Phrase", draft.line) { draft = draft.copy(line = it) }
                    } else {
                        CueDuration("Line break pause", draft.linePauseMs) { draft = draft.copy(linePauseMs = it) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(draft.sanitized()); editing = false }) { Text("Save", color = palette.ember) }
        },
        dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel", color = palette.textSecondary) } },
    )
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun <T> CueChoices(title: String, options: List<T>, selected: T, label: (T) -> String, choose: (T) -> Unit) {
    val palette = Hearth.palette
    Text(title, style = HearthText.Label, color = palette.text)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS)) {
        options.forEach { choice ->
            FilterChip(
                selected = selected == choice,
                onClick = { choose(choice) },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = palette.ember.copy(alpha = 0.16f)),
                label = { Text(label(choice), color = if (choice == selected) palette.ember else palette.text, style = HearthText.Caption) },
            )
        }
    }
}

@Composable
private fun CueField(label: String, text: String, change: (String) -> Unit) {
    val palette = Hearth.palette
    OutlinedTextField(
        text,
        onValueChange = { if (it.length <= 80) change(it) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        textStyle = HearthText.Body.copy(color = palette.text),
        label = { Text(label, color = palette.textSecondary) },
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = palette.ember, cursorColor = palette.ember),
    )
}

@Composable
private fun CueDuration(label: String, ms: Int, change: (Int) -> Unit) {
    val palette = Hearth.palette
    val value = NumberFormat.getNumberInstance().format(ms / 1000.0)
    Text("$value seconds", style = HearthText.Body, color = palette.text)
    Slider(
        value = ms.toFloat(),
        onValueChange = { change(it.toInt()) },
        valueRange = 250f..5000f,
        steps = 18,
        colors = SliderDefaults.colors(thumbColor = palette.ember, activeTrackColor = palette.ember),
        modifier = Modifier.semantics { contentDescription = label },
    )
}
