package com.enve.local

import android.content.Context
import android.net.Uri
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

object EpubCoverExtractor {

    private const val COVERS_DIR = "epub-covers"

    private const val MAX_XML_BYTES = 4 * 1024 * 1024
    private const val MAX_COVER_BYTES = 16 * 1024 * 1024

    data class Metadata(val coverUrl: String? = null, val readAlongAvailable: Boolean = false)

    fun extractMetadata(context: Context, epubUri: Uri, cacheDirectory: File = context.cacheDir): Metadata? {
        val containerBytes = readZipEntry(context, epubUri, "META-INF/container.xml", MAX_XML_BYTES)
            ?: return null
        val opfPath = parseOpfPath(containerBytes) ?: return null

        val opfBytes = readZipEntry(context, epubUri, opfPath, MAX_XML_BYTES) ?: return null
        val opfBaseDir = opfPath.substringBeforeLast('/', "")

        val parsedOpf = parseOpf(opfBytes) ?: return null
        val overlayIds = parsedOpf.items.filter { it.mediaType == "application/smil+xml" }.map { it.id }.toSet()
        val metadata = Metadata(readAlongAvailable = parsedOpf.items.any { it.mediaOverlay in overlayIds })
        val coverHref = pickCoverHref(parsedOpf) ?: return metadata
        val coverEntryPath = if (opfBaseDir.isEmpty()) coverHref else "$opfBaseDir/$coverHref"

        val coverBytes = readZipEntry(context, epubUri, coverEntryPath, MAX_COVER_BYTES) ?: return metadata

        val extension = coverHref.substringAfterLast('.', "jpg").lowercase()
            .let { if (it.matches(Regex("[a-z0-9]{1,5}"))) it else "jpg" }

        val coversDir = File(cacheDirectory, COVERS_DIR).apply { mkdirs() }
        val filename = "${uriHash(epubUri)}.$extension"
        val coverFile = File(coversDir, filename)
        coverFile.writeBytes(coverBytes)
        return metadata.copy(coverUrl = Uri.fromFile(coverFile).toString())
    }

    private fun readZipEntry(context: Context, uri: Uri, path: String, limit: Int): ByteArray? {
        if (uri.scheme == "file") {
            ZipFile(uri.path ?: return null).use { zip ->
                val entry = zip.getEntry(path) ?: return null
                if (entry.isDirectory || entry.size > limit) return null
                return zip.getInputStream(entry).use { it.readBounded(limit) }
            }
        }
        val input = context.contentResolver.openInputStream(uri) ?: return null
        ZipInputStream(input).use { zip ->
            val entry = generateSequence { zip.nextEntry }.firstOrNull { !it.isDirectory && it.name == path }
                ?: return null
            return if (entry.size > limit) null else zip.readBounded(limit)
        }
    }

    private fun InputStream.readBounded(limit: Int): ByteArray? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val count = read(buffer)
            if (count < 0) return output.toByteArray()
            if (count > limit - output.size()) return null
            output.write(buffer, 0, count)
        }
    }

    private data class ManifestItem(
        val id: String,
        val href: String,
        val mediaType: String,
        val properties: String,
        val mediaOverlay: String,
    )

    private data class ParsedOpf(
        val items: List<ManifestItem>,

        val coverMetaContentId: String?,
    )

    private fun parseOpfPath(containerBytes: ByteArray): String? {
        val parser = Xml.newPullParser().apply { setInput(containerBytes.inputStream(), null) }
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name.substringAfterLast(':') == "rootfile") {
                return parser.getAttributeValue(null, "full-path")
            }
            event = parser.next()
        }
        return null
    }

    private fun parseOpf(opfBytes: ByteArray): ParsedOpf? {
        val parser = Xml.newPullParser().apply { setInput(opfBytes.inputStream(), null) }
        val items = mutableListOf<ManifestItem>()
        var coverMetaContentId: String? = null
        var inManifest = false

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            val name = if (event == XmlPullParser.START_TAG || event == XmlPullParser.END_TAG) {
                parser.name.substringAfterLast(':')
            } else null

            when (event) {
                XmlPullParser.START_TAG -> when (name) {
                    "manifest" -> inManifest = true
                    "item" -> if (inManifest) {
                        val id = parser.getAttributeValue(null, "id") ?: ""
                        val href = parser.getAttributeValue(null, "href") ?: ""
                        if (href.isNotEmpty()) {
                            items.add(
                                ManifestItem(
                                    id = id,
                                    href = href,
                                    mediaType = parser.getAttributeValue(null, "media-type") ?: "",
                                    properties = parser.getAttributeValue(null, "properties") ?: "",
                                    mediaOverlay = parser.getAttributeValue(null, "media-overlay") ?: "",
                                )
                            )
                        }
                    }
                    "meta" -> if (coverMetaContentId == null) {
                        val metaName = parser.getAttributeValue(null, "name")
                        if (metaName?.lowercase() == "cover") {
                            val content = parser.getAttributeValue(null, "content")
                            if (!content.isNullOrEmpty()) coverMetaContentId = content
                        }
                    }
                }
                XmlPullParser.END_TAG -> if (name == "manifest") inManifest = false
            }
            event = parser.next()
        }

        return if (items.isEmpty()) null
        else ParsedOpf(items, coverMetaContentId)
    }

    private fun pickCoverHref(opf: ParsedOpf): String? {
        val items = opf.items
        val isImage = { item: ManifestItem -> item.mediaType.lowercase().startsWith("image/") }

        items.firstOrNull { it.properties.contains("cover-image") && isImage(it) }?.let { return it.href }

        opf.coverMetaContentId?.let { coverId ->
            items.firstOrNull { it.id == coverId && isImage(it) }?.let { return it.href }
        }

        items.firstOrNull {
            val lower = it.id.lowercase()
            (lower == "cover" || lower == "cover-image") && isImage(it)
        }?.let { return it.href }

        items.firstOrNull { isImage(it) && it.href.lowercase().contains("cover") }?.let { return it.href }

        items.firstOrNull { it.properties.contains("cover-image") }?.let { return it.href }

        return null
    }

    private fun uriHash(uri: Uri): String {
        val md = MessageDigest.getInstance("SHA-1")
        val digest = md.digest(uri.toString().toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }
}
