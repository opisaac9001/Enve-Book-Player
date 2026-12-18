package com.enve.app.webimport

import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import com.enve.app.data.offline.offlineDownloadKey
import com.enve.app.data.reader.EpubBridgeCheckpointEntity
import com.enve.app.data.reader.ReaderPlace
import com.enve.app.profiles.ProfileRuntimeComponent
import com.enve.app.readium.pronunciation.PronunciationDictionary
import com.enve.app.readium.pronunciation.PronunciationException
import com.enve.app.readium.pronunciation.PronunciationRule
import com.enve.app.readium.pronunciation.PronunciationScope
import com.enve.core.data.local.CachedBook
import com.enve.core.data.model.AnnotationKind
import com.enve.core.data.model.AnnotationMedia
import com.enve.core.data.model.AnnotationStyle
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ReaderAnnotation
import com.enve.core.reader.EpubBridgeCheckpointCodec
import com.enve.core.reader.ReaderCheckpointIdentity
import java.net.URLDecoder
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

internal class StoryTransferException(message: String) : Exception(message)

internal const val PROGRESS_MARK = "progress"
private const val XHTML = "application/xhtml+xml"
private val markKinds = mapOf(
    "bookmark" to AnnotationKind.BOOKMARK,
    "highlight" to AnnotationKind.HIGHLIGHT,
    "note" to AnnotationKind.NOTE,
)
private val locatorParser = Json { ignoreUnknownKeys = true }

internal class StoryReaderTransfer(private val component: ProfileRuntimeComponent) {
    private val database get() = component.database()

    suspend fun recentPlaces(bookID: String, paths: Map<String, String>): List<StoryMark> {
        val sections = StorySectionPaths(paths)
        return component.readerPlacesStore().places(offlineDownloadKey(BookSource.LOCAL, null, bookID)).map { place ->
            val position = storyPosition(place.locatorJson)
                ?: throw StoryTransferException("A recent place could not be located in this book.")
            val chapter = sections.section(position.href)
            StoryMark(
                StoryArchiveCodec.stableID("recent:" + place.savedAt + ":" + chapter), "recent", chapter,
                position.fraction, position.percent ?: place.progression, position.quote, position.before,
                position.after, "", place.label, "", place.savedAt,
            )
        }
    }

    suspend fun marks(bookID: String, paths: Map<String, String>): List<StoryMark> {
        val sections = StorySectionPaths(paths)
        return database.withTransaction {
            val cached = database.bookCacheDao().getByIdAndConnection(bookID, null)
            val progress = latestProgress(bookID, cached)?.let { (position, modified) ->
                StoryMark(
                    id = PROGRESS_MARK,
                    kind = PROGRESS_MARK,
                    chapter = sections.section(position.href),
                    fraction = position.fraction,
                    percent = position.percent ?: cached?.epubProgress?.toDouble()?.coerceIn(0.0, 1.0) ?: 0.0,
                    quote = position.quote,
                    before = position.before,
                    after = position.after,
                    note = "",
                    title = "",
                    color = "",
                    modified = modified,
                )
            }
            val annotations = database.annotationDao().getByBook(bookID, null)
                .sortedBy(ReaderAnnotation::createdAt)
                .map { it.storyMark(sections) }
            listOfNotNull(progress) + annotations
        }
    }

    suspend fun apply(marks: List<StoryMark>, bookID: String, paths: Map<String, String>, recentPlaces: List<StoryMark> = emptyList()) {
        val sections = StorySectionPaths(paths)
        val history = recentPlaces.map { mark ->
            ReaderPlace(storyLocator(sections.href(mark.chapter), mark), mark.percent, mark.title, mark.modified)
        }
        val validated = marks.map { mark ->
            if (mark.kind != PROGRESS_MARK && mark.kind !in markKinds) {
                throw StoryTransferException("This story has a reading mark Enve doesn't recognize.")
            }
            if (!mark.fraction.isFinite() || !mark.percent.isFinite() || mark.modified < 0) {
                throw StoryTransferException("This story has a reading mark with an invalid position.")
            }
            sections.href(mark.chapter)
            if (mark.kind == PROGRESS_MARK) return@map mark
            val id = canonicalUuid(mark.id)
                ?: throw StoryTransferException("This story has a reading mark with an invalid ID.")
            mark.copy(id = id)
        }
        val now = System.currentTimeMillis()
        database.withTransaction {
            val dao = database.annotationDao()
            val current = dao.getByBook(bookID, null).associateBy { portableId(it.id) }
            validated.lastOrNull { it.kind == PROGRESS_MARK }?.let { applyProgress(it, bookID, sections, now) }
            validated.filter { it.kind != PROGRESS_MARK }.forEach { mark ->
                val existing = current[mark.id] ?: dao.getById(mark.id)
                if (existing != null && existing.bookId != bookID) {
                    throw StoryTransferException("A reading mark in this story already belongs to another book.")
                }
                val merged = mergedAnnotation(mark, bookID, sections.href(mark.chapter), existing, now) ?: return@forEach
                dao.upsert(merged)
            }
        }
        if (history.isNotEmpty()) {
            component.readerPlacesStore().save(offlineDownloadKey(BookSource.LOCAL, null, bookID), history)
        }
    }

