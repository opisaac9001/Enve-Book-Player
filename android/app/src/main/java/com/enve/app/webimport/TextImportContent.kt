package com.enve.app.webimport

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton
import com.enve.hearth.design.hearthDisplay
import com.enve.hearth.design.hearthUI
import java.io.File

private val textMimeTypes = arrayOf(
    "text/plain", "text/markdown", "text/html", "application/xhtml+xml", "text/x-markdown", "application/json", "application/pdf",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TextImportContent(
    viewModel: TextStoryImportViewModel,
    commit: suspend (File) -> String,
    appendService: TextStoryAppendService,
    onDone: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val palette = Hearth.palette
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::previewFile)
    }
    when (val current = state) {
        is TextImportUiState.Entry -> {
            var text by remember { mutableStateOf("") }
            var format by rememberSaveable { mutableStateOf(TextStoryFormat.PLAIN) }
            EmberButton(
                "Choose TXT, Markdown, HTML, PDF or Still Reader JSON",
                onClick = { picker.launch(textMimeTypes) },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "To keep your Still Reader progress and bookmarks, use Story library → Restore library.",
                style = HearthText.Caption,
                color = palette.textSecondary,
            )
            ImportTextField(
                label = "Or paste text",
                value = text,
                onValueChange = { if (it.length <= TextStoryParser.MAX_CHARS) text = it },
                singleLine = false,
                minHeight = 160.dp,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
                modifier = Modifier.testTag("text-import-paste"),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                TextStoryFormat.entries.filterNot { it == TextStoryFormat.STORY }.forEach { option ->
                    HearthChip(label = option.label(), selected = option == format, onClick = { format = option })
                }
            }
            QuietButton(
                "Preview chapters",
                onClick = { if (text.isNotBlank()) viewModel.previewText(text, format) },
                modifier = Modifier.fillMaxWidth(),
            )
            current.error?.let { ImportErrorText(it) }
            Text(
                "Chapters are found from headings such as “Chapter 1” or “Prologue”, Markdown # headings and HTML h1–h3. " +
                    "Enve reads selectable PDF text and recognizes Latin-script scans on this device. You can edit, split, join, reorder " +
                    "or leave out sections before importing.",
                style = HearthText.Caption,
                color = palette.textSecondary,
            )
        }
        TextImportUiState.Reading -> WorkingContent("Finding chapters", null, onCancel = viewModel::startOver)
        is TextImportUiState.Editing -> DraftEditor(current, viewModel, commit, appendService)
        is TextImportUiState.Saving -> WorkingContent("Saving ${current.title}", null, onCancel = null)
        is TextImportUiState.Saved -> {
            val appended = current.appended
            ImportCard {
                Overline(
                    when {
                        current.restored -> "Previous version restored"
                        appended != null -> "Chapters added"
                        else -> "Added to the library"
                    },
                    color = palette.ember,
                )
                Text(current.title, style = hearthDisplay(19.sp, FontWeight.SemiBold), color = palette.text)
                if (!current.restored) {
                    Text(
                        when {
                            appended != null && current.chapters == 1 -> "1 chapter added to the end"
                            appended != null -> "${current.chapters} chapters added to the end"
                            current.chapters == 1 -> "1 chapter"
                            else -> "${current.chapters} chapters"
                        },
                        style = HearthText.Caption,
                        color = palette.textSecondary,
                    )
                }
            }
            EmberButton("Done", onClick = onDone, modifier = Modifier.fillMaxWidth())
            if (appended != null && !current.restored) {
                QuietButton("Undo and restore the previous version", onClick = { viewModel.restore(appendService) }, modifier = Modifier.fillMaxWidth())
            }
            QuietButton("Import more text", onClick = viewModel::startOver, modifier = Modifier.fillMaxWidth())
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DraftEditor(
    state: TextImportUiState.Editing,
    viewModel: TextStoryImportViewModel,
    commit: suspend (File) -> String,
    appendService: TextStoryAppendService,
) {
    val palette = Hearth.palette
    val draft = state.draft
    var editing by rememberSaveable { mutableStateOf<Int?>(null) }
    var saveImages by rememberSaveable { mutableStateOf(false) }
    ImportTextField(label = "Title", value = draft.title, onValueChange = viewModel::setTitle)
    ImportTextField(label = "Author", value = draft.author, onValueChange = viewModel::setAuthor, placeholder = "Optional")
    state.notice?.let { Text(it, style = HearthText.Caption, color = palette.textSecondary) }
    val included = draft.sections.count { it.included }
    Overline("${draft.chapterCount} chapters · $included of ${draft.sections.size} sections included")
    draft.sections.forEachIndexed { index, section ->
        key(index) {
            ImportCard {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                    verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                ) {
                    HearthChip(
                        label = if (section.included) "Included" else "Left out",
                        selected = section.included,
                        onClick = { viewModel.setIncluded(index, !section.included) },
                    )
                    if (index > 0) {
                        HearthChip(
                            label = if (section.startsChapter) "Starts a chapter" else "Joined to the chapter above",
                            selected = section.startsChapter,
                            onClick = { viewModel.toggleBreak(index) },
                        )
                    }
                }
                Column(Modifier.alpha(if (section.included || Hearth.eink.active) 1f else 0.5f)) {
                    ImportTextField(label = null, value = section.title, onValueChange = { viewModel.setSectionTitle(index, it) })
                }
                if (editing == index) {
                    BodyEditor(
                        initial = TextStoryEditor.bodyText(section.bodyXhtml),
                        onSave = { text ->
                            viewModel.setSectionBody(index, text)
                            editing = null
                        },
                        onSplit = { text, offset ->
                            viewModel.setSectionBody(index, text)
                            viewModel.split(index, offset)
                            editing = null
                        },
                        onCancel = { editing = null },
                    )
                } else {
                    Text(
                        section.excerpt.ifEmpty { "Empty" },
                        style = hearthUI(13.sp),
                        color = palette.textSecondary,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button, onClickLabel = "Edit text") { editing = index }
                            .testTag("text-import-section-$index"),
                    )
                    Text(if (section.words == 1) "1 word" else "${section.words} words", style = HearthText.Caption, color = palette.textTertiary)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                    ) {
                        HearthChip(label = "Edit text", selected = false, onClick = { editing = index })
                        if (index > 0) HearthChip(label = "Move up", selected = false, onClick = { viewModel.move(index, -1) })
                        if (index < draft.sections.lastIndex) {
                            HearthChip(label = "Move down", selected = false, onClick = { viewModel.move(index, 1) })
                        }
                        if (index > 0) HearthChip(label = "Merge into above", selected = false, onClick = { viewModel.mergeWithPrevious(index) })
                        HearthChip(label = "New chapter after", selected = false, onClick = { viewModel.insertChapter(index) })
                    }
                }
            }
        }
    }
    val hasImages = draft.sections.any { it.included && StoryLinks.IMAGE in it.bodyXhtml }
    if (hasImages) OfflineImages(saveImages) { saveImages = it }
    state.error?.let { ImportErrorText(it) }
    EmberButton(
        if (draft.chapterCount == 1) "Import 1 chapter" else "Import ${draft.chapterCount} chapters",
        onClick = {
            viewModel.import(commit, saveImages = hasImages && saveImages)
            saveImages = false
        },
        modifier = Modifier.fillMaxWidth(),
    )
    val targets = state.targets
    if (targets == null) {
        QuietButton("Add to an existing book", onClick = { viewModel.loadTargets(appendService) }, modifier = Modifier.fillMaxWidth())
    } else {
        AppendTargets(targets, onSelect = { viewModel.append(appendService, it) }, onClose = viewModel::closeTargets)
    }
    QuietButton("Start over", onClick = viewModel::startOver, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun AppendTargets(targets: List<TextAppendTarget>, onSelect: (TextAppendTarget) -> Unit, onClose: () -> Unit) {
    val palette = Hearth.palette
    ImportCard {
        Overline("Add to the end of")
        if (targets.isEmpty()) {
            Text(
                "No books can take new chapters. Chapters can be added to stories you follow and text books created in Enve.",
                style = HearthText.Caption,
                color = palette.textSecondary,
            )
        }
        targets.forEach { target ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button, onClick = { onSelect(target) })
                    .padding(vertical = Hearth.Spacing.S)
                    .testTag("text-append-target"),
            ) {
                Text(target.title, style = hearthUI(15.sp, FontWeight.SemiBold), color = palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(target.author, if (target.chapters == 1) "1 chapter" else "${target.chapters} chapters").joinToString(" · "),
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
            }
        }
        Text(
            "The book keeps its place, bookmarks and highlights. Enve saves a copy first so you can undo.",
            style = HearthText.Caption,
            color = palette.textSecondary,
        )
    }
    QuietButton("Cancel", onClick = onClose, modifier = Modifier.fillMaxWidth())
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BodyEditor(initial: String, onSave: (String) -> Unit, onSplit: (String, Int) -> Unit, onCancel: () -> Unit) {
    val palette = Hearth.palette
    val shape = importCardShape()
    var value by remember(initial) { mutableStateOf(TextFieldValue(initial)) }
    BasicTextField(
        value = value,
        onValueChange = { if (it.text.length <= TextStoryParser.MAX_CHARS) value = it },
        textStyle = hearthUI(15.sp).copy(color = palette.text),
        cursorBrush = SolidColor(palette.ember),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 200.dp, max = 480.dp)
            .clip(shape)
            .background(palette.bgElevated)
            .border(1.dp, palette.hairline, shape)
            .padding(horizontal = 14.dp, vertical = 13.dp)
            .testTag("text-import-body-editor"),
    )
    Text(
        "Separate paragraphs with a blank line. Put the cursor where a new chapter should begin, then split.",
        style = HearthText.Caption,
        color = palette.textSecondary,
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        HearthChip(label = "Save text", selected = true, onClick = { onSave(value.text) })
        HearthChip(label = "Split at cursor", selected = false, onClick = { onSplit(value.text, value.selection.start) })
        HearthChip(label = "Cancel", selected = false, onClick = onCancel)
    }
}

private fun TextStoryFormat.label() = when (this) {
    TextStoryFormat.PLAIN -> "Plain text"
    TextStoryFormat.MARKDOWN -> "Markdown"
    TextStoryFormat.HTML -> "HTML"
    TextStoryFormat.STORY -> "Still Reader JSON"
}
