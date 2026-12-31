package com.enve.hearth.library

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.hearth.design.CoverBinding
import com.enve.hearth.design.CoverFlightSource
import com.enve.hearth.design.CoverTile
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.ShelfColors
import com.enve.hearth.design.HearthPalette
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.LocalMantelInset
import com.enve.hearth.design.bookCoverFlightKey
import com.enve.hearth.design.hearthDisplay
import com.enve.hearth.hasPlayableAudio

private val ShelfPost = 10.dp
private val ShelfInset = 6.dp
private val ShelfLedge = 14.dp
private val ShelfHeadroom = 16.dp
private val ShelfCornice = 12.dp
private val ShelfLift = 6.dp
@Immutable
private class ShelfWood(
    val recess: Color,
    val recessLit: Color,
    val frame: Color,
    val frameLit: Color,
    val frameShade: Color,
    val ledge: Color,
    val ledgeLit: Color,
    val ledgeShade: Color,
    val highlight: Color,
    val grain: Color,
    val shadow: Color,
)

@Composable
private fun rememberShelfWood(): ShelfWood {
    val palette = Hearth.palette
    return remember(palette) {
        val walnut = palette.wood.takeIf { it.alpha > 0f } ?: ShelfColors.Walnut
        ShelfWood(
            recess = lerp(walnut, Color.Black, 0.74f),
            recessLit = lerp(walnut, Color.Black, 0.56f),
            frame = lerp(walnut, Color.Black, 0.2f),
            frameLit = lerp(walnut, ShelfColors.LampLight, 0.14f),
            frameShade = lerp(walnut, Color.Black, 0.46f),
            ledge = walnut,
            ledgeLit = lerp(walnut, ShelfColors.LampLight, 0.24f),
            ledgeShade = lerp(walnut, Color.Black, 0.42f),
            highlight = lerp(walnut, ShelfColors.LampLight, 0.55f).copy(alpha = 0.85f),
            grain = Color.Black.copy(alpha = 0.12f),
            shadow = Color.Black.copy(alpha = 0.44f),
        )
    }
}

private class ShelfPendingAction(val book: Book, val action: ShelfDestructiveAction)

private enum class ShelfDestructiveAction(val title: String, val confirmLabel: String) {
    REMOVE_DOWNLOAD("Remove download?", "Remove"),
    HIDE("Hide from library?", "Hide"),
    ;

    fun message(bookTitle: String): String = when (this) {
        REMOVE_DOWNLOAD -> "This removes the downloaded files for \"$bookTitle\" from this device."
        HIDE -> "This hides \"$bookTitle\" from Enve's library."
    }
}

