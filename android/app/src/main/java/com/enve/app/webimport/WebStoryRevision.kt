package com.enve.app.webimport

import com.enve.app.data.fileimport.CompletedFileImporter.Companion.RECENT_PREFIX
import com.enve.app.data.fileimport.ReaderMark
import com.enve.app.data.fileimport.ReaderMarkMove
import com.enve.app.webimport.WebStoryImportException.Reason
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import org.jsoup.Jsoup

internal object WebStoryRevision {

    class Saved(val chapter: WebStorySourceChapter, val text: String)

    class Remote(val sourceId: String, val title: String, val page: WebStoryPage, val text: String)

    sealed interface Step {
        val href: String

        class Keep(val saved: WebStorySourceChapter) : Step {
            override val href get() = saved.href
        }

        class Replace(val saved: WebStorySourceChapter, val remote: Remote) : Step {
            override val href get() = saved.href
        }

        class Add(val remote: Remote, override val href: String) : Step
    }

    class Plan(
        val steps: List<Step>,
        val moves: List<ReaderMarkMove>,
        val kept: List<String>,
        val reordered: Boolean,
        val truncated: List<String> = emptyList(),
    ) {
        val added: List<String> get() = steps.filterIsInstance<Step.Add>().map { it.href }
        val revised: Int get() = steps.count { it is Step.Replace }
        val changed: Boolean get() = added.isNotEmpty() || revised > 0 || reordered

        fun summary(): String = buildList {
            if (added.isNotEmpty()) add(count(added.size, "new chapter"))
            if (revised > 0) add(count(revised, "chapter") + " updated")
            if (reordered) add("chapter order updated")
            if (truncated.isNotEmpty()) add("incomplete download, kept the saved text for " + truncated.joinToString(", "))
            if (kept.isNotEmpty()) add("kept your marked version of ${kept.joinToString(", ")}")
        }.joinToString("; ").replaceFirstChar { it.uppercase() }.ifEmpty { "No changes found." }

        private fun count(value: Int, noun: String) = if (value == 1) "1 $noun" else "$value ${noun}s"
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val staleLocations = setOf("cssSelector", "partialCfi", "domRange", "fragments", "position", "totalProgression", "otherLocations")
    private const val MIN_UNIQUE_QUOTE = 12
    private const val CONTEXT = 48
    private const val TRUNCATION_FLOOR = 400

    fun text(xhtml: String): String = normalize(Jsoup.parse(xhtml).body().text())

    fun normalize(value: String): String = value.replace(Regex("\\s+"), " ").trim()

    fun plan(saved: List<Saved>, remote: List<Remote>, marks: List<ReaderMark>): Plan {
        val remoteIds = remote.map { it.sourceId }
        if (remote.isEmpty() || remoteIds.toSet().size != remote.size) throw WebStoryImportException(Reason.SOURCE_CHANGED)
        if (remoteIds.any { it.startsWith(WebStoryPackage.LOCAL_PREFIX) }) throw WebStoryImportException(Reason.SOURCE_CHANGED)
        val byId = saved.filterNot { it.chapter.local }.associateBy { it.chapter.id }
        if (!remoteIds.toSet().containsAll(byId.keys)) throw WebStoryImportException(Reason.SOURCE_CHANGED)
        val truncated = mutableListOf<String>()
        val anchored = localAnchors(saved)
        val marksByHref = marks.groupBy { mark -> locatorHref(mark.locatorJson) }
        val known = saved.mapTo(HashSet()) { it.chapter.href }
        check(marksByHref.keys.all { it != null && it in known }) {
            "A reading location has no matching chapter. Your copy was kept."
        }
        var next = saved.mapNotNull { WebStoryPackage.chapterNumber(it.chapter.href) }.maxOrNull() ?: 0
        val steps = mutableListOf<Step>()
        val moves = mutableListOf<ReaderMarkMove>()
        val kept = mutableListOf<String>()
        anchored[null]?.forEach { steps += Step.Keep(it.chapter) }
        for (chapter in remote) {
            val old = byId[chapter.sourceId]
            steps += when {
                old == null && chapter.text.isBlank() -> throw WebStoryImportException(Reason.STORY_INCOMPLETE)
                old == null -> Step.Add(chapter, WebStoryPackage.chapterHref(next++))
                old.text == chapter.text -> Step.Keep(old.chapter)
                chapter.text.isBlank() || chapter.text.length < old.text.length * (if (old.text.length >= TRUNCATION_FLOOR) 0.5 else 0.4) -> {
                    truncated += old.chapter.title
                    Step.Keep(old.chapter)
                }
                else -> {
                    val relocated = marksByHref[old.chapter.href].orEmpty().map { relocate(it, chapter.text) }
                    if (relocated.all { it != null }) {
                        moves += relocated.filterNotNull()
                        Step.Replace(old.chapter, chapter)
                    } else {
                        kept += old.chapter.title
                        Step.Keep(old.chapter)
                    }
                }
            }
            if (old != null) anchored[old.chapter.id]?.forEach { steps += Step.Keep(it.chapter) }
        }
        val before = saved.filterNot { it.chapter.local }.map { it.chapter.id }
        val after = remoteIds.filter { it in byId }
        if (steps.map { it.href } != saved.map { it.chapter.href }) {
            for (step in steps.filterIsInstance<Step.Keep>()) {
                marksByHref[step.href].orEmpty().mapNotNullTo(moves, ::withoutBookPosition)
            }
        }
        if (marks.any { it.key.startsWith(RECENT_PREFIX) }) {
            val lengths = saved.associate { it.chapter.href to it.text.length }
            val offsets = mutableMapOf<String, Pair<Int, Int>>()
            var total = 0
            for (step in steps) {
                val length = when (step) {
                    is Step.Keep -> lengths.getValue(step.href)
                    is Step.Add -> step.remote.text.length
                    is Step.Replace -> step.remote.text.length
                }.coerceAtLeast(1)
                offsets[step.href] = total to length
                total += length
            }
            val moved = moves.associateBy { it.key }
            moves.removeAll { it.key.startsWith(RECENT_PREFIX) }
            for (mark in marks.filter { it.key.startsWith(RECENT_PREFIX) }) {
                val locator = moved[mark.key]?.locatorJson ?: mark.locatorJson
                val (start, length) = offsets[locatorHref(locator)] ?: throw WebStoryImportException(Reason.SOURCE_CHANGED)
                val fraction = storyPosition(locator)?.fraction ?: throw WebStoryImportException(Reason.SOURCE_CHANGED)
                moves += ReaderMarkMove(mark.key, locator, (start + fraction * length) / total)
            }
        }
        return Plan(steps, moves, kept, reordered = before != after, truncated = truncated)
    }

    private fun localAnchors(saved: List<Saved>): Map<String?, List<Saved>> {
        val anchors = LinkedHashMap<String?, MutableList<Saved>>()
        var anchor: String? = null
        for (chapter in saved) {
            if (chapter.chapter.local) anchors.getOrPut(anchor) { mutableListOf() } += chapter else anchor = chapter.chapter.id
        }
        return anchors
    }

    fun locatorHref(locatorJson: String): String? = (parse(locatorJson)?.get("href") as? JsonPrimitive)?.contentOrNull
        ?.substringBefore('#')?.substringBefore('?')?.substringAfterLast('/')

    fun withoutBookPosition(mark: ReaderMark): ReaderMarkMove? {
        val locator = parse(mark.locatorJson) ?: return null
        val locations = locator["locations"] as? JsonObject ?: return null
        if ("position" !in locations && "totalProgression" !in locations) return null
        val local = JsonObject(locations - "position" - "totalProgression")
        val updated = JsonObject(locator + ("locations" to local))
        return ReaderMarkMove(mark.key, updated.toString(), mark.progression)
    }

    fun relocate(mark: ReaderMark, newText: String): ReaderMarkMove? {
        val locator = parse(mark.locatorJson) ?: return null
        val text = locator["text"] as? JsonObject
        fun field(name: String) = (text?.get(name) as? JsonPrimitive)?.contentOrNull
        val quote = normalize(field("highlight") ?: mark.quote ?: return null)
        if (quote.isEmpty()) return null
        val prefix = normalize(field("before") ?: mark.prefix.orEmpty()).takeLast(CONTEXT)
        val suffix = normalize(field("after") ?: mark.suffix.orEmpty()).take(CONTEXT)
        val at = find(newText, quote, prefix, suffix) ?: return null
        val progression = if (newText.isEmpty()) 0.0 else at.toDouble() / newText.length
        val locations = (locator["locations"] as? JsonObject).orEmpty().filterKeys { it !in staleLocations } +
            ("progression" to JsonPrimitive(progression))
        val relocated = JsonObject(
            locator + mapOf(
                "locations" to JsonObject(locations),
                "text" to buildJsonObject {
                    put("before", JsonPrimitive(newText.substring((at - CONTEXT).coerceAtLeast(0), at)))
                    put("highlight", JsonPrimitive(newText.substring(at, at + quote.length)))
                    put("after", JsonPrimitive(newText.substring(at + quote.length, (at + quote.length + CONTEXT).coerceAtMost(newText.length))))
                },
            ),
        )
        return ReaderMarkMove(mark.key, relocated.toString(), progression)
    }

    private fun find(text: String, quote: String, prefix: String, suffix: String): Int? {
        val hits = generateSequence(text.indexOf(quote).takeIf { it >= 0 }) { from ->
            text.indexOf(quote, from + 1).takeIf { it >= 0 }
        }.toList()
        if (hits.isEmpty()) return null
        if (hits.size == 1 && quote.length >= MIN_UNIQUE_QUOTE) return hits.single()
        if (prefix.isEmpty() && suffix.isEmpty()) return null
        return hits.filter { at ->
            text.substring((at - prefix.length - 1).coerceAtLeast(0), at).trimEnd().endsWith(prefix) &&
                text.substring(at + quote.length, (at + quote.length + suffix.length + 1).coerceAtMost(text.length)).trimStart().startsWith(suffix)
        }.singleOrNull()
    }

    private fun parse(value: String): JsonObject? = try {
        json.parseToJsonElement(value).jsonObject
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}
