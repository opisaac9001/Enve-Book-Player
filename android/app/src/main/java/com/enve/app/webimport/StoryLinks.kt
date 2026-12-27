package com.enve.app.webimport

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Entities
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeTraversor
import org.jsoup.select.NodeVisitor

internal data class StoryLink(val url: HttpUrl, val label: String, val image: Boolean) {
    val kind: String get() = when {
        image -> "image"
        url.host.removePrefix("www.") in setOf("youtube.com", "youtu.be", "vimeo.com") -> "video"
        url.encodedPath.substringAfterLast('.').lowercase() in setOf("mp3", "ogg", "m4a", "wav") -> "audio"
        url.encodedPath.substringAfterLast('.').lowercase() in setOf("mp4", "mov", "webm") -> "video"
        else -> "link"
    }
}

internal object StoryLinks {
    const val IMAGE = "data-story-image"
    private val plainLink = Regex("""https?://[^\s<>"“”]+""", RegexOption.IGNORE_CASE)
    private val imagePath = Regex("""\.(png|jpeg|jpg|gif|webp|avif)/?$""", RegexOption.IGNORE_CASE)

    fun url(value: String?, base: HttpUrl? = null): HttpUrl? {
        val raw = value?.trim()?.takeIf { it.length in 1..4096 } ?: return null
        if (raw.any { it.isISOControl() || it == '\\' } || raw.startsWith('#')) return null
        val resolved = (base?.resolve(raw) ?: raw.toHttpUrlOrNull()) ?: return null
        return resolved.takeIf {
            it.username.isEmpty() && it.password.isEmpty() && it.host != "text-import.invalid" && it.toString().length <= 4096
        }
    }

    fun openAnchor(href: String, image: Boolean, alt: String?): String = buildString {
        val escaped = WebStoryEpubWriter.escape(href)
        append("<a href=\"").append(escaped).append('"')
        if (image) append(" $IMAGE=\"").append(escaped).append('"')
        if (!alt.isNullOrBlank()) append(" aria-label=\"").append(WebStoryEpubWriter.escape(alt)).append('"')
        append('>')
    }

    suspend fun index(story: PortableStory, includeUnread: Boolean): List<Pair<String, StoryLink>> {
        val position = story.marks.firstOrNull { it.kind == PROGRESS_MARK }
        if (!includeUnread && story.chapters.none { it.id == position?.chapter }) return emptyList()
        val links = mutableListOf<Pair<String, StoryLink>>()
        for (chapter in story.chapters) {
            currentCoroutineContext().ensureActive()
            val current = !includeUnread && position?.chapter == chapter.id
            val text = if (current) {
                chapter.text.take((chapter.text.length * position.fraction).toInt()).dropLastWhile(Char::isHighSurrogate)
            } else chapter.text
            val visible = chapter.annotations.orEmpty().filter { it.end <= text.length && (!current || it.start < text.length) }
            if (visible.any { it.href != null } || text.contains("http", true)) {
                val body = document(StoryVisuals.xhtml(text, visible)).body()
                links += media(body, 30_000 - links.size).map { chapter.title to it }
            }
            if (current || links.size >= 30_000) break
        }
        return links
    }

    fun images(body: String): List<HttpUrl> {
        if (IMAGE !in body) return emptyList()
        return Jsoup.parseBodyFragment(body).select("[$IMAGE]").asSequence()
            .mapNotNull { url(it.attr(IMAGE)) }.distinct().take(24).toList()
    }

    fun document(body: String): Document = Jsoup.parseBodyFragment(body).also {
        it.outputSettings().syntax(Document.OutputSettings.Syntax.xml).escapeMode(Entities.EscapeMode.xhtml)
            .charset(Charsets.UTF_8).prettyPrint(false)
    }

    fun media(body: Element, limit: Int = 30_000): List<StoryLink> {
        val results = linkedMapOf<String, StoryLink>()
        fun add(raw: String?, label: String?, image: Boolean) {
            if (results.size >= limit) return
            val href = url(raw) ?: return
            val key = href.newBuilder().apply {
                href.queryParameterNames.filter {
                    it.startsWith("utm_", ignoreCase = true) || it.lowercase() in setOf("gclid", "fbclid")
                }.forEach { removeAllQueryParameters(it) }
            }.build().toString()
            val art = image || imagePath.containsMatchIn(href.encodedPath)
            val name = WebStorySanitizer.plainText(label, 200)?.dropLastWhile(Char::isHighSurrogate)
                ?: if (art) "Illustration" else href.host
            if (key !in results || (art && results[key]?.image == false)) results[key] = StoryLink(href, name, art)
        }
        var inLink = 0
        NodeTraversor.traverse(object : NodeVisitor {
            override fun head(node: org.jsoup.nodes.Node, depth: Int) {
                if (node is Element) {
                    val alt = node.attr("aria-label")
                    if (node.hasAttr(IMAGE)) add(node.attr(IMAGE), alt, true)
                    if (node.normalName() == "a") {
                        inLink++
                        if (node.parent()?.hasClass("source") != true) {
                            add(node.attr("href"), node.text().ifBlank { alt }, false)
                        }
                    }
                } else if (node is TextNode && inLink == 0 && results.size < limit) {
                    for (match in plainLink.findAll(node.wholeText)) {
                        val raw = match.value.trimEnd('.', ',', ';', ':', '!', '?', '\'', '’', ']', '}')
                        val link = if (raw.endsWith(')') && raw.count { it == ')' } > raw.count { it == '(' }) raw.dropLast(1) else raw
                        add(link, link, false)
                    }
                }
            }

            override fun tail(node: org.jsoup.nodes.Node, depth: Int) {
                if (node is Element && node.normalName() == "a") inLink--
            }
        }, body)
        return results.values.toList()
    }
}
