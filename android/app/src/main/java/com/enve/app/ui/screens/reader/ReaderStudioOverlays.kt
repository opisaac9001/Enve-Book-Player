package com.enve.app.ui.screens.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.app.data.reader.ReaderBackgroundSizing
import com.enve.app.data.reader.ReaderFocusTint
import com.enve.app.data.reader.ReaderPageInfoSettings
import com.enve.app.data.reader.ReaderPageInfoStyle
import com.enve.app.data.reader.ReaderRulerLayout
import com.enve.app.data.reader.ReaderRulerSettings
import com.enve.app.data.reader.ReaderRulerStyle
import com.enve.app.data.reader.ReaderPaper
import com.enve.app.data.reader.ReaderStudioBackground
import com.enve.app.data.reader.isDarkPage
import com.enve.app.viewmodel.ReaderUiState
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val PAPER_TILE_SIZE = 192
private const val PAPER_SPECKS = 9000

@Composable
internal fun ReaderStudioOverlays(
    state: ReaderUiState,
    einkActive: Boolean,
    backgroundFile: (ReaderStudioBackground) -> File,
) {
    val prefs = state.prefs
    val studio = prefs.studio
    if (studio.ruler.enabled) {
        ReaderRulerOverlay(studio.ruler, ReaderRulerLayout.estimatedLineHeight(prefs.fontSize, prefs.lineHeight))
    }
    if (!einkActive) {
        studio.background?.let { ReaderStudioBackgroundLayer(it, backgroundFile(it), prefs.isDarkPage) }
        if (studio.paperTexture) ReaderPaperTexture(studio.paper)
    }
    if (studio.pageInfo.visible) {
        val textColor = studio.customTheme?.text?.let { Color(0xFF000000.toInt() or it) }
            ?: if (prefs.isDarkPage) Color(0xFFE8E8E8) else Color(0xFF1A1A1A)
        ReaderPageInfoOverlay(state, studio.pageInfo, textColor.copy(alpha = 0.6f))
    }
}

@Composable
private fun ReaderRulerOverlay(settings: ReaderRulerSettings, lineHeightDp: Float) {
    val tint = Color(0xFF000000.toInt() or settings.tint.rgb)
    Canvas(Modifier.fillMaxSize().clearAndSetSemantics { }) {
        val layout = ReaderRulerLayout.of(settings, size.height / density, lineHeightDp)
        val top = layout.top * density
        val height = layout.height * density
        when (settings.style) {
            ReaderRulerStyle.LINE -> drawRect(
                tint.copy(alpha = settings.opacity),
                topLeft = Offset(0f, top),
                size = Size(size.width, height),
            )
            ReaderRulerStyle.BAND -> {
                val shade = Color.Black.copy(alpha = settings.opacity * 0.6f)
                drawRect(shade, size = Size(size.width, top))
                if (settings.tint != ReaderFocusTint.NEUTRAL) {
                    drawRect(tint.copy(alpha = 0.18f), topLeft = Offset(0f, top), size = Size(size.width, height))
                }
                drawRect(
                    shade,
                    topLeft = Offset(0f, top + height),
                    size = Size(size.width, (size.height - top - height).coerceAtLeast(0f)),
                )
            }
        }
    }
}

@Composable
private fun ReaderStudioBackgroundLayer(background: ReaderStudioBackground, file: File, darkPage: Boolean) {
    val image by produceState<ImageBitmap?>(null, file) {
        value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(file.path)?.asImageBitmap() }
    }
    val bitmap = image ?: return
    val blend = if (darkPage) BlendMode.Screen else BlendMode.Multiply
    val tile = remember(bitmap) { ShaderBrush(ImageShader(bitmap, TileMode.Repeated, TileMode.Repeated)) }
    Canvas(Modifier.fillMaxSize().clearAndSetSemantics { }) {
        if (background.sizing == ReaderBackgroundSizing.TILE) {
            drawRect(tile, alpha = background.opacity, blendMode = blend)
            return@Canvas
        }
        val widthScale = size.width / bitmap.width
        val heightScale = size.height / bitmap.height
        val scale = if (background.sizing == ReaderBackgroundSizing.FILL) {
            max(widthScale, heightScale)
        } else {
            min(widthScale, heightScale)
        }
        val drawn = IntSize((bitmap.width * scale).roundToInt(), (bitmap.height * scale).roundToInt())
        clipRect {
            drawImage(
                bitmap,
                dstOffset = IntOffset(
                    ((size.width - drawn.width) / 2f).roundToInt(),
                    ((size.height - drawn.height) / 2f).roundToInt(),
                ),
                dstSize = drawn,
                alpha = background.opacity,
                blendMode = blend,
            )
        }
    }
}

private fun paperTile(paper: ReaderPaper): ImageBitmap {
    val bitmap = Bitmap.createBitmap(PAPER_TILE_SIZE, PAPER_TILE_SIZE, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)
    val paint = Paint()
    var seed = 124UL
    for (index in 0 until PAPER_SPECKS) {
        seed = seed * 6364136223846793005UL + 1UL
        val x = ((seed shr 32) % PAPER_TILE_SIZE.toULong()).toFloat()
        val y = ((seed shr 16) % PAPER_TILE_SIZE.toULong()).toFloat()
        val length = if (index % 20 == 0) 4f else 1f
        paint.color = if (index % 2 == 0) 0x17000000 else 0x17FFFFFF
        canvas.drawRect(x, y, x + length, y + 1f, paint)
    }
    if (paper != ReaderPaper.GRAIN) {
        val pitch = if (paper == ReaderPaper.LAID) 8 else 6
        for (i in 0 until PAPER_TILE_SIZE step pitch) {
            val at = i.toFloat()
            val edge = PAPER_TILE_SIZE.toFloat()
            paint.color = 0x0A000000
            canvas.drawRect(0f, at, edge, at + 1f, paint)
            if (paper == ReaderPaper.LINEN || i % 64 == 0) canvas.drawRect(at, 0f, at + 1f, edge, paint)
            paint.color = 0x10FFFFFF
            canvas.drawRect(0f, at + 1f, edge, at + 2f, paint)
        }
    }
    return bitmap.asImageBitmap()
}

@Composable
internal fun ReaderPaperTexture(paper: ReaderPaper) {
    val brush = remember(paper) { ShaderBrush(ImageShader(paperTile(paper), TileMode.Repeated, TileMode.Repeated)) }
    Canvas(Modifier.fillMaxSize().clearAndSetSemantics { }) { drawRect(brush) }
}

@Composable
private fun ReaderPageInfoOverlay(state: ReaderUiState, settings: ReaderPageInfoSettings, defaultColor: Color) {
    val color = settings.color?.let { Color(0xFF000000.toInt() or it) } ?: defaultColor
    val style = TextStyle(
        color = color,
        fontSize = settings.size.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum",
        textAlign = TextAlign.Center,
    )
    val page = state.currentPage.takeIf { state.totalPages > 0 && it > 0 }
    val progress = (state.progressPct / 100f).takeIf { state.isReady }
    fun text(infoStyle: ReaderPageInfoStyle) = ReaderPageInfoSettings.text(
        style = infoStyle,
        progress = progress,
        page = page,
        totalPages = state.totalPages,
        chapterTitle = state.currentSection,
    )
    Column(
        Modifier.fillMaxSize()
            .windowInsetsPadding(WindowInsets.displayCutout)
            .padding(horizontal = 20.dp, vertical = 6.dp),
    ) {
        text(settings.header)?.let {
            Text(it, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
        }
        Spacer(Modifier.weight(1f))
        text(settings.footer)?.let {
            Text(it, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
        }
    }
}
