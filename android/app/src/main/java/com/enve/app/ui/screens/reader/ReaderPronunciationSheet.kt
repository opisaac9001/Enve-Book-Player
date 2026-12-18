package com.enve.app.ui.screens.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.app.readium.pronunciation.NameCandidate
import com.enve.app.readium.pronunciation.PRONUNCIATION_TEXT_LIMIT
import com.enve.app.readium.pronunciation.PronunciationRule
import com.enve.app.readium.pronunciation.PronunciationScope
import com.enve.app.viewmodel.ReaderPronunciationState
import com.enve.app.viewmodel.ReaderViewModel
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.HearthToggleRow
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton
import kotlinx.coroutines.launch

private data class PronunciationTarget(val scope: PronunciationScope, val ruleId: String?, val name: NameCandidate? = null)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderPronunciationSheet(vm: ReaderViewModel) {
    val state by vm.pronunciationState.collectAsStateWithLifecycle()
    if (!state.showSheet) return
    var target by remember { mutableStateOf<PronunciationTarget?>(null) }
    ModalBottomSheet(
        onDismissRequest = { vm.showPronunciations(false) },
        shape = if (Hearth.eink.sharpCorners) RectangleShape else BottomSheetDefaults.ExpandedShape,
        containerColor = Hearth.palette.bgElevated,
    ) {
        val editing = target
        if (editing == null) {
            PronunciationList(vm, state, onEdit = { target = it })
        } else {
            PronunciationEditor(
                vm = vm,
                state = state,
                scope = editing.scope,
                rule = editing.ruleId?.let { id -> state.dictionary.rules(state.bookKey, editing.scope).firstOrNull { it.id == id } },
                name = editing.name,
                onDone = {
                    vm.clearPronunciationError()
                    target = null
                },
            )
        }
    }
}

@Composable
private fun PronunciationList(vm: ReaderViewModel, state: ReaderPronunciationState, onEdit: (PronunciationTarget) -> Unit) {
    val palette = Hearth.palette
    val book = state.dictionary.book(state.bookKey)
    LazyColumn(
        Modifier.fillMaxWidth().heightIn(max = 560.dp).padding(horizontal = Hearth.Spacing.XL),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
    ) {
        item { Overline("Pronunciations") }
        item {
            Text(
                "Change how read back says names, places and abbreviations. The book text and highlighting stay unchanged.",
                style = HearthText.Caption,
                color = palette.textSecondary,
            )
        }
        item { HearthToggleRow("Use pronunciations in this book", book.enabled, vm::setBookPronunciationsEnabled) }
        state.error?.let { message -> item { Text(message, style = HearthText.Caption, color = palette.statusError) } }
        nameSection(state, vm, onEdit)
        ruleSection(
            title = "This book",
            help = "Book rules take priority over the same shared spelling.",
            empty = "Add a name, place or abbreviation for this book.",
            scope = PronunciationScope.BOOK,
            rules = book.rules,
            disabled = book.disabled,
            enabled = book.enabled,
            vm = vm,
            onEdit = onEdit,
        )
        ruleSection(
            title = "Shared in this profile",
            help = "Shared rules apply to every book in this profile. Each checkmark applies to this book only.",
            empty = "Add a pronunciation to use across books.",
            scope = PronunciationScope.SHARED,
            rules = state.dictionary.shared,
            disabled = book.disabled,
            enabled = book.enabled,
            vm = vm,
            onEdit = onEdit,
        )
        item { Spacer(Modifier.padding(bottom = Hearth.Spacing.XXL)) }
    }
}

