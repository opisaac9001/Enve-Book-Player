package com.enve.app.data.metadata

import com.enve.app.data.fileimport.EpubPackageReader
import com.enve.app.data.offline.DownloadTransferLocks
import com.enve.app.data.offline.withDownloadCalls
import com.enve.app.data.repository.AggregatorRepository
import com.enve.core.data.local.ProfileStorageLocations
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.remote.ConnectionScope
import com.enve.core.data.util.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okio.ByteString.Companion.encodeUtf8
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.File
import java.io.StringReader
import javax.inject.Inject
import javax.inject.Singleton
import javax.xml.parsers.SAXParserFactory

@Singleton
class RemoteBookMetadata @Inject constructor(
    private val client: OkHttpClient,
    private val aggregator: AggregatorRepository,
    locations: ProfileStorageLocations,
) {
    private val directory = File(locations.cacheDirectory, "remote-book-details")
    private val locks = DownloadTransferLocks()

    suspend fun enrich(book: Book): Book {
        val connection = book.connectionId ?: return book
        if (book.mediaType != AppMediaType.EBOOK || book.isDownloaded ||
            book.source !in setOf(BookSource.WEBDAV, BookSource.GRIMMORY, BookSource.SILO)) return book
        if (book.source != BookSource.WEBDAV && !book.author.isUnknown() && !book.description.isNullOrBlank()) return book
        return withTimeoutOrNull(12_000) {
            runSuspendCatching {
                withContext(Dispatchers.IO + ConnectionScope.asContextElement(connection)) {
                    val resource = aggregator.getEbookResource(book.id, book.source, connection) ?: return@withContext book
                    val format = resource.format.lowercase()
                    if (format !in setOf("epub", "kepub", "cbz")) return@withContext book
                    val identity = "${book.uniqueKey}:${resource.providerFileId.orEmpty()}:$format:${resource.url.substringBefore('?')}"
                    val key = identity.encodeUtf8().sha256().hex()
                    locks.withKey(key) {
                        client.withDownloadCalls { calls ->
                            val archive = RemoteBookArchive(calls, resource.url)
                            val revision = archive.open()
                            val cache = File(directory, "$key.json")
                            val cover = File(directory, "$key.cover")
                            val known = if (revision != null && cache.isFile) runCatching {
                                Json.decodeFromString<ArchiveDetails>(cache.readText())
                            }.getOrNull()?.takeIf { it.revision == revision && (!it.hasCover || cover.isFile) } else null
                            val metadata = known ?: archive.details(format == "cbz", revision, cover, book.coverUrl.isNullOrBlank())
                            if (known == null && revision != null) {
                                runCatching { cache.writeAtomically(Json.encodeToString(metadata).toByteArray()) }
                            }
                            metadata.applyTo(book, cover)
                        }
                    }
                }
            }.getOrNull()
        } ?: book
    }
}

internal fun String?.isUnknown() = this.isNullOrBlank() || trim().lowercase() in setOf("unknown", "unknown author")

internal fun File.writeAtomically(bytes: ByteArray) {
    parentFile?.mkdirs()
    val temp = File.createTempFile("metadata", ".part", parentFile)
    try {
        temp.writeBytes(bytes)
        check(temp.renameTo(this))
    } finally {
        temp.delete()
    }
}

@Serializable
internal data class ArchiveDetails(
    val revision: String?,
    val title: String?,
    val author: String?,
    val description: String?,
    val series: String?,
    val number: String?,
    val publisher: String?,
    val language: String?,
    val date: String?,
    val pageCount: Int?,
    val hasCover: Boolean,
) {
    fun applyTo(book: Book, cover: File): Book {
        val fileTitle = book.id.substringAfterLast('/').substringBeforeLast('.').replace('_', ' ')
        return book.copy(
            title = if (book.source == BookSource.WEBDAV && book.title == fileTitle) title ?: book.title else book.title,
            author = book.author?.takeUnless { it.isUnknown() } ?: author ?: book.author,
            description = book.description?.takeIf { it.isNotBlank() } ?: description,
            seriesName = book.seriesName ?: series,
            seriesNumber = book.seriesNumber ?: number?.takeIf { book.seriesName == null || book.seriesName == series },
            publisher = book.publisher ?: publisher,
            language = book.language ?: language,
            publishedDate = book.publishedDate ?: date,
            pageCount = book.pageCount ?: pageCount,
            coverUrl = book.coverUrl?.takeIf { it.isNotBlank() } ?: if (hasCover) cover.toURI().toString() else null,
        )
    }
}

