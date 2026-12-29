package com.enve.hearth.player

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.enve.engine.companions.CompanionDocument
import com.enve.engine.companions.CompanionFailure
import com.enve.engine.companions.CompanionPdf
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.hearthDisplay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal fun companionFailureMessage(failure: CompanionFailure): String = when (failure) {
    CompanionFailure.DENIED -> "Your Enve Library account isn't allowed to download this file."
    CompanionFailure.MISSING -> "This companion is no longer available."
    CompanionFailure.TOO_LARGE -> "This PDF is too large to open here."
    CompanionFailure.NOT_PDF -> "The library didn't return a PDF."
    CompanionFailure.FAILED -> "Companions couldn't be loaded. Check your connection and try again."
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerCompanionSheet(
    state: CompanionUiState,
    onOpen: (CompanionPdf) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = Hearth.palette
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.bgElevated,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.XL).padding(bottom = Hearth.Spacing.XXL)) {
            Overline("Companion PDFs")
            Spacer(Modifier.size(Hearth.Spacing.S))
            state.failure?.let {
                Text(companionFailureMessage(it), style = HearthText.Body, color = palette.statusError)
                Spacer(Modifier.size(Hearth.Spacing.S))
            }
            when {
                state.loading -> Text("Looking for companions…", style = HearthText.Body, color = palette.textSecondary)
                state.items.isEmpty() && state.failure == null ->
                    Text("This book has no companion PDFs.", style = HearthText.Body, color = palette.textSecondary)
                else -> LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(state.items, key = { "${it.bookId}:${it.fileId}" }) { pdf ->
                        val opening = state.opening == pdf
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clickable(enabled = state.opening == null, role = Role.Button) { onOpen(pdf) }
                                .padding(vertical = Hearth.Spacing.M),
                        ) {
                            Text(
                                pdf.title,
                                style = hearthDisplay(16.sp, FontWeight.Normal),
                                color = palette.text,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                if (opening) "Opening…" else "Version ${pdf.version}",
                                style = HearthText.Caption,
                                color = if (opening) palette.ember else palette.textTertiary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PlayerCompanionViewer(
    document: CompanionDocument,
    view: CompanionView,
    playing: Boolean,
    onTogglePlay: () -> Unit,
    onView: (CompanionView) -> Unit,
    onClose: () -> Unit,
) {
    val palette = Hearth.palette
    val load by produceState<CompanionLoad>(CompanionLoad.Opening, document.path) {
        val renderer = withContext(NonCancellable + Dispatchers.IO) { CompanionPdfRenderer.open(File(document.path)) }
        value = renderer?.let(CompanionLoad::Ready) ?: CompanionLoad.Unreadable
        awaitDispose { renderer?.close() }
    }
    val pageCount = (load as? CompanionLoad.Ready)?.renderer?.pageCount ?: 0
    LaunchedEffect(load, view) {
        if (load is CompanionLoad.Ready) view.within(pageCount).takeIf { it != view }?.let(onView)
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Column(Modifier.fillMaxSize().background(palette.bgSunken).statusBarsPadding().navigationBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.S),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CompanionIconButton(Icons.Outlined.Close, "Close companion", onClick = onClose)
                Text(
                    document.companion.title,
                    style = hearthDisplay(16.sp, FontWeight.SemiBold),
                    color = palette.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(horizontal = Hearth.Spacing.S),
                )
                CompanionIconButton(
                    if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    if (playing) "Pause audiobook" else "Play audiobook",
                    onClick = onTogglePlay,
                )
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                when (val current = load) {
                    CompanionLoad.Opening -> Text("Opening PDF…", style = HearthText.Body, color = palette.textSecondary)
                    CompanionLoad.Unreadable -> Text("This PDF can't be displayed.", style = HearthText.Body, color = palette.textSecondary)
                    is CompanionLoad.Ready -> CompanionPage(current.renderer, view, constraints.maxWidth)
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.S, vertical = Hearth.Spacing.XS),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CompanionIconButton(
                    Icons.AutoMirrored.Outlined.KeyboardArrowLeft,
                    "Previous page",
                    enabled = view.page > 0,
                ) { onView(view.copy(page = view.page - 1)) }
                Text(
                    if (pageCount > 0) "${view.page + 1} / $pageCount" else "",
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                    modifier = Modifier.semantics {
                        if (pageCount > 0) contentDescription = "Page ${view.page + 1} of $pageCount"
                    },
                )
                CompanionIconButton(
                    Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                    "Next page",
                    enabled = view.page < pageCount - 1,
                ) { onView(view.copy(page = view.page + 1)) }
                Spacer(Modifier.weight(1f))
                CompanionIconButton(
                    Icons.Outlined.ZoomOut,
                    "Zoom out",
                    enabled = view.zoom > CompanionView.MIN_ZOOM,
                ) { onView(view.zoomed(-1)) }
                Text(
                    "${(view.zoom * 100).roundToInt()}%",
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
                CompanionIconButton(
                    Icons.Outlined.ZoomIn,
                    "Zoom in",
                    enabled = view.zoom < CompanionView.MAX_ZOOM,
                ) { onView(view.zoomed(1)) }
            }
        }
    }
}

@Composable
private fun CompanionPage(renderer: CompanionPdfRenderer, view: CompanionView, viewportWidthPx: Int) {
    val bitmap by produceState<ImageBitmap?>(null, renderer, view.page, view.zoom, viewportWidthPx) {
        value = renderer.render(view.page, (viewportWidthPx * view.zoom).roundToInt())?.asImageBitmap()
    }
    val image = bitmap ?: return
    val density = LocalDensity.current
    key(view.page) {
        Box(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()),
            contentAlignment = Alignment.TopCenter,
        ) {
            Image(
                bitmap = image,
                contentDescription = "Page ${view.page + 1}",
                contentScale = ContentScale.FillBounds,
                modifier = with(density) { Modifier.size(image.width.toDp(), image.height.toDp()) },
            )
        }
    }
}

@Composable
private fun CompanionIconButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val palette = Hearth.palette
    Box(
        Modifier.size(48.dp).clip(CircleShape).clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = if (enabled) palette.text else palette.textTertiary, modifier = Modifier.size(26.dp))
    }
}