private fun LazyListScope.nameSection(state: ReaderPronunciationState, vm: ReaderViewModel, onEdit: (PronunciationTarget) -> Unit) {
    item(key = "names-header") {
        Row(Modifier.fillMaxWidth().padding(top = Hearth.Spacing.L), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Likely names", style = HearthText.Label, color = Hearth.palette.text)
                Text(
                    "Finds names that appear often in this book. Scanning stays on this device.",
                    style = HearthText.Caption,
                    color = Hearth.palette.textSecondary,
                )
            }
            TextButton(onClick = vm::findPronunciationNames, enabled = !state.findingNames) {
                Text(
                    when {
                        state.findingNames -> "Scanning…"
                        state.names == null -> "Find"
                        else -> "Scan again"
                    },
                    color = if (state.findingNames) Hearth.palette.textTertiary else Hearth.palette.ember,
                )
            }
        }
    }
    val names = state.names ?: return
    if (names.isEmpty()) {
        item(key = "names-empty") {
            Text("No new names found. Names that already have a rule are skipped.", style = HearthText.Body, color = Hearth.palette.textSecondary)
        }
    }
    items(names, key = { "name-${it.written}" }) { name ->
        Column(
            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .clickable(role = Role.Button, onClickLabel = "Add pronunciation for ${name.written}") {
                    onEdit(PronunciationTarget(PronunciationScope.BOOK, null, name))
                }
                .padding(vertical = Hearth.Spacing.XS),
            verticalArrangement = Arrangement.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    name.written,
                    style = HearthText.Body.copy(fontWeight = FontWeight.SemiBold),
                    color = Hearth.palette.text,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(if (name.count == 1) "1 time" else "${name.count} times", style = HearthText.Caption, color = Hearth.palette.textSecondary)
            }
            Text("“${name.example}”", style = HearthText.Caption, color = Hearth.palette.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun LazyListScope.ruleSection(
    title: String,
    help: String,
    empty: String,
    scope: PronunciationScope,
    rules: List<PronunciationRule>,
    disabled: Set<String>,
    enabled: Boolean,
    vm: ReaderViewModel,
    onEdit: (PronunciationTarget) -> Unit,
) {
    item(key = "header-$scope") {
        Row(Modifier.fillMaxWidth().padding(top = Hearth.Spacing.L), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = HearthText.Label, color = Hearth.palette.text)
                Text(help, style = HearthText.Caption, color = Hearth.palette.textSecondary)
            }
            TextButton(
                onClick = { onEdit(PronunciationTarget(scope, null)) },
                modifier = Modifier.semantics { contentDescription = "Add ${title.lowercase()} rule" },
            ) {
                Icon(Icons.Outlined.Add, contentDescription = null, tint = Hearth.palette.ember)
                Spacer(Modifier.width(Hearth.Spacing.XS))
                Text("Add", color = Hearth.palette.ember)
            }
        }
    }
    if (rules.isEmpty()) {
        item(key = "empty-$scope") { Text(empty, style = HearthText.Body, color = Hearth.palette.textSecondary) }
    }
    items(rules, key = { "$scope-${it.id}" }) { rule ->
        PronunciationRow(
            rule = rule,
            used = rule.id !in disabled,
            enabled = enabled,
            onUse = { vm.setPronunciationEnabled(rule.id, it) },
            onEdit = { onEdit(PronunciationTarget(scope, rule.id)) },
        )
    }
}

