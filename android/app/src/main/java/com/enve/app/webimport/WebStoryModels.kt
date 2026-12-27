package com.enve.app.webimport

import com.enve.app.data.fileimport.WebStoryFollowKind
import okhttp3.HttpUrl
import java.io.File

data class WebStoryMetadata(
    val title: String,
    val author: String?,
    val description: String?,
    val language: String,
    val sourceUrl: HttpUrl,
    val coverUrl: HttpUrl? = null,
)

data class WebStoryChapterRef(
    val title: String,
    val url: HttpUrl,
    val sourceId: String,
    val publishedAt: Long? = null,
)

class WebStoryPage(val url: HttpUrl, val bodyXhtml: String)

enum class WebStoryScope { THIS_CHAPTER, FROM_HERE, WHOLE_STORY }

data class WebStorySeries(
    val kind: WebStoryFollowKind,
    val feedUrl: HttpUrl?,
    val perPage: Int = 0,
    val locked: Boolean = false,
)

data class WebStoryFollowSeed(
    val kind: WebStoryFollowKind,
    val title: String,
    val sourceUrl: HttpUrl,
    val feedUrl: HttpUrl?,
    val chapterCount: Int,
    val publishedAt: List<Long>,
    val locked: Boolean,
)

sealed interface WebStoryPreview {
    val metadata: WebStoryMetadata

    data class Page(
        override val metadata: WebStoryMetadata,
        val page: WebStoryPage,
        val feedUrl: HttpUrl? = null,
        val fromFeed: Boolean = false,
    ) : WebStoryPreview

    data class Collected(
        override val metadata: WebStoryMetadata,
        val chapters: List<WebStoryCollectedChapter>,
        val series: WebStorySeries,
    ) : WebStoryPreview

    data class Serial(
        override val metadata: WebStoryMetadata,
        val chapters: List<WebStoryChapterRef>,
        val currentIndex: Int?,
        val currentPage: WebStoryPage?,
        val series: WebStorySeries? = null,
        val collectedPages: Map<String, WebStoryPage> = emptyMap(),
    ) : WebStoryPreview {
        val scopes: List<WebStoryScope>
            get() = if (currentIndex == null) {
                listOf(WebStoryScope.WHOLE_STORY)
            } else {
                listOf(WebStoryScope.THIS_CHAPTER, WebStoryScope.FROM_HERE, WebStoryScope.WHOLE_STORY)
            }

        val defaultScope: WebStoryScope
            get() = if (currentIndex == null) WebStoryScope.WHOLE_STORY else WebStoryScope.THIS_CHAPTER

        fun indices(scope: WebStoryScope): IntRange = when (scope) {
            WebStoryScope.THIS_CHAPTER -> checkNotNull(currentIndex).let { it..it }
            WebStoryScope.FROM_HERE -> checkNotNull(currentIndex)..chapters.lastIndex
            WebStoryScope.WHOLE_STORY -> chapters.indices
        }
    }

    data class Download(
        override val metadata: WebStoryMetadata,
        val file: File,
        val format: WebStoryFileFormat,
    ) : WebStoryPreview
}

class WebStoryCollectedChapter(
    val sourceId: String,
    val title: String,
    val page: WebStoryPage,
    val publishedAt: Long?,
)

data class WebStoryImportProgress(val completed: Int, val total: Int)

data class WebStoryImportResult(
    val file: File,
    val title: String,
    val chapters: Int,
    val follow: WebStoryFollowSeed? = null,
)

