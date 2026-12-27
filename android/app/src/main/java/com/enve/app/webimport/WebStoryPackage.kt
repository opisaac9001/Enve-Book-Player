package com.enve.app.webimport

import com.enve.app.data.fileimport.WebStoryFollowKind
import com.enve.app.webimport.WebStoryImportException.Reason
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipException
import java.util.zip.ZipFile

@Serializable
internal data class WebStorySourceChapter(
    val id: String,
    val title: String,
    val href: String,
    val url: String,
    val local: Boolean = false,
)

@Serializable
internal data class WebStorySourceManifest(
    val version: Int = 1,
    val kind: WebStoryFollowKind,
    val packageId: String,
    val sourceUrl: String,
    val title: String,
    val author: String? = null,
    val description: String? = null,
    val language: String,
    val perPage: Int = 0,
    val cover: String? = null,
    val chapters: List<WebStorySourceChapter>,
) {
    val source: HttpUrl get() = sourceUrl.toHttpUrlOrNull() ?: throw WebStoryImportException(Reason.NOT_FOLLOWABLE)

    fun metadata() = WebStoryMetadata(title, author, description, language, source)

    companion object {
        const val PATH = "enve-source.json"
    }
}

internal class WebStoryPackage private constructor(
    private val zip: ZipFile,
    val manifest: WebStorySourceManifest,
) : Closeable {

    val file: File get() = File(zip.name)

    fun chapter(chapter: WebStorySourceChapter): Pair<InputStream, Long> = entry(chapter.href, MAX_CHAPTER_BYTES)

    fun chapterText(chapter: WebStorySourceChapter): String = try {
        chapter(chapter).first.use { it.readBytes().toString(Charsets.UTF_8) }
    } catch (_: IOException) {
        throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
    }

    fun hasIllustration(href: String): Boolean =
        href.matches(Regex("media/[a-f0-9]{64}[.]jpg")) && zip.getEntry("$CONTENT_DIR/$href") != null

    fun illustration(href: String): Pair<InputStream, Long> {
        require(hasIllustration(href))
        return entry(href, 4L * 1024 * 1024)
    }

    fun cover(): Pair<InputStream, Long>? = manifest.cover?.let { entry(it, MAX_COVER_BYTES) }

    fun coverFormat(): WebStoryImageFormat? =
        manifest.cover?.substringAfterLast('.')?.let { extension -> WebStoryImageFormat.entries.firstOrNull { it.extension == extension } }

    fun fingerprint(chapter: WebStorySourceChapter): Pair<Long, Long> {
        val entry = zip.getEntry("$CONTENT_DIR/${chapter.href}") ?: throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
        return entry.crc to entry.size
    }

    override fun close() = zip.close()

    private fun entry(href: String, limit: Long): Pair<InputStream, Long> {
        val entry = zip.getEntry("$CONTENT_DIR/$href") ?: throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
        if (entry.isDirectory || entry.size !in 1..limit) throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
        return zip.getInputStream(entry) to entry.size
    }

    companion object {
        private const val CONTENT_DIR = "OEBPS"
        private const val MAX_MANIFEST_BYTES = 2L * 1024 * 1024
        private const val MAX_PACKAGE_BYTES = 4L * 1024 * 1024
        const val MAX_CHAPTER_BYTES = 16L * 1024 * 1024
        const val MAX_COVER_BYTES = 8L * 1024 * 1024
        const val LOCAL_PREFIX = "local-"
        private val json = Json { ignoreUnknownKeys = true }
        private val packageIdPattern = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val sourceIdPattern = Regex("[A-Za-z0-9_-]{1,64}")
        private val coverPattern = Regex("cover\\.(jpg|png|webp|gif)")
        private val chapterHrefPattern = Regex("chapter-(\\d{4,6})\\.xhtml")

        fun chapterHref(index: Int): String = "chapter-%04d.xhtml".format(Locale.ROOT, index + 1)

        fun chapterNumber(href: String): Int? = chapterHrefPattern.matchEntire(href)?.groupValues?.get(1)?.toIntOrNull()

        fun open(file: File, maxChapters: Int): WebStoryPackage {
            val zip = try {
                ZipFile(file)
            } catch (_: ZipException) {
                throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
            }
            try {
                val opf = zip.text("content.opf", MAX_PACKAGE_BYTES)
                val manifest = if (zip.getEntry("$CONTENT_DIR/${WebStorySourceManifest.PATH}") != null) {
                    parse(zip.text(WebStorySourceManifest.PATH, MAX_MANIFEST_BYTES))
                } else {
                    SavedRoyalRoadStory.read(zip, opf, maxChapters) { zip.text(it, MAX_CHAPTER_BYTES) }
                }
                validate(manifest, maxChapters)
                if ("urn:uuid:${manifest.packageId}<" !in opf) throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
                manifest.chapters.forEach { chapter ->
                    val entry = zip.getEntry("$CONTENT_DIR/${chapter.href}")
                    if (entry == null || entry.isDirectory || "href=\"${chapter.href}\"" !in opf) {
                        throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
                    }
                }
                return WebStoryPackage(zip, manifest)
            } catch (e: Throwable) {
                zip.close()
                throw e
            }
        }

        private fun parse(text: String): WebStorySourceManifest = try {
            json.decodeFromString(WebStorySourceManifest.serializer(), text)
        } catch (_: SerializationException) {
            throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
        } catch (_: IllegalArgumentException) {
            throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
        }

        private fun validate(manifest: WebStorySourceManifest, maxChapters: Int) {
            val source = manifest.sourceUrl.toHttpUrlOrNull()
            val valid = manifest.version == 1 &&
                packageIdPattern.matches(manifest.packageId) &&
                source != null && source.username.isEmpty() && source.password.isEmpty() &&
                manifest.title.isNotBlank() &&
                manifest.perPage in 0..200 &&
                (manifest.cover == null || coverPattern.matches(manifest.cover)) &&
                manifest.chapters.size in 1..maxChapters &&
                manifest.chapters.map { it.id }.toSet().size == manifest.chapters.size &&
                manifest.chapters.map { it.href }.toSet().size == manifest.chapters.size &&
                manifest.chapters.all { chapter ->
                    chapterNumber(chapter.href).let { it != null && it in 1..maxChapters * 2 } &&
                        chapter.local == chapter.id.startsWith(LOCAL_PREFIX) &&
                        sourceIdPattern.matches(chapter.id) &&
                        chapter.title.isNotBlank() &&
                        chapter.url.toHttpUrlOrNull()?.let { WebStoryUrls.sameOrigin(it, source) || manifest.kind == WebStoryFollowKind.FEED } == true
                }
            if (!valid) throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
        }

        private fun ZipFile.text(href: String, limit: Long): String {
            val entry = getEntry("$CONTENT_DIR/$href") ?: throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
            if (entry.isDirectory || entry.size !in 1..limit) throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
            return try {
                getInputStream(entry).use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        if (output.size() > limit) throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
                    }
                    output.toString(Charsets.UTF_8.name())
                }
            } catch (_: IOException) {
                throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
            }
        }

    }
}
