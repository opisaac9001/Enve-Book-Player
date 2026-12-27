package com.enve.app.webimport

import com.enve.app.data.fileimport.WebStoryFollow
import com.enve.app.data.fileimport.WebStoryFollowKind
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AO3SourceTest {
    @get:Rule val folder = TemporaryFolder()
    private val base = "https://archiveofourown.org/works/321"
    private val full = "$base?view_full_work=true"
    private val source = checkNotNull(AO3Source.route(base.toHttpUrl()))

    @Test
    fun onlyWorkAndChapterRoutesAreAccepted() {
        val route = checkNotNull(AO3Source.route("https://ao3.org/works/321/chapters/42?ref=ignored#workskin".toHttpUrl()))
        assertEquals("42", route.chapterId)
        assertEquals(full, route.workUrl.toString())
        assertNull(AO3Source.route("https://archiveofourown.org.example/works/321".toHttpUrl()))
        assertNull(AO3Source.route("$base/comments".toHttpUrl()))
        assertNull(AO3Source.route("$base/chapters/0".toHttpUrl()))
    }

    @Test
    fun missingRepeatedAndForeignLinksCannotReplaceSavedChapters() {
        val html = listing(listOf(28, 42))
        for (invalid in listOf(
            html.replace("/42", "/28"),
            html.replace("/works/321/", "/works/123/"),
            html.replace("/works/321/", "https://other.example/works/321/"),
            html.replace("2. Part", "4. Part"),
        )) {
            assertThrows(WebStoryImportException::class.java) { source.index(page(invalid, "$base/navigate"), 20) }
        }
        val refs = source.index(page(html, "$base/navigate"), 20)
        assertThrows(WebStoryImportException::class.java) {
            source.content(page(work(listOf(28, 43)), full), 20, refs)
        }
        assertThrows(WebStoryImportException::class.java) {
            source.content(page(work(listOf(28, 42), 1), full), 20)
        }
    }

    @Test
    fun standaloneAndAgeGate() {
        val poem = work(listOf(28)).replace(section(1, 28), "<div class='userstuff'><p>A short poem.</p></div>")
        val serial = source.content(page(poem, full), 20)
        assertEquals("0", serial.chapters.single().sourceId)
        assertTrue(serial.collectedPages.getValue("0").bodyXhtml.contains("A short poem."))
        val error = assertThrows(WebStoryImportException::class.java) {
            source.content(page("<div id='main'><p class='caution'>Confirm age</p></div>$poem", full), 20)
        }
        assertEquals(WebStoryImportException.Reason.AO3_RESTRICTED, error.reason)
    }

    @Test
    fun chapterSnapshotAndFollowShareOneFetchAndRequestOnlyNeededChanges() = runBlocking {
        val requests = mutableListOf<String>()
        var ids = listOf(28, 42)
        val client = WebPageFetcher.defaultClient().newBuilder().addInterceptor { chain ->
            val request = chain.request()
            val address = request.url.toString()
            requests += address
            val body = when (address) {
                full -> work(ids)
                "$base/navigate" -> listing(ids)
                "$base/chapters/51" -> work(ids, 2)
                else -> error("Unexpected request")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("OK")
                .code(200).body(body.toResponseBody()).build()
        }.build()
        val importer = WebStoryImporter(client, requestSpacingMs = 0)
        val preview = importer.preview("$base/chapters/42?ref=ignored", folder.newFolder()) as WebStoryPreview.Serial
        assertEquals(1, preview.currentIndex)
        assertEquals(WebStoryScope.THIS_CHAPTER, preview.defaultScope)
        val html = checkNotNull(preview.currentPage).bodyXhtml
        assertTrue(html.contains("<em>Morning</em>"))
        assertFalse(html.contains("Notes"))
        assertFalse(html.contains("Heading"))
        val single = importer.import(preview, WebStoryScope.THIS_CHAPTER, folder.newFolder(), follow = true) {}
        assertEquals(1, single.chapters)
        assertNull(single.follow)
        val all = importer.import(preview, WebStoryScope.WHOLE_STORY, folder.newFolder(), follow = true) {}
        val seed = checkNotNull(all.follow)
        assertEquals(WebStoryFollowKind.AO3, seed.kind)
        val follow = WebStoryFollow("book", seed.kind, seed.title, seed.sourceUrl.toString(), chapterCount = all.chapters)
        val updater = WebStoryUpdater(client, requestSpacingMs = 0)
        assertEquals(listOf(full), requests)
        requests.clear()
        assertTrue(updater.check(follow, all.file, folder.newFolder(), true) is WebStoryUpdater.Outcome.Current)
        assertEquals(listOf("$base/navigate"), requests)
        requests.clear()
        ids = ids + 51
        val update = updater.check(follow, all.file, folder.newFolder(), false) as WebStoryUpdater.Outcome.Updated
        assertEquals(1, update.added)
        assertEquals(listOf("$base/navigate", "$base/chapters/51"), requests)
        requests.clear()
        ids = ids + 62
        val catchUp = updater.check(follow, all.file, folder.newFolder(), false) as WebStoryUpdater.Outcome.Updated
        assertEquals(2, catchUp.added)
        assertEquals(listOf("$base/navigate", full), requests)
        requests.clear()
        updater.deepCheck(follow, all.file, folder.newFolder(), emptyList())
        assertEquals(listOf("$base/navigate", full), requests)
    }

    private fun page(html: String, url: String) = WebFetched.Html(url.toHttpUrl(), Jsoup.parse(html, url))

    private fun listing(ids: List<Int>) = ids.mapIndexed { i, id ->
        """<li><a href="/works/321/chapters/$id">${i + 1}. Part ${i + 1}</a></li>"""
    }.joinToString("", "<ol class='chapter index'>", "</ol>")

    private fun work(ids: List<Int>, single: Int? = null): String {
        val body = ids.mapIndexedNotNull { i, id -> if (single == null || single == i) section(i + 1, id) else null }.joinToString("")
        return """
            <dl><dd class="chapters">${ids.size}/?</dd></dl>
            <div id="workskin"><div class="preface"><h2 class="title">A Day</h2><h3 class="byline">Sam</h3></div>
            <div id="chapters">$body</div></div>
        """
    }

    private fun section(number: Int, id: Int) = """
        <div class="chapter" id="chapter-$number">
          <div class="preface"><h3 class="title"><a href="/works/321/chapters/$id">Chapter $number</a>: Part $number</h3>
          <blockquote class="userstuff">Notes</blockquote></div>
          <div class="userstuff"><h3 class="landmark">Heading</h3><p><em>Morning</em> has arrived.</p></div>
        </div>
    """
}
