package com.enve.app.webimport

import com.enve.app.data.fileimport.WebStoryFollowKind
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest
import java.time.Instant
import java.time.format.DateTimeParseException

internal object StoryArchiveCodec {
    const val LIMIT = 96 * 1024 * 1024
    const val INVALID = "Choose an intact Enve story library or Still Reader v1 backup."
    private const val OVERSIZED = "This library exceeds the 96 MB transfer limit."
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    fun stableID(seed: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(seed.toByteArray())
        bytes[6] = ((bytes[6].toInt() and 15) or 80).toByte()
        bytes[8] = ((bytes[8].toInt() and 63) or 128).toByte()
        return buildString {
            repeat(16) {
                if (it == 4 || it == 6 || it == 8 || it == 10) append('-')
                append((bytes[it].toInt() and 255).toString(16).padStart(2, '0'))
            }
        }
    }

    fun decode(data: ByteArray): StoryArchive {
        require(data.size <= LIMIT) { OVERSIZED }
        val text = data.decodeToString().removePrefix("\uFEFF")
        try {
            val header = json.decodeFromString<Header>(text)
            require(header.version == 1 || (header.format == null && header.version == null)) { INVALID }
            return when (header.format) {
                "enve-stories" -> json.decodeFromString<StoryArchive>(text)
                "still-reader-backup" -> json.decodeFromString<StillLibrary>(text).archive()
                null -> {
                    require(header.kind == "story") { INVALID }
                    val root = json.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject
                    val single = if ("id" in root) root else kotlinx.serialization.json.JsonObject(
                        root + ("id" to kotlinx.serialization.json.JsonPrimitive(stableID(text)))
                    )
                    StillLibrary(listOf(json.decodeFromString<Item>(single.toString()))).archive()
                }
                else -> throw IllegalArgumentException(INVALID)
            }.also(::validate)
        } catch (e: SerializationException) {
            throw IllegalArgumentException(INVALID, e)
        }
    }

    fun encode(archive: StoryArchive): ByteArray {
        validate(archive)
        return json.encodeToString(archive).toByteArray().also { require(it.size <= LIMIT) { OVERSIZED } }
    }

    fun validUrl(value: String) = value.toHttpUrlOrNull()?.let { it.username.isEmpty() && it.password.isEmpty() } == true

    private val uuid = Regex("[a-fA-F0-9]{8}-(?:[a-fA-F0-9]{4}-){3}[a-fA-F0-9]{12}")

    fun validate(archive: StoryArchive) {
        fun validRules(rules: List<StoryRule>) = rules.distinctBy { it.id }.size == rules.size &&
            rules.all { uuid.matches(it.id) && it.from.isNotEmpty() && it.to.isNotEmpty() }
        require(archive.format == "enve-stories" && archive.version == 1 && archive.books.size <= 2000 &&
            archive.books.distinctBy { it.id }.size == archive.books.size && validRules(archive.rules) &&
            archive.books.mapTo(hashSetOf()) { it.id }.containsAll(archive.shelf.keys) &&
            archive.shelf.values.all { it.modified in 0..253402300799999L } &&
            archive.deletions.size <= StorySyncDeletions.LIMIT &&
            archive.deletions.distinctBy { it.book to it.mark }.size == archive.deletions.size &&
            archive.deletions.all { it.book.isNotEmpty() && uuid.matches(it.mark) && it.modified in 0..253402300799999L }) { INVALID }
        for (book in archive.books) {
            val ids = book.chapters.mapTo(hashSetOf()) { it.id }
            require(book.chapters.sumOf { it.annotations.orEmpty().size.toLong() } <= 30_000 &&
                book.chapters.all { section ->
                    val ranges = section.annotations.orEmpty()
                    ranges.isEmpty() || StoryVisuals.validated(section.text, ranges.asSequence()) == ranges.sortedWith(StoryVisuals.rangeOrder)
                }) { INVALID }
            require(book.recentPlaces.size <= 8 && book.recentPlaces.distinctBy { it.id }.size == book.recentPlaces.size &&
                book.recentPlaces.all {
                    it.kind == "recent" && uuid.matches(it.id) && it.modified in 1..253402300799999L &&
                        it.chapter in ids && it.fraction in 0.0..1.0 && it.percent in 0.0..1.0
                }) { INVALID }
            require(book.modified in 0..253402300799999L && book.id.isNotEmpty() && book.title.isNotEmpty() && ids.size in 1..10000 && "" !in ids &&
                ids.size == book.chapters.size && book.chapters.all { it.title.isNotEmpty() && '\u0000' !in it.text } &&
                book.marks.distinctBy { it.id }.size == book.marks.size && validRules(book.rules) &&
                book.marks.all {
                    it.modified in 0..253402300799999L && it.chapter in ids && it.fraction in 0.0..1.0 && it.percent in 0.0..1.0 &&
                        if (it.kind == "progress") it.id == "progress"
                        else it.kind in setOf("bookmark", "highlight", "note") && uuid.matches(it.id)
                }) { INVALID }
            book.follow?.let {
                require(ids.containsAll(it.unread) && it.kind in setOf("royalRoad", "forum", "feed", "ao3") &&
                    validUrl(it.url) && (it.feed == null || validUrl(it.feed))) { INVALID }
            }
        }
    }

