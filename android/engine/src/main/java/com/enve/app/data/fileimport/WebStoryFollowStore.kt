package com.enve.app.data.fileimport

import com.enve.core.data.local.ProfileStorageLocations
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

@Serializable
enum class WebStoryFollowKind { ROYAL_ROAD, FORUM, FEED, AO3 }

@Serializable
data class WebStoryFeedPost(
    val key: String,
    val title: String,
    val link: String,
    val publishedAt: Long? = null,
)

@Serializable
data class WebStoryFollow(
    val bookId: String,
    val kind: WebStoryFollowKind,
    val title: String,
    val sourceUrl: String,
    val feedUrl: String? = null,
    val autoCheck: Boolean = true,
    val chapterCount: Int = 0,
    val newChapters: Int = 0,
    val etag: String? = null,
    val checkedAt: Long? = null,
    val nextAt: Long? = null,
    val updatedAt: Long? = null,
    val failures: Int = 0,
    val error: String? = null,
    val lastPublishedAt: Long? = null,
    val gapMs: Long? = null,
    val locked: Boolean = false,
    val filter: String = "",
    val seenPosts: List<String> = emptyList(),
    val pendingPosts: List<WebStoryFeedPost> = emptyList(),
    val unreadHrefs: List<String> = emptyList(),
    val revisionSummary: String? = null,
    val revisedAt: Long? = null,
    val ao3StandaloneId: String? = null,
)

class WebStoryFollowStore private constructor(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()
    private val _follows = MutableStateFlow<List<WebStoryFollow>>(emptyList())
    private var loaded = false

    val follows: StateFlow<List<WebStoryFollow>> = _follows.asStateFlow()
    val checkLock = Mutex()

    suspend fun all(): List<WebStoryFollow> = mutate { it }

    suspend fun get(bookId: String): WebStoryFollow? = all().firstOrNull { it.bookId == bookId }

    suspend fun put(follow: WebStoryFollow) {
        val clean = requireNotNull(follow.sanitized()) { "The followed story is invalid." }
        mutate { current ->
            val others = current.filterNot { it.bookId == clean.bookId }
            check(others.size < MAX_FOLLOWS) { "Enve follows up to $MAX_FOLLOWS stories." }
            others + clean
        }
    }

    suspend fun update(bookId: String, transform: (WebStoryFollow) -> WebStoryFollow): WebStoryFollow? {
        var result: WebStoryFollow? = null
        mutate { current ->
            current.map { follow ->
                if (follow.bookId != bookId) return@map follow
                val next = requireNotNull(transform(follow).sanitized()?.takeIf { it.bookId == bookId })
                next.also { result = it }
            }
        }
        return result
    }

    suspend fun remove(bookId: String) {
        mutate { current -> current.filterNot { it.bookId == bookId } }
    }

    suspend fun markSeen(bookId: String) {
        update(bookId) { it.copy(newChapters = 0, unreadHrefs = emptyList()) }
    }

    suspend fun markChapterRead(bookId: String, href: String) {
        update(bookId) { follow ->
            if (href !in follow.unreadHrefs) return@update follow
            val unread = follow.unreadHrefs - href
            follow.copy(unreadHrefs = unread, newChapters = unread.size)
        }
    }

    private suspend fun mutate(change: (List<WebStoryFollow>) -> List<WebStoryFollow>): List<WebStoryFollow> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                if (!loaded) {
                    _follows.value = read()
                    loaded = true
                }
                val before = _follows.value
                val after = change(before)
                if (after != before) {
                    write(after)
                    _follows.value = after
                }
                after
            }
        }

    private fun read(): List<WebStoryFollow> {
        if (!file.isFile) return emptyList()
        if (file.length() > MAX_FILE_BYTES) return emptyList()
        return try {
            json.decodeFromString(FollowFile.serializer(), file.readText()).follows
                .mapNotNull { it.sanitized() }
                .distinctBy { it.bookId }
                .take(MAX_FOLLOWS)
        } catch (_: SerializationException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        } catch (_: IOException) {
            emptyList()
        }
    }

    private fun write(follows: List<WebStoryFollow>) {
        val directory = checkNotNull(file.parentFile)
        check(directory.isDirectory || directory.mkdirs())
        val staged = File(directory, "${file.name}.tmp")
        val bytes = json.encodeToString(FollowFile.serializer(), FollowFile(follows = follows)).toByteArray(Charsets.UTF_8)
        check(bytes.size <= MAX_FILE_BYTES) { "Clear pending feed posts or unfollow a story to make room." }
        FileOutputStream(staged).use { output ->
            output.write(bytes)
            output.fd.sync()
        }
        Files.move(staged.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    @Serializable
    private data class FollowFile(val version: Int = 1, val follows: List<WebStoryFollow>)

    companion object {
        const val MAX_FOLLOWS = 500
        const val MAX_SEEN_POSTS = 300
        const val MAX_PENDING_POSTS = 30
        const val MAX_UNREAD = 2_000
        private val CHAPTER_HREF = Regex("[A-Za-z0-9._-]{1,128}")
        private const val MAX_FILE_BYTES = 4L * 1_024L * 1_024L
        private const val MAX_URL_LENGTH = 2_048
        private val SAFE_ID = Regex("[A-Za-z0-9_-]{1,255}")
        private val POST_KEY = Regex("[a-z0-9]{1,32}")
        private val stores = ConcurrentHashMap<String, WebStoryFollowStore>()

        fun of(locations: ProfileStorageLocations): WebStoryFollowStore =
            at(File(locations.filesDirectory, "web-story-follows/follows.json"))

        fun at(file: File): WebStoryFollowStore = stores.getOrPut(file.absoluteFile.path) { WebStoryFollowStore(file.absoluteFile) }

        fun webAddress(value: String?): String? {
            if (value == null || value.length > MAX_URL_LENGTH) return null
            val url = value.toHttpUrlOrNull() ?: return null
            if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
            return url.toString()
        }

        private fun WebStoryFollow.sanitized(): WebStoryFollow? {
            if (!SAFE_ID.matches(bookId)) return null
            val source = webAddress(sourceUrl) ?: return null
            val feed = feedUrl?.let { webAddress(it) ?: return null }
            if (kind == WebStoryFollowKind.FEED && feed == null) return null
            val unread = unreadHrefs.filter(CHAPTER_HREF::matches).distinct().takeLast(MAX_UNREAD)
            return copy(
                title = title.replace(Regex("\\s+"), " ").trim().take(300).ifEmpty { return null },
                sourceUrl = source,
                feedUrl = feed,
                chapterCount = chapterCount.coerceIn(0, 100_000),
                newChapters = if (unread.isEmpty()) newChapters.coerceIn(0, 100_000) else unread.size,
                unreadHrefs = unread,
                revisionSummary = revisionSummary?.trim()?.take(1_000)?.ifEmpty { null },
                etag = etag?.take(256)?.takeIf { it.none(Char::isISOControl) },
                failures = failures.coerceIn(0, 1_000),
                error = error?.take(300),
                gapMs = gapMs?.takeIf { it > 0 },
                filter = filter.trim().take(100),
                seenPosts = seenPosts.filter(POST_KEY::matches).distinct().take(MAX_SEEN_POSTS),
                pendingPosts = pendingPosts.mapNotNull { post ->
                    val link = webAddress(post.link) ?: return@mapNotNull null
                    val heading = post.title.replace(Regex("\\s+"), " ").trim().take(250)
                    if (!POST_KEY.matches(post.key) || heading.isEmpty()) null else post.copy(title = heading, link = link)
                }.distinctBy { it.key }.take(MAX_PENDING_POSTS),
            )
        }
    }
}