private sealed interface CompanionLoad {
    data object Opening : CompanionLoad
    data object Unreadable : CompanionLoad
    data class Ready(val renderer: CompanionPdfRenderer) : CompanionLoad
}

internal class CompanionPdfRenderer private constructor(
    private val descriptor: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
) {
    val pageCount: Int = renderer.pageCount
    private var closed = false

    suspend fun render(index: Int, widthPx: Int): Bitmap? = withContext(Dispatchers.IO) {
        synchronized(this@CompanionPdfRenderer) {
            if (closed || index !in 0 until pageCount || widthPx <= 0) return@synchronized null
            renderer.openPage(index).use { page ->
                val (width, height) = companionBitmapSize(page.width, page.height, widthPx)
                Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
                    bitmap.eraseColor(AndroidColor.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
            }
        }
    }

    fun close() = synchronized(this) {
        if (closed) return@synchronized
        closed = true
        renderer.close()
        descriptor.close()
    }

    companion object {
        fun open(file: File): CompanionPdfRenderer? {
            val descriptor = try {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            } catch (_: IOException) {
                return null
            }
            return try {
                val opened = CompanionPdfRenderer(descriptor, PdfRenderer(descriptor))
                if (opened.pageCount > 0) opened else null.also { opened.close() }
            } catch (_: IOException) {
                descriptor.close()
                null
            } catch (_: SecurityException) {
                descriptor.close()
                null
            }
        }
    }
}

internal fun companionBitmapSize(pageWidth: Int, pageHeight: Int, targetWidth: Int): Pair<Int, Int> {
    val safePageWidth = pageWidth.coerceAtLeast(1)
    val safePageHeight = pageHeight.coerceAtLeast(1)
    var width = targetWidth.coerceIn(1, MAX_BITMAP_EDGE)
    var height = (safePageHeight.toLong() * width / safePageWidth).coerceAtLeast(1L)
    if (height > MAX_BITMAP_EDGE || width * height > MAX_BITMAP_PIXELS) {
        val scale = minOf(MAX_BITMAP_EDGE.toDouble() / height, sqrt(MAX_BITMAP_PIXELS.toDouble() / (width * height)))
        width = (width * scale).toInt().coerceAtLeast(1)
        height = (height * scale).toLong().coerceAtLeast(1L)
    }
    return width to height.toInt()
}

private const val MAX_BITMAP_EDGE = 4096
private const val MAX_BITMAP_PIXELS = 12_000_000L
