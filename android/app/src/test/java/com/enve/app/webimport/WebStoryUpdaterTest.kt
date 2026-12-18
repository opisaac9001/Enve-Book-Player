package com.enve.app.webimport

import com.enve.app.data.fileimport.ReaderMark
import com.enve.app.data.fileimport.ReaderMarkMove
import com.enve.app.data.fileimport.WebStoryFollow
import com.enve.app.data.fileimport.WebStoryFollowKind
import com.enve.app.data.fileimport.WebStoryFollowStore
import com.enve.app.webimport.WebStoryImportException.Reason
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

class WebStoryUpdaterTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val loopback = InetAddress.getByName("127.0.0.1")
    private val server = MockWebServer()
    private val routes = ConcurrentHashMap<String, (RecordedRequest) -> MockResponse>()
    private val requested: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private lateinit var client: OkHttpClient

    @Volatile
    private var chapters = listOf(1001L, 1002L, 1003L)
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(32) { 3 }
    private val text = "The caravan crossed the salt flats at dawn, and every wheel left a pale scar behind it."

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                requested += path
                return routes[path]?.invoke(request) ?: MockResponse().setResponseCode(404)
            }
        }
        server.start(loopback, 0)
        client = WebPageFetcher.defaultClient().newBuilder()
            .dns(object : Dns {
                override fun lookup(hostname: String) = listOf(loopback)
            })
            .build()
        routes["/fiction/77"] = { html(fictionPage()) }
        routes["/cover.png"] = { MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(png)) }
        (1001L..1010L).forEach { id -> routes[chapterPath(id)] = { html(chapterPage(id)) } }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun newRoyalRoadChaptersAreAppendedWithoutTouchingSavedBytes() = runBlocking {
        val (book, follow) = importStory()
        chapters = chapters + 1004L
        requested.clear()

        val outcome = updater().check(follow, book, folder.newFolder(), thorough = true) as WebStoryUpdater.Outcome.Updated

        assertEquals(1, outcome.added)
        assertEquals(4, outcome.follow.chapterCount)
        assertEquals(1, outcome.follow.newChapters)
        val before = epubEntries(book)
        val after = epubEntries(outcome.file)
        (1..3).forEach { index ->
            val name = "OEBPS/${WebStoryPackage.chapterHref(index - 1)}"
            assertArrayEquals(name, before.getValue(name), after.getValue(name))
        }
        assertTrue(after.text("OEBPS/chapter-0004.xhtml").contains("Text of chapter 1004."))
        val old = manifest(book)
        val new = manifest(outcome.file)
        assertEquals(old.packageId, new.packageId)
        assertEquals(old.chapters, new.chapters.take(3))
        assertEquals(listOf("1001", "1002", "1003", "1004"), new.chapters.map { it.id })
        assertTrue(after.text("OEBPS/content.opf").contains("urn:uuid:${old.packageId}<"))
        val cover = "OEBPS/${checkNotNull(old.cover)}"
        assertArrayEquals(before.getValue(cover), after.getValue(cover))
        assertEquals(listOf(chapterPath(1004)), requested.filter { it.contains("/chapter/") })
        assertFalse(requested.contains("/cover.png"))
    }

    @Test
    fun reorderedRemovedOrInsertedChaptersAreRejected() = runBlocking {
        val (book, follow) = importStory()
        val bytes = book.readBytes()
        val work = folder.newFolder()
        for (changed in listOf(listOf(1002L, 1001L, 1003L, 1004L), listOf(1001L, 1003L, 1004L), listOf(1001L, 1005L, 1002L, 1003L))) {
            chapters = changed
            expectReason(Reason.SOURCE_CHANGED) { updater().check(follow, book, work, thorough = true) }
        }
        assertArrayEquals(bytes, book.readBytes())
        assertTrue(work.walk().none { it.isFile })
    }

    @Test
    fun chapterServedForAnotherIdFailsTheUpdate() = runBlocking {
        val (book, follow) = importStory()
        chapters = chapters + 1004L
        routes[chapterPath(1004)] = { html(chapterPage(1004, canonical = chapterPath(1003))) }
        val work = folder.newFolder()
        expectReason(Reason.CHAPTER_MISMATCH) { updater().check(follow, book, work, thorough = true) }
        assertTrue(work.walk().none { it.isFile })
    }

    @Test
    fun feedWithOnlySavedChaptersSkipsTheIndexAndHonoursTheEtag() = runBlocking {
        val (book, follow) = importStory()
        routes["/syndication/77"] = { request ->
            if (request.getHeader("If-None-Match") == "\"v1\"") {
                MockResponse().setResponseCode(304)
            } else {
                feed(listOf(1002L, 1003L)).setHeader("ETag", "\"v1\"")
            }
        }
        requested.clear()

        val first = updater().check(follow, book, folder.newFolder(), thorough = false) as WebStoryUpdater.Outcome.Current
        assertEquals("\"v1\"", first.follow.etag)
        assertNotNull(first.follow.nextAt)
        val second = updater().check(first.follow, book, folder.newFolder(), thorough = false)
        assertTrue(second is WebStoryUpdater.Outcome.Current)
        assertEquals(listOf("/syndication/77", "/syndication/77"), requested.toList())
    }

    @Test
    fun feedWithAnUnknownChapterTriggersAVerifiedAppend() = runBlocking {
        val (book, follow) = importStory()
        chapters = chapters + 1004L
        routes["/syndication/77"] = { feed(listOf(1003L, 1004L)) }

        val outcome = updater().check(follow, book, folder.newFolder(), thorough = false) as WebStoryUpdater.Outcome.Updated
        assertEquals(1, outcome.added)
        assertEquals(manifest(book).packageId, manifest(outcome.file).packageId)
    }

    @Test
    fun foreignFeedFallsBackToTheVerifiedIndex() = runBlocking {
        val (book, follow) = importStory()
        routes["/syndication/77"] = { feed(listOf(1003L), channelLink = "$base/syndication/78") }
        requested.clear()
        val outcome = updater().check(follow, book, folder.newFolder(), thorough = false)
        assertTrue(outcome is WebStoryUpdater.Outcome.Current)
        assertTrue(requested.contains("/fiction/77"))
    }

    @Test
    fun serviceReplacesTheSameBookAndKeepsUserChoices() = runBlocking {
        val (imported, follow) = importStory()
        val library = File(folder.newFolder("library"), "book.epub")
        imported.copyTo(library)
        val packageId = manifest(library).packageId
        val replaced = mutableListOf<String>()
        val store = WebStoryFollowStore.at(File(folder.newFolder("follows"), "follows.json"))
        val service = WebStoryUpdateService(
            store = store,
            bookFile = { id -> library.takeIf { id == follow.bookId } },
            replaceBook = { id, file ->
                replaced += id
                file.copyTo(library, overwrite = true)
            },
            workDir = folder.newFolder("updates"),
            updater = updater(),
        )
        store.put(follow)
        store.update(follow.bookId) { it.copy(autoCheck = false, filter = "Chapter") }
        chapters = chapters + listOf(1004L, 1005L)

        assertEquals(WebStoryUpdateService.CheckResult.Updated(2), service.checkNow(follow.bookId, thorough = true))
        assertEquals(listOf(follow.bookId), replaced)
        assertEquals(packageId, manifest(library).packageId)
        val saved = checkNotNull(store.get(follow.bookId))
        assertEquals(5, saved.chapterCount)
        assertEquals(2, saved.newChapters)
        assertFalse(saved.autoCheck)
        assertEquals("Chapter", saved.filter)

        assertEquals(WebStoryUpdateService.CheckResult.Current, service.checkNow(follow.bookId, thorough = true))
        service.markSeen(follow.bookId)
        assertEquals(0, checkNotNull(store.get(follow.bookId)).newChapters)
        assertTrue(folder.root.resolve("updates").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun deepCheckRevisesSafelyBacksUpAndRestores() = runBlocking {
        val (imported, follow) = importStory()
        val library = File(folder.newFolder("library"), "book.epub")
        imported.copyTo(library)
        val original = library.readBytes()
        val before = epubEntries(library)
        val store = WebStoryFollowStore.at(File(folder.newFolder("follows"), "follows.json"))
        val highlight = ReaderMark(
            key = "highlight",
            locatorJson = """{"href":"OEBPS/chapter-0001.xhtml","locations":{"progression":0.4,"cssSelector":"p"},"text":{"before":"at dawn, and","highlight":"every wheel left a pale scar","after":"behind it."}}""",
            quote = null, prefix = null, suffix = null, progression = 0.4,
        )
        val bookmark = ReaderMark("reading-position", """{"href":"OEBPS/chapter-0002.xhtml","locations":{"progression":0.2}}""", null, null, null, null)
        val marks = mutableListOf(bookmark, highlight)
        val moves = mutableListOf<List<ReaderMarkMove>>()
        val service = WebStoryUpdateService(
            store = store,
            bookFile = { library },
            replaceBook = { _, file -> file.copyTo(library, overwrite = true) },
            workDir = folder.newFolder("updates"),
            updater = updater(),
            readerMarks = { marks.toList() },
            reviseBook = { _, file, relocated ->
                moves += relocated
                file.copyTo(library, overwrite = true)
            },
            backupDir = File(folder.root, "backups"),
        )
        store.put(follow.copy(newChapters = 1))

        chapters = listOf(1001L, 1003L)
        assertTrue(service.deepCheck(follow.bookId) is WebStoryUpdateService.CheckResult.Failed)
        assertArrayEquals(original, library.readBytes())
        assertFalse(service.hasBackup(follow.bookId))
        assertEquals(0, checkNotNull(store.get(follow.bookId)).failures)

        chapters = listOf(1002L, 1001L, 1004L, 1003L)
        routes[chapterPath(1001)] = { html(chapterPage(1001, body = "A new opening. Text of chapter 1001. $text Then the storm came.")) }
        routes[chapterPath(1002)] = { html(chapterPage(1002, body = "Text of chapter 1002, rewritten from the first word to the last.")) }
        val first = (service.previewEdits(follow.bookId) as WebStoryUpdateService.PreviewResult.Ready).preview
        assertTrue(first.changes.any { it.kind == WebStoryChapterChange.Kind.REVISED })
        assertTrue(first.changes.any { it.kind == WebStoryChapterChange.Kind.ADDED })
        assertArrayEquals(original, library.readBytes())
        marks += highlight.copy(key = "new-note")
        assertTrue(service.applyEdits(first.token) is WebStoryUpdateService.CheckResult.Failed)
        assertArrayEquals(original, library.readBytes())
        assertTrue(service.revisions(follow.bookId).isEmpty())
        marks.removeAt(marks.lastIndex)
        val result = service.deepCheck(follow.bookId) as WebStoryUpdateService.CheckResult.Updated
        assertTrue(service.revisions(follow.bookId).isNotEmpty())

        assertEquals(1, result.added)
        assertEquals(1, result.revised)
        val oldTitle = manifest(imported).chapters[1].title
        assertEquals(listOf(oldTitle), result.kept)
        val revised = manifest(library)
        assertEquals(manifest(imported).packageId, revised.packageId)
        assertEquals(listOf("1002", "1001", "1004", "1003"), revised.chapters.map { it.id })
        assertEquals(listOf("chapter-0002.xhtml", "chapter-0001.xhtml", "chapter-0004.xhtml", "chapter-0003.xhtml"), revised.chapters.map { it.href })
        val after = epubEntries(library)
        listOf("OEBPS/chapter-0002.xhtml", "OEBPS/chapter-0003.xhtml").forEach { assertArrayEquals(it, before.getValue(it), after.getValue(it)) }
        assertTrue(after.text("OEBPS/chapter-0001.xhtml").contains("Then the storm came."))
        val relocated = moves.single().single()
        assertEquals("highlight", relocated.key)
        assertFalse(relocated.locatorJson.contains("cssSelector"))
        val saved = checkNotNull(store.get(follow.bookId))
        assertEquals(listOf("chapter-0004.xhtml", "chapter-0003.xhtml"), saved.unreadHrefs)
        assertEquals(result.summary, saved.revisionSummary)
        assertTrue(service.hasBackup(follow.bookId))

        service.markChapterRead(follow.bookId, "chapter-0003.xhtml")
        assertEquals(listOf("chapter-0004.xhtml"), checkNotNull(store.get(follow.bookId)).unreadHrefs)

        val updated = library.readBytes()
        marks += bookmark.copy(key = "later", locatorJson = """{"href":"OEBPS/chapter-0004.xhtml"}""")
        assertTrue(service.restoreBackup(follow.bookId) is WebStoryUpdateService.CheckResult.Failed)
        assertArrayEquals(updated, library.readBytes())
        assertTrue(service.hasBackup(follow.bookId))
        marks.removeAt(marks.lastIndex)

        val restored = service.restoreBackup(follow.bookId)
        assertTrue(restored is WebStoryUpdateService.CheckResult.Updated)
        assertArrayEquals(original, library.readBytes())
        assertEquals(setOf("highlight", "reading-position"), moves.last().map { it.key }.toSet())
        assertEquals(highlight.locatorJson, moves.last().single { it.key == "highlight" }.locatorJson)
        assertFalse(service.hasBackup(follow.bookId))
        val back = checkNotNull(store.get(follow.bookId))
        assertTrue(back.unreadHrefs.isEmpty())
        assertEquals(3, back.chapterCount)
        assertTrue(service.restoreBackup(follow.bookId) is WebStoryUpdateService.CheckResult.Failed)
    }

    @Test
    fun localTextChaptersSurviveLaterAppendOnlyChecks() = runBlocking {
        val (imported, follow) = importStory()
        val library = File(folder.newFolder("library"), "book.epub")
        imported.copyTo(library)
        val store = WebStoryFollowStore.at(File(folder.newFolder("follows"), "follows.json"))
        val service = WebStoryUpdateService(
            store = store,
            bookFile = { library },
            replaceBook = { _, file -> file.copyTo(library, overwrite = true) },
            workDir = folder.newFolder("updates"),
            updater = updater(),
        )
        store.put(follow)

        val added = service.appendText(follow.bookId, listOf("Side story" to "<p>First &lt;line&gt;.</p><p>Second line.</p>"))
        assertTrue(service.hasBackup(follow.bookId))
        assertEquals(WebStoryUpdateService.CheckResult.Updated(1), added)
        val local = manifest(library).chapters.last()
        assertTrue(local.local)
        assertTrue(epubEntries(library).text("OEBPS/${local.href}").contains("<p>First &lt;line&gt;.</p><p>Second line.</p>"))
        assertTrue(checkNotNull(store.get(follow.bookId)).unreadHrefs.isEmpty())

        chapters = chapters + 1004L
        assertEquals(WebStoryUpdateService.CheckResult.Updated(1), service.checkNow(follow.bookId, thorough = true))
        val ids = manifest(library).chapters.map { it.id }
        assertEquals(listOf("1001", "1002", "1003", local.id, "1004"), ids)
        assertEquals(listOf("chapter-0005.xhtml"), checkNotNull(store.get(follow.bookId)).unreadHrefs)
    }

    @Test
    fun refusedReplacementLeavesTheBookAndBacksOff() = runBlocking {
        val (imported, follow) = importStory()
        val library = File(folder.newFolder("library"), "book.epub")
        imported.copyTo(library)
        val bytes = library.readBytes()
        val store = WebStoryFollowStore.at(File(folder.newFolder("follows"), "follows.json"))
        val service = WebStoryUpdateService(
            store = store,
            bookFile = { library },
            replaceBook = { _, _ -> throw IllegalStateException("Close the book before it is updated.") },
            workDir = folder.newFolder("updates"),
            updater = updater(),
        )
        store.put(follow)
        chapters = chapters + 1004L

        val result = service.checkNow(follow.bookId, thorough = true)

        assertEquals(WebStoryUpdateService.CheckResult.Failed("Close the book before it is updated."), result)
        assertArrayEquals(bytes, library.readBytes())
        val saved = checkNotNull(store.get(follow.bookId))
        assertEquals(1, saved.failures)
        assertEquals(0, saved.newChapters)
        assertEquals(3, saved.chapterCount)
        assertTrue(checkNotNull(saved.nextAt) > checkNotNull(saved.checkedAt))
    }

    @Test
    fun missingBookTurnsAutomaticChecksOff() = runBlocking {
        val (_, follow) = importStory()
        val store = WebStoryFollowStore.at(File(folder.newFolder("follows"), "follows.json"))
        val service = WebStoryUpdateService(
            store = store,
            bookFile = { null },
            replaceBook = { _, _ -> error("unused") },
            workDir = folder.newFolder("updates"),
            updater = updater(),
        )
        store.put(follow)
        assertTrue(service.checkNow(follow.bookId, thorough = false) is WebStoryUpdateService.CheckResult.Failed)
        assertFalse(checkNotNull(store.get(follow.bookId)).autoCheck)
    }

    @Test
    fun followedFeedQueuesNewerPostsForReviewThenAppendsOne() = runBlocking {
        val blog = "http://blog.example:${server.port}"
        listOf("first", "second", "third").forEach { slug ->
            routes["/posts/$slug"] = {
                html(
                    """
                    <html lang="en"><head><title>Field notes: $slug</title>
                    <link rel="alternate" type="application/rss+xml" title="Posts" href="/feed.xml">
                    <link rel="alternate" type="application/rss+xml" title="Comments" href="/comments.xml"></head>
                    <body><article><h1>Field notes: $slug</h1><p>Entry $slug. $text</p></article></body></html>
                    """,
                )
            }
        }
        routes["/feed.xml"] = {
            val items = listOf("third" to 3, "second" to 2, "first" to 1).joinToString("") { (slug, day) ->
                "<item><title>Field notes: $slug</title><link>$blog/posts/$slug</link><guid>$blog/posts/$slug</guid>" +
                    "<pubDate>${day + 1} Dec 2026 10:00:00 GMT</pubDate></item>"
            }
            MockResponse().setHeader("Content-Type", "application/rss+xml")
                .setBody("<?xml version=\"1.0\"?><rss version=\"2.0\"><channel><title>Field notes</title>$items</channel></rss>")
        }
        val importer = WebStoryImporter(client, WebStoryLimits(), requestSpacingMs = 0)
        val work = folder.newFolder()
        val direct = importer.preview("$blog/feed.xml", work) as WebStoryPreview.Page
        assertEquals("$blog/feed.xml", direct.feedUrl.toString())
        assertEquals("$blog/posts/third", direct.page.url.toString())
        val preview = importer.preview("$blog/posts/first", work) as WebStoryPreview.Page
        assertEquals("$blog/feed.xml", preview.feedUrl.toString())
        val imported = importer.import(preview, WebStoryScope.WHOLE_STORY, work, follow = true) {}
        val seed = checkNotNull(imported.follow)
        assertEquals(WebStoryFollowKind.FEED, seed.kind)
        val follow = WebStoryFollow("local-feed", seed.kind, seed.title, seed.sourceUrl.toString(), seed.feedUrl?.toString(), chapterCount = 1)

        val checked = updater().check(follow, imported.file, folder.newFolder(), thorough = false).follow
        assertEquals(listOf("Field notes: third", "Field notes: second"), checked.pendingPosts.map { it.title })
        assertEquals(3, checked.seenPosts.size)

        val post = checked.pendingPosts.last()
        val page = updater().review(post).page
        val outcome = updater().append(checked, imported.file, post, page, folder.newFolder())

        val manifest = manifest(outcome.file)
        assertEquals(manifest(imported.file).packageId, manifest.packageId)
        assertEquals(listOf(manifest(imported.file).chapters.single().id, post.key), manifest.chapters.map { it.id })
        assertArrayEquals(epubEntries(imported.file).getValue("OEBPS/chapter-0001.xhtml"), epubEntries(outcome.file).getValue("OEBPS/chapter-0001.xhtml"))
        assertTrue(epubEntries(outcome.file).text("OEBPS/chapter-0002.xhtml").contains("Entry second."))
        assertEquals(listOf("Field notes: third"), outcome.follow.pendingPosts.map { it.title })
        expectReason(Reason.SOURCE_CHANGED) { updater().append(outcome.follow, outcome.file, post, page, folder.newFolder()) }
    }

    private suspend fun importStory(): Pair<File, WebStoryFollow> {
        val importer = WebStoryImporter(client, WebStoryLimits(), requestSpacingMs = 0)
        val work = folder.newFolder()
        val preview = importer.preview("$base/fiction/77/the-long-road", work) as WebStoryPreview.Serial
        val result = importer.import(preview, WebStoryScope.WHOLE_STORY, work, follow = true) {}
        val seed = checkNotNull(result.follow)
        assertEquals(WebStoryFollowKind.ROYAL_ROAD, seed.kind)
        assertEquals("$base/syndication/77", seed.feedUrl.toString())
        val follow = WebStoryFollow(
            bookId = "local-web-story",
            kind = seed.kind,
            title = seed.title,
            sourceUrl = seed.sourceUrl.toString(),
            feedUrl = seed.feedUrl?.toString(),
            chapterCount = seed.chapterCount,
        )
        return result.file to follow
    }

    private fun updater() = WebStoryUpdater(client, WebStoryLimits(), requestSpacingMs = 0)

    private fun manifest(file: File) = WebStoryPackage.open(file, 1_000).use { it.manifest }

    private val base get() = "http://www.royalroad.com:${server.port}"

    private fun chapterPath(id: Long) = "/fiction/77/the-long-road/chapter/$id/part-$id"

    private fun fictionPage(): String {
        val entries = chapters.joinToString(",") { id ->
            """{"id":$id,"title":"Chapter $id","url":"${chapterPath(id)}","date":"2026-11-${(id - 990).toString().padStart(2, '0')}T08:00:00Z","isUnlocked":true}"""
        }
        return """
            <html lang="en"><head><title>The Long Road</title><meta property="og:image" content="/cover.png">
            <meta property="books:author" content="A. Writer"></head><body>
            <div class="fic-title"><h1>The Long Road</h1></div>
            <script>
            window.chapters = [$entries];
            </script>
            </body></html>
        """
    }

    private fun chapterPage(id: Long, canonical: String = chapterPath(id), body: String = "Text of chapter $id. $text") = """
        <html><head><link rel="canonical" href="$base$canonical"></head><body>
        <div class="chapter-inner chapter-content"><p>$body</p></div>
        </body></html>
    """

    private fun feed(ids: List<Long>, channelLink: String = "$base/syndication/77"): MockResponse {
        val items = ids.reversed().joinToString("") { id ->
            "<item><title>The Long Road - Chapter $id</title><link>$base${chapterPath(id)}</link><guid>$id</guid>" +
                "<pubDate>Tue, 01 Dec 2026 10:00:00 GMT</pubDate></item>"
        }
        return MockResponse()
            .setHeader("Content-Type", "application/rss+xml; charset=utf-8")
            .setBody("<?xml version=\"1.0\"?><rss version=\"2.0\"><channel><title>The Long Road</title><link>$channelLink</link>$items</channel></rss>")
    }

    private fun html(body: String) = MockResponse()
        .setHeader("Content-Type", "text/html; charset=utf-8")
        .setBody(body.trimIndent())

    private fun expectReason(reason: Reason, block: suspend () -> Unit) {
        val error = assertThrows(WebStoryImportException::class.java) { runBlocking { block() } }
        assertEquals(error.displayMessage, reason, error.reason)
    }
}
