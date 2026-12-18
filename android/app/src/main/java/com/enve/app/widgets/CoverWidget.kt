package com.enve.app.widgets

import android.appwidget.AppWidgetManager
import android.content.Context
import androidx.annotation.DrawableRes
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
import androidx.glance.action.Action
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
import androidx.glance.layout.fillMaxWidth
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

class CoverWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        provideContent {
            val state by remember {
                combine(
                    widgetSnapshots(context, WidgetLibraryStore.PREFS) { WidgetLibraryStore.load(context) },
                    widgetSnapshots(context, WidgetConfigStore.PREFS) { WidgetConfigStore.all(context) },
                ) { library, _ -> library to WidgetConfigStore.cover(context, library.profileId, appWidgetId) }
            }.collectAsState(WidgetLibraryStore.load(context).let { it to WidgetConfigStore.cover(context, it.profileId, appWidgetId) })
            val (library, config) = state
            val palette = widgetPalette(library.eink)
            val key = config.pinnedKey ?: library.currentKey
            val entry = key?.let(library.entries::get)
            Framed(palette, GlanceModifier.fillMaxSize().background(palette.background)) {
                when {
                    entry != null -> Cover(context, library, entry, config, palette, LocalSize.current)
                    config.pinnedKey != null -> Placeholder(config.pinnedTitle ?: "Pinned book", "Not available", palette)
                    else -> Placeholder("Open Enve", null, palette)
                }
            }
        }
    }

    @Composable
    private fun Placeholder(title: String, detail: String?, palette: WidgetPalette) {
        val label = listOfNotNull(title, detail).joinToString(", ")
        Column(
            GlanceModifier.fillMaxSize().padding(8.dp).clickable(openAppAction())
                .semantics { contentDescription = "Open Enve. $label" },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = TextStyle(palette.text, 12.sp, FontWeight.Bold, textAlign = TextAlign.Center), maxLines = 3)
            detail?.let { Text(it, style = TextStyle(palette.secondary, 10.sp, textAlign = TextAlign.Center), maxLines = 1) }
        }
    }

    @Composable
    private fun Cover(
        context: Context,
        library: WidgetLibrarySnapshot,
        entry: WidgetBookEntry,
        config: CoverWidgetConfig,
        palette: WidgetPalette,
        size: DpSize,
    ) {
        val key = entry.book.uniqueKey
        val audio = library.playsAudio(entry)
        val live = library.isLive(key)
        val shortest = minOf(size.width, size.height)
        val roomy = size.width >= 158.dp && size.height >= 54.dp
        Box(
            GlanceModifier.fillMaxSize().clickable(context.widgetBookAction(library, entry))
                .semantics { contentDescription = library.accessibilityLabel(entry) },
        ) {
            val bitmap = decodeWidgetBitmap(entry.artworkPath, maxOf(size.width, size.height).toPx(context))
            val controls = audio && config.showControls && (bitmap != null || size.height >= 90.dp || roomy)
            val open = audio && live && config.showOpenPlayer && shortest >= 72.dp && size.width >= 132.dp
            val inline = controls && bitmap == null && size.height < 90.dp
            if (bitmap != null) {
                Image(ImageProvider(bitmap), null, GlanceModifier.fillMaxSize(), ContentScale.Crop)
            } else if (controls || open) {
                val inset = if (open && !inline) 42.dp else 10.dp
                val end = if (inline) minOf(136.dp, size.width - 68.dp) else inset
                Box(GlanceModifier.fillMaxSize().background(palette.surface)
                    .padding(start = inset, end = end, top = 6.dp), contentAlignment = Alignment.TopCenter) {
                    Text(entry.book.title, style = TextStyle(palette.text, 13.sp, FontWeight.Bold, textAlign = TextAlign.Center),
                        maxLines = if (size.height >= 138.dp) 2 else 1)
                }
            } else {
                MissingArtwork(entry.book.title, entry.book.author, palette, compact = shortest < 110.dp)
            }
            if (controls) {
                Box(GlanceModifier.fillMaxSize().padding(horizontal = 4.dp),
                    contentAlignment = if (inline) Alignment.CenterEnd else Alignment.Center) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val skip = roomy && (!inline || size.width >= 210.dp) && live && library.readAlongSessionId == null
                        val button = if (shortest < 90.dp) 32.dp else 44.dp
                        if (skip) Control(context.widgetCommandAction(library, key, BookWidgetCommandReceiver.COMMAND_BACK),
                            R.drawable.widget_rewind, "Skip backward", button, palette)
                        if (skip) Spacer(GlanceModifier.width(8.dp))
                        Control(context.widgetCommandAction(library, key, BookWidgetCommandReceiver.COMMAND_TOGGLE),
                            if (library.showsPause(entry)) R.drawable.widget_pause else R.drawable.widget_play,
                            if (library.showsPause(entry)) "Pause" else "Play", button, palette)
                        if (skip) Spacer(GlanceModifier.width(8.dp))
                        if (skip) Control(context.widgetCommandAction(library, key, BookWidgetCommandReceiver.COMMAND_FORWARD),
                            R.drawable.widget_forward, "Skip forward", button, palette)
                    }
                }
            }
            if (open && !inline) {
                Box(GlanceModifier.fillMaxSize().padding(6.dp), contentAlignment = Alignment.TopEnd) {
                    Control(openPlayerAction(), R.drawable.widget_open_player, "Open player", 32.dp, palette)
                }
            }
            Footer(entry, config, palette, size, shortest)
        }
    }

    @Composable
    private fun Footer(entry: WidgetBookEntry, config: CoverWidgetConfig, palette: WidgetPalette, size: DpSize, shortest: Dp) {
        val remaining = entry.remainingSeconds?.takeIf { config.showRemaining && shortest >= 56.dp }
        val percentage = if (config.showPercentage) "${(entry.progress * 100).toInt()}%" else null
        val label = listOfNotNull(percentage, remaining?.let(::formatRemaining)).joinToString(" · ")
        if (label.isEmpty() && !config.showProgress) return
        Box(GlanceModifier.fillMaxSize(), contentAlignment = Alignment.BottomStart) {
            Column(GlanceModifier.fillMaxWidth()) {
                if (label.isNotEmpty()) {
                    Text(label,
                        modifier = GlanceModifier.padding(start = 6.dp, bottom = 4.dp).background(palette.scrim)
                            .cornerRadius(palette.radius / 2).padding(horizontal = 6.dp, vertical = 2.dp),
                        style = TextStyle(palette.onScrim, 10.sp, FontWeight.Bold), maxLines = 1)
                }
                if (config.showProgress) ProgressTrack(entry.progress, size.width, if (shortest < 90.dp) 3.dp else 4.dp, palette)
            }
        }
    }

    @Composable
    private fun Control(action: Action, @DrawableRes icon: Int, label: String, diameter: Dp, palette: WidgetPalette) {
        Box(
            GlanceModifier.size(diameter).background(palette.scrim).cornerRadius(diameter / 2).clickable(action)
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            Image(ImageProvider(icon), label, GlanceModifier.size(diameter * 0.55f), colorFilter = ColorFilter.tint(palette.onScrim))
        }
    }
}

class CoverWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = CoverWidget()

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
