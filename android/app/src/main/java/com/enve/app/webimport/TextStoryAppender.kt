package com.enve.app.webimport

import com.enve.app.data.fileimport.OpenEbookGuard
import com.enve.app.data.fileimport.WebStoryFollowStore
import com.enve.app.data.offline.ComicOfflineStorage
import com.enve.core.data.local.ProfileStorageLocations
import com.enve.core.data.model.BookSource
import com.enve.app.webimport.WebStoryImportException.Reason
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

data class TextAppendTarget(val id: String, val title: String, val author: String?, val chapters: Int, val followed: Boolean = false)

data class TextAppendResult(val id: String, val title: String, val added: Int, val backup: File?)

internal class AppendablePackage(val chapterCount: Int, val language: String)

internal object TextStoryAppender {
    private const val OPF = "OEBPS/content.opf"
    private const val NAV = "OEBPS/nav.xhtml"
    private const val MAX_TEXT_BYTES = 4L * 1024 * 1024
    private val itemref = Regex("<itemref idref=\"([^\"]+)\"/>")
    private val chapterItem = Regex("<item id=\"chapter-(\\d+)\" href=\"([^\"]+)\" media-type=\"application/xhtml\\+xml\"/>")
    private val language = Regex("<dc:language>([^<]{1,35})</dc:language>")
    private val modified = Regex("(<meta property=\"dcterms:modified\">)[^<]*(</meta>)")

    fun inspect(epub: File): AppendablePackage? = try {
        ZipFile(epub).use { zip ->
            val required = listOf("mimetype", "META-INF/container.xml", OPF, NAV, "OEBPS/style.css")
            if (required.any { zip.getEntry(it) == null }) return null
            if (zip.getEntry("META-INF/encryption.xml") != null || zip.getEntry("OEBPS/${WebStorySourceManifest.PATH}") != null) return null
            val opf = zip.text(OPF)
            val nav = zip.text(NAV)
            if (!opf.contains("unique-identifier=\"book-id\"") || !opf.contains("<dc:identifier id=\"book-id\">urn:uuid:")) return null
            if (!opf.contains("<item id=\"style\" href=\"style.css\"") || opf.contains("enve-source")) return null
            val spine = itemref.findAll(opf).map { it.groupValues[1] }.toList()
            val items = chapterItem.findAll(opf).map { it.groupValues[1].toInt() to it.groupValues[2] }.toList()
            val consistent = spine.isNotEmpty() &&
                spine == spine.indices.map { "chapter-${it + 1}" } &&
                items == spine.indices.map { (it + 1) to WebStoryPackage.chapterHref(it) } &&
                items.all { (_, href) -> zip.getEntry("OEBPS/$href") != null }
            val anchored = opf.split("</manifest>").size == 2 && opf.split("</spine>").size == 2 && nav.split("</ol></nav>").size == 2
            if (!consistent || !anchored || !modified.containsMatchIn(opf)) return null
            AppendablePackage(spine.size, language.find(opf)?.groupValues?.get(1) ?: "und")
        }
    } catch (_: ZipException) {
        null
    } catch (_: IOException) {
        null
    }

    fun append(source: File, existing: AppendablePackage, chapters: List<Pair<String, String>>, output: File, maxBytes: Long, now: Instant) {
        require(chapters.isNotEmpty())
        var written = 0L
        fun reserve(size: Long) {
            written += size
            if (written > maxBytes) throw WebStoryImportException(Reason.STORY_TOO_LARGE)
        }
        ZipFile(source).use { zip ->
            ZipOutputStream(BufferedOutputStream(output.outputStream())).use { out ->
                val mimetype = "application/epub+zip".toByteArray(Charsets.US_ASCII)
                out.putNextEntry(ZipEntry("mimetype").apply {
                    method = ZipEntry.STORED
                    size = mimetype.size.toLong()
                    compressedSize = mimetype.size.toLong()
                    crc = CRC32().apply { update(mimetype) }.value
                })
                out.write(mimetype)
                out.closeEntry()
                for (entry in zip.entries()) {
                    if (entry.isDirectory || entry.name in setOf("mimetype", OPF, NAV)) continue
                    reserve(entry.size.coerceAtLeast(0))
                    out.putNextEntry(ZipEntry(entry.name))
                    zip.getInputStream(entry).use { it.copyTo(out) }
                    out.closeEntry()
                }
                val hrefs = chapters.indices.map { WebStoryPackage.chapterHref(existing.chapterCount + it) }
                chapters.forEachIndexed { index, (title, body) ->
                    val bytes = chapterDocument(title, body, existing.language).toByteArray(Charsets.UTF_8)
                    reserve(bytes.size.toLong())
                    out.putNextEntry(ZipEntry("OEBPS/${hrefs[index]}"))
                    out.write(bytes)
                    out.closeEntry()
                }
                val numbers = chapters.indices.map { existing.chapterCount + it + 1 }
                val opf = zip.text(OPF)
                    .replace("</manifest>", numbers.indices.joinToString("", postfix = "</manifest>") {
                        "<item id=\"chapter-${numbers[it]}\" href=\"${hrefs[it]}\" media-type=\"application/xhtml+xml\"/>"
                    })
                    .replace("</spine>", numbers.joinToString("", postfix = "</spine>") { "<itemref idref=\"chapter-$it\"/>" })
                    .replace(modified) { "${it.groupValues[1]}${DateTimeFormatter.ISO_INSTANT.format(now.truncatedTo(ChronoUnit.SECONDS))}${it.groupValues[2]}" }
                val nav = zip.text(NAV).replace("</ol></nav>", chapters.indices.joinToString("", postfix = "</ol></nav>") {
                    "<li><a href=\"${hrefs[it]}\">${WebStoryEpubWriter.escape(chapters[it].first)}</a></li>"
                })
                for ((name, text) in listOf(NAV to nav, OPF to opf)) {
                    val bytes = text.toByteArray(Charsets.UTF_8)
                    reserve(bytes.size.toLong())
                    out.putNextEntry(ZipEntry(name))
                    out.write(bytes)
                    out.closeEntry()
                }
            }
        }
    }