    @Serializable
    private class Header(val format: String? = null, val version: Int? = null, val kind: String? = null)

    @Serializable
    private class Rule(val id: String, val from: String, val to: String, val caseSensitive: Boolean = true) {
        fun converted(scope: String, prefs: Preferences? = null) = StoryRule(
            stableID("rule:$scope:$id"), from, to, caseSensitive,
            prefs?.enabled != false && id !in prefs?.disabled.orEmpty(),
        )
    }

    @Serializable
    private class Preferences(val enabled: Boolean = true, val disabled: List<String> = emptyList(), val rules: List<Rule> = emptyList())

    @Serializable
    private class DictionarySettings(val shared: List<Rule> = emptyList(), val stories: Map<String, Preferences> = emptyMap())

    @Serializable
    private class Settings(val pronunciations: DictionarySettings? = null)

    @Serializable
    private class Heading(val start: Int, val title: String)

    @Serializable
    private class Bookmark(val index: Int, val note: String = "")

    @Serializable
    private class Item(
        val id: String, val title: String, val text: String, val author: String = "",
        val source: String? = null, val updatedAt: String? = null, val coverImage: String? = null,
        val position: Int = 0, val chapters: List<Heading> = emptyList(), val bookmarks: List<Bookmark> = emptyList(),
        val annotations: kotlinx.serialization.json.JsonElement? = null,
    ) {
        fun book(dictionary: DictionarySettings?): PortableStory {
            require(text.isNotEmpty() && id.isNotEmpty()) { INVALID }
            fun valid(index: Int) = index in 0..text.length && (index == text.length || !text[index].isLowSurrogate())
            val headings = if (chapters.firstOrNull()?.start == 0) chapters else listOf(Heading(0, title)) + chapters
            require(headings.size <= 10_000 && headings.all { valid(it.start) } &&
                headings.zipWithNext().all { (a, b) -> a.start < b.start }) { INVALID }
            val visuals = StoryVisuals.chapters(headings.map { it.start }, text.length, StoryVisuals.read(text, annotations))
            val sections = headings.mapIndexed { i, h ->
                val end = headings.getOrNull(i + 1)?.start ?: text.length
                require(valid(h.start) && valid(end) && end > h.start) { INVALID }
                StorySection("c" + (i + 1), h.title, text.substring(h.start, end), null, false, visuals[i].ifEmpty { null })
            }
            val time = try {
                updatedAt?.let { Instant.parse(it).toEpochMilli() } ?: 0L
            } catch (_: DateTimeParseException) {
                0L
            }
            fun mark(index: Int, key: String, note: String): StoryMark {
                require(valid(index)) { INVALID }
                val i = headings.indexOfLast { it.start <= index }
                val section = sections[i]
                val local = section.text
                val offset = index - headings[i].start
                var start = if (offset == local.length) (offset - 56).coerceAtLeast(0) else offset
                var end = (offset + 56).coerceAtMost(local.length)
                if (!valid(headings[i].start + start)) start++
                if (!valid(headings[i].start + end)) end--
                return StoryMark(
                    key, if (key == "progress") "progress" else "bookmark", section.id,
                    offset.toDouble() / local.length, index.toDouble() / text.length,
                    local.substring(start, end), local.take(start).takeLast(48).dropWhile(Char::isLowSurrogate),
                    local.drop(end).take(48).dropLastWhile(Char::isHighSurrogate), note, section.title, "", time,
                )
            }
            val marks = bookmarks.mapIndexed { i, b -> mark(b.index, stableID("bookmark:$id:$i:" + b.index), b.note) }.toMutableList()
            if (position != 0) marks += mark(position, "progress", "")
            val prefs = dictionary?.stories?.get(id)
            val rules = prefs?.rules.orEmpty().map { it.converted(id, prefs) } +
                dictionary?.shared.orEmpty().filter { prefs?.enabled == false || it.id in prefs?.disabled.orEmpty() }
                    .map { it.converted("shared", prefs) }
            val cover = coverImage?.takeIf { it.startsWith("data:image/") && ";base64," in it }?.substringAfter(";base64,")
            return PortableStory("still:$id", title, author, sections, null, marks, rules, time, cover, source?.takeIf(::validUrl))
        }
    }

