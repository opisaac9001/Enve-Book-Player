package com.enve.app.widgets

import android.content.Context
import com.enve.app.readium.ReadAloudPlaybackState
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.engine.library.LibraryEditionLink
import com.enve.engine.playback.NowPlaying
import com.enve.engine.playback.PlaybackQueueItem
import com.enve.engine.playback.PlaybackTransport
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal const val MAX_SHELF_BOOKS = 12

@Serializable
internal data class WidgetBookEntry(
    val book: Book,
    val readerBook: Book? = null,
    val progress: Float = 0f,
    val remainingSeconds: Long? = null,
    val coverIdentity: String? = null,
    val artworkPath: String? = null,
)

@Serializable
internal data class WidgetLibrarySnapshot(
    val profileId: String? = null,
    val generation: Long = 0L,
    val eink: Boolean = false,
    val currentKey: String? = null,
    val shelf: List<String> = emptyList(),
    val nextUp: List<String> = emptyList(),
    val liveKey: String? = null,
    val isPlaying: Boolean = false,
    val readAlongSessionId: String? = null,
    val entries: Map<String, WidgetBookEntry> = emptyMap(),
) {
    fun isLive(key: String): Boolean = liveKey == key

    fun playsAudio(entry: WidgetBookEntry): Boolean = isLive(entry.book.uniqueKey) || entry.book.let {
        it.supportsListening() && !it.readAlongAvailable && it.mediaType != AppMediaType.EBOOK
    }

    fun showsPause(entry: WidgetBookEntry): Boolean = isLive(entry.book.uniqueKey) && isPlaying
}

internal data class WidgetLiveAudio(
    val key: String? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val readAlongSessionId: String? = null,
)

internal data class WidgetLibraryBuild(
    val snapshot: WidgetLibrarySnapshot,
    val coverUrls: Map<String, String>,
)

internal fun liveAudio(now: NowPlaying?, transport: PlaybackTransport, narration: ReadAloudPlaybackState): WidgetLiveAudio {
    if (narration.sessionId != null && narration.hasMediaItem && narration.bookKey != null) {
        return WidgetLiveAudio(narration.bookKey, narration.isPlaying, readAlongSessionId = narration.sessionId)
    }
    if (now == null || !transport.hasMedia || transport.bookId != now.bookId) return WidgetLiveAudio()
    return WidgetLiveAudio(now.bookKey, transport.isPlaying, transport.positionMs, transport.durationMs)
}

internal fun buildWidgetLibrary(
    demand: WidgetDemand,
    continuing: List<Book>,
    queue: List<PlaybackQueueItem>,
    links: List<LibraryEditionLink>,
    books: List<Book>,
    live: WidgetLiveAudio,
    lastOpened: String? = null,
): WidgetLibraryBuild {
    if (demand.isEmpty) return WidgetLibraryBuild(WidgetLibrarySnapshot(), emptyMap())
    val byKey = buildMap {
        books.forEach { put(it.uniqueKey, it) }
        queue.forEach { put(it.book.uniqueKey, it.book) }
        continuing.forEach { put(it.uniqueKey, it) }
    }
    val last = lastOpened?.takeIf { it in byKey }
    val current = if (demand.needsCurrent) {
        live.key?.takeIf { live.isPlaying && it in byKey }
            ?: last
            ?: selectWidgetBook(continuing, queue, links, books).book?.uniqueKey
            ?: live.key?.takeIf { it in byKey }
    } else null
    val shelf = if (demand.needsAutomaticShelf) {
        (listOfNotNull(current, last, live.key?.takeIf { it in byKey }) + automaticShelf(continuing, queue)).distinct().take(MAX_SHELF_BOOKS)
    } else emptyList()
    val keys = (listOfNotNull(current) + demand.pinnedKeys + shelf).distinct()
    val resolved = keys.mapNotNull(byKey::get)
    val entries = resolved.associate { book ->
        book.uniqueKey to WidgetBookEntry(
            book = book.widgetSafeCopy(),
            readerBook = readerBookFor(book, links, byKey)?.widgetSafeCopy(),
            progress = (entryProgress(book, live) * 100).toInt() / 100f,
            remainingSeconds = entryRemainingSeconds(book, live)?.let { it / 60 * 60 },
            coverIdentity = book.coverUrl?.let(::sha256),
        )
    }
    val snapshot = WidgetLibrarySnapshot(
        currentKey = current,
        shelf = shelf,
        nextUp = nextUpKeys(shelf, continuing, queue, listOfNotNull(current, last, live.key)),
        liveKey = live.key,
        isPlaying = live.isPlaying,
        readAlongSessionId = live.readAlongSessionId,
        entries = entries,
    )
    return WidgetLibraryBuild(snapshot, resolved.mapNotNull { book -> book.coverUrl?.let { book.uniqueKey to it } }.toMap())
}

