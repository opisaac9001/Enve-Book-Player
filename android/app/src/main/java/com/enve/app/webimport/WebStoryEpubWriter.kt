package com.enve.app.webimport

import com.enve.app.data.fileimport.WebStoryFollowKind
import com.enve.app.webimport.WebStoryImportException.Reason
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal class WebStoryEpubWriter(
    file: File,
    private val maxBytes: Long,
    private val packageId: String = UUID.randomUUID().toString(),
    private val illustrationSource: File? = null,
) : Closeable {

    private class Chapter(val href: String, val title: String, val sourceId: String?, val url: HttpUrl?, val local: Boolean)

    private val zip = ZipOutputStream(BufferedOutputStream(FileOutputStream(file)))
    private val chapters = mutableListOf<Chapter>()
    private val hrefs = HashSet<String>()
    private var cover: Pair<String, String>? = null
    private var bytesWritten = 0L
    private val illustrations = linkedMapOf<HttpUrl, String>()
    private val assets = linkedSetOf<String>()
    private val savedPaths by lazy {
        illustrationSource?.let { source ->
            java.util.zip.ZipFile(source).use { zip ->
                val index = zip.getEntry("OEBPS/links.xhtml")?.takeIf { it.size in 1..8_388_608L } ?: return@use emptyMap()
                val links = zip.getInputStream(index).use {
                    org.jsoup.Jsoup.parse(it, "UTF-8", "").select("a[data-offline][href]")
                }
                links.asSequence().mapNotNull { node ->
                    val path = node.attr("data-offline")
                    if (!path.matches(imagePath)) return@mapNotNull null
                    val url = StoryLinks.url(node.attr("href")) ?: return@mapNotNull null
                    url to path
                }.distinctBy { it.first }.take(24).toMap()
            }
        }.orEmpty()
    }

    private fun reuseIllustration(url: HttpUrl): String? {
        val source = illustrationSource ?: return null
        val path = savedPaths[url] ?: return null
        if (path !in assets) {
            java.util.zip.ZipFile(source).use { zip ->
                val entry = zip.getEntry("OEBPS/$path")?.takeIf { it.size in 1..4_194_304L } ?: return null
                val data = ByteArray(entry.size.toInt())
                java.io.DataInputStream(zip.getInputStream(entry)).use { it.readFully(data) }
                if (WebStoryImageFormat.detect(data) != WebStoryImageFormat.JPEG || illustrationPath(data) != path) return null
                write(path, data)
                assets.add(path)
            }
        }
        illustrations[url] = path
        return path
    }

    private val linkGroups = linkedMapOf<String, Pair<String, List<StoryLink>>>()
    private var linkCount = 0

    fun addIllustration(url: HttpUrl, bytes: ByteArray) {
        val path = illustrationPath(bytes)
        if (assets.add(path)) write(path, bytes)
        illustrations[url] = path
    }

    private fun prepareBody(chapter: Chapter, html: String, saved: WebStoryPackage? = null): String {
        if (!html.contains("http", true) && "media/" !in html) return html
        val document = StoryLinks.document(html)
        val body = document.body()
        if (linkCount < 30_000) {
            val links = StoryLinks.media(body, 30_000 - linkCount)
            if (links.isNotEmpty()) linkGroups[chapter.href] = chapter.title to links
            linkCount += links.size
        }
        if (saved != null) {
            body.select("img[src]").forEach { image ->
                val src = image.attr("src")
                if (saved.hasIllustration(src) && assets.add(src)) {
                    val (input, size) = saved.illustration(src)
                    stream(src, input, size)
                }
            }
            for (marker in body.select("[${StoryLinks.IMAGE}]")) {
                val url = StoryLinks.url(marker.attr(StoryLinks.IMAGE)) ?: continue
                savedPaths[url]?.takeIf { it in assets }?.let { illustrations[url] = it }
            }
            return html
        }
        if (StoryLinks.IMAGE !in html || (illustrations.isEmpty() && illustrationSource == null)) return html
        for (marker in body.select("[${StoryLinks.IMAGE}]")) {
            val url = StoryLinks.url(marker.attr(StoryLinks.IMAGE)) ?: continue
            val path = illustrations[url] ?: reuseIllustration(url) ?: continue
            val image = org.jsoup.nodes.Element("img").attr("src", path).attr("alt", marker.attr("aria-label"))
            val anchor = marker.closest("a[href]")
            if (anchor != null) anchor.before(image) else marker.prependChild(image)
        }
        return body.html()
    }

    val chapterCount: Int get() = chapters.size

    init {
        val mimetype = "application/epub+zip".toByteArray(Charsets.US_ASCII)
        val entry = ZipEntry("mimetype").apply {
            method = ZipEntry.STORED
            size = mimetype.size.toLong()
            compressedSize = mimetype.size.toLong()
            crc = CRC32().apply { update(mimetype) }.value
        }
        zip.putNextEntry(entry)
        zip.write(mimetype)
        zip.closeEntry()
    }

    fun addChapter(
        title: String,
        bodyXhtml: String,
        language: String,
        source: HttpUrl?,
        sourceId: String? = null,
        href: String = nextHref(),
        local: Boolean = false,
    ): String {
        require(WebStoryPackage.chapterNumber(href) != null && hrefs.add(href))
        val chapter = Chapter(href, title, sourceId, source, local)
        write(chapter.href, chapterDocument(title, prepareBody(chapter, bodyXhtml), language, source).toByteArray(Charsets.UTF_8))
        chapters += chapter
        return href
    }

    fun copyChapter(chapter: WebStorySourceChapter, source: HttpUrl, input: InputStream, size: Long, saved: WebStoryPackage? = null) {
        require(WebStoryPackage.chapterNumber(chapter.href) != null && hrefs.add(chapter.href))
        val copy = Chapter(chapter.href, chapter.title, chapter.id, source, chapter.local)
        if (size !in 1..WebStoryPackage.MAX_CHAPTER_BYTES) throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
        val bytes = ByteArray(size.toInt())
        java.io.DataInputStream(input).use { stream ->
            stream.readFully(bytes)
            if (stream.read() >= 0) throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
        }
        prepareBody(copy, bytes.toString(Charsets.UTF_8), saved)
        write(chapter.href, bytes)
        chapters += copy
    }

    private fun nextHref(): String =
        generateSequence(chapters.size) { it + 1 }.map(WebStoryPackage::chapterHref).first { it !in hrefs }

    fun addCover(format: WebStoryImageFormat, input: InputStream, size: Long) {
        check(cover == null)
        val href = "cover.${format.extension}"
        stream(href, input, size)
        cover = href to format.mediaType
    }

    fun finish(
        metadata: WebStoryMetadata,
        modified: Instant,
        follow: WebStoryFollowKind? = null,
        perPage: Int = 0,
    ) = finish(
        PackageInfo(metadata.title, metadata.author, metadata.description, metadata.language, metadata.sourceUrl),
        modified,
        follow?.let { sourceManifest(metadata, it, perPage) },
    )

    fun finishDocument(title: String, author: String?, language: String, modified: Instant) =
        finish(PackageInfo(title, author, description = null, language, source = null), modified, sourceManifest = null)

    private class PackageInfo(
        val title: String,
        val author: String?,
        val description: String?,
        val language: String,
        val source: HttpUrl?,
    )

    private fun finish(info: PackageInfo, modified: Instant, sourceManifest: ByteArray?) {
        write("style.css", STYLESHEET.toByteArray(Charsets.UTF_8))
        write("nav.xhtml", navDocument(info.language).toByteArray(Charsets.UTF_8))
        if (linkGroups.isNotEmpty()) write("links.xhtml", linksDocument(info.language).toByteArray(Charsets.UTF_8))
        if (sourceManifest != null) write(WebStorySourceManifest.PATH, sourceManifest)
        write("content.opf", packageDocument(info, modified, sourceManifest != null).toByteArray(Charsets.UTF_8))
        write(CONTAINER_PATH, CONTAINER.toByteArray(Charsets.UTF_8), directory = null)
    }

    override fun close() = zip.close()

    private fun write(href: String, bytes: ByteArray, directory: String? = CONTENT_DIR) {
        reserve(bytes.size.toLong())
        zip.putNextEntry(ZipEntry(directory?.let { "$it/$href" } ?: href))
        zip.write(bytes)
        zip.closeEntry()
    }

    private fun stream(href: String, input: InputStream, size: Long) {
        reserve(size)
        zip.putNextEntry(ZipEntry("$CONTENT_DIR/$href"))
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        var copied = 0L
        input.use {
            while (true) {
                val count = it.read(buffer)
                if (count < 0) break
                copied += count
                if (copied > size) throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
                zip.write(buffer, 0, count)
            }
        }
        if (copied != size) throw WebStoryImportException(Reason.NOT_FOLLOWABLE)
        zip.closeEntry()
    }

    private fun reserve(size: Long) {
        if (bytesWritten + size > maxBytes) throw WebStoryImportException(Reason.STORY_TOO_LARGE)
        bytesWritten += size
    }

    private fun sourceManifest(metadata: WebStoryMetadata, kind: WebStoryFollowKind, perPage: Int): ByteArray {
        val manifest = WebStorySourceManifest(
            kind = kind,
            packageId = packageId,
            sourceUrl = metadata.sourceUrl.toString(),
            title = metadata.title,
            author = metadata.author,
            description = metadata.description,
            language = metadata.language,
            perPage = perPage,
            cover = cover?.first,
            chapters = chapters.map { chapter ->
                WebStorySourceChapter(
                    checkNotNull(chapter.sourceId),
                    chapter.title,
                    chapter.href,
                    checkNotNull(chapter.url).toString(),
                    chapter.local,
                )
            },
        )
        return json.encodeToString(WebStorySourceManifest.serializer(), manifest).toByteArray(Charsets.UTF_8)
    }

    private fun navDocument(language: String) = buildString {
        append(xhtmlHead("Contents", language))
        append("<body><nav epub:type=\"toc\" id=\"toc\" role=\"doc-toc\"><h1>Contents</h1><ol>")
        for (chapter in chapters) {
            append("<li><a href=\"").append(chapter.href).append("\">").append(escape(chapter.title)).append("</a></li>")
        }
        append("</ol></nav>")
        if (linkGroups.isNotEmpty()) append("<p><a href=\"links.xhtml\">Links and illustrations</a></p>")
        append("</body></html>")
    }

    private fun linksDocument(language: String) = buildString {
        append(xhtmlHead("Links and illustrations", language))
        append("<body><h1>Links and illustrations</h1>")
        for ((path, group) in linkGroups) {
            append("<section><h2><a href=\"").append(path).append("\">").append(escape(group.first)).append("</a></h2><ul>")
            for (link in group.second) {
                append("<li><a href=\"").append(escape(link.url.toString())).append("\" data-kind=\"")
                append(link.kind).append('"')
                illustrations[link.url]?.let { append(" data-offline=\"").append(it).append('"') }
                append('>')
                append(escape(link.label)).append("</a></li>")
            }
            append("</ul></section>")
        }
        append("</body></html>")
    }

    private fun packageDocument(info: PackageInfo, modified: Instant, followed: Boolean) = buildString {
        val language = escape(info.language)
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"book-id\" xml:lang=\"$language\">")
        append("<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">")
        append("<dc:identifier id=\"book-id\">urn:uuid:").append(packageId).append("</dc:identifier>")
        append("<dc:title>").append(escape(info.title)).append("</dc:title>")
        info.author?.let { append("<dc:creator id=\"creator\">").append(escape(it)).append("</dc:creator>") }
        append("<dc:language>").append(language).append("</dc:language>")
        info.description?.let { append("<dc:description>").append(escape(it)).append("</dc:description>") }
        info.source?.let { source ->
            append("<dc:publisher>").append(escape(source.host)).append("</dc:publisher>")
            append("<dc:source>").append(escape(source.toString())).append("</dc:source>")
        }
        if (cover != null) append("<meta name=\"cover\" content=\"cover-image\"/>")
        append("<meta property=\"dcterms:modified\">")
        append(DateTimeFormatter.ISO_INSTANT.format(modified.truncatedTo(ChronoUnit.SECONDS)))
        append("</meta></metadata><manifest>")
        append("<item id=\"nav\" href=\"nav.xhtml\" media-type=\"$XHTML\" properties=\"nav\"/>")
        append("<item id=\"style\" href=\"style.css\" media-type=\"text/css\"/>")
        cover?.let { (href, type) ->
            append("<item id=\"cover-image\" href=\"").append(href).append("\" media-type=\"").append(type)
            append("\" properties=\"cover-image\"/>")
        }
        if (linkGroups.isNotEmpty()) append("<item id=\"story-links\" href=\"links.xhtml\" media-type=\"$XHTML\"/>")
        assets.forEachIndexed { index, path ->
            append("<item id=\"media-$index\" href=\"$path\" media-type=\"image/jpeg\"/>")
        }
        if (followed) append("<item id=\"enve-source\" href=\"${WebStorySourceManifest.PATH}\" media-type=\"application/json\"/>")
        chapters.forEachIndexed { index, chapter ->
            append("<item id=\"chapter-").append(index + 1).append("\" href=\"").append(chapter.href)
            append("\" media-type=\"$XHTML\"/>")
        }
        append("</manifest><spine>")
        chapters.indices.forEach { append("<itemref idref=\"chapter-").append(it + 1).append("\"/>") }
        append("</spine></package>")
    }

    companion object {
        fun illustrationPath(bytes: ByteArray): String {
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            return "media/$digest.jpg"
        }

        fun chapterDocument(title: String, body: String, language: String, source: HttpUrl?) = buildString {
            append(xhtmlHead(title, language))
            append("<body><section epub:type=\"chapter\" role=\"doc-chapter\"><h1>")
            append(escape(title))
            append("</h1>")
            append(body)
            source?.let { append("<p class=\"source\"><a href=\"").append(escape(it.toString())).append("\">Original page</a></p>") }
            append("</section></body></html>")
        }

        private fun xhtmlHead(title: String, language: String) = buildString {
            val lang = escape(language)
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!DOCTYPE html>\n")
            append("<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\" lang=\"$lang\" xml:lang=\"$lang\">")
            append("<head><meta charset=\"UTF-8\"/><title>").append(escape(title)).append("</title>")
            append("<link rel=\"stylesheet\" type=\"text/css\" href=\"style.css\"/></head>")
        }

        private val imagePath = Regex("media/[a-f0-9]{64}[.]jpg")
        private const val CONTENT_DIR = "OEBPS"
        private const val CONTAINER_PATH = "META-INF/container.xml"
        private const val XHTML = "application/xhtml+xml"
        private const val STREAM_BUFFER_BYTES = 64 * 1024
        private val json = Json { encodeDefaults = true }

        private const val CONTAINER = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\">" +
            "<rootfiles><rootfile full-path=\"$CONTENT_DIR/content.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles>" +
            "</container>"

        private const val STYLESHEET = "body { margin: 0 5%; line-height: 1.5; }\n" +
            "h1 { font-size: 1.4em; margin: 1.2em 0 1em; }\n" +
            "p { margin: 0 0 0.8em; }\n" +
            "img { max-width: 100%; height: auto; } .story-quote { font-style: italic; } .story-large { font-size: 1.2em; }\n" +
            ".story-serif,.story-times,.story-georgia { font-family: serif; } .story-mono,.story-courier { font-family: monospace; }\n" +
            ".story-sans,.story-arial,.story-tahoma,.story-verdana { font-family: sans-serif; }\n" +
            ".story-comic,.story-cursive { font-family: cursive; } .story-fantasy,.story-impact { font-family: fantasy; }\n" +
            "p.source { margin-top: 2em; font-size: 0.85em; }\n" +
            "blockquote { margin: 1em 1.5em; }\n" +
            "pre { white-space: pre-wrap; }\n" +
            "table { border-collapse: collapse; }\n" +
            "th, td { border: 1px solid currentColor; padding: 0.2em 0.4em; }\n"

        fun escape(text: String): String = buildString(text.length) {
            for (char in WebStorySanitizer.xmlSafe(text)) {
                when (char) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&apos;")
                    else -> append(char)
                }
            }
        }
    }
}
