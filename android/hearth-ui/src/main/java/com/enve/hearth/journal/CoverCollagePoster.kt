package com.enve.hearth.journal

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.FileProvider
import coil.ImageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.enve.hearth.design.HearthPalette
import com.enve.hearth.design.stableCoverCacheKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal data class CollageStyle(
    val columns: Int = 0,
    val crop: Boolean = false,
    val theme: String = "Auto",
    val stats: Boolean = false,
    val activity: Boolean = false,
    val genres: Boolean = false,
)

internal data class CoverCollagePoster(
    val selected: CollageSelection,
    val title: String,
    val from: LocalDate,
    val through: LocalDate,
    val style: CollageStyle,
    val palette: HearthPalette,
) {
    private val columns = CoverCollagePolicy.columns(style.columns, selected.books.size)
    private val pageSize = CoverCollagePolicy.pageSize(columns)
    val pages = (selected.books.size + pageSize - 1) / pageSize

    fun pageDescription(page: Int): String = buildList {
        add("Cover collage for $title, page ${page + 1} of $pages")
        addAll(selected.books.subList(page * pageSize, min((page + 1) * pageSize, selected.books.size)).map { it.title })
        if (style.stats) add("${ReadingRecapFormat.duration(selected.reading)} reading, ${ReadingRecapFormat.duration(selected.listening)} listening, ${selected.days.size} active days")
        if (style.activity) add("Activity heatmap, ${selected.days.size} active days")
        if (style.genres) addAll(selected.genres.take(5).map { (genre, count) -> "$genre, $count" })
    }.joinToString(". ")

    private val tile = (880f - 8 * (columns - 1)) / columns

    private fun footer(page: Int): Float {
        val count = min(pageSize, selected.books.size - page * pageSize)
        val rows = (count + columns - 1) / columns
        return 146f + rows * (tile + 8f)
    }

    fun height(page: Int): Float = footer(page) + (if (style.stats) 50 else 0) + (if (style.activity) 216 else 0) +
        (if (style.genres) 36 + 34 * selected.genres.size.coerceIn(1, 5) else 0) + 62

    suspend fun render(context: Context, loader: ImageLoader, page: Int, width: Int): Bitmap = withContext(Dispatchers.IO) {
        val books = selected.books.subList(page * pageSize, min((page + 1) * pageSize, selected.books.size))
        val scale = width / 960f
        val bitmap = Bitmap.createBitmap(width, ceil(height(page) * scale).toInt(), Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.scale(scale, scale)
            canvas.drawColor(palette.bg.toArgb())
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

            fun text(value: String, x: Float, y: Float, size: Float, color: Int, face: Typeface, maxWidth: Float = 880f) {
                paint.color = color
                paint.textSize = size
                paint.typeface = face
                val label = TextUtils.ellipsize(value, paint, maxWidth, TextUtils.TruncateAt.END).toString()
                canvas.drawText(label, x, y, paint)
            }

            text(title, 40f, 53f, 26f, palette.textSecondary.toArgb(), Typeface.DEFAULT_BOLD)
            text("Books I spent time with", 40f, 112f, 49f, palette.text.toArgb(), Typeface.SERIF)
            for ((index, book) in books.withIndex()) {
                currentCoroutineContext().ensureActive()
                val x = 40f + (index % columns) * (tile + 8)
                val y = 146f + (index / columns) * (tile + 8)
                val cover = book.cover?.takeIf(String::isNotBlank)?.let { url ->
                    val request = ImageRequest.Builder(context).data(url).diskCacheKey(stableCoverCacheKey(url))
                        .size((tile * scale).roundToInt().coerceAtLeast(1)).allowHardware(false).build()
                    val result = loader.execute(request) as? SuccessResult
                    (result?.drawable as? BitmapDrawable)?.bitmap
                }
                paint.color = if (cover == null) palette.bgElevated.toArgb() else cover.getPixel(cover.width / 2, 0)
                canvas.drawRect(x, y, x + tile, y + tile, paint)
                if (cover != null) {
                    val factor = if (style.crop) max(tile / cover.width, tile / cover.height)
                        else min(tile / cover.width, tile / cover.height)
                    val w = cover.width * factor
                    val h = cover.height * factor
                    val left = x + (tile - w) / 2
                    val top = y + (tile - h) / 2
                    canvas.save()
                    canvas.clipRect(x, y, x + tile, y + tile)
                    paint.alpha = 255
                    canvas.drawBitmap(cover, null, RectF(left, top, left + w, top + h), paint)
                    canvas.restore()
                } else {
                    paint.color = palette.text.toArgb()
                    paint.textSize = (tile * .125f).coerceIn(20f, 60f)
                    paint.typeface = Typeface.SERIF
                    val layout = StaticLayout.Builder.obtain(book.title, 0, book.title.length, paint, (tile * .84f).toInt())
                        .setAlignment(Layout.Alignment.ALIGN_CENTER).setMaxLines(4)
                        .setEllipsize(TextUtils.TruncateAt.END).build()
                    canvas.save()
                    canvas.translate(x + tile * .08f, y + (tile - layout.height) / 2)
                    layout.draw(canvas)
                    canvas.restore()
                }
            }
            var y = footer(page) + 30
            if (style.stats) {
                text("${ReadingRecapFormat.duration(selected.reading)} reading   ·   ${ReadingRecapFormat.duration(selected.listening)} listening   ·   ${selected.days.size} active ${if (selected.days.size == 1) "day" else "days"}",
                    40f, y, 26f, palette.text.toArgb(), Typeface.DEFAULT)
                y += 50
            }
            if (style.activity) {
                val (perBin, bins) = CoverCollagePolicy.activityBins(selected.days, from, through)
                val maxTime = bins.maxOrNull()?.coerceAtLeast(1) ?: 1
                text("Activity   ·   ${if (perBin == 1L) "one day" else "$perBin days"} per square", 40f, y, 24f, palette.textSecondary.toArgb(), Typeface.DEFAULT_BOLD)
                val offset = if (perBin == 1L) from.dayOfWeek.value - 1 else 0
                val weeks = (bins.size + offset + 6) / 7
                val step = min(22f, 880f / weeks)
                bins.forEachIndexed { index, seconds ->
                    val left = 40f + (index + offset) / 7 * step
                    val top = y + 14 + (index + offset) % 7 * step
                    paint.color = if (seconds == 0L) palette.bgSunken.toArgb() else palette.ember.toArgb()
                    paint.alpha = if (seconds == 0L) 255 else 80 + (175 * seconds.toDouble() / maxTime).toInt()
                    canvas.drawRect(left, top, left + step - 3, top + step - 3, paint)
                    if (seconds == 0L) {
                        paint.style = Paint.Style.STROKE
                        paint.strokeWidth = 1f
                        paint.color = palette.textTertiary.toArgb()
                        canvas.drawRect(left, top, left + step - 3, top + step - 3, paint)
                        paint.style = Paint.Style.FILL
                    }
                }
                y += 216
            }
            if (style.genres) {
                text("Top genres by book count", 40f, y, 24f, palette.textSecondary.toArgb(), Typeface.DEFAULT_BOLD)
                y += 36
                if (selected.genres.isEmpty()) {
                    text("No genre information", 40f, y, 25f, palette.text.toArgb(), Typeface.DEFAULT)
                    y += 34
                }
                for ((genre, count) in selected.genres.take(5)) {
                    val barWidth = 250f * count / selected.genres.first().second
                    paint.color = palette.ember.toArgb()
                    canvas.drawRect(40f, y - 16f, 40f + barWidth, y - 3f, paint)
                    text("$count   $genre", 315f, y, 25f, palette.text.toArgb(), Typeface.DEFAULT, 605f)
                    y += 34
                }
            }
            text("Enve Book Player", 40f, y + 14f, 23f, palette.textSecondary.toArgb(), Typeface.DEFAULT_BOLD)
            if (pages > 1) text("${page + 1} / $pages", 792f, y + 14f, 22f, palette.textSecondary.toArgb(), Typeface.DEFAULT, 130f)
            bitmap
        } catch (failure: Throwable) {
            bitmap.recycle()
            throw failure
        }
    }

    suspend fun share(context: Context, loader: ImageLoader) {
        val root = File(context.cacheDir, "reading-recap-share/collages")
        val directory = File(root, UUID.randomUUID().toString())
        try {
            val uris = withContext(Dispatchers.IO) {
                if (!directory.mkdirs()) throw IOException("Could not create image directory")
                root.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 86_400_000L }?.forEach { it.deleteRecursively() }
                ArrayList<Uri>(pages).apply {
                    for (page in 0 until pages) {
                        currentCoroutineContext().ensureActive()
                        val file = File(directory, "Enve-${page + 1}.png")
                        val bitmap = render(context, loader, page, 1200)
                        try {
                            file.outputStream().use {
                                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IOException("PNG encoding failed")
                            }
                        } finally {
                            bitmap.recycle()
                        }
                        add(FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file))
                    }
                }
            }
            val intent = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
                type = "image/png"
                if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris.first())
                else putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                clipData = ClipData.newRawUri("Cover collage", uris.first()).apply {
                    uris.drop(1).forEach { addItem(ClipData.Item(it)) }
                }
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Share cover collage"))
        } catch (failure: Exception) {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { directory.deleteRecursively() }
            throw failure
        }
    }
}
