package com.enve.app.ui.screens.reader

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.app.data.reader.CopyChapter
import com.enve.app.viewmodel.ReaderViewModel
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderCopyTextSheet(vm: ReaderViewModel, currentSection: String) {
    val state by vm.copyState.collectAsStateWithLifecycle()
    if (!state.showSheet) return
    val palette = Hearth.palette
    ModalBottomSheet(
        onDismissRequest = vm::closeCopyText,
        shape = if (Hearth.eink.sharpCorners) RectangleShape else BottomSheetDefaults.ExpandedShape,
        containerColor = palette.bgElevated,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = Hearth.Spacing.XL).padding(bottom = Hearth.Spacing.XXL),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
        ) {
            Overline("Copy text")
            when {
                state.loading -> Text("Reading this book’s contents…", style = HearthText.Body, color = palette.textSecondary)
                !state.allowed && state.error == null -> Text(
                    "This book’s publisher doesn’t allow copying its text.",
                    style = HearthText.Body,
                    color = palette.textSecondary,
                )
                state.allowed -> CopyChoices(vm, state.chapters, currentSection, state.copying)
            }
            state.error?.let {
                Text(
                    it,
                    style = HearthText.Caption,
                    color = palette.statusError,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}

@Composable
private fun CopyChoices(vm: ReaderViewModel, chapters: List<CopyChapter>, currentSection: String, copying: Boolean) {
    val palette = Hearth.palette
    val here = remember(chapters, currentSection) {
        chapters.indexOfLast { it.title == currentSection }.coerceAtLeast(0)
    }
    var first by rememberSaveable(chapters.size) { mutableIntStateOf(here) }
    var last by rememberSaveable(chapters.size) { mutableIntStateOf(here) }
    Text(
        "Copies the book’s text as plain paragraphs. Very long books may need to be copied a few chapters at a time.",
        style = HearthText.Caption,
        color = palette.textSecondary,
    )
    EmberButton(
        text = if (copying) "Copying…" else "Copy whole book",
        onClick = { if (!copying) vm.copyBookText() },
        leadingIcon = Icons.Outlined.ContentCopy,
        modifier = Modifier.fillMaxWidth(),
    )
    if (chapters.isEmpty()) return
    Text("Chapters", style = HearthText.Label, color = palette.text, modifier = Modifier.padding(top = Hearth.Spacing.M))
    ChapterPicker("From", chapters, first) { chosen ->
        first = chosen
        if (last < chosen) last = chosen
    }
    ChapterPicker("Through", chapters, last) { chosen ->
        last = chosen
        if (first > chosen) first = chosen
    }
    val count = last - first + 1
    Text(
        "$count ${if (count == 1) "chapter" else "chapters"} selected",
        style = HearthText.Caption,
        color = palette.textSecondary,
    )
    QuietButton(
        if (copying) "Copying…" else "Copy selected chapters",
        onClick = { if (!copying) vm.copyChapterText(first, last) },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ChapterPicker(label: String, chapters: List<CopyChapter>, selected: Int, onSelect: (Int) -> Unit) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    var expanded by remember { mutableStateOf(false) }
    val title = chapters.getOrNull(selected)?.title.orEmpty()
    Box {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).background(palette.bg, shape)
                .border(1.dp, palette.hairline, shape)
                .clickable(role = Role.DropdownList, onClickLabel = "Choose the $label chapter") { expanded = true }
                .padding(horizontal = Hearth.Spacing.M, vertical = Hearth.Spacing.S),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(label, style = HearthText.Caption, color = palette.textSecondary)
                Text(title, style = HearthText.Body, color = palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = null, tint = palette.textSecondary)
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = palette.bgElevated,
            border = BorderStroke(1.dp, palette.hairline),
            shadowElevation = if (eink.borderInsteadOfShadow) 0.dp else 8.dp,
            modifier = Modifier.heightIn(max = 360.dp),
        ) {
            chapters.forEachIndexed { index, chapter ->
                DropdownMenuItem(
                    text = {
                        Text(
                            chapter.title,
                            style = HearthText.Body,
                            color = if (index == selected) palette.ember else palette.text,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = (chapter.depth.coerceAtMost(2) * 12).dp),
                        )
                    },
                    onClick = {
                        expanded = false
                        onSelect(index)
                    },
                )
            }
        }
    }
}
