package com.enve.hearth.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.core.data.provider.RemoteCatalogFacet
import com.enve.engine.library.SavedBookList
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.LocalMantelInset
import com.enve.hearth.design.Overline
import com.enve.hearth.design.fadeHorizontalEdges
import com.enve.hearth.design.hearthDisplay

private val ShelfStatuses = listOf(
    StatusFilter.ALL,
    StatusFilter.CURRENTLY_READING,
    StatusFilter.UNREAD,
    StatusFilter.FINISHED,
    StatusFilter.DOWNLOADED,
)

private fun shelfTitle(status: StatusFilter): String =
    if (status == StatusFilter.ALL) "Everything" else status.label

@Composable
internal fun ShelvesMenu(
    facet: LibraryFacet,
    status: StatusFilter,
    savedList: SavedBookList?,
    savedCounts: Map<SavedBookList, Int>,
    onStatus: (StatusFilter) -> Unit,
    onSavedList: (SavedBookList) -> Unit,
    onCollections: () -> Unit,
) {
    val palette = Hearth.palette
    var open by remember { mutableStateOf(false) }
    val showingBooks = savedList == null && facet == LibraryFacet.BOOKS
    val showingCollections = savedList == null && facet == LibraryFacet.SHELVES
    val current = when {
        savedList != null -> savedList.title
        showingCollections -> "Collections"
        showingBooks && status != StatusFilter.ALL -> shelfTitle(status)
        else -> null
    }
    val sectionPadding = Modifier.padding(start = Hearth.Spacing.M, end = Hearth.Spacing.M, top = Hearth.Spacing.S, bottom = Hearth.Spacing.XS)
    Box {
        ControlPill(
            icon = Icons.Outlined.Bookmarks,
            label = current ?: "Shelves",
            active = current != null,
            description = "Shelves",
            state = current,
            onClick = { open = true },
        ) {
            Icon(
                Icons.Outlined.ExpandMore,
                contentDescription = null,
                tint = if (current != null) palette.ember else palette.textSecondary,
                modifier = Modifier.size(16.dp),
            )
        }
        LibraryMenu(expanded = open, onDismissRequest = { open = false }) {
            Overline("Status", modifier = sectionPadding)
            ShelfStatuses.forEach { option ->
                LibraryMenuOption(shelfTitle(option), selected = showingBooks && status == option) {
                    open = false
                    onStatus(option)
                }
            }
            Overline("Saved lists", modifier = sectionPadding)
            SavedBookList.entries.forEach { list ->
                val count = savedCounts[list] ?: 0
                LibraryMenuOption(
                    list.title,
                    supportingText = if (count == 1) "1 book" else "$count books",
                    selected = savedList == list,
                ) {
                    open = false
                    onSavedList(list)
                }
            }
            Overline("Collections", modifier = sectionPadding)
            LibraryMenuOption(
                "Collections",
                supportingText = "Server and personal collections",
                selected = showingCollections,
            ) {
                open = false
                onCollections()
            }
        }
    }
}

@Composable
internal fun FilterSortButton(activeFilterCount: Int, onClick: () -> Unit) {
    val palette = Hearth.palette
    val narrowed = activeFilterCount > 0
    ControlPill(
        icon = Icons.Outlined.FilterList,
        label = "Filter & Sort",
        active = narrowed,
        description = "Filter & Sort",
        state = if (narrowed) "$activeFilterCount active ${if (activeFilterCount == 1) "filter" else "filters"}" else null,
        onClick = onClick,
    ) {
        if (narrowed) {
            Box(
                Modifier
                    .sizeIn(minWidth = 18.dp, minHeight = 18.dp)
                    .clip(if (Hearth.eink.sharpCorners) RectangleShape else CircleShape)
                    .background(palette.ember)
                    .padding(horizontal = Hearth.Spacing.XS)
                    .clearAndSetSemantics {},
                contentAlignment = Alignment.Center,
            ) {
                Text("$activeFilterCount", style = HearthText.Overline, color = palette.readableOnEmber)
            }
        }
    }
}