internal suspend fun RemoteBookArchive.details(comic: Boolean, revision: String?, cover: File, needsCover: Boolean): ArchiveDetails {
    val pages = if (comic) names.filter {
        it.substringAfterLast('.').lowercase() in setOf("jpg", "jpeg", "png", "webp", "gif") &&
            it.split('/').none { part -> part.startsWith('.') || part == "__MACOSX" }
    } else emptyList()
    val path = if (comic) names.firstOrNull { it.substringAfterLast('/').equals("ComicInfo.xml", true) }
    else {
        val container = BookXml(checkNotNull(read("META-INF/container.xml")))
        checkNotNull(container.rootFile?.let { EpubPackageReader.resolve("", it) })
    }
    val xml = path?.let { BookXml(checkNotNull(read(it))) }
    val coverPath = if (comic) {
        pages.minByOrNull { name -> Regex("[0-9]+").replace(name.lowercase()) { it.value.trimStart('0').padStart(16, '0') } }
    } else {
        xml?.coverHref()?.let { EpubPackageReader.resolve(path.orEmpty().substringBeforeLast('/', ""), it) }
    }
    val written = if (needsCover && coverPath != null) {
        runSuspendCatching {
            val image = read(coverPath, 4_194_304) ?: return@runSuspendCatching false
            cover.writeAtomically(image)
            true
        }.getOrDefault(false)
    } else false
    return ArchiveDetails(
        revision, xml?.get("title"), xml?.authors?.distinct()?.joinToString(", ")?.ifBlank { null },
        xml?.get(if (comic) "summary" else "description"), xml?.get("series"), xml?.get("number"),
        xml?.get("publisher"), xml?.get(if (comic) "languageiso" else "language"), xml?.get(if (comic) "year" else "date"),
        xml?.get("pagecount")?.toIntOrNull()?.takeIf { it > 0 } ?: pages.size.takeIf { it > 0 }, written,
    )
}

internal class BookXml(bytes: ByteArray) : DefaultHandler() {
    private val fields = mutableMapOf<String, String>()
    private val images = mutableMapOf<String, String>()
    private var coverId: String? = null
    private var coverImage: String? = null
    private var active: String? = null
    private val text = StringBuilder()
    var rootFile: String? = null
    val authors = mutableListOf<String>()

    init {
        val xml = bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
        require("<!DOCTYPE" !in xml)
        val parser = SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser()
        parser.parse(InputSource(StringReader(xml)), this)
    }

    operator fun get(key: String): String? = fields[key]

    fun coverHref() = coverImage ?: images[coverId] ?: images.values.firstOrNull { it.contains("cover", true) }

    override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
        val name = localName.lowercase()
        when (name) {
            "rootfile" -> if (rootFile == null) rootFile = attributes.getValue("full-path")
            "meta" -> {
                val content = attributes.getValue("content")?.trim()?.takeIf { it.isNotEmpty() }
                when (attributes.getValue("name")) {
                    "cover" -> coverId = content
                    "calibre:series" -> content?.let { fields["series"] = it }
                    "calibre:series_index" -> content?.let { fields["number"] = it }
                }
            }
            "item" -> {
                if (attributes.getValue("media-type")?.startsWith("image/") != true) return
                val href = attributes.getValue("href") ?: return
                attributes.getValue("id")?.let { images[it] = href }
                if ("cover-image" in attributes.getValue("properties").orEmpty().split(' ')) coverImage = href
            }
            "title", "creator", "writer", "description", "summary", "publisher", "date", "language",
            "series", "number", "languageiso", "year", "pagecount" -> if (active == null) active = name
        }
    }

    override fun characters(ch: CharArray, start: Int, length: Int) {
        if (active != null) text.append(ch, start, minOf(65_536 - text.length, length))
    }

    override fun endElement(uri: String, localName: String, qName: String) {
        val name = active ?: return
        if (localName.lowercase() != name) return
        val value = text.toString().trim()
        active = null
        text.clear()
        if (value.isEmpty()) return
        if (name == "creator" || name == "writer") authors += value else fields.putIfAbsent(name, value)
    }
}
