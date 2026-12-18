package com.enve.app.webimport

import com.enve.app.webimport.WebStoryImportException.Reason
import kotlinx.coroutines.delay
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

internal object ForumReaderSource {
    const val MAX_PAGES = 250
    private const val MAX_TITLE_LENGTH = 300
    private val hosts = setOf("forums.spacebattles.com", "forums.sufficientvelocity.com")
    private val readerPath = Regex("^/threads/([^/]+)/reader(?:/page-([1-9]\\d{0,3}))?/?$", RegexOption.IGNORE_CASE)
    private val threadName = Regex("^[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N}._-]*\\.\\d{1,15}$")
    private val category = Regex("[1-9]\\d{0,8}")
    private val postId = Regex("post-(\\d{1,15})")
    private val threadmarkCount = Regex("Statistics\\s*\\(\\s*([\\d,]+)\\s+threadmarks?\\b", RegexOption.IGNORE_CASE)
    private val pageOf = Regex("^(\\d+)\\s+of\\s+(\\d+)$", RegexOption.IGNORE_CASE)

    data class Route(
        val origin: HttpUrl,
        val thread: String,
        val category: String,
        val explicitCategory: Boolean,
        val page: Int,
    ) {
        fun page(number: Int): HttpUrl = origin.newBuilder()
            .addPathSegment("threads")
            .addPathSegment(thread)
            .addPathSegment("reader")
            .apply { if (number > 1) addPathSegment("page-$number") else addPathSegment("") }
            .apply { if (explicitCategory) addQueryParameter("threadmark_category", category) }
            .build()

        val feedUrl: HttpUrl
            get() = origin.newBuilder()
                .addPathSegment("threads")
                .addPathSegment(thread)
                .addPathSegment("threadmarks.rss")
                .addQueryParameter("threadmark_category", category)
                .build()
    }

    class ReaderPage(
        val title: String,
        val posts: List<WebStoryCollectedChapter>,
        val author: String?,
        val expectedChapters: Int?,
        val nextPage: Int?,
        val lastPage: Int?,
        val locked: Boolean,
    )

    class Walk(
        val title: String,
        val author: String?,
        val chapters: List<WebStoryCollectedChapter>,
        val expectedChapters: Int,
        val firstPage: Int,
        val lastPage: Int,
        val firstPageCount: Int,
        val locked: Boolean,
    )

    fun route(url: HttpUrl, strictQuery: Boolean = false): Route? {
        if (url.host !in hosts) return null
        val path = "/" + url.pathSegments.joinToString("/")
        val match = readerPath.find(path)
        if (match == null) {
            if (Regex("/reader(/|$)", RegexOption.IGNORE_CASE).containsMatchIn(path)) throw WebStoryImportException(Reason.UNSUPPORTED)
            return null
        }
        val thread = match.groupValues[1]
        if (!threadName.matches(thread)) throw WebStoryImportException(Reason.INVALID_URL)
        val categories = url.queryParameterValues("threadmark_category")
        if (categories.size > 1 || categories.any { it == null || !category.matches(it) }) throw WebStoryImportException(Reason.INVALID_URL)
        if (strictQuery && url.queryParameterNames.any { it != "threadmark_category" }) throw WebStoryImportException(Reason.PAGINATION)
        val origin = HttpUrl.Builder().scheme(url.scheme).host(url.host).port(url.port).build()
        return Route(origin, thread, categories.firstOrNull() ?: "1", categories.isNotEmpty(), match.groupValues[2].toIntOrNull() ?: 1)
    }

