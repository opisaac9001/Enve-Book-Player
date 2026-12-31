package com.enve.app.widgets

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceModifier
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.appwidget.action.actionSendBroadcast
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.enve.app.MainActivity
import com.enve.core.data.model.AppMediaType

internal data class WidgetPalette(
    val background: ColorProvider,
    val surface: ColorProvider,
    val text: ColorProvider,
    val secondary: ColorProvider,
    val accent: ColorProvider,
    val track: ColorProvider,
    val scrim: ColorProvider,
    val onScrim: ColorProvider,
    val border: ColorProvider?,
    val radius: Dp,
)

internal fun widgetPalette(eink: Boolean): WidgetPalette = if (eink) {
    val black = ColorProvider(Color.Black)
    val white = ColorProvider(Color.White)
    WidgetPalette(white, white, black, black, black, ColorProvider(Color(0xFFBDBDBD)), white, black, black, 0.dp)
} else {
    WidgetPalette(
        background = ColorProvider(Color(0xFF191512)),
        surface = ColorProvider(Color(0xFF302821)),
        text = ColorProvider(Color(0xFFF3EBDD)),
        secondary = ColorProvider(Color(0xFFB9AA98)),
        accent = ColorProvider(Color(0xFFF5921A)),
        track = ColorProvider(Color(0x66F3EBDD)),
        scrim = ColorProvider(Color(0xB3191512)),
        onScrim = ColorProvider(Color(0xFFF3EBDD)),
        border = null,
        radius = 20.dp,
    )
}

internal fun decodeWidgetBitmap(path: String?, targetPx: Int): Bitmap? {
    if (path == null) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= targetPx) sample *= 2
    return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
}

internal fun Dp.toPx(context: Context): Int = (value * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)

internal fun Context.widgetBookAction(snapshot: WidgetLibrarySnapshot, entry: WidgetBookEntry): Action {
    val key = entry.book.uniqueKey
    return when {
        snapshot.playsAudio(entry) -> widgetCommandAction(snapshot, key, BookWidgetCommandReceiver.COMMAND_TOGGLE)
        entry.readerBook != null -> actionStartActivity(
            android.content.Intent(this, WidgetReaderActivity::class.java)
                .putExtra(WidgetReaderActivity.EXTRA_KEY, entry.readerBook.uniqueKey)
                .putExtra(com.enve.app.profiles.ProfileActivityBinding.EXTRA_PROFILE_ID, snapshot.profileId)
                .putExtra(com.enve.app.profiles.ProfileActivityBinding.EXTRA_GENERATION, snapshot.generation),
        )
        else -> openAppAction()
    }
}

internal fun Context.widgetCommandAction(snapshot: WidgetLibrarySnapshot, key: String, command: String): Action =
    actionSendBroadcast(BookWidgetCommandReceiver.intent(
        this, command, key,
        snapshot.readAlongSessionId.takeIf { snapshot.isLive(key) },
        snapshot.profileId, snapshot.generation,
    ))

internal fun openAppAction(): Action = actionStartActivity<MainActivity>()

internal fun openPlayerAction(): Action = actionStartActivity<MainActivity>(
    actionParametersOf(ActionParameters.Key<Boolean>(MainActivity.EXTRA_OPEN_PLAYER) to true),
)

internal fun WidgetLibrarySnapshot.accessibilityLabel(entry: WidgetBookEntry): String {
    val book = entry.book
    val verb = when {
        playsAudio(entry) -> if (showsPause(entry)) "Pause" else "Play"
        entry.readerBook != null -> if (book.readAlongAvailable) "Read along with" else "Read"
        else -> "Open"
    }
    val mode = when {
        book.readAlongAvailable -> "complete"
        book.mediaType == AppMediaType.EBOOK -> "read"
        else -> "listened"
    }
    val detail = listOfNotNull(
        book.author?.takeIf { it.isNotBlank() }?.let { "by $it" },
        "${(entry.progress * 100).toInt()}% $mode",
        entry.remainingSeconds?.let(::formatRemaining),
    ).joinToString(", ")
    val queued = if (book.uniqueKey in nextUp) "Up next. " else ""
    return "$queued$verb ${book.title}, $detail"
}

@Composable
internal fun MissingArtwork(title: String, author: String?, palette: WidgetPalette, compact: Boolean) {
    Column(
        GlanceModifier.fillMaxSize().background(palette.surface).padding(if (compact) 6.dp else 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = TextStyle(palette.text, if (compact) 11.sp else 13.sp, FontWeight.Bold, textAlign = TextAlign.Center),
            maxLines = if (compact) 3 else 4)
        if (!compact && !author.isNullOrBlank()) {
            Text(author, style = TextStyle(palette.secondary, 10.sp, textAlign = TextAlign.Center), maxLines = 1)
        }
    }
}

@Composable
internal fun ProgressTrack(fraction: Float, width: Dp, height: Dp, palette: WidgetPalette) {
    Box(GlanceModifier.width(width).height(height).background(palette.track)) {
        val filled = width * fraction.coerceIn(0f, 1f)
        if (filled > 0.dp) Box(GlanceModifier.width(filled).height(height).background(palette.accent)) {}
    }
}

@Composable
internal fun Framed(palette: WidgetPalette, modifier: GlanceModifier, content: @Composable () -> Unit) {
    val border = palette.border
    if (border == null) {
        Box(modifier.cornerRadius(palette.radius)) { content() }
    } else {
        Box(modifier.background(border).padding(1.dp)) {
            Box(GlanceModifier.fillMaxSize().background(palette.background)) { content() }
        }
    }
}
