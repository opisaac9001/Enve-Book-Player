package com.enve.app.webimport

import com.enve.app.webimport.WebStoryImportException.Reason
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.parser.Parser
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

internal object RoyalRoadSource {
    private const val MAX_TITLE_LENGTH = 300
    private val hosts = setOf("royalroad.com", "www.royalroad.com")
    private val path = Regex(
        "^/fiction/([1-9]\\d{0,14})(?:/((?!chapter(?:/|$))[^/]+))?(?:/chapter/([1-9]\\d{0,14})(?:/[^/]+)?)?/?$",
        RegexOption.IGNORE_CASE,
    )
    private val shortChapter = Regex("^/fiction/chapter/([1-9]\\d{0,14})/?$")
    private val chaptersScript = Regex("(?:^|\\n)\\s*window\\.chapters\\s*=\\s*(\\[[\\s\\S]*?])\\s*;(?=\\s*(?:\\n|$))")

    data class Route(val fictionId: String, val chapterId: String?)

    class FeedChapter(val id: String, val title: String, val publishedAt: Long?)

    fun route(url: HttpUrl): Route? {
        if (url.host !in hosts) return null
        val match = path.find(url.encodedPath) ?: return null
        return Route(match.groupValues[1], match.groupValues[3].ifEmpty { null })
    }

    fun feedUrl(fiction: HttpUrl, fictionId: String): HttpUrl =
        fiction.newBuilder().encodedPath("/syndication/$fictionId").query(null).fragment(null).build()

    fun chapters(doc: Document, page: HttpUrl, fictionId: String): List<WebStoryChapterRef>? {
        val script = doc.select("script:not([src])").firstNotNullOfOrNull { chaptersScript.find(it.data())?.groupValues?.get(1) }
            ?: return null
        val entries = try {
            Json.parseToJsonElement(script) as? JsonArray
        } catch (_: SerializationException) {
            null
        } ?: throw WebStoryImportException(Reason.INDEX_INCOMPLETE)
        val seen = HashSet<String>()
        val chapters = entries.mapNotNull { element ->
            val item = element as? JsonObject ?: throw WebStoryImportException(Reason.INDEX_INCOMPLETE)
            val rawUrl = item.string("url")
            val hidden = item.primitive("isUnlocked")?.booleanOrNull == false ||
                item.primitive("visible")?.intOrNull == 0 ||
                (item.primitive("hiddenCount")?.intOrNull ?: 0) > 0 && rawUrl == null
            if (hidden) return@mapNotNull null
            val id = item.primitive("id")?.longOrNull?.takeIf { it > 0 }?.toString()
            val url = rawUrl?.let(page::resolve)?.let(WebStoryUrls::withoutFragment)
            val title = WebStorySanitizer.plainText(item.string("title"), MAX_TITLE_LENGTH)
            val route = url?.let(::route)
            if (id == null || url == null || title == null || !WebStoryUrls.sameOrigin(url, page) ||
                route?.fictionId != fictionId || route.chapterId != id || !seen.add(id)
            ) {
                throw WebStoryImportException(Reason.INDEX_INCOMPLETE)
            }
            WebStoryChapterRef(title, url, id, item.string("date")?.let(::isoInstant))
        }
        if (chapters.isEmpty()) throw WebStoryImportException(Reason.NO_CHAPTERS)
        return chapters
    }

    fun verifyChapter(doc: Document, pageUrl: HttpUrl, fictionId: String, chapterId: String) {
        val canonical = doc.selectFirst("link[rel~=(?i)(^|\\s)canonical(\\s|$)][href]")?.absUrl("href")
        val addresses = listOfNotNull(pageUrl, canonical?.let { it.toHttpUrlOrNull() ?: throw WebStoryImportException(Reason.CHAPTER_MISMATCH) })
        for (address in addresses) {
            val route = route(address)
            if (route == null || route.fictionId != fictionId || route.chapterId != chapterId) {
                throw WebStoryImportException(Reason.CHAPTER_MISMATCH)
            }
        }
        if (doc.select(".chapter-content").size != 1) throw WebStoryImportException(Reason.NO_CONTENT)
    }

    fun coverUrl(doc: Document): HttpUrl? =
        (doc.selectFirst("meta[property=og:image][content]")?.absUrl("content")?.ifBlank { null }
            ?: doc.selectFirst(".fic-header img.thumbnail[src], .fiction-info img.thumbnail[src]")?.absUrl("src"))
            ?.toHttpUrlOrNull()
            ?.takeIf { it.username.isEmpty() && it.password.isEmpty() }

    fun parseFeed(xml: String, feedUrl: HttpUrl, fictionId: String): List<FeedChapter> {
        val doc = Jsoup.parse(xml, feedUrl.toString(), Parser.xmlParser())
        val channel = doc.selectFirst("rss > channel") ?: throw WebStoryImportException(Reason.FEED_UNREADABLE)
        val channelLink = channel.children().firstOrNull { it.tagName() == "link" }?.text()?.let(feedUrl::resolve)
        if (channelLink == null || !sameFeed(channelLink, feedUrl, fictionId)) throw WebStoryImportException(Reason.FEED_UNREADABLE)
        val prefix = (channel.children().firstOrNull { it.tagName() == "title" }?.text()?.trim().orEmpty()) + " - "
        val seen = HashSet<String>()
        val chapters = channel.children().filter { it.tagName() == "item" }.map { item ->
            val field = { name: String -> item.children().firstOrNull { it.tagName() == name }?.text()?.trim() }
            val link = field("link")?.let(feedUrl::resolve)
            val id = link?.let { url ->
                shortChapter.find(url.encodedPath)?.groupValues?.get(1)
                    ?: route(url)?.takeIf { it.fictionId == fictionId }?.chapterId
            }
            val title = field("title").orEmpty()
            if (link == null || id == null || !WebStoryUrls.sameOrigin(link, feedUrl) || field("guid") != id ||
                !seen.add(id) || !title.startsWith(prefix) || title.length == prefix.length
            ) {
                throw WebStoryImportException(Reason.FEED_UNREADABLE)
            }
            val heading = WebStorySanitizer.plainText(title.substring(prefix.length), MAX_TITLE_LENGTH)
                ?: throw WebStoryImportException(Reason.FEED_UNREADABLE)
            FeedChapter(id, heading, field("pubDate")?.let(::rfcInstant))
        }
        if (chapters.isEmpty()) throw WebStoryImportException(Reason.FEED_UNREADABLE)
        return chapters.reversed()
    }

    private fun sameFeed(url: HttpUrl, feed: HttpUrl, fictionId: String): Boolean =
        WebStoryUrls.sameOrigin(url, feed) && url.query == null &&
            url.encodedPath.trimEnd('/') in setOf("/syndication/$fictionId", "/fiction/syndication/$fictionId")

    private fun JsonObject.primitive(key: String): JsonPrimitive? = get(key) as? JsonPrimitive

    private fun JsonObject.string(key: String): String? = primitive(key)?.takeIf { it.isString }?.contentOrNull

    private fun isoInstant(value: String): Long? = try {
        Instant.parse(value).toEpochMilli()
    } catch (_: DateTimeParseException) {
        null
    }

    fun rfcInstant(value: String): Long? = try {
        ZonedDateTime.parse(value.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
    } catch (_: DateTimeParseException) {
        null
    }
}
