package com.enve.app.webimport

import android.content.Context
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import com.enve.app.packs.PackUnavailable
import com.enve.app.packs.ReadingPacks
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.ExecutionException
import kotlin.math.roundToInt
import java.io.File
import java.io.IOException
import java.io.InputStream

internal class PdfImportException(message: String) : Exception(message)

internal class PdfText(val text: String, val pages: Int, val blankPages: Int, val scannedPages: Int)

internal object PdfStoryReader {
    const val MAX_BYTES = 64L * 1024 * 1024
    const val MAX_PAGES = 3_000
    private val encryptMarker = "/Encrypt".toByteArray(Charsets.US_ASCII)

    const val PROTECTED = "This PDF is protected. Enve only converts PDFs that have no password or copy restrictions."
    const val SCANNED = "Enve couldn’t recognize readable text in this PDF."
    const val UNREADABLE = "Enve couldn't read that PDF."
    const val TOO_MANY_PAGES = "This PDF has more than 3,000 pages."

    fun isPdf(name: String?, mimeType: String?): Boolean =
        mimeType == "application/pdf" || name?.substringAfterLast('.', "")?.equals("pdf", ignoreCase = true) == true

    fun copyChecked(input: InputStream, destination: File) {
        var matched = 0
        var total = 0L
        var encrypted = false
        destination.outputStream().use { output ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > MAX_BYTES) throw WebStoryImportException(WebStoryImportException.Reason.TOO_LARGE)
                for (i in 0 until count) {
                    matched = when (buffer[i]) {
                        encryptMarker[matched] -> matched + 1
                        encryptMarker[0] -> 1
                        else -> 0
                    }
                    if (matched == encryptMarker.size) {
                        encrypted = true
                        matched = 0
                    }
                }
                output.write(buffer, 0, count)
            }
        }
        if (encrypted) throw PdfImportException(PROTECTED)
    }

    suspend fun read(context: Context, file: File, checkActive: () -> Unit = {}): PdfText {
        val renderer = try {
            PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY))
        } catch (_: SecurityException) {
            throw PdfImportException(PROTECTED)
        } catch (_: IOException) {
            throw PdfImportException(UNREADABLE)
        }
        return renderer.use {
            if (it.pageCount > MAX_PAGES) throw PdfImportException(TOO_MANY_PAGES)
            var chars = 0
            var scans = 0
            val recognizer = lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
            val pages = try {
                (0 until it.pageCount).map { index ->
                    checkActive()
                    it.openPage(index).use { page ->
                        val layer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                            page.textContents.joinToString("\n") { content -> content.text }
                        } else ""
                        val text = if (layer.count { c -> !c.isWhitespace() } < 16) {
                            if (!recognizer.isInitialized()) {
                                try {
                                    ReadingPacks.recognition(context)
                                } catch (e: PackUnavailable) {
                                    throw PdfImportException(e.message.orEmpty())
                                }
                            }
                            val detected = recognize(page, recognizer.value)
                            if (detected.length > layer.length) {
                                scans++
                                detected
                            } else layer
                        } else layer
                        chars += text.length
                        if (chars > TextStoryParser.MAX_CHARS) throw WebStoryImportException(WebStoryImportException.Reason.TOO_LARGE)
                        text
                    }
                }
            } finally {
                if (recognizer.isInitialized()) recognizer.value.close()
            }
            val blank = pages.count { page -> page.isBlank() }
            if (blank == pages.size) throw PdfImportException(SCANNED)
            PdfText(PdfTextReflow.reflow(pages), pages.size, blank, scans)
        }
    }

    private fun recognize(page: PdfRenderer.Page, recognizer: TextRecognizer): String {
        val edge = maxOf(page.width, page.height)
        if (edge <= 0) throw PdfImportException(UNREADABLE)
        val scale = 2200f / edge
        val width = (page.width * scale).roundToInt().coerceAtLeast(1)
        val height = (page.height * scale).roundToInt().coerceAtLeast(1)
        val bitmap = createBitmap(width, height)
        return try {
            bitmap.eraseColor(Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, 0))).text
        } catch (_: ExecutionException) {
            throw PdfImportException(SCANNED)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw PdfImportException(UNREADABLE)
        } finally {
            bitmap.recycle()
        }
    }
}

internal object PdfTextReflow {
    private val pageNumber = Regex("^(?:page\\s+)?\\d{1,5}(?:\\s*(?:/|of)\\s*\\d{1,5})?$", RegexOption.IGNORE_CASE)
    private val digits = Regex("\\d+")
    private const val TERMINAL = ".!?\"”’:)"

    fun reflow(pages: List<String>): String {
        val pageLines = pages.map { page -> page.replace("\r\n", "\n").replace('\r', '\n').split('\n').map(String::trim) }
        val furniture = repeatedEdges(pageLines)
        val out = StringBuilder()
        val paragraph = StringBuilder()
        fun flush() {
            if (paragraph.isNotEmpty()) out.append(paragraph).append("\n\n")
            paragraph.clear()
        }
        for (page in pageLines) {
            val lines = page.filterNot { line -> pageNumber.matches(line) || normalize(line) in furniture }
            val lengths = lines.filter(String::isNotEmpty).map(String::length).sorted()
            val typical = lengths.getOrNull(lengths.size * 3 / 4) ?: 0
            for (line in lines) {
                when {
                    line.isEmpty() -> flush()
                    isHeading(line) -> {
                        flush()
                        out.append(line).append("\n\n")
                    }
                    else -> {
                        when {
                            paragraph.isEmpty() -> paragraph.append(line)
                            paragraph.endsWith("-") && line.first().isLowerCase() -> paragraph.deleteCharAt(paragraph.lastIndex).append(line)
                            else -> paragraph.append(' ').append(line)
                        }
                        if (line.last() in TERMINAL && line.length < typical * 0.8) flush()
                    }
                }
            }
            if (paragraph.isNotEmpty() && paragraph.last() in TERMINAL) flush()
        }
        flush()
        return out.toString().trimEnd()
    }

    private fun isHeading(line: String) = TextStoryParser.detectHeadings(listOf("", line, "")).isNotEmpty()

    private fun normalize(line: String) = line.lowercase().replace(digits, "#")

    private fun repeatedEdges(pages: List<List<String>>): Set<String> {
        if (pages.size < 3) return emptySet()
        val edges = pages.flatMap { lines ->
            val content = lines.filter(String::isNotEmpty)
            listOfNotNull(content.firstOrNull(), content.lastOrNull()).map(::normalize).distinct()
        }
        val threshold = maxOf(3, pages.size / 2)
        return edges.groupingBy { it }.eachCount().filter { (line, count) -> count >= threshold && !isHeading(line) }.keys
    }
}
