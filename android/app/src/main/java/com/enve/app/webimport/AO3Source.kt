package com.enve.app.webimport

import com.enve.app.data.fileimport.WebStoryFollowKind
import com.enve.app.webimport.WebStoryImportException.Reason
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.time.LocalDate
import java.time.ZoneId

internal class AO3Source private constructor(val workId: String, val chapterId: String?) {
    val workUrl = "https://archiveofourown.org/works/$workId?view_full_work=true".toHttpUrl()
    val indexUrl = "https://archiveofourown.org/works/$workId/navigate".toHttpUrl()

    companion object {
        private val hosts = setOf("archiveofourown.org", "www.archiveofourown.org", "ao3.org")
        private val path = Regex("/works/([1-9][0-9]{0,14})(?:/chapters/([1-9][0-9]{0,14})|/navigate)?/?")
        private val indexLabel = Regex("""([0-9]+)\.\s+(.+)""")
        private val chapterLabel = Regex("""Chapter\s+([0-9]+)(?:\s*:\s*(.*))?""", RegexOption.IGNORE_CASE)
        private val countLabel = Regex("""([0-9,]+)\s*/\s*(?:[0-9,]+|\?)""")

        fun route(url: HttpUrl): AO3Source? {
            if (url.host !in hosts || url.port != HttpUrl.defaultPort(url.scheme) ||
                url.username.isNotEmpty() || url.password.isNotEmpty()
            ) return null
            val match = path.matchEntire(url.encodedPath) ?: return null
            return AO3Source(match.groupValues[1], match.groups[2]?.value)
        }

        private fun published(element: Element?): Long? {
            val date = element?.text()?.trim(' ', '(', ')') ?: return null
            return runCatching { LocalDate.parse(date).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrNull()
        }
    }

    private fun verify(page: WebFetched.Html, expected: HttpUrl): Document {
        val doc = page.document
        if (page.url != expected || doc.selectFirst("#main .caution, #main form[action*='/users/login'] input[type=password]") != null) {
            throw WebStoryImportException(Reason.AO3_RESTRICTED)
        }
        return doc
    }

    private fun link(element: Element?, seen: MutableSet<String>): HttpUrl {
        val url = element?.attr("href")?.let(workUrl::resolve) ?: throw WebStoryImportException(Reason.INDEX_INCOMPLETE)
        val target = route(url) ?: throw WebStoryImportException(Reason.CHAPTER_MISMATCH)
        val id = target.chapterId
        if (id == null || target.workId != workId || !WebStoryUrls.sameOrigin(workUrl, url) || !seen.add(id)) {
            throw WebStoryImportException(Reason.CHAPTER_MISMATCH)
        }
        return "https://archiveofourown.org/works/$workId/chapters/$id".toHttpUrl()
    }

    fun index(page: WebFetched.Html, limit: Int): List<WebStoryChapterRef> {
        val doc = verify(page, indexUrl)
        val rows = doc.select("ol.chapter.index").singleOrNull()?.children()
            ?: throw WebStoryImportException(Reason.NO_CHAPTERS)
        if (rows.isEmpty()) throw WebStoryImportException(Reason.NO_CHAPTERS)
        if (rows.size > limit) throw WebStoryImportException(Reason.STORY_TOO_LARGE)
        val seen = mutableSetOf<String>()
        return rows.mapIndexed { i, row ->
            val anchor = row.selectFirst("a[href]")
            val match = indexLabel.matchEntire(anchor?.text().orEmpty())
            if (row.tagName() != "li" || match == null || match.groupValues[1].toIntOrNull() != i + 1) {
                throw WebStoryImportException(Reason.INDEX_INCOMPLETE)
            }
            val url = link(anchor, seen)
            WebStoryChapterRef(match.groupValues[2].trim().take(300), url, url.pathSegments.last(), published(row.selectFirst(".datetime")))
        }
    }

    fun content(
        page: WebFetched.Html,
        limit: Int,
        index: List<WebStoryChapterRef>? = null,
        single: Int? = null,
    ): WebStoryPreview.Serial {
        val expectedUrl = if (single == null) workUrl else index?.getOrNull(single)?.url
            ?: throw WebStoryImportException(Reason.INDEX_INCOMPLETE)
        val doc = verify(page, expectedUrl)
        val count = countLabel.matchEntire(doc.selectFirst("dd.chapters")?.text().orEmpty())
            ?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull()
            ?: throw WebStoryImportException(Reason.NO_CHAPTERS)
        if (count > limit) throw WebStoryImportException(Reason.STORY_TOO_LARGE)
        val title = WebStorySanitizer.plainText(doc.selectFirst("#workskin > .preface h2.title")?.text(), 300)
            ?: throw WebStoryImportException(Reason.NO_CONTENT)
        val author = WebStorySanitizer.plainText(doc.selectFirst("#workskin > .preface .byline")?.text(), 200)
        val metadata = WebStoryMetadata(title, author, null, WebStoryExtractor.metadata(doc, workUrl).language, workUrl)
        val root = doc.select("#workskin #chapters").singleOrNull() ?: throw WebStoryImportException(Reason.NO_CONTENT)
        val wrappers = root.children().filter { it.hasClass("chapter") }
        val standalone = count == 1 && wrappers.isEmpty()
        val sections = if (standalone) listOf(root) else wrappers
        if (count < 1 || index != null && count != index.size || sections.size != (if (single == null) count else 1)) {
            throw WebStoryImportException(Reason.STORY_INCOMPLETE)
        }
        val seen = mutableSetOf<String>()
        val hidden = WebStoryExtractor.hiddenClasses(doc)
        val pages = mutableMapOf<String, WebStoryPage>()
        val lastPublished = published(doc.selectFirst("dd.status") ?: doc.selectFirst("dd.published"))
        val refs = sections.mapIndexed { i, section ->
            val offset = single ?: i
            val expected = index?.get(offset)
            val href: HttpUrl
            val label: String
            if (standalone) {
                href = expected?.url ?: workUrl
                label = "Chapter 1"
            } else {
                val heading = section.children().firstOrNull { it.hasClass("preface") }?.selectFirst("h3.title")
                val match = chapterLabel.matchEntire(heading?.text().orEmpty())
                if (match == null || match.groupValues[1].toIntOrNull() != offset + 1 || section.id() != "chapter-${offset + 1}") {
                    throw WebStoryImportException(Reason.INDEX_INCOMPLETE)
                }
                href = link(heading?.selectFirst("a[href]"), seen)
                label = match.groupValues[2].trim().ifEmpty { "Chapter ${offset + 1}" }.take(300)
            }
            if (expected != null && (expected.url != href || expected.title != label)) {
                throw WebStoryImportException(Reason.SOURCE_CHANGED)
            }
            val body = section.children().singleOrNull { it.hasClass("userstuff") } ?: throw WebStoryImportException(Reason.NO_CONTENT)
            body.children().filter { it.hasClass("landmark") }.forEach { it.remove() }
            val html = WebStorySanitizer.sanitize(body, href, hidden, null) ?: throw WebStoryImportException(Reason.NO_CONTENT)
            val id = expected?.sourceId ?: if (standalone) "0" else href.pathSegments.last()
            pages[id] = WebStoryPage(href, html)
            expected ?: WebStoryChapterRef(label, href, id, lastPublished.takeIf { offset == count - 1 })
        }
        val current = chapterId?.let { id ->
            refs.indexOfFirst { route(it.url)?.chapterId == id }.takeIf { it >= 0 }
                ?: throw WebStoryImportException(Reason.CHAPTER_NOT_IN_INDEX)
        }
        return WebStoryPreview.Serial(metadata, refs, current, current?.let { pages[refs[it].sourceId] },
            WebStorySeries(WebStoryFollowKind.AO3, null), pages)
    }
}
