package com.enve.app.webimport

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

@Serializable
internal data class StoryVisual(
    val start: Int,
    val end: Int,
    val style: String? = null,
    val href: String? = null,
    val image: Boolean = false,
    val alt: String? = null,
)

internal object StoryVisuals {
    private const val LIMIT = 30_000
    val rangeOrder = compareBy<StoryVisual> { it.start }.thenByDescending { it.end }
    private val tags = mapOf(
        "bold" to "strong", "italic" to "em", "underline" to "u", "strike" to "s", "small" to "small",
        "super" to "sup", "sub" to "sub", "mono" to "code",
    )
    private val classes = setOf(
        "quote", "large", "courier", "serif", "georgia", "times", "sans", "arial",
        "verdana", "tahoma", "comic", "impact", "cursive", "fantasy",
    )

    fun read(text: String, annotations: JsonElement?): List<StoryVisual> {
        val items = annotations as? JsonArray ?: return emptyList()
        fun JsonObject.string(name: String) = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
        fun JsonObject.offset(name: String) = (this[name] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        return validated(text, items.asSequence().mapNotNull { value ->
            val item = value as? JsonObject ?: return@mapNotNull null
            StoryVisual(
                item.offset("start") ?: return@mapNotNull null, item.offset("end") ?: return@mapNotNull null,
                item.string("style"), item.string("href"),
                (item["image"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull == true, item.string("alt"),
            )
        })
    }

    fun validated(text: String, items: Sequence<StoryVisual>): List<StoryVisual> {
        var remaining = 2_000_000
        val ranges = ArrayList<StoryVisual>()
        for (item in items) {
            if (remaining <= 0 || ranges.size >= LIMIT) break
            if (item.start !in 0..item.end || item.end > text.length ||
                text.getOrNull(item.start)?.isLowSurrogate() == true || text.getOrNull(item.end)?.isLowSurrogate() == true
            ) continue
            if (item.start < item.end && (item.style in classes || item.style in tags)) {
                ranges += StoryVisual(item.start, item.end, style = item.style)
                remaining -= 48
            } else {
                val url = StoryLinks.url(item.href)?.toString() ?: continue
                val alt = WebStorySanitizer.plainText(item.alt, 200)?.dropLastWhile(Char::isHighSurrogate)
                ranges += StoryVisual(item.start, item.end, href = url, image = item.image, alt = alt)
                remaining -= 64 + url.length + (alt?.length ?: 0)
            }
        }
        ranges.sortWith(rangeOrder)
        val active = ArrayList<Int>()
        return ranges.filter { span ->
            if (span.start == span.end) return@filter true
            active.removeAll { it <= span.start }
            if (active.size >= 16) return@filter false
            active.add(span.end)
            true
        }
    }

    fun chapters(starts: List<Int>, length: Int, visuals: List<StoryVisual>): List<List<StoryVisual>> {
        val sections = starts.map { mutableListOf<StoryVisual>() }
        var count = 0
        for (span in visuals) {
            val match = starts.binarySearch(span.start)
            var index = if (match >= 0) match else -match - 2
            while (index in sections.indices) {
                if (++count > LIMIT) return sections.map { it.sortedWith(rangeOrder) }
                val base = starts[index]
                val end = starts.getOrNull(index + 1) ?: length
                sections[index] += span.copy(start = maxOf(base, span.start) - base, end = minOf(end, span.end) - base)
                if (span.end <= end) break
                index++
            }
        }
        return sections.map { it.sortedWith(rangeOrder) }
    }

    fun relocated(original: String, text: String, annotations: List<StoryVisual>?): List<StoryVisual>? {
        if (annotations.isNullOrEmpty() || text == original) return annotations
        val prefix = original.commonPrefixWith(text).length
        val suffix = original.commonSuffixWith(text).length.coerceAtMost(minOf(original.length, text.length) - prefix)
        val shift = text.length - original.length
        var searchBudget = 8_000_000
        val moved = annotations.mapNotNull { span ->
            when {
                span.end <= prefix && span.start < prefix -> span
                span.start >= original.length - suffix -> span.copy(start = span.start + shift, end = span.end + shift)
                else -> {
                    if (searchBudget < text.length) return@mapNotNull null
                    searchBudget -= text.length
                    val left = maxOf(0, span.start - 16)
                    val right = minOf(original.length, span.end + 16)
                    val passage = original.substring(left, right)
                    if (passage.isBlank()) return@mapNotNull null
                    val match = text.indexOf(passage)
                    if (match < 0 || text.indexOf(passage, match + 1) >= 0) return@mapNotNull null
                    span.copy(start = span.start + match - left, end = span.end + match - left)
                }
            }
        }
        return validated(text, moved.asSequence()).ifEmpty { null }
    }

    fun xhtml(text: String, annotations: List<StoryVisual>): String = buildString {
        val ranges = validated(text, annotations.asSequence())
        val boundaries = (ranges.flatMap { listOf(it.start, it.end) } + text.length).distinct().sorted()
        val active = ArrayList<StoryVisual>()
        var opened = emptyList<StoryVisual>()
        fun tag(span: StoryVisual) = if (span.href != null) "a" else tags[span.style] ?: "span"
        fun transition(next: List<StoryVisual>) {
            var shared = 0
            while (shared < minOf(opened.size, next.size) && opened[shared] == next[shared]) shared++
            for (i in opened.lastIndex downTo shared) append("</").append(tag(opened[i])).append('>')
            for (i in shared until next.size) {
                val span = next[i]
                if (span.href != null) append(StoryLinks.openAnchor(span.href, span.image, span.alt))
                else if (span.style in classes) append("<span class=\"story-").append(span.style).append("\">")
                else append('<').append(tag(span)).append('>')
            }
            opened = next
        }
        var cursor = 0
        var index = 0
        append("<p>")
        for (boundary in boundaries) {
            if (boundary > cursor) {
                append(WebStoryEpubWriter.escape(WebStorySanitizer.xmlSafe(text.substring(cursor, boundary)))
                    .replace("\r\n", "\n").replace('\r', '\n').replace("\n", "<br/>"))
            }
            active.removeAll { it.end <= boundary }
            while (index < ranges.size && ranges[index].start == boundary) {
                val span = ranges[index++]
                if (span.end > boundary) active += span
                else if (span.href != null) {
                    transition(emptyList())
                    append(StoryLinks.openAnchor(span.href, span.image, span.alt)).append("</a>")
                }
            }
            val anchor = active.firstOrNull { it.href != null }
            transition(listOfNotNull(anchor) + active.filter { it.style != null }.distinctBy { it.style })
            cursor = boundary
        }
        append("</p>")
    }
}
