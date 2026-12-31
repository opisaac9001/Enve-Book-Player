package com.enve.hearth.journal

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.core.data.local.DailyPassageSource
import com.enve.core.data.model.Book
import com.enve.core.data.model.ReaderAnnotation
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.hearthDisplay
import com.enve.hearth.home.HearthQuotes
import com.enve.hearth.shell.profileViewModel
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun JournalPassageSection(
    onOpenAnnotation: ((Book, ReaderAnnotation) -> Unit)?,
    onOpenNotebook: ((Book) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val vm: JournalPassageViewModel = profileViewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = if (eink.sharpCorners) RectangleShape else RoundedCornerShape(Hearth.Radius.Card)
    val personalAvailable = onOpenAnnotation != null || onOpenNotebook != null
    val source = if (personalAvailable) state.source else DailyPassageSource.QUOTES
    val passage = state.passage?.takeIf { personalAvailable }
    var notice by rememberSaveable(state.day?.toEpochDay(), source) { mutableStateOf<String?>(null) }

    fun open(shown: DailyPassage) {
        scope.launch {
            val current = vm.confirm(shown)
            if (current == null) {
                notice = "That passage is no longer available."
                return@launch
            }
            val notebook = onOpenNotebook?.takeIf { current.book.primaryFileType.equals("EPUB", ignoreCase = true) }
            when {
                current.exactLocation && onOpenAnnotation != null -> onOpenAnnotation(current.book, current.annotation)
                notebook != null -> notebook(current.book)
                else -> notice = "This highlight has no saved location to open."
            }
        }
    }

    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(palette.bgElevated)
            .border(if (eink.active) 1.5.dp else 1.dp, if (eink.active) palette.text else palette.hairline, shape)
            .padding(Hearth.Spacing.L)
            .testTag("journal-passage"),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
    ) {
        Overline(
            when (source) {
                DailyPassageSource.QUOTES -> "Daily passage"
                DailyPassageSource.HIGHLIGHTS -> "From your highlights"
                DailyPassageSource.ON_THIS_DAY -> "On this day"
            },
        )
        when {
            state.dismissed -> {
                Text("Hidden for today.", style = HearthText.Body, color = palette.textSecondary)
                PassageActions { PassageAction("Show again") { vm.select(source) } }
            }
            source == DailyPassageSource.QUOTES -> {
                val quote = HearthQuotes.daily
                PassageText(quote.text, quote.author)
                PassageActions { PassageAction("Not today", vm::dismiss) }
            }
            passage == null -> {
                Text(
                    if (source == DailyPassageSource.ON_THIS_DAY) {
                        "Nothing highlighted on this day in earlier years."
                    } else {
                        "No highlights to show. Passages you highlight while reading appear here."
                    },
                    style = HearthText.Body,
                    color = palette.textSecondary,
                )
                if (state.hasExclusions) {
                    PassageActions { PassageAction("Restore hidden passages", vm::restore) }
                }
            }
            else -> {
                val years = passage.yearsAgo
                val attribution = listOfNotNull(
                    passage.book.title,
                    passage.book.author?.takeIf(String::isNotBlank),
                    years?.let { if (it == 1) "1 year ago" else "$it years ago" },
                ).joinToString(" · ")
                PassageText(passage.text, attribution)
                PassageActions {
                    PassageAction(if (passage.exactLocation) "Open in book" else "Open notebook") { open(passage) }
                    PassageAction("Not today", vm::dismiss)
                    PassageAction("Hide this passage") { vm.exclude(passage) }
                    PassageAction("Hide this book") { vm.excludeBook(passage) }
                }
            }
        }
        notice?.let { message ->
            Text(
                message,
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = HearthText.Caption,
                color = palette.textSecondary,
            )
        }
        if (personalAvailable) {
            FlowRow(
                Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
            ) {
                SourceChoice("Quotes", source == DailyPassageSource.QUOTES) { vm.select(DailyPassageSource.QUOTES) }
                SourceChoice("My highlights", source == DailyPassageSource.HIGHLIGHTS) { vm.select(DailyPassageSource.HIGHLIGHTS) }
                SourceChoice("On this day", source == DailyPassageSource.ON_THIS_DAY) { vm.select(DailyPassageSource.ON_THIS_DAY) }
            }
        }
    }
}

@Composable
private fun PassageText(text: String, attribution: String) {
    val palette = Hearth.palette
    Text(text, style = hearthDisplay(18.sp, FontWeight.Medium), color = palette.text)
    if (attribution.isNotBlank()) {
        Text(attribution, style = HearthText.Caption, color = palette.textSecondary)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PassageActions(content: @Composable () -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.L)) { content() }
}

@Composable
private fun PassageAction(label: String, onClick: () -> Unit) {
    val palette = Hearth.palette
    Box(
        Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = HearthText.Label, color = if (Hearth.eink.active) palette.text else palette.ember)
    }
}

@Composable
private fun SourceChoice(label: String, selected: Boolean, onSelect: () -> Unit) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = if (eink.sharpCorners) RectangleShape else RoundedCornerShape(50)
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .selectable(selected, role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = Hearth.Spacing.S),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            Modifier
                .clip(shape)
                .then(if (selected) Modifier.background(palette.text) else Modifier.border(1.dp, palette.textSecondary, shape))
                .padding(horizontal = Hearth.Spacing.M, vertical = Hearth.Spacing.XS),
            style = HearthText.Caption,
            color = if (selected) palette.bg else palette.text,
        )
    }
}