@Composable
private fun PronunciationRow(rule: PronunciationRule, used: Boolean, enabled: Boolean, onUse: (Boolean) -> Unit, onEdit: () -> Unit) {
    val palette = Hearth.palette
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(
            checked = used,
            onCheckedChange = onUse,
            enabled = enabled,
            colors = CheckboxDefaults.colors(checkedColor = palette.ember, uncheckedColor = palette.textSecondary, checkmarkColor = palette.bg),
            modifier = Modifier.semantics { contentDescription = "Use ${rule.written} in this book" },
        )
        Column(
            Modifier.weight(1f).heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClickLabel = "Edit ${rule.written}", onClick = onEdit)
                .padding(vertical = Hearth.Spacing.XS),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(rule.written, style = HearthText.Body.copy(fontWeight = FontWeight.SemiBold), color = palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull("Say “${rule.spoken}”", "any case".takeUnless { rule.matchCase }).joinToString(" · "),
                style = HearthText.Caption,
                color = palette.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PronunciationEditor(
    vm: ReaderViewModel,
    state: ReaderPronunciationState,
    scope: PronunciationScope,
    rule: PronunciationRule?,
    name: NameCandidate?,
    onDone: () -> Unit,
) {
    val palette = Hearth.palette
    val coroutines = rememberCoroutineScope()
    var written by rememberSaveable(rule?.id) { mutableStateOf(rule?.written ?: name?.written.orEmpty()) }
    var shared by rememberSaveable(rule?.id) { mutableStateOf(scope == PronunciationScope.SHARED) }
    val target = if (shared) PronunciationScope.SHARED else PronunciationScope.BOOK
    var spoken by rememberSaveable(rule?.id) { mutableStateOf(rule?.spoken.orEmpty()) }
    var matchCase by rememberSaveable(rule?.id) { mutableStateOf(rule?.matchCase ?: true) }
    var confirmDelete by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding()
            .padding(horizontal = Hearth.Spacing.XL).padding(bottom = Hearth.Spacing.XXL),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
    ) {
        Overline("${if (rule == null) "Add" else "Edit"} ${if (target == PronunciationScope.SHARED) "shared" else "book"} rule")
        if (rule == null) HearthToggleRow("Use in every book in this profile", shared) { shared = it }
        Text(
            if (target == PronunciationScope.SHARED) "Changes apply to every book in this profile."
            else "This rule applies only to this book.",
            style = HearthText.Caption,
            color = palette.textSecondary,
        )
        PronunciationField("Written in the book", written, "e.g. Aelwyn") { written = it }
        HearthToggleRow("Match case", matchCase) { matchCase = it }
        PreviewButton("Hear original", enabled = written.isNotBlank()) { vm.previewPronunciation(written) }
        PronunciationField("Say it as", spoken, "e.g. Ayl-win") { spoken = it }
        PreviewButton("Hear pronunciation", enabled = spoken.isNotBlank()) { vm.previewPronunciation(spoken) }
        name?.example?.takeIf { it.isNotBlank() }?.let { example ->
            Text("In the book: “$example”", style = HearthText.Caption, color = palette.textSecondary)
            PreviewButton("Hear in context", enabled = spoken.isNotBlank() && written.isNotBlank()) {
                vm.previewPronunciation(example.replace(written.trim(), spoken.trim(), ignoreCase = !matchCase))
            }
        }
        state.error?.let { Text(it, style = HearthText.Caption, color = palette.statusError) }
        Row(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M)) {
            QuietButton("Cancel", onClick = onDone, modifier = Modifier.weight(1f))
            EmberButton(
                text = if (saving) "Saving…" else "Save rule",
                onClick = {
                    if (saving) return@EmberButton
                    saving = true
                    coroutines.launch {
                        val updated = (rule ?: PronunciationRule(written = written, spoken = spoken))
                            .copy(written = written, spoken = spoken, matchCase = matchCase)
                        val saved = vm.savePronunciation(target, updated)
                        saving = false
                        if (saved) onDone()
                    }
                },
                modifier = Modifier.weight(1f),
            )
        }
        if (rule != null) {
            TextButton(
                onClick = {
                    if (!confirmDelete) {
                        confirmDelete = true
                    } else {
                        coroutines.launch { if (vm.deletePronunciation(scope, rule.id)) onDone() }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    when {
                        !confirmDelete -> "Delete rule"
                        scope == PronunciationScope.SHARED -> "Confirm delete from every book"
                        else -> "Confirm delete from this book"
                    },
                    color = palette.statusError,
                )
            }
        }
    }
}

@Composable
private fun PronunciationField(label: String, value: String, placeholder: String, onChange: (String) -> Unit) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS)) {
        Text(label, style = HearthText.Label, color = palette.text)
        Box(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).background(palette.bg, shape)
                .border(1.dp, palette.hairline, shape).padding(Hearth.Spacing.M),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) Text(placeholder, style = HearthText.Body, color = palette.textTertiary)
            BasicTextField(
                value = value,
                onValueChange = { onChange(it.replace('\n', ' ').take(PRONUNCIATION_TEXT_LIMIT)) },
                singleLine = true,
                textStyle = HearthText.Body.copy(color = palette.text),
                cursorBrush = SolidColor(palette.ember),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
            )
        }
    }
}

@Composable
private fun PreviewButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    val palette = Hearth.palette
    TextButton(onClick = onClick, enabled = enabled) {
        Icon(Icons.Outlined.PlayArrow, contentDescription = null, tint = if (enabled) palette.ember else palette.textTertiary)
        Spacer(Modifier.width(Hearth.Spacing.XS))
        Text(label, color = if (enabled) palette.ember else palette.textTertiary)
    }
}