@Composable
private fun ControlPill(
    icon: ImageVector,
    label: String,
    active: Boolean,
    description: String,
    state: String?,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = if (eink.sharpCorners) RectangleShape else RoundedCornerShape(50)
    val tint = if (active) palette.ember else palette.textSecondary
    val fill = when {
        active && eink.active -> palette.bg
        active -> palette.ember.copy(alpha = 0.16f)
        else -> palette.bgElevated
    }
    val outline = when {
        active && eink.active -> palette.ember
        active -> palette.ember.copy(alpha = 0.5f)
        else -> palette.hairline
    }
    Row(
        Modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clip(shape)
            .background(fill)
            .border(if (active && eink.active) 2.dp else 1.dp, outline, shape)
            .semantics {
                contentDescription = description
                state?.let { stateDescription = it }
            }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Hearth.Spacing.M, vertical = Hearth.Spacing.S),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
        Text(label, style = HearthText.Caption, color = tint, modifier = Modifier.clearAndSetSemantics {})
        trailing()
    }
}

@Composable
internal fun FloatingSearch(
    query: String,
    onQuery: (String) -> Unit,
    placeholder: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    Row(
        modifier
            .fillMaxWidth()
            .imePadding()
            .padding(bottom = if (expanded) Hearth.Spacing.M else LocalMantelInset.current)
            .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (expanded) {
            LaunchedEffect(Unit) { focusRequester.requestFocus() }
            val shape = RoundedCornerShape(50)
            Row(
                Modifier
                    .weight(1f)
                    .then(if (eink.suppressShadows) Modifier else Modifier.shadow(14.dp, shape, clip = false))
                    .clip(shape)
                    .background(palette.bgElevated)
                    .border(1.dp, palette.hairline, shape)
                    .padding(start = Hearth.Spacing.L, end = Hearth.Spacing.XS),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Search, contentDescription = null, tint = palette.textTertiary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(Hearth.Spacing.S))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text(placeholder, style = hearthDisplay(18.sp, FontWeight.Normal).copy(fontStyle = FontStyle.Italic), color = palette.textTertiary)
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = onQuery,
                        singleLine = true,
                        textStyle = hearthDisplay(18.sp, FontWeight.Normal).copy(color = palette.text),
                        cursorBrush = SolidColor(palette.ember),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                        modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                    )
                }
                IconButton(onClick = { onExpandedChange(false) }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Outlined.Close, contentDescription = "Close search", tint = palette.textTertiary, modifier = Modifier.size(18.dp))
                }
            }
        } else {
            val shape = CircleShape
            Box(
                Modifier
                    .size(54.dp)
                    .then(if (eink.suppressShadows) Modifier else Modifier.shadow(12.dp, shape, clip = false))
                    .clip(shape)
                    .background(palette.bgElevated)
                    .border(1.dp, palette.hairline, shape)
                    .clickable { onExpandedChange(true) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Search, contentDescription = "Search the library", tint = palette.ember, modifier = Modifier.size(22.dp))
            }
        }
    }
}