    suspend fun deletedAt(ids: Collection<String>): Map<String, Long> {
        val dao = database.annotationDao()
        return ids.mapNotNull { id -> dao.getById(id)?.deletedAt?.let { id to it } }.toMap()
    }

    suspend fun remove(bookID: String, deletions: Map<String, Long>): Map<String, String> = database.withTransaction {
        val dao = database.annotationDao()
        val now = System.currentTimeMillis()
        dao.getByBook(bookID, null)
            .filter { annotation -> deletions[portableId(annotation.id)]?.let { annotation.updatedAt <= it } == true }
            .onEach { dao.softDelete(it.id, maxOf(now, it.updatedAt + 1)) }
            .associate { portableId(it.id) to it.id }
    }

    suspend fun restore(bookID: String, annotationID: String): Boolean = database.withTransaction {
        val dao = database.annotationDao()
        val annotation = (dao.getById(annotationID) ?: return@withTransaction false).takeIf { it.bookId == bookID && it.deletedAt != null }
            ?: return@withTransaction false
        dao.restore(annotation.id, maxOf(System.currentTimeMillis(), checkNotNull(annotation.deletedAt) + 1))
        true
    }

    suspend fun rules(bookID: String?): List<StoryRule> {
        val dictionary = component.pronunciationStore().dictionary.first()
        if (bookID == null) return dictionary.shared.map { it.storyRule(enabled = true) }
        val book = dictionary.book(pronunciationKey(bookID))
        return book.rules.map { it.storyRule(enabled = book.enabled && it.id !in book.disabled) }
    }

    suspend fun saveRules(rules: List<StoryRule>, bookID: String?) {
        val key = bookID?.let(::pronunciationKey).orEmpty()
        val scope = if (bookID == null) PronunciationScope.SHARED else PronunciationScope.BOOK
        try {
            component.pronunciationStore().edit { start ->
                rules.fold(start) { dictionary, rule -> dictionary.merged(rule, key, scope, bookID != null) }
            }
        } catch (error: PronunciationException) {
            throw StoryTransferException(error.message ?: "Enve couldn't save this story's pronunciations.")
        }
    }

    private suspend fun latestProgress(bookID: String, cached: CachedBook?): Pair<StoryPosition, Long>? {
        val checkpoints = checkpointRows(bookID).mapNotNull { row ->
            val locator = EpubBridgeCheckpointCodec.decode(row.checkpointJson)
                ?.let(EpubBridgeCheckpointCodec::toReadiumLocatorJson)
            storyPosition(locator)?.let { it to row.observedAt }
        }
        val cachedPosition = cached?.let { book ->
            book.epubLocator
                ?.let { raw -> EpubBridgeCheckpointCodec.decode(raw)?.let(EpubBridgeCheckpointCodec::toReadiumLocatorJson) ?: raw }
                ?.let(::storyPosition)
                ?.let { it to book.lastReadTime }
        }
        return (checkpoints + listOfNotNull(cachedPosition)).maxByOrNull { it.second }
    }

    private suspend fun applyProgress(mark: StoryMark, bookID: String, sections: StorySectionPaths, now: Long) {
        val locator = storyLocator(sections.href(mark.chapter), mark)
        val observedAt = mark.modified.takeIf { it > 0 } ?: now
        val checkpoints = database.epubBridgeCheckpointDao()
        checkpointRows(bookID).forEach { row ->
            val checkpoint = EpubBridgeCheckpointCodec.fromReadiumLocator(
                locatorJson = locator,
                publicationSha256 = row.publicationSha256,
                providerFileId = row.providerFileId,
                writerEpoch = row.writerEpoch,
                revision = row.revision + 1,
                observedAt = observedAt,
            ) ?: return@forEach
            checkpoints.upsert(
                EpubBridgeCheckpointEntity(
                    bookKey = row.bookKey,
                    publicationSha256 = checkpoint.publicationSha256,
                    providerFileId = checkpoint.providerFileId,
                    schemaVersion = checkpoint.schemaVersion,
                    revision = checkpoint.revision,
                    writerEpoch = checkpoint.writerEpoch,
                    observedAt = checkpoint.observedAt,
                    checkpointJson = EpubBridgeCheckpointCodec.encode(checkpoint),
                ),
            )
        }
        database.bookCacheDao().updateUnifiedProgress(
            bookId = bookID,
            connectionId = null,
            progress = mark.percent.toFloat(),
            currentTimeSec = -1L,
            locatorJson = locator,
            nowMs = observedAt,
        )
    }