    @Serializable
    private class Watch(val version: Int, val stories: Map<String, WatchState>)

    @Serializable
    private class Site(val follow: Boolean = false, val feedURL: String? = null, val filter: String = "")

    @Serializable
    private class WatchState(
        val posts: List<Long> = emptyList(),
        val fresh: List<Int> = emptyList(),
        val auto: Boolean = true,
        val locked: Boolean = false,
        val site: Site? = null,
    ) {
        fun reconnect(story: PortableStory, headingCount: Int): PortableStory {
            val source = story.source?.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: return story
            val feed = site?.takeIf { it.follow }?.feedURL?.toHttpUrlOrNull()?.takeIf { it.isHttps && validUrl(it.toString()) }
            val kind: WebStoryFollowKind
            val address: String
            val ids: List<String>
            val ao3 = AO3Source.route(source)
            if (ao3 != null && feed == null) {
                if (posts.size != headingCount || posts.isEmpty() || posts.distinct().size != posts.size ||
                    (posts != listOf(0L) && posts.any { it !in 1..999999999999999L })
                ) return story
                kind = WebStoryFollowKind.AO3
                address = ao3.workUrl.toString()
                ids = posts.map { it.toString() }
            } else if (feed != null) {
                kind = WebStoryFollowKind.FEED
                address = feed.toString()
                ids = story.chapters.indices.map { "local-" + stableID(story.id + ":" + it) }
            } else {
                if (posts.size != headingCount || posts.isEmpty() || posts.any { it !in 1..999999999999999L } ||
                    posts.distinct().size != posts.size) return story
                val fiction = RoyalRoadSource.route(source)
                if (fiction != null && fiction.chapterId == null) {
                    kind = WebStoryFollowKind.ROYAL_ROAD
                    address = source.toString()
                    ids = posts.map { it.toString() }
                } else {
                    val route = try {
                        ForumReaderSource.route(source) ?: ForumReaderSource.route(
                            source.newBuilder().encodedPath(source.encodedPath.trimEnd('/') + "/reader/").build()
                        )
                    } catch (_: WebStoryImportException) {
                        null
                    } ?: return story
                    kind = WebStoryFollowKind.FORUM
                    address = route.page(1).toString()
                    ids = posts.map { "post-$it" }
                }
            }
            val id = StoryBookIds.followed(kind, address, feed?.toString()) ?: return story
            val offset = story.chapters.size - ids.size
            if (offset !in 0..1) return story
            val subscription = StorySubscription(StoryBookIds.kindName(kind), address, feed?.toString(),
                auto && !locked, site?.filter.orEmpty(), fresh.mapNotNull(ids::getOrNull))
            val chapters = story.chapters.mapIndexed { index, chapter ->
                val key = ids.getOrNull(index - offset) ?: ("local-" + stableID(story.id + ":intro"))
                val url = when {
                    key.startsWith("local-") -> null
                    kind == WebStoryFollowKind.AO3 && ao3 != null ->
                        if (key == "0") ao3.workUrl else ao3.workUrl.resolve("/works/${ao3.workId}/chapters/$key")
                    kind == WebStoryFollowKind.FORUM -> source.resolve("/posts/" + posts[index - offset] + "/")
                    else -> source.resolve("/fiction/chapter/$key")
                }
                chapter.copy(id = key, local = key.startsWith("local-"), url = url?.toString())
            }
            val mapping = story.chapters.zip(chapters).associate { (old, new) -> old.id to new.id }
            return story.copy(id = id, follow = subscription, chapters = chapters,
                marks = story.marks.map { it.copy(chapter = mapping.getValue(it.chapter)) })
        }
    }

    @Serializable
    private class StillLibrary(val library: List<Item>, val settings: Settings? = null, val watch: Watch? = null) {
        fun archive(): StoryArchive {
            val dictionary = settings?.pronunciations
            return StoryArchive("enve-stories", 1, "still-reader", library.map {
                val story = it.book(dictionary)
                watch?.takeIf { data -> data.version == 1 }?.stories?.get(it.id)?.reconnect(story, it.chapters.size) ?: story
            },
                dictionary?.shared.orEmpty().map { it.converted("shared") })
        }
    }
}
