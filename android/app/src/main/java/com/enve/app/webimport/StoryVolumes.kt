package com.enve.app.webimport

import java.util.Base64
import java.util.UUID
import kotlin.math.abs

internal data class StoryCleanupOptions(
    val recurring: Boolean = true,
    val navigation: Boolean = true,
    val authorNotes: Boolean = false,
)

internal data class StoryCleanup(val story: PortableStory, val removed: Int, val protectedChapters: Int)

internal object StoryVolumes {
    private const val SCOPE = "enve.volume"
    private const val EDGE = 3
    private const val MAX_RECURRING_LENGTH = 160
    private const val MAX_NAVIGATION_LENGTH = 80
    private val spaces = Regex("\\s+")
    private val digits = Regex("\\d+")
    private val words = Regex("[^\\p{L}]+")
    private val navigationWords = setOf(
        "previous", "prev", "next", "index", "contents", "toc", "table", "of", "chapter", "chapters",
        "page", "list", "home", "back", "to", "top", "go",
    )
    private val navigationKeys = setOf("previous", "prev", "next", "index", "contents", "toc")
    private val authorNote = Regex("(?i)^(?:a/n|t/n|an:|tl ?note|(?:author|translator)['’]?s? ?notes?)(?:\\W|$)")

    private class Part(val origin: String, val sections: List<StorySection>, val marks: List<StoryMark>, val rules: List<StoryRule>)

    fun newId(): String = "book:" + UUID.randomUUID()

    fun merge(stories: List<PortableStory>, title: String, id: String = newId()): PortableStory {
        require(stories.size >= 2 && stories.distinctBy { it.id }.size == stories.size) { "Choose at least two different stories to combine." }
        val used = HashSet<String>()
        val parts = stories.mapIndexed { volume, story ->
            val ids = story.chapters.associate { it.id to uniqueSection(it.id, volume, used) }
            Part(
                story.id,
                story.chapters.map { it.copy(id = ids.getValue(it.id)) },
                (story.marks + story.recentPlaces).map { it.copy(chapter = ids.getValue(it.chapter)) },
                story.rules,
            )
        }
        return assemble(id, title, stories.first(), parts)
    }

    fun split(story: PortableStory, starts: Set<Int>, ids: () -> String = ::newId): List<PortableStory> {
        val bounds = (starts + 0).filter { it in story.chapters.indices }.sorted()
        require(bounds.size >= 2) { "Choose where each new volume starts." }
        return bounds.mapIndexed { volume, start ->
            val chapters = story.chapters.subList(start, bounds.getOrNull(volume + 1) ?: story.chapters.size)
            val included = chapters.mapTo(hashSetOf()) { it.id }
            assemble(
                ids(),
                "${story.title} — Volume ${volume + 1}",
                story,
                listOf(Part(story.id, chapters, (story.marks + story.recentPlaces).filter { it.chapter in included }, story.rules)),
            )
        }
    }

    fun edited(story: PortableStory, title: String, author: String, cover: String?, id: String = newId()): PortableStory {
        val label = title.trim().ifEmpty { story.title }
        return assemble(
            id,
            if (label == story.title) "$label (edited)" else label,
            story.copy(author = author.trim(), cover = cover ?: story.cover),
            listOf(Part(story.id, story.chapters, (story.marks + story.recentPlaces), story.rules)),
        )
    }

