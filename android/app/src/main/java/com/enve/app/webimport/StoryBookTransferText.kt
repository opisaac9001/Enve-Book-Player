package com.enve.app.webimport

import com.enve.app.data.fileimport.WebStoryFollowKind
import com.enve.app.data.fileimport.WebStoryFollowStore
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeTraversor
import org.jsoup.select.NodeVisitor
import java.security.MessageDigest

internal object StoryBookText {
    private val spaces = Regex("[ \\t\\r\\n\\u000B\\u000C]+")
    private val breaks = Regex("\n{3,}")

    fun normalize(text: String): String =
        WebStorySanitizer.xmlSafe(text).replace("\r\n", "\n").replace('\r', '\n')
            .lineSequence().joinToString("\n") { it.replace(spaces, " ").trim() }
            .replace(breaks, "\n\n").trim()

    fun xhtml(text: String): String =
        normalize(text).split("\n\n").filter { it.isNotEmpty() }
            .joinToString("") { "<p>" + WebStoryEpubWriter.escape(it).replace("\n", "<br/>") + "</p>" }
            .ifEmpty { "<p></p>" }

    data class Content(val text: String, val annotations: List<StoryVisual>?)

    fun plain(document: String): String = content(document).text

    fun content(document: String): Content {
        val root = Jsoup.parse(document).let { it.selectFirst("section") ?: it.body() }
        root.selectFirst("h1")?.remove()
        root.select("p.source").remove()
        val out = StringBuilder()
        val ranges = mutableListOf<StoryVisual>()
        val marked = mutableMapOf<Element, StoryVisual>()
        NodeTraversor.traverse(object : NodeVisitor {
            override fun head(node: Node, depth: Int) {
                when {
                    node is TextNode -> out.append(node.wholeText.replace(spaces, " "))
                    node is Element && node.normalName() == "br" -> out.append('\n')
                    node is Element && ranges.size + marked.size < 30_000 -> {
                        val style = when (node.normalName()) {
                            "b", "strong" -> "bold"
                            "i", "em" -> "italic"
                            "u" -> "underline"
                            "s", "del" -> "strike"
                            "sub", "small" -> node.normalName()
                            "sup" -> "super"
                            "code" -> "mono"
                            "blockquote", "q" -> "quote"
                            "span" -> node.classNames().firstOrNull { it.startsWith("story-") }?.removePrefix("story-")
                            else -> null
                        }
                        val image = node.hasAttr(StoryLinks.IMAGE)
                        val href = if (image) node.attr(StoryLinks.IMAGE) else node.attr("href")
                        if (style != null || href.isNotBlank()) marked[node] = StoryVisual(
                            out.length, out.length, style, href.takeIf(String::isNotBlank), image,
                            node.attr("aria-label").takeIf(String::isNotBlank),
                        )
                    }
                }
            }

            override fun tail(node: Node, depth: Int) {
                if (node !is Element) return
                marked.remove(node)?.let { ranges.add(it.copy(end = out.length)) }
                if (node !== root && node.isBlock && node.normalName() != "br") out.append("\n\n")
            }
        }, root)
        return normalized(out.toString(), ranges)
    }

    fun normalized(text: String, annotations: List<StoryVisual>): Content {
        val plain = normalize(text)
        if (annotations.isEmpty()) return Content(plain, null)
        val ranges = StoryVisuals.validated(text, annotations.asSequence())
        val offsets = mutableMapOf<Int, Int>()
        var raw = 0
        var rendered = 0
        for (offset in ranges.flatMap { listOf(it.start, it.end) }.distinct().sorted()) {
            while (raw < offset && rendered < plain.length) {
                val ch = text[raw++]
                if (ch == plain[rendered]) rendered++
                else if (!ch.isWhitespace() && !ch.isISOControl()) {
                    while (rendered < plain.length && plain[rendered].isWhitespace()) rendered++
                    if (plain.getOrNull(rendered) == ch) rendered++
                }
            }
            offsets[offset] = rendered
        }
        val shifted = ranges.asSequence().map { it.copy(start = offsets.getValue(it.start), end = offsets.getValue(it.end)) }
        return Content(plain, StoryVisuals.validated(plain, shifted).ifEmpty { null })
    }

