package com.enve.app.widgets

import android.appwidget.AppWidgetManager
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import com.enve.app.R
import kotlinx.coroutines.flow.combine

internal data class ShelfGrid(val columns: Int, val rows: Int, val cellWidth: Dp, val coverHeight: Dp, val showTitles: Boolean)

internal fun shelfGrid(width: Dp, height: Dp, header: Dp): ShelfGrid {
    val gap = 8.dp
    val usableWidth = width - 24.dp
    val usableHeight = height - 24.dp - header
    val columns = ((usableWidth + gap) / (72.dp + gap)).toInt().coerceIn(3, 5)
    var cellWidth = (usableWidth - gap * (columns - 1)) / columns
    val chrome = 7.dp
    val title = 16.dp
    if (cellWidth * 1.25f + chrome > usableHeight) cellWidth = ((usableHeight - chrome) / 1.25f).coerceAtLeast(24.dp)
    val withTitles = cellWidth * 1.25f + chrome + title
    val rowsWithTitles = ((usableHeight + gap) / (withTitles + gap)).toInt()
    val showTitles = rowsWithTitles >= 2
    val rows = if (showTitles) rowsWithTitles.coerceAtMost(3) else 1
    return ShelfGrid(columns, rows, cellWidth, cellWidth * 1.25f, showTitles)
}

class ShelfWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        provideContent {
            val state by remember {
                combine(
                    widgetSnapshots(context, WidgetLibraryStore.PREFS) { WidgetLibraryStore.load(context) },
                    widgetSnapshots(context, WidgetConfigStore.PREFS) { WidgetConfigStore.all(context) },
                ) { library, _ -> library to WidgetConfigStore.shelf(context, library.profileId, appWidgetId) }
            }.collectAsState(WidgetLibraryStore.load(context).let { it to WidgetConfigStore.shelf(context, it.profileId, appWidgetId) })
            val (library, config) = state
            val palette = widgetPalette(library.eink)
            val pinned = config.pinnedKeys.isNotEmpty()
            val books = (if (pinned) config.pinnedKeys else library.shelf).mapNotNull(library.entries::get)
            val size = LocalSize.current
            Framed(palette, GlanceModifier.fillMaxSize().background(palette.background)) {
                if (books.isEmpty()) Empty(palette, pinned) else Shelf(context, library, books, pinned, palette, size)
            }
        }
    }

    @Composable
    private fun Empty(palette: WidgetPalette, pinned: Boolean) {
        val detail = if (pinned) "Pinned books are not available" else "Books you start appear here"
        Column(
            GlanceModifier.fillMaxSize().padding(16.dp).clickable(openAppAction())
                .semantics { contentDescription = "Open Enve. Light a new fire. $detail" },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Light a new fire", style = TextStyle(palette.text, 16.sp, FontWeight.Bold, textAlign = TextAlign.Center))
            Spacer(GlanceModifier.height(4.dp))
            Text(detail, style = TextStyle(palette.secondary, 12.sp, textAlign = TextAlign.Center), maxLines = 2)
        }
    }

    @Composable
    private fun Shelf(
        context: Context,
        library: WidgetLibrarySnapshot,
        books: List<WidgetBookEntry>,
        pinned: Boolean,
        palette: WidgetPalette,
        size: DpSize,
    ) {
        val showHeader = size.height >= 150.dp
        val grid = shelfGrid(size.width, size.height, if (showHeader) 20.dp else 0.dp)
        Column(GlanceModifier.fillMaxSize().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (showHeader) {
                Text(if (pinned) "YOUR SHELF" else "CONTINUE",
                    modifier = GlanceModifier.height(20.dp).clickable(openAppAction()),
                    style = TextStyle(palette.accent, 10.sp, FontWeight.Bold), maxLines = 1)
            }
            books.take(grid.columns * grid.rows).chunked(grid.columns).forEachIndexed { index, row ->
                if (index > 0) Spacer(GlanceModifier.height(8.dp))
                Row {
                    row.forEachIndexed { column, entry ->
                        if (column > 0) Spacer(GlanceModifier.width(8.dp))
                        Cell(context, library, entry, grid, palette)
                    }
                }
            }
        }
    }

    @Composable
    private fun Cell(context: Context, library: WidgetLibrarySnapshot, entry: WidgetBookEntry, grid: ShelfGrid, palette: WidgetPalette) {
        Column(GlanceModifier.width(grid.cellWidth)) {
            Framed(palette.copy(radius = if (palette.border == null) 10.dp else 0.dp),
                GlanceModifier.width(grid.cellWidth).height(grid.coverHeight).background(palette.surface)) {
                Box(
                    GlanceModifier.fillMaxSize().clickable(context.widgetBookAction(library, entry))
                        .semantics { contentDescription = library.accessibilityLabel(entry) },
                    contentAlignment = Alignment.BottomEnd,
                ) {
                    val bitmap = decodeWidgetBitmap(entry.artworkPath, grid.coverHeight.toPx(context))
                    if (bitmap != null) {
                        Image(ImageProvider(bitmap), null, GlanceModifier.fillMaxSize(), ContentScale.Crop)
                    } else {
                        MissingArtwork(entry.book.title, entry.book.author, palette, compact = true)
                    }
                    if (library.isLive(entry.book.uniqueKey)) {
                        Box(GlanceModifier.padding(4.dp)) {
                            Box(GlanceModifier.size(22.dp).background(palette.scrim).cornerRadius(11.dp),
                                contentAlignment = Alignment.Center) {
                                Image(ImageProvider(if (library.isPlaying) R.drawable.widget_pause else R.drawable.widget_play),
                                    null, GlanceModifier.size(14.dp), colorFilter = ColorFilter.tint(palette.onScrim))
                            }
                        }
                    }
                }
            }
            Spacer(GlanceModifier.height(4.dp))
            ProgressTrack(entry.progress, grid.cellWidth, 3.dp, palette)
            if (grid.showTitles) {
                Text(entry.book.title, modifier = GlanceModifier.height(16.dp),
                    style = TextStyle(palette.text, 11.sp), maxLines = 1)
            }
        }
    }
}

class ShelfWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ShelfWidget()

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        WidgetConfigStore.placementsChanged(context)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        WidgetConfigStore.remove(context, appWidgetIds)
    }

    override fun onRestored(context: Context, oldWidgetIds: IntArray, newWidgetIds: IntArray) {
        super.onRestored(context, oldWidgetIds, newWidgetIds)
        WidgetConfigStore.remap(context, oldWidgetIds, newWidgetIds)
    }
}