@Composable
internal fun LibraryBookshelf(
    books: List<Book>,
    prefs: LibraryShelfPrefs,
    vm: HearthLibraryViewModel,
    selectionMode: Boolean,
    selection: Set<String>,
    onOpen: (Book) -> Unit,
    onPlay: (Book) -> Unit,
    onToggleFinished: (Book) -> Unit,
    openBookKey: String? = null,
    canGroup: Boolean = false,
) {
    val palette = Hearth.palette
    val fontScale = LocalDensity.current.fontScale
    val listState = rememberLazyListState()
    val wood = rememberShelfWood()
    var anchorKey by rememberSaveable { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<ShelfPendingAction?>(null) }
    val grouped = remember(books, prefs.groupSeries, selectionMode, canGroup) {
        if (prefs.groupSeries && canGroup && !selectionMode) groupBookshelf(books) else null
    }
    val shelfBooks = grouped?.shelf ?: books
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    val open: (Book) -> Unit = { book ->
        anchorKey = bookGridKey(book)
        onOpen(book)
    }
    val play: (Book) -> Unit = { book ->
        anchorKey = bookGridKey(book)
        onPlay(book)
    }
    expanded?.let { key ->
        grouped?.boxes?.get(key)?.let { box ->
            BookshelfSeriesSheet(box, close = { expanded = null }, open = open)
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val contentWidth = (maxWidth - (Hearth.Spacing.L + ShelfPost + ShelfInset) * 2).value - 1f
        val metrics = remember(contentWidth, fontScale) { shelfMetrics(contentWidth.coerceAtLeast(160f), fontScale) }
        val rows = remember(shelfBooks, metrics, prefs.style, prefs.featured) {
            shelfRows(shelfBooks, metrics, prefs.style, prefs.featured)
        }
        val featured = remember(prefs.featured) { prefs.featured.toSet() }
        val rowKeys = remember(rows) { rows.map(ShelfRow::key) }
        val anchorRowKey = remember(rows, anchorKey, grouped) {
            val representative = grouped?.boxes?.values?.firstOrNull { box ->
                box.volumes.any { bookGridKey(it) == anchorKey }
            }?.let { box -> shelfBooks.firstOrNull { grouped.boxes[it.uniqueKey] === box } }
            shelfAnchorRowKey(rows, representative?.let(::bookGridKey) ?: anchorKey)
        }
        val revealAnchor = remember(books, anchorKey, openBookKey) {
            openBookKey != null && books.any { it.uniqueKey == openBookKey && bookGridKey(it) == anchorKey }
        }
        AnchorListItem(listState, rowKeys, anchorRowKey, revealAnchor)
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(
                start = Hearth.Spacing.L,
                end = Hearth.Spacing.L,
                bottom = LocalMantelInset.current + Hearth.Spacing.L,
            ),
            modifier = Modifier.fillMaxSize().testTag("library-bookshelf"),
        ) {
            itemsIndexed(rows, key = { _, row -> row.key }, contentType = { _, _ -> "shelf" }) { index, row ->
                ShelfBay(wood = wood, bookHeight = metrics.bookHeight.dp, first = index == 0, gap = metrics.gap.dp) {
                    row.books.forEach { book ->
                        key(book.uniqueKey) {
                            val faceOut = book.uniqueKey == row.faceOutKey
                            val box = grouped?.boxes?.get(book.uniqueKey)
                            if (box != null) {
                                BookshelfSlipcase(
                                    box, faceOut,
                                    if (faceOut) faceOutWidth(book, metrics).dp else (spineThickness(book, metrics) * row.spineScale).dp,
                                    metrics.bookHeight.dp,
                                ) { expanded = book.uniqueKey }
                            } else {
                                ShelfBook(
                                    book = book,
                                    faceOut = faceOut,
                                    width = if (faceOut) faceOutWidth(book, metrics).dp else (spineThickness(book, metrics) * row.spineScale).dp,
                                    height = if (faceOut) metrics.bookHeight.dp else spineHeight(book, metrics).dp,
                                    featured = (book.uniqueKey in featured).takeIf { prefs.style == ShelfStyle.MIXED },
                                    vm = vm,
                                    selectionMode = selectionMode,
                                    selected = book.uniqueKey in selection,
                                    coverVisible = book.uniqueKey != openBookKey,
                                    onOpen = open,
                                    onPlay = play,
                                    onToggleFinished = onToggleFinished,
                                    onDestructive = { action -> pending = ShelfPendingAction(book, action) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    pending?.let { request ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(request.action.title) },
            text = { Text(request.action.message(request.book.title)) },
            confirmButton = {
                TextButton(onClick = {
                    when (request.action) {
                        ShelfDestructiveAction.REMOVE_DOWNLOAD -> vm.removeDownload(request.book)
                        ShelfDestructiveAction.HIDE -> vm.hide(request.book)
                    }
                    pending = null
                }) { Text(request.action.confirmLabel, color = palette.statusError) }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ShelfBay(
    wood: ShelfWood,
    bookHeight: Dp,
    first: Boolean,
    gap: Dp,
    content: @Composable () -> Unit,
) {
    val cornice = if (first) ShelfCornice else 0.dp
    Box(
        Modifier
            .fillMaxWidth()
            .height(bookHeight + ShelfHeadroom + ShelfLedge + cornice)
            .shelfBay(wood, cornice),
    ) {
        Row(
            Modifier
                .align(Alignment.BottomStart)
                .padding(start = ShelfPost + ShelfInset, end = ShelfPost + ShelfInset, bottom = ShelfLedge),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalAlignment = Alignment.Bottom,
        ) { content() }
    }
}

private fun Modifier.shelfBay(wood: ShelfWood, cornice: Dp): Modifier = drawWithCache {
    val post = ShelfPost.toPx()
    val ledge = ShelfLedge.toPx()
    val top = cornice.toPx()
    val floor = size.height - ledge
    val inner = Size(size.width - post * 2, floor - top)
    val sideShade = 16.dp.toPx()
    val topShade = 24.dp.toPx()
    val floorShade = 10.dp.toPx()
    val lip = 1.5.dp.toPx()
    val back = Brush.verticalGradient(listOf(wood.recess, wood.recessLit), startY = top, endY = floor)
    val underShelf = Brush.verticalGradient(listOf(wood.shadow, Color.Transparent), startY = top, endY = top + topShade)
    val leftWall = Brush.horizontalGradient(listOf(wood.shadow, Color.Transparent), startX = post, endX = post + sideShade)
    val rightWall = Brush.horizontalGradient(
        listOf(Color.Transparent, wood.shadow),
        startX = size.width - post - sideShade,
        endX = size.width - post,
    )
    val contact = Brush.verticalGradient(listOf(Color.Transparent, wood.shadow), startY = floor - floorShade, endY = floor)
    val leftPost = Brush.horizontalGradient(listOf(wood.frameLit, wood.frame, wood.frameShade), startX = 0f, endX = post)
    val rightPost = Brush.horizontalGradient(
        listOf(wood.frameShade, wood.frame, wood.frameLit),
        startX = size.width - post,
        endX = size.width,
    )
    val board = Brush.verticalGradient(listOf(wood.ledgeLit, wood.ledge, wood.ledgeShade), startY = floor, endY = size.height)
    val crown = Brush.verticalGradient(listOf(wood.frameLit, wood.frame, wood.frameShade), startY = 0f, endY = top)
    onDrawBehind {
        drawRect(back, topLeft = Offset(post, top), size = inner)
        drawRect(underShelf, topLeft = Offset(post, top), size = Size(inner.width, topShade))
        drawRect(leftWall, topLeft = Offset(post, top), size = Size(sideShade, inner.height))
        drawRect(rightWall, topLeft = Offset(size.width - post - sideShade, top), size = Size(sideShade, inner.height))
        drawRect(contact, topLeft = Offset(post, floor - floorShade), size = Size(inner.width, floorShade))
        drawRect(leftPost, topLeft = Offset.Zero, size = Size(post, size.height))
        drawRect(rightPost, topLeft = Offset(size.width - post, 0f), size = Size(post, size.height))
        drawRect(board, topLeft = Offset(post, floor), size = Size(inner.width, ledge))
        drawRect(wood.highlight, topLeft = Offset(post, floor), size = Size(inner.width, lip))
        for (line in 1..3) {
            val y = floor + ledge * line / 4f
            drawLine(wood.grain, Offset(post, y), Offset(size.width - post, y), strokeWidth = 1f)
        }
        if (top > 0f) {
            drawRect(crown, topLeft = Offset.Zero, size = Size(size.width, top))
            drawRect(wood.highlight, topLeft = Offset.Zero, size = Size(size.width, lip))
            drawLine(wood.shadow, Offset(0f, top), Offset(size.width, top), strokeWidth = lip)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ShelfBook(
    book: Book,
    faceOut: Boolean,
    width: Dp,
    height: Dp,
    featured: Boolean?,
    vm: HearthLibraryViewModel,
    selectionMode: Boolean,
    selected: Boolean,
    coverVisible: Boolean,
    onOpen: (Book) -> Unit,
    onPlay: (Book) -> Unit,
    onToggleFinished: (Book) -> Unit,
    onDestructive: (ShelfDestructiveAction) -> Unit,
) {
    val palette = Hearth.palette
    val animate = !Hearth.eink.suppressAnimations && !Hearth.reduceMotion
    var menu by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val lift by animateDpAsState(
        targetValue = if (animate && !faceOut && (pressed || selected)) ShelfLift else 0.dp,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessMedium),
        label = "shelfLift",
    )
    val progress = remember(book) { shelfProgress(book) }
    val label = remember(book, progress, featured) { shelfBookLabel(book, progress, featured == true) }
    val shape = RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp)
    val isSelected = selected
    Box(
        Modifier
            .width(width)
            .height(height)
            .graphicsLayer { translationY = -lift.toPx() }
            .combinedClickable(
                interactionSource = interaction,
                indication = if (faceOut && animate) null else LocalIndication.current,
                role = Role.Button,
                onLongClickLabel = if (selectionMode) null else "More options",
                onLongClick = { if (!selectionMode) menu = true },
                onClick = { if (selectionMode) vm.toggleSelected(book) else onOpen(book) },
            )
            .semantics {
                contentDescription = label
                if (selectionMode) this.selected = isSelected
            },
    ) {
        Box(Modifier.fillMaxSize().clearAndSetSemantics { }) {
            if (faceOut) {
                ShelfCover(book, progress, interaction, coverVisible)
            } else {
                ShelfSpine(book, progress, wide = width >= 40.dp, shape = shape)
            }
            if (selected) {
                Box(Modifier.fillMaxSize().border(2.dp, palette.ember, if (faceOut) RoundedCornerShape(Hearth.Radius.Cover) else shape))
                Icon(
                    Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = palette.ember,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .clip(CircleShape)
                        .background(palette.bg)
                        .size(20.dp),
                )
            }
        }
        ShelfBookMenu(
            expanded = menu,
            onDismiss = { menu = false },
            book = book,
            vm = vm,
            featured = featured,
            onPlay = onPlay,
            onToggleFinished = onToggleFinished,
            onDestructive = onDestructive,
        )
    }
}

@Composable
private fun ShelfBookMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    book: Book,
    vm: HearthLibraryViewModel,
    featured: Boolean?,
    onPlay: (Book) -> Unit,
    onToggleFinished: (Book) -> Unit,
    onDestructive: (ShelfDestructiveAction) -> Unit,
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        val listen = book.hasPlayableAudio
        DropdownMenuItem(text = { Text(if (listen) "Play" else "Read") }, onClick = { onDismiss(); onPlay(book) })
        if (listen) {
            DropdownMenuItem(text = { Text("Play next") }, onClick = { onDismiss(); vm.addNext(book) })
            DropdownMenuItem(text = { Text("Add to Up Next") }, onClick = { onDismiss(); vm.addLast(book) })
        }
        if (featured != null) {
            DropdownMenuItem(
                text = { Text(if (featured) "Stop featuring cover" else "Feature cover on shelf") },
                onClick = { onDismiss(); vm.toggleShelfFeatured(book) },
            )
        }
        DropdownMenuItem(
            text = { Text(if (book.isFinished) "Mark unfinished" else "Mark finished") },
            onClick = { onDismiss(); onToggleFinished(book) },
        )
        if (book.source != BookSource.LOCAL) {
            if (book.isDownloaded) {
                DropdownMenuItem(
                    text = { Text("Remove download") },
                    onClick = { onDismiss(); onDestructive(ShelfDestructiveAction.REMOVE_DOWNLOAD) },
                )
            } else {
                DropdownMenuItem(text = { Text("Download") }, onClick = { onDismiss(); vm.download(book) })
            }
        }
        DropdownMenuItem(
            text = { Text("Hide from library") },
            onClick = { onDismiss(); onDestructive(ShelfDestructiveAction.HIDE) },
        )
        DropdownMenuItem(text = { Text("Choose books") }, onClick = { onDismiss(); vm.startSelection(book) })
    }
}

@Immutable
private class SpineColors(val cloth: Color, val ink: Color, val band: Color)

private fun spineColors(cloth: SpineCloth): SpineColors {
    val ground = Color.hsl(cloth.hue, cloth.saturation, cloth.lightness)
    val ink = when {
        cloth.pale -> Color.hsl(cloth.hue, 0.35f, 0.16f)
        cloth.gilt -> ShelfColors.GiltFoil
        else -> Color.hsl(cloth.hue, 0.3f, 0.93f)
    }
    return SpineColors(ground, ink, if (cloth.pale) ink.copy(alpha = 0.5f) else ShelfColors.GiltFoil.copy(alpha = 0.72f))
}

private fun Modifier.clothTexture(colors: SpineColors): Modifier = drawWithCache {
    val weave = 2.dp.toPx()
    val band = 1.dp.toPx()
    val bandInset = 7.dp.toPx()
    val bandGap = 3.dp.toPx()
    val edge = Color.Black.copy(alpha = 0.3f)
    val thread = Color.Black.copy(alpha = 0.07f)
    val round = Brush.horizontalGradient(0f to edge, 0.2f to Color.Transparent, 0.72f to Color.Transparent, 1f to edge)
    val sheen = Brush.horizontalGradient(
        0.18f to Color.Transparent,
        0.36f to Color.White.copy(alpha = 0.09f),
        0.52f to Color.Transparent,
    )
    val bands = listOf(bandInset, bandInset + bandGap, size.height - bandInset, size.height - bandInset - bandGap)
    onDrawBehind {
        drawRect(colors.cloth)
        var x = weave
        while (x < size.width) {
            drawLine(thread, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
            x += weave
        }
        var y = weave
        while (y < size.height) {
            drawLine(thread, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
            y += weave * 2
        }
        drawRect(round)
        drawRect(sheen)
        bands.forEach { at ->
            drawRect(colors.band, topLeft = Offset(0f, at), size = Size(size.width, band))
        }
    }
}

internal fun Modifier.quarterTurn(): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(
        Constraints(
            minWidth = constraints.minHeight,
            maxWidth = constraints.maxHeight,
            minHeight = constraints.minWidth,
            maxHeight = constraints.maxWidth,
        ),
    )
    layout(placeable.height, placeable.width) {
        val shift = (placeable.width - placeable.height) / 2
        placeable.placeWithLayer(-shift, shift) { rotationZ = 90f }
    }
}

@Composable
private fun ShelfSpine(book: Book, progress: ShelfProgress, wide: Boolean, shape: RoundedCornerShape) {
    val colors = remember(book.title, book.author) { spineColors(spineCloth(book)) }
    val author = remember(book.author) { spineAuthorLabel(book.author)?.uppercase() }
    val ribbons = shelfRibbons(progress, Hearth.palette)
    val ribbonReach = 30.dp
    val head = if (ribbons.isEmpty()) 14.dp else ribbons.maxOf { ribbonLength(it.fraction, ribbonReach) } + 4.dp
    val foot = when (progress.kind) {
        ShelfProgressKind.NONE -> 14.dp
        ShelfProgressKind.BOTH -> 38.dp
        else -> 24.dp
    }
    Box(Modifier.fillMaxSize().clip(shape).clothTexture(colors)) {
        Row(
            Modifier
                .fillMaxSize()
                .padding(top = head, bottom = foot)
                .quarterTurn()
                .padding(horizontal = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
        ) {
            Text(
                book.title,
                style = hearthDisplay(if (wide) 12.sp else 11.sp, FontWeight.SemiBold).copy(lineHeight = 13.sp),
                color = colors.ink,
                maxLines = if (wide) 2 else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            author?.let {
                Text(
                    it,
                    style = HearthText.Overline.copy(fontSize = 8.sp, letterSpacing = 0.8.sp),
                    color = colors.ink.copy(alpha = 0.8f),
                    maxLines = 1,
                )
            }
        }
        ShelfRibbons(ribbons, width = if (ribbons.size > 1) 5.dp else 7.dp, reach = ribbonReach, modifier = Modifier.align(Alignment.TopCenter))
        Column(
            Modifier.align(Alignment.BottomCenter).padding(bottom = Hearth.Spacing.S),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XXS),
        ) {
            shelfSymbols(progress.kind).forEach { symbol ->
                Icon(symbol, contentDescription = null, tint = colors.ink, modifier = Modifier.size(12.dp))
            }
        }
    }
}

@Composable
private fun ShelfCover(
    book: Book,
    progress: ShelfProgress,
    interaction: MutableInteractionSource,
    visible: Boolean,
) {
    val palette = Hearth.palette
    val ribbons = shelfRibbons(progress, palette)
    CoverFlightSource(
        key = bookCoverFlightKey(book.uniqueKey),
        model = book.coverUrl,
        title = book.title,
        visible = visible,
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .wrapContentHeight(Alignment.Bottom)
                .padding(end = Hearth.Spacing.XS, bottom = Hearth.Spacing.XXS),
        ) {
            CoverTile(
                model = book.coverUrl,
                mediaType = book.mediaType,
                modifier = Modifier.fillMaxWidth(),
                title = book.title,
                author = book.author,
                binding = CoverBinding.Standard,
                pressInteraction = interaction,
            )
            ShelfRibbons(
                ribbons,
                width = 9.dp,
                reach = 46.dp,
                modifier = Modifier.align(Alignment.TopEnd).padding(end = Hearth.Spacing.M),
            )
            if (progress.kind != ShelfProgressKind.NONE || book.isDownloaded) {
                Row(
                    Modifier
                        .align(Alignment.BottomStart)
                        .padding(Hearth.Spacing.XS)
                        .clip(RoundedCornerShape(Hearth.Radius.Cover))
                        .background(palette.bg.copy(alpha = 0.84f))
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    shelfSymbols(progress.kind).forEachIndexed { index, symbol ->
                        Icon(symbol, contentDescription = null, tint = ribbons[index].color, modifier = Modifier.size(13.dp))
                        val percent = if (symbol == Icons.Outlined.Headphones) progress.listenPercent else progress.readPercent
                        percent?.takeIf { progress.kind != ShelfProgressKind.FINISHED }?.let {
                            Text("$it%", style = HearthText.Caption.copy(fontSize = 11.sp), color = palette.text, maxLines = 1)
                        }
                    }
                    if (book.isDownloaded) {
                        Icon(Icons.Outlined.Download, contentDescription = null, tint = palette.text, modifier = Modifier.size(13.dp))
                    }
                }
            }
        }
    }
}

@Immutable
private class ShelfRibbon(val color: Color, val fraction: Float?)

private fun shelfRibbons(progress: ShelfProgress, palette: HearthPalette): List<ShelfRibbon> = when (progress.kind) {
    ShelfProgressKind.NONE -> emptyList()
    ShelfProgressKind.READING -> listOf(ShelfRibbon(ShelfColors.Reading, progress.readFraction))
    ShelfProgressKind.LISTENING -> listOf(ShelfRibbon(ShelfColors.ListeningSatin, progress.listenFraction))
    ShelfProgressKind.BOTH -> listOf(
        ShelfRibbon(ShelfColors.Paired, progress.readFraction),
        ShelfRibbon(ShelfColors.Paired, progress.listenFraction),
    )
    ShelfProgressKind.FINISHED -> listOf(ShelfRibbon(palette.statusOK, 1f))
}

private fun shelfSymbols(kind: ShelfProgressKind): List<ImageVector> = when (kind) {
    ShelfProgressKind.NONE -> emptyList()
    ShelfProgressKind.READING -> listOf(Icons.AutoMirrored.Outlined.MenuBook)
    ShelfProgressKind.LISTENING -> listOf(Icons.Outlined.Headphones)
    ShelfProgressKind.BOTH -> listOf(Icons.AutoMirrored.Outlined.MenuBook, Icons.Outlined.Headphones)
    ShelfProgressKind.FINISHED -> listOf(Icons.Outlined.Check)
}

private fun ribbonLength(fraction: Float?, reach: Dp): Dp = 12.dp + (reach - 12.dp) * (fraction ?: 0.35f).coerceIn(0f, 1f)

@Composable
private fun ShelfRibbons(ribbons: List<ShelfRibbon>, width: Dp, reach: Dp, modifier: Modifier = Modifier) {
    if (ribbons.isEmpty()) return
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.XXS)) {
        ribbons.forEach { ribbon ->
            Canvas(Modifier.width(width).height(ribbonLength(ribbon.fraction, reach))) {
                val notch = size.width * 0.45f
                val tail = Path().apply {
                    moveTo(0f, 0f)
                    lineTo(size.width, 0f)
                    lineTo(size.width, size.height)
                    lineTo(size.width / 2f, size.height - notch)
                    lineTo(0f, size.height)
                    close()
                }
                drawPath(tail, ribbon.color)
                drawPath(tail, Color.Black.copy(alpha = 0.32f), style = Stroke(1f))
                drawLine(
                    Color.White.copy(alpha = 0.28f),
                    Offset(size.width * 0.3f, 0f),
                    Offset(size.width * 0.3f, size.height - notch),
                    strokeWidth = 1f,
                )
            }
        }
    }
}