    fun roundTrip(text: String): String = plain("<section><h1></h1>${xhtml(text)}</section>")

    fun digest(chapters: List<Triple<String, String, String>>): String {
        val sha = MessageDigest.getInstance("SHA-256")
        for ((id, title, text) in chapters) {
            for (part in listOf(id, title, text)) {
                sha.update(part.toByteArray(Charsets.UTF_8))
                sha.update(0)
            }
        }
        return sha.digest().joinToString("") { "%02x".format(it) }
    }
}

internal object StoryBookIds {
    private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private val royalRoad = Regex("royalroad:[1-9]\\d{0,14}")
    private val ao3 = Regex("ao3:[1-9][0-9]{0,14}")
    private val forum = Regex("forum:([a-z0-9.-]{1,253}):(\\d{1,15})")
    private val still = Regex("still:[A-Za-z0-9._:-]{1,128}")
    private val sourceSection = Regex("[A-Za-z0-9_-]{1,64}")

    fun followed(kind: WebStoryFollowKind, sourceUrl: String, feedUrl: String?): String? = when (kind) {
        WebStoryFollowKind.AO3 -> sourceUrl.toHttpUrlOrNull()?.let { AO3Source.route(it) }?.let { "ao3:${it.workId}" }
        WebStoryFollowKind.ROYAL_ROAD -> sourceUrl.toHttpUrlOrNull()?.let(RoyalRoadSource::route)?.let { "royalroad:${it.fictionId}" }
        WebStoryFollowKind.FORUM -> sourceUrl.toHttpUrlOrNull()?.let { url ->
            val route = try {
                ForumReaderSource.route(url)
            } catch (_: WebStoryImportException) {
                null
            }
            route?.thread?.substringAfterLast('.')?.let { "forum:${url.host}:$it" }
        }
        WebStoryFollowKind.FEED -> feedUrl?.let(WebStoryFollowStore::webAddress)?.let { "feed:$it" }
    }

    fun book(packageId: String): String = "book:${packageId.lowercase()}"

    fun packageId(portableId: String): String? = portableId.removePrefix("book:").takeIf { portableId.startsWith("book:") && uuid.matches(it) }

    fun valid(portableId: String): Boolean = when {
        portableId.startsWith("feed:") -> WebStoryFollowStore.webAddress(portableId.removePrefix("feed:")) == portableId.removePrefix("feed:")
        else -> ao3.matches(portableId) || royalRoad.matches(portableId) || forum.matches(portableId) || still.matches(portableId) || packageId(portableId) != null
    }

    fun validSection(id: String, followed: Boolean): Boolean =
        if (followed) sourceSection.matches(id) else id.length in 1..128 && id.none(Char::isISOControl)

    fun kind(name: String): WebStoryFollowKind? = when (name) {
        "ao3" -> WebStoryFollowKind.AO3
        "royalRoad" -> WebStoryFollowKind.ROYAL_ROAD
        "forum" -> WebStoryFollowKind.FORUM
        "feed" -> WebStoryFollowKind.FEED
        else -> null
    }

    fun kindName(kind: WebStoryFollowKind): String = when (kind) {
        WebStoryFollowKind.AO3 -> "ao3"
        WebStoryFollowKind.ROYAL_ROAD -> "royalRoad"
        WebStoryFollowKind.FORUM -> "forum"
        WebStoryFollowKind.FEED -> "feed"
    }

    fun textSections(hrefs: List<String>, saved: Map<String, String>): List<String> {
        val used = HashSet<String>()
        return hrefs.mapIndexed { index, href ->
            val preferred = saved[href]?.takeIf { it !in used }
            val id = preferred ?: generateSequence(0) { it + 1 }
                .map { if (it == 0) "c${index + 1}" else "c${index + 1}-$it" }
                .first { it !in used && it !in saved.values }
            id.also(used::add)
        }
    }
}