@Composable
internal fun FacetRow(selected: LibraryFacet?, onSelect: (LibraryFacet) -> Unit) {
    Row(
        Modifier.fillMaxWidth().fadeHorizontalEdges().horizontalScroll(rememberScrollState()).padding(horizontal = Hearth.Spacing.L),
        horizontalArrangement = Arrangement.spacedBy(if (Hearth.typeCompact) Hearth.Spacing.XS else Hearth.Spacing.S),
    ) {
        LibraryFacet.entries.filter { it != LibraryFacet.SHELVES }.forEach { f ->
            val isSelected = f == selected
            Box(
                Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .selectable(selected = isSelected, role = Role.Tab) { onSelect(f) }
                    .padding(horizontal = Hearth.Spacing.XS),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    f.name.lowercase().replaceFirstChar { it.uppercase() },
                    style = HearthText.Overline,
                    color = if (isSelected) Hearth.palette.ember else Hearth.palette.textTertiary,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
internal fun NameFilterChips(filters: LibraryAdvancedFilters, onRemove: (RemoteCatalogFacet, String) -> Unit) {
    val selected = listOf(
        RemoteCatalogFacet.AUTHOR to filters.authors,
        RemoteCatalogFacet.NARRATOR to filters.narrators,
        RemoteCatalogFacet.SERIES to filters.seriesNames,
    ).flatMap { (facet, names) -> names.sortedWith(String.CASE_INSENSITIVE_ORDER).map { facet to it } }
    if (selected.isEmpty()) return
    Row(
        Modifier.fillMaxWidth().fadeHorizontalEdges().horizontalScroll(rememberScrollState()).padding(horizontal = Hearth.Spacing.XL),
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        selected.forEach { (facet, name) ->
            HearthChip(
                label = "${facet.label}: $name  ✕",
                selected = true,
                onClick = { onRemove(facet, name) },
                modifier = Modifier.semantics { contentDescription = "Remove ${facet.label.lowercase()} filter $name" },
            )
        }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun FilterSortSheet(vm: HearthLibraryViewModel, onDismiss: () -> Unit) {
    val palette = Hearth.palette
    val sortStack by vm.sortStack.collectAsStateWithLifecycle()
    val status by vm.effectiveStatus.collectAsStateWithLifecycle()
    val media by vm.effectiveMedia.collectAsStateWithLifecycle()
    val readingEnabled by vm.readingEnabled.collectAsStateWithLifecycle()
    val advanced by vm.advancedFilters.collectAsStateWithLifecycle()
    val options by vm.filterOptions.collectAsStateWithLifecycle()
    val optionSearch by vm.filterOptionSearch.collectAsStateWithLifecycle()
    val plan by vm.catalogPlan.collectAsStateWithLifecycle()
    DisposableEffect(vm) {
        vm.setFilterSheetVisible(true)
        onDispose { vm.setFilterSheetVisible(false) }
    }
    val cachedOnly = if (plan.siloInScope) " · cached books only" else ""
    val sheetShape = if (Hearth.eink.sharpCorners) {
        androidx.compose.ui.graphics.RectangleShape
    } else {
        androidx.compose.material3.BottomSheetDefaults.ExpandedShape
    }
    androidx.compose.material3.ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = sheetShape,
        containerColor = palette.bgElevated,
    ) {
        Column(
            Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Hearth.Spacing.XL)
                .padding(bottom = Hearth.Spacing.XXL),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.L),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Overline("Library")
                    Text("Filter & Sort", style = hearthDisplay(22.sp, FontWeight.SemiBold), color = palette.text)
                }
                Text(
                    "Done", style = HearthText.Label, color = palette.ember,
                    modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onDismiss)
                        .padding(horizontal = Hearth.Spacing.M, vertical = Hearth.Spacing.S),
                )
            }

            Overline("Sort priority")
            if (sortStack.isEmpty()) {
                Text(
                    "Default order: recent books first.",
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
            }
            plan.sortNotice?.let { Text(it, style = HearthText.Caption, color = palette.ember) }
            sortStack.forEachIndexed { index, descriptor ->
                SortPriorityRow(
                    index = index,
                    descriptor = descriptor,
                    canMoveUp = index > 0,
                    canMoveDown = index < sortStack.lastIndex,
                    onDirection = { vm.setSortDirection(descriptor.field, it) },
                    onUp = { vm.moveSortUp(descriptor.field) },
                    onDown = { vm.moveSortDown(descriptor.field) },
                    onRemove = { vm.removeSort(descriptor.field) },
                )
            }

            val unused = LibrarySort.entries.filter { field ->
                field !in setOf(LibrarySort.PUBLICATION, LibrarySort.DOWNLOAD, LibrarySort.ADDED) && sortStack.none { it.field == field }
            }
            if (unused.isNotEmpty()) {
                Overline("Add sort")
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                    verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                ) {
                    unused.forEach { field ->
                        HearthChip("+ ${field.label}", selected = false, onClick = { vm.addSort(field) })
                    }
                }
            }

            if (sortStack.isNotEmpty()) {
                Overline("Primary direction")
                Row(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                    SortDirection.entries.forEach { dir ->
                        HearthChip(
                            "${dir.arrow} ${dir.label}",
                            selected = sortStack.first().direction == dir,
                            onClick = { vm.setPrimaryDirection(dir) },
                        )
                    }
                }
            }

            Overline("Status")
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
            ) {
                availableLibraryStatuses(readingEnabled).forEach { s ->
                    HearthChip(s.label, selected = s == status, onClick = { vm.setStatus(s) })
                }
            }

            Overline("Media")
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
            ) {
                availableLibraryMedia(readingEnabled).forEach { m ->
                    HearthChip(m.label, selected = m == media, onClick = { vm.setMedia(m) })
                }
            }

            if (plan.siloInScope && (advanced.minimumRating != null || advanced.seriesNeedsCache)) {
                Text(
                    "With a rating or series filter on, the whole result uses cached books. Silo books that haven't been cached won't appear.",
                    style = HearthText.Caption,
                    color = palette.ember,
                )
            }

            Overline("Rating$cachedOnly")
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
            ) {
                listOf<Float?>(null, 3f, 4f, 4.5f).forEach { rating ->
                    HearthChip(
                        label = rating?.let { "${"%.1f".format(it)}+ stars" } ?: "Any rating",
                        selected = advanced.minimumRating == rating,
                        onClick = { vm.setMinimumRating(rating) },
                    )
                }
            }

            Overline("Series$cachedOnly")
            Row(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                SeriesFilter.entries.forEach { series ->
                    HearthChip(
                        series.label,
                        selected = advanced.series == series,
                        onClick = { vm.setSeriesFilter(series) },
                    )
                }
            }

            if (options.remote || optionSearch.isNotEmpty() || options.genres.isNotEmpty() || options.languages.isNotEmpty()) {
                FilterOptionSearchField(optionSearch, vm::setFilterOptionSearch)
            }
            if (options.loading) {
                Text("Loading genres and languages…", style = HearthText.Caption, color = palette.textSecondary)
            }
            options.error?.let { error ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(error, style = HearthText.Caption, color = palette.statusError, modifier = Modifier.weight(1f))
                    androidx.compose.material3.TextButton(
                        onClick = vm::retryFilterOptions,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Retry", style = HearthText.Label, color = palette.ember) }
                }
            }
            if (options.hasMore) {
                Text(
                    "Showing the first matches. Type to find more genres or languages.",
                    style = HearthText.Caption,
                    color = palette.textTertiary,
                )
            }

            if (options.genres.isNotEmpty()) {
                Overline("Genres")
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                    verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                ) {
                    options.genres.forEach { genre ->
                        HearthChip(
                            genre,
                            selected = genre in advanced.genres,
                            onClick = { vm.toggleGenre(genre) },
                        )
                    }
                }
            }

            if (options.languages.isNotEmpty()) {
                Overline("Languages")
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                    verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                ) {
                    options.languages.forEach { language ->
                        HearthChip(
                            language,
                            selected = language in advanced.languages,
                            onClick = { vm.toggleLanguage(language) },
                        )
                    }
                }
            }

            Text(
                "Reset filters and sorting",
                style = HearthText.Label, color = palette.ember,
                modifier = Modifier.clip(RoundedCornerShape(50))
                    .clickable { vm.resetFiltersAndSorting() }
                    .padding(vertical = Hearth.Spacing.M),
            )
        }
    }
}