class WebStoryImportException(
    val reason: Reason,
    val chapterTitle: String? = null,
    cause: Throwable? = null,
) : Exception(reason.message, cause) {

    val displayMessage: String
        get() = chapterTitle?.let { "$it: ${reason.message}" } ?: reason.message

    fun forChapter(title: String) = WebStoryImportException(reason, title, cause ?: this)

    enum class Reason(val message: String) {
        INVALID_STORY("Choose a Still Reader v1 JSON backup containing one story."),
        INVALID_URL("Paste a complete address that starts with http:// or https://."),
        ACCESS_DENIED("The site refused access. Use Open in browser for pages that need sign-in or verification."),
        BROWSER_CHECK("The site asked for a browser check. Use Open in browser to continue."),
        NOT_FOUND("The page couldn't be found."),
        RATE_LIMITED("The site is limiting requests. Wait a little and try again."),
        SERVER_ERROR("The site returned an error."),
        OFF_ORIGIN("The site sent Enve to a different website, so the import stopped."),
        UNSUPPORTED("That link isn't a web page, plain text or a supported ebook file."),
        TOO_LARGE("The page or file is larger than Enve imports."),
        AO3_RESTRICTED("Only public AO3 works available without signing in or confirming age can be imported."),
        NO_CONTENT("No readable text was found."),
        NO_CHAPTERS("No chapters were found for this story."),
        INTERACTIVE_INDEX("Open this story in the browser to read its interactive chapter list."),
        INDEX_INCOMPLETE("The story's chapter list couldn't be read completely."),
        CHAPTER_NOT_IN_INDEX("That chapter isn't in the story's chapter list."),
        STORY_TOO_LARGE("The story is larger than Enve can import at once."),
        NETWORK("The page couldn't be reached. Check the connection and try again."),
        CHAPTER_MISMATCH("The site returned a different chapter than the one requested."),
        SOURCE_CHANGED("Earlier chapters were changed, reordered or removed at the source. Your saved copy is untouched."),
        PAGINATION("The story's pages were repeated, skipped or changed while reading. Nothing was imported."),
        STORY_INCOMPLETE("The site didn't return every chapter it lists. Nothing was imported."),
        FEED_UNREADABLE("The site's feed couldn't be read."),
        NOT_FOLLOWABLE("This book wasn't imported in a way Enve can update."),
    }
}

enum class WebStoryImageFormat(val extension: String, val mediaType: String) {
    JPEG("jpg", "image/jpeg"),
    PNG("png", "image/png"),
    WEBP("webp", "image/webp"),
    GIF("gif", "image/gif");

    companion object {
        const val HEADER_LENGTH = 12

        fun detect(header: ByteArray): WebStoryImageFormat? {
            fun at(offset: Int, vararg bytes: Int) =
                header.size >= offset + bytes.size && bytes.indices.all { header[offset + it] == bytes[it].toByte() }
            return when {
                at(0, 0xFF, 0xD8, 0xFF) -> JPEG
                at(0, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> PNG
                at(0, 0x52, 0x49, 0x46, 0x46) && at(8, 0x57, 0x45, 0x42, 0x50) -> WEBP
                at(0, 0x47, 0x49, 0x46, 0x38) -> GIF
                else -> null
            }
        }
    }
}

enum class WebStoryFileFormat(
    val extension: String,
    private val mediaTypes: Set<String>,
    private val magicOffset: Int,
    private val magic: ByteArray,
) {
    EPUB("epub", setOf("application/epub+zip"), 0, byteArrayOf(0x50, 0x4B, 0x03, 0x04)),
    PDF("pdf", setOf("application/pdf"), 0, "%PDF-".toByteArray(Charsets.US_ASCII)),
    AZW3("azw3", setOf("application/vnd.amazon.ebook", "application/x-mobi8-ebook"), 60, "BOOKMOBI".toByteArray(Charsets.US_ASCII)),
    CBZ("cbz", setOf("application/vnd.comicbook+zip", "application/x-cbz"), 0, byteArrayOf(0x50, 0x4B, 0x03, 0x04)),
    CBR("cbr", setOf("application/vnd.comicbook-rar", "application/x-cbr"), 0, byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1a, 0x07));

    val headerLength: Int get() = magicOffset + magic.size

    fun matches(header: ByteArray): Boolean =
        header.size >= headerLength && magic.indices.all { header[magicOffset + it] == magic[it] }

    companion object {
        private val genericMediaTypes = setOf("application/octet-stream", "binary/octet-stream", "application/zip", "application/x-zip-compressed")

        fun detect(mediaType: String?, url: HttpUrl): WebStoryFileFormat? {
            entries.firstOrNull { mediaType in it.mediaTypes }?.let { return it }
            if (mediaType != null && mediaType !in genericMediaTypes) return null
            val name = url.pathSegments.lastOrNull().orEmpty().lowercase()
            if (name.endsWith(".kepub")) return EPUB
            return entries.firstOrNull { name.endsWith(".${it.extension}") }
        }
    }
}