    fun parsePage(doc: Document, route: Route): ReaderPage {
        val posts = doc.select("article.message--post").filter { it.parent()?.closest("article.message--post") == null }
        if (posts.isEmpty()) throw WebStoryImportException(Reason.NO_CHAPTERS)
        val panels = doc.select(".js-threadmarkTabPanes > .is-active[role=tabpanel], [role=tabpanel].is-active[aria-labelledby^=threadmark-category-]")
        panels.forEach { panel ->
            val panelCategory = Regex("threadmark-category-(\\d+)").find(panel.attr("aria-labelledby"))?.groupValues?.get(1)
            if (panelCategory != null && panelCategory != route.category) throw WebStoryImportException(Reason.PAGINATION)
        }
        val counts = (panels.ifEmpty { listOf(doc.body()) }).flatMap { region ->
            threadmarkCount.findAll(region.text()).map { it.groupValues[1].replace(",", "").toIntOrNull() ?: -1 }.toList()
        }
        if (counts.any { it < 1 } || counts.toSet().size > 1) throw WebStoryImportException(Reason.STORY_INCOMPLETE)
        val hidden = WebStoryExtractor.hiddenClasses(doc)
        var author: String? = null
        val chapters = posts.map { post ->
            val id = post.attr("data-content").takeIf(postId::matches) ?: throw WebStoryImportException(Reason.STORY_INCOMPLETE)
            post.classNames().firstOrNull { it.startsWith("threadmark-category-") }?.let {
                if (it != "threadmark-category-${route.category}") throw WebStoryImportException(Reason.PAGINATION)
            }
            val body = post.selectFirst(".message-body .bbWrapper")
            val title = WebStorySanitizer.plainText(post.selectFirst(".threadmarkLabel")?.text(), MAX_TITLE_LENGTH)
            if (body == null || title == null) throw WebStoryImportException(Reason.STORY_INCOMPLETE)
            val url = route.origin.newBuilder().addPathSegment("posts").addPathSegment(id.removePrefix("post-")).addPathSegment("").build()
            val xhtml = WebStorySanitizer.sanitize(body, url, hidden, title)
                ?: throw WebStoryImportException(Reason.NO_CONTENT).forChapter(title)
            if (author == null) author = WebStorySanitizer.plainText(post.attr("data-author"), MAX_TITLE_LENGTH)
            WebStoryCollectedChapter(id, title, WebStoryPage(url, xhtml), post.publishedAt())
        }
        val pagination = pagination(doc, route)
        return ReaderPage(
            title = WebStorySanitizer.plainText(doc.selectFirst(".p-title-value")?.text() ?: doc.title(), MAX_TITLE_LENGTH) ?: route.thread,
            posts = chapters,
            author = author,
            expectedChapters = counts.firstOrNull(),
            nextPage = pagination.first,
            lastPage = pagination.second,
            locked = doc.selectFirst(".blockStatus-message--locked") != null,
        )
    }

    private fun pagination(doc: Document, route: Route): Pair<Int?, Int?> {
        fun resolve(element: Element): Route {
            val href = element.absUrl("href").toHttpUrlOrNull() ?: throw WebStoryImportException(Reason.PAGINATION)
            return sameReader(href, route)
        }
        val nextPages = doc.select("link[rel~=(?i)(^|\\s)next(\\s|$)], a[rel~=(?i)(^|\\s)next(\\s|$)], .pageNav-jump--next[href], .pageNavSimple-el--next[href]")
            .map { resolve(it).page }
        if (nextPages.any { it != route.page + 1 }) throw WebStoryImportException(Reason.PAGINATION)
        val lastSelector = ".pageNavSimple-el--last[href], .pageNav-jump--last[href], link[rel~=(?i)(^|\\s)last(\\s|$)], a[rel~=(?i)(^|\\s)last(\\s|$)]"
        val navigation = doc.select(".pageNav-page a[href], $lastSelector").map { resolve(it).page }
        val lastPages = doc.select(lastSelector).map { resolve(it).page }.toMutableList()
        doc.select(".pageNavSimple-el--current").forEach { current ->
            pageOf.find(current.text().trim())?.let { match ->
                if (match.groupValues[1].toInt() != route.page) throw WebStoryImportException(Reason.PAGINATION)
                lastPages += match.groupValues[2].toInt()
            }
        }
        if (lastPages.any { it < route.page } || lastPages.toSet().size > 1) throw WebStoryImportException(Reason.PAGINATION)
        val lastPage = lastPages.firstOrNull()
        val visibleMax = (navigation + listOfNotNull(lastPage) + route.page).max()
        if (nextPages.isEmpty() && visibleMax > route.page) throw WebStoryImportException(Reason.PAGINATION)
        if (lastPage == route.page && nextPages.isNotEmpty()) throw WebStoryImportException(Reason.PAGINATION)
        if (visibleMax > MAX_PAGES) throw WebStoryImportException(Reason.STORY_TOO_LARGE)
        return nextPages.firstOrNull() to lastPage
    }