@Composable
private fun FilterOptionSearchField(value: String, onValueChange: (String) -> Unit) {
    val palette = Hearth.palette
    val shape = if (Hearth.eink.sharpCorners) RectangleShape else RoundedCornerShape(50)
    val keyboard = LocalSoftwareKeyboardController.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(shape).background(palette.bg)
            .border(1.dp, palette.hairline, shape)
            .padding(start = Hearth.Spacing.M, end = Hearth.Spacing.XS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Search, contentDescription = null, tint = palette.textTertiary, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(Hearth.Spacing.S))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text("Find a genre or language", style = HearthText.Body, color = palette.textTertiary)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = HearthText.Body.copy(color = palette.text),
                cursorBrush = SolidColor(palette.ember),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Find a genre or language" },
            )
        }
        if (value.isNotEmpty()) {
            IconButton(onClick = { onValueChange("") }, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Outlined.Close, contentDescription = "Clear genre and language search", tint = palette.textTertiary, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun SortPriorityRow(
    index: Int,
    descriptor: SortDescriptor,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onDirection: (SortDirection) -> Unit,
    onUp: () -> Unit,
    onDown: () -> Unit,
    onRemove: () -> Unit,
) {
    val palette = Hearth.palette
    val sharp = Hearth.eink.sharpCorners
    val shape = if (sharp) RectangleShape else RoundedCornerShape(Hearth.Radius.Inner)
    val field = descriptor.field.label
    val ascending = descriptor.direction == SortDirection.ASCENDING
    val flipped = if (ascending) SortDirection.DESCENDING else SortDirection.ASCENDING
    Column(
        Modifier.fillMaxWidth().clip(shape).background(palette.bg).border(1.dp, palette.hairline, shape)
            .padding(start = Hearth.Spacing.M, end = Hearth.Spacing.XS, top = Hearth.Spacing.S),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
        ) {
            Box(
                Modifier.size(24.dp).clip(if (sharp) RectangleShape else CircleShape).background(palette.ember.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Text("${index + 1}", style = HearthText.Overline, color = palette.ember)
            }
            Text(field, style = HearthText.Body, color = palette.text, modifier = Modifier.weight(1f))
        }
        androidx.compose.foundation.layout.FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                Modifier
                    .heightIn(min = 48.dp)
                    .clip(shape)
                    .semantics {
                        contentDescription = "$field order"
                        stateDescription = descriptor.direction.label
                    }
                    .clickable(role = Role.Button, onClickLabel = "Switch to ${flipped.label.lowercase()}") { onDirection(flipped) }
                    .padding(horizontal = Hearth.Spacing.XS),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
            ) {
                Icon(
                    if (ascending) Icons.Outlined.ArrowUpward else Icons.Outlined.ArrowDownward,
                    contentDescription = null,
                    tint = palette.ember,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    descriptor.direction.label,
                    style = HearthText.Label,
                    color = palette.textSecondary,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
            Row {
                SortActionButton(Icons.Outlined.KeyboardArrowUp, "Move $field up", enabled = canMoveUp, onClick = onUp)
                SortActionButton(Icons.Outlined.KeyboardArrowDown, "Move $field down", enabled = canMoveDown, onClick = onDown)
                SortActionButton(Icons.Outlined.Close, "Remove $field sort", enabled = true, onClick = onRemove)
            }
        }
    }
}

@Composable
private fun SortActionButton(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    val palette = Hearth.palette
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp)) {
        Icon(
            icon,
            contentDescription = label,
            tint = if (enabled) palette.textSecondary else palette.textTertiary.copy(alpha = 0.4f),
        )
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun FolderSortSheet(
    kind: BookFilterKind,
    settings: FolderSettings,
    onDismiss: () -> Unit,
) {
    val saved by settings.values.collectAsStateWithLifecycle()
    val options = saved[kind] ?: FolderOptions()
    val palette = Hearth.palette
    val stack = options.sort
    fun save(stack: List<SortDescriptor>) = settings.save(kind, options.copy(sort = stack))
    fun move(index: Int, to: Int) = save(stack.toMutableList().apply { add(to, removeAt(index)) })
    androidx.compose.material3.ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.bgElevated,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Hearth.Spacing.XL)
                .padding(bottom = Hearth.Spacing.XXL),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Filter & Sort", Modifier.weight(1f), style = hearthDisplay(22.sp, FontWeight.SemiBold), color = palette.text)
                HearthChip("Done", selected = false, onClick = onDismiss)
            }
            Text("Saved for " + kind.label.lowercase() + " folders in this profile.", style = HearthText.Caption, color = palette.textSecondary)
            Overline("Sort priority")
            if (stack.isEmpty()) Text(
                if (kind == BookFilterKind.SERIES) "Series reading order" else "Default folder order",
                style = HearthText.Body, color = palette.text,
            )
            stack.forEachIndexed { index, descriptor ->
                SortPriorityRow(
                    index, descriptor, index > 0, index < stack.lastIndex,
                    onDirection = { direction -> save(stack.map { if (it == descriptor) it.copy(direction = direction) else it }) },
                    onUp = { move(index, index - 1) },
                    onDown = { move(index, index + 1) },
                    onRemove = { save(stack - descriptor) },
                )
            }
            Overline("Add sort")
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
            ) {
                LibrarySort.entries.filter { field -> stack.none { it.field == field } }.forEach { field ->
                    HearthChip("+ " + field.label, selected = false, onClick = { save(stack + SortDescriptor(field, field.defaultDirection)) })
                }
            }
            Overline("Status")
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
            ) {
                StatusFilter.entries.forEach { status ->
                    HearthChip(status.label, selected = status == options.status, onClick = { settings.save(kind, options.copy(status = status)) })
                }
            }
            HearthChip("Reset folder settings", selected = false, onClick = { settings.save(kind, FolderOptions()) })
        }
    }
}