    private fun chapterDocument(title: String, body: String, language: String) = buildString {
        val lang = WebStoryEpubWriter.escape(language)
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!DOCTYPE html>\n")
        append("<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\" lang=\"$lang\" xml:lang=\"$lang\">")
        append("<head><meta charset=\"UTF-8\"/><title>").append(WebStoryEpubWriter.escape(title)).append("</title>")
        append("<link rel=\"stylesheet\" type=\"text/css\" href=\"style.css\"/></head>")
        append("<body><section epub:type=\"chapter\" role=\"doc-chapter\"><h1>").append(WebStoryEpubWriter.escape(title)).append("</h1>")
        append(body)
        append("</section></body></html>")
    }

    private fun ZipFile.text(name: String): String {
        val entry = getEntry(name) ?: throw IOException("Missing $name")
        if (entry.size > MAX_TEXT_BYTES) throw IOException("$name is too large")
        return getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
    }
}

class TextStoryAppendService internal constructor(
    private val storage: ComicOfflineStorage,
    private val locations: ProfileStorageLocations,
    private val updates: WebStoryUpdateService,
    private val replace: suspend (String, File) -> Unit,
) {
    private val backups = File(locations.filesDirectory, "text-append-backups")

    suspend fun targets(): List<TextAppendTarget> = withContext(Dispatchers.IO) {
        val followed = updates.load().associateBy { it.bookId }
        storage.listManifests()
            .filter { it.source == BookSource.LOCAL && storage.isDownloaded(it.id) }
            .mapNotNull { book ->
                val file = storage.getDownloadedFile(book.id)?.takeIf { it.name == BOOK_FILE } ?: return@mapNotNull null
                followed[book.id]?.let {
                    return@mapNotNull TextAppendTarget(book.id, book.title, book.author, it.chapterCount, followed = true)
                }
                TextStoryAppender.inspect(file)?.let { TextAppendTarget(book.id, book.title, book.author, it.chapterCount) }
            }
            .sortedBy { it.title.lowercase() }
    }

    internal suspend fun append(target: TextAppendTarget, chapters: List<Pair<String, String>>, workDir: File, maxBytes: Long): TextAppendResult =
        withContext(Dispatchers.IO) {
            check(!OpenEbookGuard.isOpen(locations, target.id)) { OPEN }
            val book = storage.getManifest(target.id)?.takeIf { it.source == BookSource.LOCAL } ?: error(MISSING)
            val current = storage.getDownloadedFile(target.id)?.takeIf { it.name == BOOK_FILE } ?: error(MISSING)
            if (target.followed) {
                when (val result = updates.appendText(target.id, chapters)) {
                    is WebStoryUpdateService.CheckResult.Updated ->
                        return@withContext TextAppendResult(target.id, book.title, result.added, null)
                    is WebStoryUpdateService.CheckResult.Failed -> error(result.message)
                    WebStoryUpdateService.CheckResult.Current -> error(INCOMPATIBLE)
                }
            }
            check(WebStoryFollowStore.of(locations).get(target.id) == null) { FOLLOWED }
            val existing = TextStoryAppender.inspect(current) ?: error(INCOMPATIBLE)
            check(workDir.isDirectory || workDir.mkdirs())
            val staged = File(workDir, "${UUID.randomUUID()}.epub")
            try {
                TextStoryAppender.append(current, existing, chapters, staged, maxBytes, Instant.now())
                checkNotNull(TextStoryAppender.inspect(staged)) { INCOMPATIBLE }
                val backup = backup(target.id, current)
                replace(target.id, staged)
                TextAppendResult(target.id, book.title, chapters.size, backup)
            } finally {
                staged.delete()
            }
        }

    suspend fun restore(result: TextAppendResult) = withContext(Dispatchers.IO) {
        if (result.backup == null) {
            val restored = updates.restoreBackup(result.id)
            if (restored is WebStoryUpdateService.CheckResult.Failed) error(restored.message)
            return@withContext
        }
        val saved = TextStoryAppender.inspect(result.backup) ?: error("The backup is no longer available.")
        updates.validateTextRestore(result.id, saved.chapterCount)
        replace(result.id, result.backup)
    }

    private fun backup(id: String, current: File): File {
        val dir = File(backups, MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString("") { "%02x".format(it) })
        check(dir.isDirectory || dir.mkdirs())
        val target = File(dir, "${System.currentTimeMillis()}.epub")
        val partial = File(dir, "${target.name}.part")
        current.copyTo(partial, overwrite = true)
        check(partial.renameTo(target)) { "Enve couldn't back up the book." }
        dir.listFiles { file -> file.extension == "epub" }.orEmpty().sortedByDescending { it.name }.drop(KEEP_BACKUPS).forEach { it.delete() }
        return target
    }

    private companion object {
        const val BOOK_FILE = "book.epub"
        const val KEEP_BACKUPS = 3
        const val FOLLOWED = "Followed stories get new chapters from their source."
        const val OPEN = "Close the book before adding chapters."
        const val MISSING = "The book is no longer in the library."
        const val INCOMPATIBLE = "Chapters can only be added to text books that Enve created."
    }
}