    fun sameReader(url: HttpUrl, expected: Route): Route {
        val actual = route(url, strictQuery = true)
        if (actual == null || actual.origin != expected.origin || actual.thread != expected.thread || actual.category != expected.category) {
            throw WebStoryImportException(Reason.PAGINATION)
        }
        return actual
    }

    private fun Element.publishedAt(): Long? {
        val time = selectFirst("time[datetime]") ?: return null
        return time.attr("data-timestamp").toLongOrNull()?.takeIf { it > 0 }?.times(1_000)
            ?: RoyalRoadSource.rfcInstant(time.attr("datetime"))
    }
}

internal class ForumReaderCollector(
    private val fetcher: WebPageFetcher,
    private val limits: WebStoryLimits,
    private val requestSpacingMs: Long,
) {
    suspend fun collect(
        route: ForumReaderSource.Route,
        startPage: Int,
        budget: WebFetchBudget,
        onProgress: (WebStoryImportProgress) -> Unit = {},
    ): ForumReaderSource.Walk {
        require(startPage in 1..ForumReaderSource.MAX_PAGES)
        val chapters = LinkedHashMap<String, WebStoryCollectedChapter>()
        var page = startPage
        var title: String? = null
        var author: String? = null
        var expected: Int? = null
        var lastPage: Int? = null
        var locked = false
        var firstPageCount = 0
        while (true) {
            if (page > startPage) delay(requestSpacingMs)
            val requested = route.page(page)
            val fetched = fetcher.fetchDocument(requested, budget, origin = route.origin)
            if (ForumReaderSource.sameReader(fetched.url, route).page != page) throw WebStoryImportException(Reason.PAGINATION)
            val reader = ForumReaderSource.parsePage(fetched.document, route.copy(page = page))
            title = title ?: reader.title
            author = author ?: reader.author
            locked = locked || reader.locked
            reader.expectedChapters?.let {
                if (expected != null && expected != it) throw WebStoryImportException(Reason.PAGINATION)
                expected = it
            }
            reader.lastPage?.let {
                if (lastPage != null && lastPage != it) throw WebStoryImportException(Reason.PAGINATION)
                lastPage = it
            }
            var added = 0
            for (post in reader.posts) {
                val previous = chapters[post.sourceId]
                if (previous != null) {
                    if (previous.title != post.title || previous.page.bodyXhtml != post.page.bodyXhtml) throw WebStoryImportException(Reason.PAGINATION)
                    continue
                }
                if (chapters.size >= limits.maxChapters) throw WebStoryImportException(Reason.STORY_TOO_LARGE)
                chapters[post.sourceId] = post
                added++
            }
            if (added == 0) throw WebStoryImportException(Reason.PAGINATION)
            if (page == startPage) firstPageCount = chapters.size
            expected?.let { if (chapters.size > it) throw WebStoryImportException(Reason.STORY_INCOMPLETE) }
            onProgress(WebStoryImportProgress(page - startPage + 1, (lastPage ?: page) - startPage + 1))
            val next = reader.nextPage ?: break
            if (next != page + 1 || next > ForumReaderSource.MAX_PAGES) throw WebStoryImportException(Reason.PAGINATION)
            page = next
        }
        lastPage?.let { if (it != page) throw WebStoryImportException(Reason.STORY_INCOMPLETE) }
        return ForumReaderSource.Walk(
            title = checkNotNull(title),
            author = author,
            chapters = chapters.values.toList(),
            expectedChapters = expected ?: throw WebStoryImportException(Reason.STORY_INCOMPLETE),
            firstPage = startPage,
            lastPage = page,
            firstPageCount = firstPageCount,
            locked = locked,
        )
    }
}