    fun cleanup(story: PortableStory, options: StoryCleanupOptions, id: String = newId()): StoryCleanup {
        val paragraphs = story.chapters.map { chapter -> StoryBookText.normalize(chapter.text).split("\n\n").filter { it.isNotEmpty() } }
        val recurring = if (options.recurring && story.chapters.size >= 3) {
            paragraphs.flatMap { list -> (list.take(EDGE) + list.takeLast(EDGE)).map(::key).distinct() }
                .filter { it.length in 1..MAX_RECURRING_LENGTH }
                .groupingBy { it }.eachCount()
                .filterValues { it >= maxOf(3, (story.chapters.size + 1) / 2) }.keys
        } else {
            emptySet()
        }
        val byChapter = (story.marks + story.recentPlaces).groupBy { it.chapter }
        val relocated = HashMap<String, StoryMark>()
        var removed = 0
        var protectedChapters = 0
        val chapters = story.chapters.mapIndexed { index, chapter ->
            val list = paragraphs[index]
            val drop = list.indices.filter { i ->
                val paragraph = list[i]
                (i < EDGE || i >= list.size - EDGE) && (
                    key(paragraph) in recurring ||
                        options.navigation && navigation(paragraph) ||
                        options.authorNotes && authorNote.containsMatchIn(paragraph)
                    )
            }.toSet()
            if (drop.isEmpty() || drop.size == list.size) return@mapIndexed chapter
            val text = list.filterIndexed { i, _ -> i !in drop }.joinToString("\n\n")
            val moved = byChapter[chapter.id].orEmpty().map { mark ->
                relocate(mark, text) ?: run {
                    protectedChapters++
                    return@mapIndexed chapter
                }
            }
            moved.forEach { relocated[it.id] = it }
            removed += drop.size
            chapter.copy(text = text, annotations = StoryVisuals.relocated(chapter.text, text, chapter.annotations))
        }
        val cleaned = assemble(
            id,
            "${story.title} (cleaned)",
            story,
            listOf(Part(story.id, chapters, (story.marks + story.recentPlaces).map { relocated[it.id] ?: it }, story.rules)),
        )
        return StoryCleanup(cleaned, removed, protectedChapters)
    }

    fun contentKey(story: PortableStory): String =
        StoryBookText.digest(story.chapters.map { Triple("", it.title.trim(), StoryBookText.normalize(it.text)) })

    fun covers(keeper: PortableStory, copy: PortableStory): Boolean {
        if (keeper.id == copy.id || contentKey(keeper) != contentKey(copy)) return false
        if (copy.follow != null || copy.cover != null && copy.cover != keeper.cover) return false
        if (copy.chapters.zip(keeper.chapters).any { (source, kept) ->
                !source.annotations.isNullOrEmpty() && source.annotations != kept.annotations
            }) return false
        val copyIndex = copy.chapters.withIndex().associate { it.value.id to it.index }
        val keeperIndex = keeper.chapters.withIndex().associate { it.value.id to it.index }
        val rules = keeper.rules.mapTo(hashSetOf()) { it.copy(id = "") }
        return copy.rules.all { it.copy(id = "") in rules } && copy.marks.all { mark ->
            keeper.marks.any { other ->
                other.kind == mark.kind && keeperIndex[other.chapter] == copyIndex[mark.chapter] && other.note == mark.note &&
                    abs(other.fraction - mark.fraction) < 0.00001 && other.quote == mark.quote && other.before == mark.before &&
                    other.after == mark.after && other.color == mark.color && other.title == mark.title &&
                    (mark.kind != PROGRESS_MARK || other.modified >= mark.modified)
            }
        }
    }