    private suspend fun checkpointRows(bookID: String): List<EpubBridgeCheckpointEntity> {
        val prefix = ReaderCheckpointIdentity.key(BookSource.LOCAL, null, bookID, null, "").removeSuffix("0:|")
        val keys = database.query(
            SimpleSQLiteQuery("SELECT bookKey FROM epub_bridge_checkpoints WHERE bookKey LIKE ?", arrayOf("v1|${BookSource.LOCAL.name}|%")),
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
        val dao = database.epubBridgeCheckpointDao()
        return keys.filter { it.startsWith(prefix) }.mapNotNull { dao.get(it) }
    }
}

internal class StorySectionPaths(paths: Map<String, String>) {
    private val sections = paths.entries.associate { (href, id) -> normalizedHref(href) to id }
    private val hrefs = paths.entries.associate { (href, id) -> id to href }

    fun section(href: String): String = sections[normalizedHref(href)]
        ?: throw StoryTransferException("A reading mark points to a chapter that isn't in this story.")

    fun href(section: String): String = hrefs[section]
        ?: throw StoryTransferException("A reading mark points to a chapter that isn't in this story.")
}

internal data class StoryPosition(
    val href: String,
    val fraction: Double,
    val percent: Double?,
    val quote: String,
    val before: String,
    val after: String,
)

internal fun storyPosition(locatorJson: String?): StoryPosition? {
    val root = locatorJson
        ?.let { runCatching { locatorParser.parseToJsonElement(it).jsonObject }.getOrNull() }
        ?: return null
    val href = root.text("href")?.takeIf { it.isNotBlank() } ?: return null
    val locations = root["locations"] as? JsonObject
    val text = root["text"] as? JsonObject
    return StoryPosition(
        href = href,
        fraction = locations.number("progression") ?: 0.0,
        percent = locations.number("totalProgression"),
        quote = text?.text("highlight").orEmpty(),
        before = text?.text("before").orEmpty(),
        after = text?.text("after").orEmpty(),
    )
}

internal fun storyLocator(href: String, mark: StoryMark): String = buildJsonObject {
    put("href", href)
    put("type", XHTML)
    putJsonObject("locations") {
        put("progression", mark.fraction.coerceIn(0.0, 1.0))
        put("totalProgression", mark.percent.coerceIn(0.0, 1.0))
    }
    if (mark.quote.isNotEmpty() || mark.before.isNotEmpty() || mark.after.isNotEmpty()) {
        putJsonObject("text") {
            if (mark.before.isNotEmpty()) put("before", mark.before)
            if (mark.quote.isNotEmpty()) put("highlight", mark.quote)
            if (mark.after.isNotEmpty()) put("after", mark.after)
        }
    }
}.toString()

internal fun ReaderAnnotation.storyMark(sections: StorySectionPaths): StoryMark {
    val position = annotationPosition()
        ?: throw StoryTransferException("A saved highlight or bookmark has no location Enve can export.")
    val kind = AnnotationKind.parse(kind)
    return StoryMark(
        id = portableId(id),
        kind = markKinds.entries.first { it.value == kind }.key,
        chapter = sections.section(position.href),
        fraction = position.fraction.coerceIn(0.0, 1.0),
        percent = (position.percent ?: 0.0).coerceIn(0.0, 1.0),
        quote = if (kind == AnnotationKind.BOOKMARK) position.quote else selectedText.ifEmpty { position.quote },
        before = position.before,
        after = position.after,
        note = note,
        title = chapterId.orEmpty(),
        color = colorHex,
        modified = updatedAt,
    )
}

internal fun mergedAnnotation(
    mark: StoryMark,
    bookID: String,
    href: String,
    existing: ReaderAnnotation?,
    now: Long,
): ReaderAnnotation? {
    val modified = mark.modified.takeIf { it > 0 } ?: now
    if (existing != null) {
        val deletedAt = existing.deletedAt
        if (deletedAt != null && modified <= deletedAt) return null
        if (existing.updatedAt > modified) return null
    }
    val kind = markKinds.getValue(mark.kind)
    val previous = existing?.annotationPosition()
    val sameAnchor = previous != null &&
        normalizedHref(previous.href) == normalizedHref(href) &&
        previous.quote == mark.quote && previous.before == mark.before && previous.after == mark.after &&
        kotlin.math.abs(previous.fraction - mark.fraction) < 0.0005
    val base = existing ?: ReaderAnnotation(id = mark.id, bookId = bookID, createdAt = modified, updatedAt = modified)
    val locator = when {
        !sameAnchor -> storyLocator(href, mark)
        previous.percent == mark.percent -> base.locatorJson
        base.locatorJson?.let(EpubBridgeCheckpointCodec::decode) != null -> storyLocator(href, mark)
        else -> {
            val original = locatorParser.parseToJsonElement(checkNotNull(base.locatorJson)).jsonObject
            val locations = (original["locations"] as? JsonObject).orEmpty() + ("totalProgression" to JsonPrimitive(mark.percent))
            JsonObject(original + ("locations" to JsonObject(locations))).toString()
        }
    }
    val merged = base.copy(
        kind = kind.name,
        media = AnnotationMedia.EPUB.name,
        style = when {
            kind != AnnotationKind.HIGHLIGHT -> AnnotationStyle.NONE.name
            base.style == AnnotationStyle.NONE.name -> AnnotationStyle.HIGHLIGHT.name
            else -> base.style
        },
        colorHex = mark.color.ifBlank { base.colorHex },
        locatorJson = locator,
        chapterId = mark.title.ifBlank { null } ?: base.chapterId,
        cfi = base.cfi.takeIf { sameAnchor },
        cssSelector = base.cssSelector.takeIf { sameAnchor },
        textQuoteExact = mark.quote.ifEmpty { null },
        textQuotePrefix = mark.before.ifEmpty { null },
        textQuoteSuffix = mark.after.ifEmpty { null },
        progression = mark.fraction.coerceIn(0.0, 1.0),
        totalProgression = mark.percent.coerceIn(0.0, 1.0),
        selectedText = if (kind == AnnotationKind.BOOKMARK) mark.title.ifBlank { base.selectedText } else mark.quote,
        note = mark.note,
        updatedAt = modified,
        deletedAt = null,
    )
    if (merged == existing) return null
    return merged.copy(syncDirty = true)
}

private fun ReaderAnnotation.annotationPosition(): StoryPosition? {
    val locator = locatorJson?.let { raw ->
        EpubBridgeCheckpointCodec.decode(raw)?.let(EpubBridgeCheckpointCodec::toReadiumLocatorJson) ?: raw
    }
    val position = storyPosition(locator) ?: return null
    return position.copy(
        fraction = progression ?: position.fraction,
        percent = totalProgression ?: position.percent,
        quote = textQuoteExact ?: position.quote,
        before = textQuotePrefix ?: position.before,
        after = textQuoteSuffix ?: position.after,
    )
}

private fun PronunciationRule.storyRule(enabled: Boolean) = StoryRule(
    id = portableId(id),
    from = written,
    to = spoken,
    matchCase = matchCase,
    enabled = enabled,
)

private fun PronunciationDictionary.merged(
    rule: StoryRule,
    key: String,
    scope: PronunciationScope,
    perBook: Boolean,
): PronunciationDictionary {
    val id = canonicalUuid(rule.id) ?: throw PronunciationException("A pronunciation rule in this story has an invalid ID.")
    val incoming = PronunciationRule(id = id, written = rule.from.trim(), spoken = rule.to.trim(), matchCase = rule.matchCase)
    val replaced = rules(key, scope).filter { other ->
        other.id != id && (
            portableId(other.id) == id ||
                other.written == incoming.written ||
                (!incoming.matchCase && !other.matchCase && other.written.equals(incoming.written, ignoreCase = true))
            )
    }
    val saved = replaced
        .fold(this) { dictionary, other -> dictionary.deleteRule(key, scope, other.id) }
        .saveRule(key, scope, incoming)
    return if (perBook) saved.setRuleEnabled(key, id, rule.enabled) else saved
}

private fun pronunciationKey(bookID: String): String = offlineDownloadKey(BookSource.LOCAL, null, bookID)

internal fun canonicalUuid(value: String): String? =
    runCatching { UUID.fromString(value).toString() }.getOrNull()?.takeIf { it.equals(value, ignoreCase = true) }

internal fun portableId(value: String): String =
    canonicalUuid(value) ?: StoryArchiveCodec.stableID("enve.story-mark:$value")

internal fun normalizedHref(href: String): String {
    val path = href.substringBefore('#').substringBefore('?').trimStart('/')
    return try {
        URLDecoder.decode(path.replace("+", "%2B"), "UTF-8")
    } catch (_: IllegalArgumentException) {
        path
    }
}

private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

private fun JsonObject?.number(name: String): Double? =
    (this?.get(name) as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)
