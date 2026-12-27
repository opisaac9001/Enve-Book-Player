package com.enve.app.webimport

import com.enve.app.data.fileimport.WebStoryFollowKind
import com.enve.app.webimport.WebStoryImportException.Reason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.File
import java.time.Instant
import java.util.UUID

internal class WebStoryImporter(
    client: OkHttpClient = WebPageFetcher.defaultClient(),
    private val limits: WebStoryLimits = WebStoryLimits(),
    private val requestSpacingMs: Long = 500,
) {
    private val fetcher = WebPageFetcher(client, limits)
    private val forum = ForumReaderCollector(fetcher, limits, requestSpacingMs)

    suspend fun preview(
        input: String,
        workDir: File,
        onProgress: (WebStoryImportProgress) -> Unit = {},
    ): WebStoryPreview = withContext(Dispatchers.IO) {
        val url = WebStoryUrls.parseInput(input)
        val budget = WebFetchBudget(limits)
        AO3Source.route(url)?.let { source ->
            return@withContext source.content(fetcher.fetchDocument(source.workUrl, budget, source.workUrl), limits.maxChapters)
        }
        val fictionId = WebStoryUrls.royalRoadFictionId(url)
        if (fictionId != null) return@withContext royalRoad(url, fictionId, budget)
        ForumReaderSource.route(url)?.let { route -> return@withContext forumStory(route, budget, onProgress) }
        when (val fetched = fetcher.fetchEntry(url, budget, workDir)) {
            is WebFetched.Html -> previewHtml(fetched, budget)
            is WebFetched.Text -> previewText(fetched)
            is WebFetched.Feed -> {
                val posts = WebFeeds.parse(fetched.xml, fetched.url)
                val latest = posts.maxByOrNull { it.publishedAt ?: 0L } ?: throw WebStoryImportException(Reason.FEED_UNREADABLE)
                val post = fetcher.fetchDocument(latest.link, budget, origin = null)
                val metadata = WebStoryExtractor.metadata(post.document, post.url)
                WebStoryPreview.Page(metadata, snapshot(post.document, post.url, metadata.title), fetched.url, fromFeed = true)
            }
            is WebFetched.Ebook -> WebStoryPreview.Download(fileMetadata(fetched.url), fetched.file, fetched.format)
        }
    }

    suspend fun previewCaptured(url: String, html: String): WebStoryPreview = withContext(Dispatchers.Default) {
        val pageUrl = WebStoryUrls.parseInput(url)
        AO3Source.route(pageUrl)?.let { source ->
            return@withContext withContext(Dispatchers.IO) {
                source.content(fetcher.fetchDocument(source.workUrl, WebFetchBudget(limits), source.workUrl), limits.maxChapters)
            }
        }
        if (html.length > limits.maxPageBytes) throw WebStoryImportException(Reason.TOO_LARGE)
        val doc = Jsoup.parse(html, pageUrl.toString())
        val chapterId = WebStoryUrls.chapterId(pageUrl)
        val fictionId = WebStoryUrls.royalRoadFictionId(pageUrl)
        if (WebStoryExtractor.chapterLinks(doc, pageUrl, fictionId).isNotEmpty()) {
            val current = chapterId?.let { snapshot(doc, pageUrl, null) }
            return@withContext serial(WebFetched.Html(pageUrl, doc), WebFetchBudget(limits), fictionId, chapterId, current)
        }
        val metadata = WebStoryExtractor.metadata(doc, pageUrl)
        WebStoryPreview.Page(metadata, snapshot(doc, pageUrl, metadata.title))
    }

    suspend fun previewPage(url: HttpUrl): WebStoryPreview.Page = withContext(Dispatchers.IO) {
        val page = fetcher.fetchDocument(url, WebFetchBudget(limits), origin = null)
        val metadata = WebStoryExtractor.metadata(page.document, page.url)
        WebStoryPreview.Page(metadata, snapshot(page.document, page.url, metadata.title))
    }

    suspend fun import(
        preview: WebStoryPreview,
        scope: WebStoryScope,
        workDir: File,
        follow: Boolean = false,
        range: IntRange? = null,
        saveImages: Boolean = false,
        onProgress: (WebStoryImportProgress) -> Unit,
    ): WebStoryImportResult = withContext(Dispatchers.IO) {
        val images = if (saveImages) StoryImageCollector() else null
        when (preview) {
            is WebStoryPreview.Download -> WebStoryImportResult(preview.file, preview.metadata.title, chapters = 0)
            is WebStoryPreview.Page -> {
                val feed = preview.feedUrl?.takeIf { follow }
                val result = buildEpub(preview.metadata, workDir, feed?.let { WebStoryFollowKind.FEED }) { writer ->
                    images?.collect(preview.page.bodyXhtml, writer::addIllustration)
                    writer.addChapter(
                        preview.metadata.title,
                        preview.page.bodyXhtml,
                        preview.metadata.language,
                        preview.page.url,
                        feed?.let { WebFeeds.key(preview.page.url.toString()) },
                    )
                    onProgress(WebStoryImportProgress(1, 1))
                }
                result.copy(follow = feed?.let { seed(WebStoryFollowKind.FEED, preview.metadata, it, 1, emptyList(), locked = false) })
            }
            is WebStoryPreview.Collected -> {
                val series = preview.series
                val result = buildEpub(preview.metadata, workDir, series.kind, series.perPage) { writer ->
                    val budget = WebFetchBudget(limits)
                    addCover(writer, preview.metadata.coverUrl, budget)
                    preview.chapters.forEachIndexed { index, chapter ->
                        images?.collect(chapter.page.bodyXhtml, writer::addIllustration)
                        writer.addChapter(chapter.title, chapter.page.bodyXhtml, preview.metadata.language, chapter.page.url, chapter.sourceId)
                        onProgress(WebStoryImportProgress(index + 1, preview.chapters.size))
                    }
                }
                result.copy(
                    follow = seed(
                        series.kind, preview.metadata, series.feedUrl, preview.chapters.size,
                        preview.chapters.mapNotNull { it.publishedAt }, series.locked,
                    ).takeIf { follow },
                )
            }
            is WebStoryPreview.Serial -> {
                val partial = range != null && range != preview.chapters.indices
                val series = preview.series?.takeIf { scope == WebStoryScope.WHOLE_STORY && !partial }
                val fictionId = WebStoryUrls.royalRoadFictionId(preview.metadata.sourceUrl)
                val indices = range ?: preview.indices(scope)
                val total = indices.last - indices.first + 1
                val result = buildEpub(preview.metadata, workDir, series?.kind) { writer ->
                    val budget = WebFetchBudget(limits)
                    if (series != null) addCover(writer, preview.metadata.coverUrl, budget)
                    indices.forEachIndexed { position, index ->
                        val ref = preview.chapters[index]
                        val page = preview.collectedPages[ref.sourceId] ?: if (preview.series?.kind == WebStoryFollowKind.AO3) {
                            throw WebStoryImportException(Reason.STORY_INCOMPLETE)
                        } else if (index == preview.currentIndex && preview.currentPage != null) {
                            preview.currentPage
                        } else {
                            if (position > 0) delay(requestSpacingMs)
                            fetchChapter(ref, budget, preview.metadata.sourceUrl, fictionId)
                        }
                        images?.collect(page.bodyXhtml, writer::addIllustration)
                        writer.addChapter(ref.title, page.bodyXhtml, preview.metadata.language, page.url, ref.sourceId.takeIf { series != null })
                        onProgress(WebStoryImportProgress(position + 1, total))
                    }
                }
                result.copy(
                    follow = series?.takeIf { follow }?.let {
                        seed(it.kind, preview.metadata, it.feedUrl, preview.chapters.size, preview.chapters.mapNotNull { ref -> ref.publishedAt }, it.locked)
                    },
                )
            }
        }
    }

    suspend fun fetchChapter(ref: WebStoryChapterRef, budget: WebFetchBudget, origin: HttpUrl, fictionId: String?): WebStoryPage =
        try {
            val page = fetcher.fetchDocument(ref.url, budget, origin)
            if (fictionId != null) {
                RoyalRoadSource.verifyChapter(page.document, page.url, fictionId, ref.sourceId)
            } else if (WebStoryUrls.chapterId(page.url) != ref.sourceId) {
                throw WebStoryImportException(Reason.CHAPTER_MISMATCH)
            }
            snapshot(page.document, page.url, ref.title)
        } catch (e: WebStoryImportException) {
            throw e.forChapter(ref.title)
        }

    suspend fun cover(url: HttpUrl?, budget: WebFetchBudget): WebImage? {
        if (url == null) return null
        return try {
            fetcher.fetchImage(url, budget, MAX_COVER_BYTES)
        } catch (e: CancellationException) {
            throw e
        } catch (_: WebStoryImportException) {
            null
        }
    }

    private suspend fun addCover(writer: WebStoryEpubWriter, url: HttpUrl?, budget: WebFetchBudget) {
        val image = cover(url, budget) ?: return
        writer.addCover(image.format, image.bytes.inputStream(), image.bytes.size.toLong())
    }

    private suspend fun royalRoad(url: HttpUrl, fictionId: String, budget: WebFetchBudget): WebStoryPreview.Serial {
        val index = fetcher.fetchDocument(WebStoryUrls.royalRoadFictionUrl(url, fictionId), budget, origin = null)
        if (WebStoryUrls.royalRoadFictionId(index.url) != fictionId) throw WebStoryImportException(Reason.CHAPTER_MISMATCH)
        val currentId = WebStoryUrls.chapterId(url)
        val chapters = RoyalRoadSource.chapters(index.document, index.url, fictionId)
        val preview = if (chapters == null) {
            serial(index, budget, fictionId, currentId, currentPage = null)
        } else {
            WebStoryPreview.Serial(
                metadata = WebStoryExtractor.metadata(index.document, index.url),
                chapters = chapters,
                currentIndex = currentIndex(chapters, currentId),
                currentPage = null,
            )
        }
        return preview.copy(
            metadata = preview.metadata.copy(coverUrl = RoyalRoadSource.coverUrl(index.document)),
            series = WebStorySeries(WebStoryFollowKind.ROYAL_ROAD, RoyalRoadSource.feedUrl(index.url, fictionId)),
        )
    }

    private suspend fun forumStory(
        route: ForumReaderSource.Route,
        budget: WebFetchBudget,
        onProgress: (WebStoryImportProgress) -> Unit,
    ): WebStoryPreview.Collected {
        val walk = forum.collect(route, startPage = 1, budget, onProgress)
        if (walk.chapters.size != walk.expectedChapters) throw WebStoryImportException(Reason.STORY_INCOMPLETE)
        val source = route.page(1)
        return WebStoryPreview.Collected(
            metadata = WebStoryMetadata(walk.title, walk.author, description = null, language = "und", sourceUrl = source),
            chapters = walk.chapters,
            series = WebStorySeries(
                kind = WebStoryFollowKind.FORUM,
                feedUrl = route.feedUrl,
                perPage = if (walk.lastPage > 1) walk.firstPageCount else 0,
                locked = walk.locked,
            ),
        )
    }

    private suspend fun previewHtml(page: WebFetched.Html, budget: WebFetchBudget): WebStoryPreview {
        val doc = page.document
        val chapterId = WebStoryUrls.chapterId(page.url)
        if (WebStoryExtractor.chapterLinks(doc, page.url, fictionId = null).isNotEmpty()) {
            return serial(page, budget, null, chapterId, chapterId?.let { snapshot(doc, page.url, null) })
        }
        val metadata = WebStoryExtractor.metadata(doc, page.url)
        val current = snapshot(doc, page.url, metadata.title)
        val parent = chapterId?.let { WebStoryExtractor.parentIndex(doc) }
            ?.toHttpUrlOrNull()
            ?.let(WebStoryUrls::withoutFragment)
            ?.takeIf { WebStoryUrls.sameOrigin(it, page.url) }
            ?: return WebStoryPreview.Page(metadata, current, WebFeeds.discover(doc))
        return serial(fetcher.fetchDocument(parent, budget, origin = page.url), budget, null, chapterId, current)
    }

    private suspend fun serial(
        first: WebFetched.Html,
        budget: WebFetchBudget,
        fictionId: String?,
        currentId: String?,
        currentPage: WebStoryPage?,
    ): WebStoryPreview.Serial {
        val origin = first.url
        val chapters = LinkedHashMap<String, WebStoryChapterRef>()
        val visited = HashSet<HttpUrl>()
        var page = first
        while (true) {
            if (!visited.add(page.url)) throw WebStoryImportException(Reason.INDEX_INCOMPLETE)
            for (link in WebStoryExtractor.chapterLinks(page.document, page.url, fictionId)) {
                if (link.id in chapters) continue
                if (chapters.size >= limits.maxChapters) throw WebStoryImportException(Reason.STORY_TOO_LARGE)
                chapters[link.id] = WebStoryChapterRef(link.title ?: "Chapter ${chapters.size + 1}", link.url, link.id)
            }
            val next = WebStoryExtractor.nextIndexPage(page.document) ?: break
            val nextUrl = next.toHttpUrlOrNull()
                ?.let(WebStoryUrls::withoutFragment)
                ?.takeIf { WebStoryUrls.sameOrigin(it, origin) && it !in visited }
                ?: throw WebStoryImportException(Reason.INDEX_INCOMPLETE)
            if (visited.size >= limits.maxIndexPages) throw WebStoryImportException(Reason.STORY_TOO_LARGE)
            delay(requestSpacingMs)
            page = fetcher.fetchDocument(nextUrl, budget, origin)
        }
        if (chapters.isEmpty()) throw WebStoryImportException(Reason.NO_CHAPTERS)
        val list = chapters.values.toList()
        return WebStoryPreview.Serial(
            metadata = WebStoryExtractor.metadata(first.document, first.url),
            chapters = list,
            currentIndex = currentIndex(list, currentId),
            currentPage = currentPage,
        )
    }

    private fun currentIndex(chapters: List<WebStoryChapterRef>, currentId: String?): Int? = currentId?.let { id ->
        chapters.indexOfFirst { it.sourceId == id }.takeIf { it >= 0 } ?: throw WebStoryImportException(Reason.CHAPTER_NOT_IN_INDEX)
    }

    private fun previewText(text: WebFetched.Text): WebStoryPreview.Page {
        val body = text.text.split(blankLine).mapNotNull { block ->
            block.lines()
                .map { WebStoryEpubWriter.escape(it.trim()) }
                .filter { it.isNotEmpty() }
                .takeIf { it.isNotEmpty() }
                ?.joinToString("<br />", prefix = "<p>", postfix = "</p>")
        }
        if (body.isEmpty()) throw WebStoryImportException(Reason.NO_CONTENT)
        return WebStoryPreview.Page(fileMetadata(text.url), WebStoryPage(text.url, body.joinToString("")))
    }

    private fun fileMetadata(url: HttpUrl) = WebStoryMetadata(
        title = WebStorySanitizer.plainText(url.pathSegments.lastOrNull()?.substringBeforeLast('.'), MAX_TITLE_LENGTH) ?: url.host,
        author = null,
        description = null,
        language = "und",
        sourceUrl = url,
    )

    private fun snapshot(doc: Document, url: HttpUrl, title: String?): WebStoryPage {
        val body = WebStorySanitizer.sanitize(WebStoryExtractor.content(doc), url, WebStoryExtractor.hiddenClasses(doc), title)
            ?: throw WebStoryImportException(Reason.NO_CONTENT)
        return WebStoryPage(url, body)
    }

    private fun seed(
        kind: WebStoryFollowKind,
        metadata: WebStoryMetadata,
        feedUrl: HttpUrl?,
        chapters: Int,
        publishedAt: List<Long>,
        locked: Boolean,
    ) = WebStoryFollowSeed(kind, metadata.title, metadata.sourceUrl, feedUrl, chapters, publishedAt, locked)

    private inline fun buildEpub(
        metadata: WebStoryMetadata,
        workDir: File,
        follow: WebStoryFollowKind?,
        perPage: Int = 0,
        write: (WebStoryEpubWriter) -> Unit,
    ): WebStoryImportResult {
        workDir.mkdirs()
        val file = File(workDir, "${UUID.randomUUID()}.epub")
        try {
            val chapters = WebStoryEpubWriter(file, limits.maxEpubBytes).use { writer ->
                write(writer)
                writer.finish(metadata, Instant.now(), follow, perPage)
                writer.chapterCount
            }
            return WebStoryImportResult(file, metadata.title, chapters)
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
    }

    private companion object {
        const val MAX_TITLE_LENGTH = 300
        const val MAX_COVER_BYTES = 5L * 1024 * 1024
        val blankLine = Regex("\\r?\\n[ \\t]*\\r?\\n")
    }
}