    fun coverImage(value: String?): Pair<WebStoryImageFormat, ByteArray>? {
        val bytes = try {
            Base64.getMimeDecoder().decode(value ?: return null)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (bytes.isEmpty() || bytes.size > WebStoryPackage.MAX_COVER_BYTES) return null
        return WebStoryImageFormat.detect(bytes.copyOf(WebStoryImageFormat.HEADER_LENGTH))?.let { it to bytes }
    }

    fun encodeCover(bytes: ByteArray): String {
        require(bytes.isNotEmpty() && bytes.size <= WebStoryPackage.MAX_COVER_BYTES) { "Choose an image under 8 MB." }
        requireNotNull(WebStoryImageFormat.detect(bytes.copyOf(WebStoryImageFormat.HEADER_LENGTH))) { "Choose a JPEG, PNG, GIF or WebP image." }
        return Base64.getEncoder().encodeToString(bytes)
    }

    private fun assemble(id: String, title: String, template: PortableStory, parts: List<Part>): PortableStory {
        val sections = parts.flatMap { it.sections }
        val recent = parts.flatMap { part ->
            part.marks.filter { it.kind == "recent" }.map { it.copy(id = markId(id, part.origin, it.id)) }
        }.sortedWith(compareByDescending<StoryMark> { it.modified }.thenByDescending { it.id }).take(8)
        val progress = parts.flatMap { part -> part.marks.filter { it.kind == PROGRESS_MARK }.map { part.origin to it } }
            .sortedByDescending { it.second.modified }
        val marks = parts.flatMap { part ->
            part.marks.filter { it.kind != PROGRESS_MARK && it.kind != "recent" }.map { it.copy(id = markId(id, part.origin, it.id)) }
        } + progress.drop(1).map { (origin, mark) ->
            mark.copy(id = markId(id, origin, PROGRESS_MARK), kind = "bookmark", title = "Previous reading position")
        } + listOfNotNull(progress.firstOrNull()?.second)
        val rules = parts.flatMap { part ->
            part.rules.map { it.copy(id = StoryArchiveCodec.stableID("$SCOPE-rule:$id:${part.origin}:${it.id}")) }
        }.distinctBy { (if (it.matchCase) it.from else it.from.lowercase()) to it.matchCase }
        return template.copy(
            id = id,
            title = title.replace(spaces, " ").trim().take(300).ifEmpty { template.title },
            chapters = sections,
            follow = null,
            marks = positioned(sections, marks),
            recentPlaces = positioned(sections, recent),
            rules = rules,
            modified = System.currentTimeMillis(),
        )
    }

    private fun markId(book: String, origin: String, mark: String) = StoryArchiveCodec.stableID("$SCOPE:$book:$origin:$mark")

    private fun positioned(sections: List<StorySection>, marks: List<StoryMark>): List<StoryMark> {
        var total = 0.0
        val layout = sections.associate { section ->
            val length = section.text.length.coerceAtLeast(1).toDouble()
            (section.id to (total to length)).also { total += length }
        }
        return marks.map { mark ->
            val (start, length) = layout.getValue(mark.chapter)
            mark.copy(percent = ((start + mark.fraction * length) / total).coerceIn(0.0, 1.0))
        }
    }

    private fun uniqueSection(id: String, volume: Int, used: MutableSet<String>): String {
        if (used.add(id)) return id
        val base = "v${volume + 1}-$id".take(120)
        return generateSequence(0) { it + 1 }.map { if (it == 0) base else "$base-$it" }.first(used::add)
    }

    private fun key(paragraph: String) = paragraph.lowercase().replace(digits, "#").replace(spaces, " ").trim()

    private fun navigation(paragraph: String): Boolean {
        if (paragraph.length > MAX_NAVIGATION_LENGTH) return false
        val tokens = paragraph.lowercase().split(words).filter { it.isNotEmpty() }
        return tokens.isNotEmpty() && tokens.all { it in navigationWords } && tokens.any { it in navigationKeys }
    }

    private fun relocate(mark: StoryMark, text: String): StoryMark? {
        val quote = mark.quote.replace(spaces, " ").trim()
        if (quote.isEmpty()) return null
        val flat = text.replace(spaces, " ")
        val hits = generateSequence(flat.indexOf(quote).takeIf { it >= 0 }) { at -> flat.indexOf(quote, at + 1).takeIf { it >= 0 } }.toList()
        val prefix = mark.before.replace(spaces, " ").trim().takeLast(32)
        val start = hits.singleOrNull() ?: hits.singleOrNull { flat.take(it).trimEnd().endsWith(prefix) } ?: return null
        return mark.copy(
            fraction = start.toDouble() / flat.length,
            quote = quote,
            before = flat.take(start).takeLast(48).dropWhile(Char::isLowSurrogate),
            after = flat.drop(start + quote.length).take(48).dropLastWhile(Char::isHighSurrogate),
        )
    }
}
