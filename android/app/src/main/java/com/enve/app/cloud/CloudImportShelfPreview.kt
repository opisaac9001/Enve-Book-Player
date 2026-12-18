package com.enve.app.cloud

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.enve.app.data.fileimport.AudioGrouping
import com.enve.app.data.fileimport.ImportItem
import com.enve.app.data.fileimport.ImportPlanner
import com.enve.app.data.fileimport.ImportedFileKind
import com.enve.app.data.fileimport.ShelfBook
import com.enve.app.data.fileimport.SkipReason
import com.enve.app.data.fileimport.SkippedImportFile
import com.enve.app.ui.components.SettingsCard
import com.enve.app.ui.theme.DS
import com.enve.app.ui.theme.EnveTheme
import com.enve.app.ui.theme.eink
import com.enve.app.ui.theme.rememberAdaptiveMetrics
import com.enve.app.ui.theme.scaled

private const val MAX_SKIPPED_ROWS = 100

@Composable
internal fun ShelfPreviewList(
    preview: FolderShelfPreview,
    onOrganizeChange: (Boolean) -> Unit,
    onToggleShelf: (String) -> Unit,
) {
    val colors = EnveTheme.colors
    val eink = EnveTheme.eink
    val metrics = rememberAdaptiveMetrics()
    val rowPadding = Modifier.padding(horizontal = DS.Spacing.LG.scaled(metrics), vertical = DS.Spacing.SM.scaled(metrics))
    val tint = if (eink.monochrome) colors.primaryText else colors.accent
    val books = preview.plan.books
    val skipped = preview.plan.skipped

    LazyColumn(modifier = Modifier.fillMaxSize()) {
        item(key = "summary") {
            Column(modifier = rowPadding, verticalArrangement = Arrangement.spacedBy(DS.Spacing.XS.scaled(metrics))) {
                Text(
                    text = "Shelves from ${preview.folderName}",
                    color = colors.primaryText,
                    fontSize = DS.FontSize.Headline.scaled(metrics),
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = buildList {
                        add(count(books.size, "book", "books"))
                        add(count(preview.plan.shelves.count { it.name != null }, "shelf", "shelves"))
                        if (preview.alreadyImported.isNotEmpty()) add("${preview.alreadyImported.size} already in library")
                        if (preview.renamedCount > 0) add("${preview.renamedCount} renamed")
                        if (skipped.isNotEmpty()) add("${skipped.size} skipped")
                    }.joinToString(" • "),
                    color = colors.secondaryText,
                    fontSize = DS.FontSize.Footnote.scaled(metrics),
                )
                if (preview.truncated) {
                    PreviewNote("This folder is very large. Only part of it is shown and will be imported.")
                }
                if (preview.providerStillLoading) {
                    PreviewNote("The provider is still fetching some folders. Close the preview and try again in a moment.")
                }
            }
        }
        item(key = "organize") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .toggleable(value = preview.organize, role = Role.Switch, onValueChange = onOrganizeChange)
                    .then(rowPadding),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Organize into shelves", color = colors.primaryText, fontSize = DS.FontSize.Body.scaled(metrics))
                    Text(
                        "Each folder becomes a shelf. Shelves that already exist with the same name are reused.",
                        color = colors.secondaryText,
                        fontSize = DS.FontSize.Caption.scaled(metrics),
                    )
                }
                Switch(
                    checked = preview.organize,
                    onCheckedChange = null,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = colors.background,
                        checkedTrackColor = tint,
                        uncheckedThumbColor = colors.secondaryText,
                        uncheckedTrackColor = colors.secondaryBackground,
                        uncheckedBorderColor = colors.secondaryText,
                    ),
                )
            }
        }
        preview.plan.shelves.forEach { shelf ->
            val name = shelf.name
            item(key = "shelf:${name.orEmpty()}") {
                if (name != null && preview.organize) {
                    val included = name !in preview.excludedShelves
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(value = included, role = Role.Checkbox, onValueChange = { onToggleShelf(name) })
                            .then(rowPadding)
                            .semantics { heading() },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ShelfHeading(name, shelf.books.size, Modifier.weight(1f))
                        Checkbox(
                            checked = included,
                            onCheckedChange = null,
                            colors = CheckboxDefaults.colors(checkedColor = tint, uncheckedColor = colors.secondaryText),
                        )
                    }
                } else {
                    ShelfHeading(
                        name = name ?: "Not on a shelf",
                        bookCount = shelf.books.size,
                        modifier = rowPadding.semantics { heading() },
                    )
                }
            }
            items(shelf.books) { book -> PreviewBookRow(book, book.item in preview.alreadyImported) }
        }
        if (skipped.isNotEmpty()) {
            item(key = "skipped") {
                Text(
                    text = "Skipped",
                    color = colors.primaryText,
                    fontSize = DS.FontSize.Subheadline.scaled(metrics),
                    fontWeight = FontWeight.SemiBold,
                    modifier = rowPadding.semantics { heading() },
                )
            }
            items(skipped.take(MAX_SKIPPED_ROWS)) { file -> SkippedRow(file) }
            if (skipped.size > MAX_SKIPPED_ROWS) {
                item(key = "skipped-more") {
                    PreviewNote("And ${skipped.size - MAX_SKIPPED_ROWS} more.", rowPadding)
                }
            }
        }
    }
}

