package com.enve.app.webimport

import com.enve.app.webimport.WebStoryImportException.Reason
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

internal object WebFeeds {
    private const val MAX_ITEMS = 100
    private const val MAX_TITLE_LENGTH = 250
    private const val MAX_ID_LENGTH = 2_000
    private val feedTypes = setOf("application/rss+xml", "application/atom+xml")
    private val roots = setOf("rss", "feed", "rdf:rdf")
    private val forumPost = Regex("(?:/posts/|[#/]post-)(\\d{1,15})")

    class Item(val id: String, val title: String, val link: HttpUrl, val publishedAt: Long?)

    class Threadmark(val postId: String, val title: String, val publishedAt: Long?)

    fun discover(doc: Document): HttpUrl? =
        doc.select("link[rel~=(?i)(^|\\s)alternate(\\s|$)][href][type]").firstNotNullOfOrNull { link ->
            if (link.attr("type").trim().lowercase() !in feedTypes || link.attr("title").contains("comment", ignoreCase = true)) {
                return@firstNotNullOfOrNull null
            }
            link.baseUri().toHttpUrlOrNull()?.resolve(link.attr("href"))?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
        }

    fun parse(xml: String, base: HttpUrl): List<Item> = entries(xml, base).mapNotNull { block ->
        val links = block.children().filter { it.tagName() == "link" }
        val href = links.firstOrNull { it.hasAttr("href") && it.attr("rel").let { rel -> rel.isEmpty() || rel == "alternate" } }?.attr("href")
            ?: links.firstOrNull { it.hasAttr("href") }?.attr("href")
            ?: links.firstOrNull()?.text()
        val link = href?.trim()?.let(base::resolve)?.let(WebStoryUrls::withoutFragment)
            ?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
            ?: return@mapNotNull null
        val title = block.field("title")?.let { WebStorySanitizer.plainText(Jsoup.parse(it).text(), MAX_TITLE_LENGTH) }
            ?: return@mapNotNull null
        Item(
            id = (block.field("guid") ?: block.field("id") ?: link.toString()).take(MAX_ID_LENGTH),
            title = title,
            link = link,
            publishedAt = block.field("pubDate")?.let(RoyalRoadSource::rfcInstant)
                ?: listOf("published", "updated", "dc:date").firstNotNullOfOrNull { name -> block.field(name)?.let(::isoInstant) },
        )
    }

    fun threadmarks(xml: String, base: HttpUrl): List<Threadmark> = entries(xml, base).mapNotNull { block ->
        val postId = (block.field("guid")?.let(forumPost::find) ?: block.field("link")?.let(forumPost::find))
            ?.groupValues?.get(1)
            ?: return@mapNotNull null
        val title = WebStorySanitizer.plainText(block.field("title"), MAX_TITLE_LENGTH) ?: return@mapNotNull null
        Threadmark("post-$postId", title, block.field("pubDate")?.let(RoyalRoadSource::rfcInstant))
    }

    fun key(id: String): String {
        var hash = 0x811c9dc5.toInt()
        for (char in id) hash = (hash xor char.code) * 0x01000193
        return hash.toUInt().toString(36) + (id.length % 1296).toString(36)
    }

    private fun entries(xml: String, base: HttpUrl): List<Element> {
        val doc = Jsoup.parse(xml, base.toString(), Parser.xmlParser())
        val root = doc.children().firstOrNull()?.tagName()?.lowercase()
        if (root !in roots) throw WebStoryImportException(Reason.FEED_UNREADABLE)
        return doc.select("item, entry").take(MAX_ITEMS)
    }

    private fun Element.field(name: String): String? =
        children().firstOrNull { it.tagName().equals(name, ignoreCase = true) }?.text()?.trim()?.ifEmpty { null }

    private fun isoInstant(value: String): Long? = try {
        OffsetDateTime.parse(value).toInstant().toEpochMilli()
    } catch (_: DateTimeParseException) {
        null
    }
}