internal fun automaticShelf(continuing: List<Book>, queue: List<PlaybackQueueItem>): List<String> =
    (continuing + queue.map { it.book }.filter { it.supportsListening() })
        .map { it.uniqueKey }
        .distinct()
        .take(MAX_SHELF_BOOKS)

internal fun nextUpKeys(
    shelf: List<String>,
    continuing: List<Book>,
    queue: List<PlaybackQueueItem>,
    active: List<String>,
): List<String> {
    val started = continuing.map { it.uniqueKey }.toSet() + active
    val queued = queue.map { it.book.uniqueKey }.toSet()
    return shelf.filter { it in queued && it !in started }
}

internal fun readerBookFor(book: Book, links: List<LibraryEditionLink>, byKey: Map<String, Book>): Book? =
    book.takeIf { it.supportsReading() } ?: links.firstOrNull { it.audiobookKey == book.uniqueKey }
        ?.let { byKey[it.ebookKey] }?.takeIf { it.supportsReading() }

private fun entryProgress(book: Book, live: WidgetLiveAudio): Float = when {
    book.mediaType == AppMediaType.EBOOK || book.readAlongAvailable -> book.epubProgress ?: book.readProgress
    live.key == book.uniqueKey && live.durationMs > 0 -> live.positionMs.toFloat() / live.durationMs
    else -> book.progress
}.coerceIn(0f, 1f)

private fun entryRemainingSeconds(book: Book, live: WidgetLiveAudio): Long? = when {
    book.mediaType == AppMediaType.EBOOK || book.readAlongAvailable || !book.supportsListening() -> null
    live.key == book.uniqueKey && live.readAlongSessionId == null && live.durationMs > 0 ->
        ((live.durationMs - live.positionMs) / 1_000L).coerceAtLeast(0L)
    book.duration <= 0L -> null
    book.currentTime > 0L || book.readProgress > 0f -> book.remainingTime
    else -> book.duration
}

internal fun formatRemaining(seconds: Long): String =
    if (seconds < 60L) "<1m left" else "${Book.formatDuration(seconds)} left"

internal fun Book.widgetSafeCopy() = copy(
    coverUrl = null, chapters = emptyList(), audioTracks = emptyList(),
    podcastEnclosureUrl = null, opdsAcquisitionUrl = null, opdsProgressionUrl = null,
)

internal fun sha256(value: String): String =
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

internal object WidgetLibraryStore {
    const val PREFS = "enve_widget_library"
    private const val SNAPSHOT = "snapshot"
    private val json = Json { ignoreUnknownKeys = true }

    fun save(context: Context, snapshot: WidgetLibrarySnapshot) {
        if (snapshot.profileId != null && !widgetProfileIsActive(context, snapshot.profileId, snapshot.generation, strict = true)) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(SNAPSHOT, json.encodeToString(WidgetLibrarySnapshot.serializer(), snapshot))
            .apply()
    }

    fun load(context: Context): WidgetLibrarySnapshot {
        val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(SNAPSHOT, null)
            ?.let { runCatching { json.decodeFromString(WidgetLibrarySnapshot.serializer(), it) }.getOrNull() }
            ?: return WidgetLibrarySnapshot()
        return stored.takeIf { widgetProfileIsActive(context, it.profileId, it.generation, strict = false) }
            ?: WidgetLibrarySnapshot()
    }
}

internal fun Context.widgetProfiles() = dagger.hilt.android.EntryPointAccessors.fromApplication(
    applicationContext, com.enve.app.profiles.ProfileActivityBinding.DeviceEntryPoint::class.java,
).profiles()

internal fun widgetProfileIsActive(context: Context, profileId: String?, generation: Long, strict: Boolean): Boolean {
    val coordinator = context.widgetProfiles()
    val state = coordinator.state.value
    if (!strict && !state.enabled && !state.locked && !state.switching && profileId == com.enve.core.data.local.DEFAULT_ADULT_PROFILE_ID) return true
    return !state.locked && !state.switching &&
        coordinator.activeRuntime.value?.let { it.profileId == profileId && it.generation == generation } == true
}