@Composable
internal fun ShelfPreviewBar(
    preview: FolderShelfPreview,
    grouping: AudioGrouping,
    loading: Boolean,
    onGroupingChange: (AudioGrouping) -> Unit,
    onDismiss: () -> Unit,
    onImport: () -> Unit,
    modifier: Modifier,
) {
    val colors = EnveTheme.colors
    val eink = EnveTheme.eink
    val metrics = rememberAdaptiveMetrics()
    val books = preview.plan.books.size
    val shelves = preview.plan.shelves.count { preview.shelfFor(it) != null }
    val ready = books > 0 && !loading
    val hasAudioSets = preview.files.count { it.file.kind == ImportedFileKind.AUDIO } > 1
    SettingsCard(modifier = modifier.padding(bottom = DS.Spacing.MD.scaled(metrics))) {
        Column(
            modifier = Modifier.padding(DS.Spacing.MD.scaled(metrics)),
            verticalArrangement = Arrangement.spacedBy(DS.Spacing.SM.scaled(metrics)),
        ) {
            if (hasAudioSets) GroupingChips(grouping, onGroupingChange)
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onDismiss) {
                    Text("Back", color = colors.secondaryText)
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onImport, enabled = ready) {
                    Text(
                        text = buildString {
                            append("Import ${count(books, "book", "books")}")
                            if (shelves > 0) append(" to ${count(shelves, "shelf", "shelves")}")
                        },
                        color = if (ready) (if (eink.monochrome) colors.primaryText else colors.accent) else colors.tertiaryText,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun ShelfHeading(name: String, bookCount: Int, modifier: Modifier) {
    val colors = EnveTheme.colors
    val metrics = rememberAdaptiveMetrics()
    Column(modifier = modifier) {
        Text(
            text = name,
            color = colors.primaryText,
            fontSize = DS.FontSize.Subheadline.scaled(metrics),
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(count(bookCount, "book", "books"), color = colors.tertiaryText, fontSize = DS.FontSize.Caption.scaled(metrics))
    }
}

@Composable
private fun PreviewBookRow(book: ShelfBook, alreadyImported: Boolean) {
    val colors = EnveTheme.colors
    val metrics = rememberAdaptiveMetrics()
    val item = book.item
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .padding(
                start = DS.Spacing.XL.scaled(metrics),
                end = DS.Spacing.LG.scaled(metrics),
                top = DS.Spacing.XS.scaled(metrics),
                bottom = DS.Spacing.XS.scaled(metrics),
            ),
    ) {
        Text(
            text = item.title,
            color = colors.primaryText,
            fontSize = DS.FontSize.Body.scaled(metrics),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val details = buildList {
            if (item is ImportItem.Audiobook) {
                add(count(item.tracks.size, "track", "tracks"))
                if (book.discCount > 1) add("${book.discCount} discs")
            } else {
                add(item.files.single().extension.uppercase())
            }
            if (book.titleChanged) add("was ${book.originalName}")
            if (alreadyImported) add("Already in library")
        }
        Text(
            text = details.joinToString(" • "),
            color = colors.secondaryText,
            fontSize = DS.FontSize.Caption.scaled(metrics),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SkippedRow(file: SkippedImportFile) {
    val colors = EnveTheme.colors
    val metrics = rememberAdaptiveMetrics()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = DS.Spacing.LG.scaled(metrics), vertical = DS.Spacing.XS.scaled(metrics)),
    ) {
        Text(
            text = file.name,
            color = colors.secondaryText,
            fontSize = DS.FontSize.Footnote.scaled(metrics),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = listOf(file.location, skipReason(file.reason)).filter { it.isNotEmpty() }.joinToString(" • "),
            color = colors.tertiaryText,
            fontSize = DS.FontSize.Caption.scaled(metrics),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PreviewNote(text: String, modifier: Modifier = Modifier) {
    val colors = EnveTheme.colors
    val metrics = rememberAdaptiveMetrics()
    Text(text = text, color = colors.tertiaryText, fontSize = DS.FontSize.Caption.scaled(metrics), modifier = modifier)
}

private fun skipReason(reason: SkipReason): String = when (reason) {
    SkipReason.UNSUPPORTED -> "Not a supported book format"
    SkipReason.DUPLICATE -> "Duplicate of another file"
    SkipReason.OVER_LIMIT -> "Over the ${ImportPlanner.MAX_FILES}-file limit"
}

private fun count(value: Int, one: String, many: String): String = if (value == 1) "1 $one" else "$value $many"
