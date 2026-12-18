package com.enve.app.webimport

import com.enve.app.data.fileimport.ReaderMark
import com.enve.app.webimport.WebStoryImportException.Reason
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WebStoryRevisionTest {

    private val url = "https://www.royalroad.com/fiction/77/x/chapter/1/c".toHttpUrl()
    private val passage = "The caravan crossed the salt flats at dawn, and every wheel left a pale scar behind it."

    @Test fun recentPlaceUsesBookProgressAfterEditAndReorder() {
        val a = saved("1", 1, "A long road home to the place where the first story began.")
        val b = saved("2", 2, "The crossing was quiet.")
        val place = highlight(b.chapter.href, "crossing was quiet").copy(key = "recent-place:42")
        val updated = "At dawn the crossing was quiet."
        val plan = WebStoryRevision.plan(listOf(a, b), listOf(remote("2", updated), remote("1", a.text)), listOf(place))
        val move = plan.moves.single()
        assertEquals(updated.indexOf("crossing").toDouble() / (updated.length + a.text.length), checkNotNull(move.progression), 1e-8)
        assertEquals(b.chapter.href, WebStoryRevision.locatorHref(move.locatorJson))
    }

    private fun saved(id: String, number: Int, text: String, local: Boolean = false) = WebStoryRevision.Saved(
        WebStorySourceChapter(id, "Chapter $id", WebStoryPackage.chapterHref(number - 1), url.toString(), local),
        WebStoryRevision.normalize(text),
    )

    private fun remote(id: String, text: String) =
        WebStoryRevision.Remote(id, "Chapter $id", WebStoryPage(url, "<p>$text</p>"), WebStoryRevision.normalize(text))

    private fun highlight(href: String, quote: String, before: String = "", after: String = "") = ReaderMark(
        key = "hl-$href",
        locatorJson = """{"href":"OEBPS/$href#frag","type":"application/xhtml+xml","locations":{"progression":0.9,"cssSelector":"#p3","position":4,"totalProgression":0.71},"text":{"before":"$before","highlight":"$quote","after":"$after"}}""",
        quote = null,
        prefix = null,
        suffix = null,
        progression = 0.9,
    )

    @Test
    fun reordersAndInsertsByStableIdKeepingHrefsAndLocalChapters() {
        val plan = WebStoryRevision.plan(
            saved = listOf(saved("1", 1, "one"), saved("2", 2, "two"), saved("local-a", 3, "mine", local = true), saved("3", 4, "three")),
            remote = listOf(remote("2", "two"), remote("1", "one"), remote("9", "nine"), remote("3", "three")),
            marks = listOf(highlight("chapter-0002.xhtml", "two")),
        )
        assertEquals(
            listOf("chapter-0002.xhtml", "chapter-0003.xhtml", "chapter-0001.xhtml", "chapter-0005.xhtml", "chapter-0004.xhtml"),
            plan.steps.map { it.href },
        )
        val moved = Json.parseToJsonElement(plan.moves.single().locatorJson).jsonObject
        assertEquals("OEBPS/chapter-0002.xhtml#frag", moved.getValue("href").jsonPrimitive.content)
        val local = moved.getValue("locations").jsonObject
        assertFalse("position" in local)
        assertFalse("totalProgression" in local)
        assertEquals("#p3", local.getValue("cssSelector").jsonPrimitive.content)
        assertEquals("0.9", local.getValue("progression").jsonPrimitive.content)
        assertTrue(plan.reordered)
        assertEquals(listOf("chapter-0005.xhtml"), plan.added)
        assertEquals(0, plan.revised)
        assertTrue(plan.steps.filterNot { it is WebStoryRevision.Step.Add }.all { it is WebStoryRevision.Step.Keep })
    }

    @Test
    fun truncatedShortChapterIsRetainedAlongsideNewContent() {
        val plan = WebStoryRevision.plan(listOf(saved("1", 1, passage)), listOf(remote("1", "The"), remote("2", "New text.")), emptyList())
        assertEquals(listOf("Chapter 1"), plan.truncated)
        assertTrue(plan.steps.first() is WebStoryRevision.Step.Keep)
        assertEquals(1, plan.added.size)
    }

    @Test
    fun missingDuplicateAndEmptyNewChaptersAreRefused() {
        val savedChapters = listOf(saved("1", 1, passage.repeat(10)), saved("2", 2, "two"))
        fun refused(reason: Reason, remote: List<WebStoryRevision.Remote>) {
            val error = assertThrows(WebStoryImportException::class.java) { WebStoryRevision.plan(savedChapters, remote, emptyList()) }
            assertEquals(reason, error.reason)
        }
        refused(Reason.SOURCE_CHANGED, listOf(remote("1", passage.repeat(10))))
        refused(Reason.SOURCE_CHANGED, listOf(remote("1", passage.repeat(10)), remote("2", "two"), remote("2", "again")))
        refused(Reason.STORY_INCOMPLETE, listOf(remote("1", passage), remote("2", "two"), remote("3", " ")))
        val plan = WebStoryRevision.plan(savedChapters, listOf(remote("2", "two revised"), remote("3", "new"), remote("1", passage)), emptyList())
        assertEquals(listOf("Chapter 1"), plan.truncated)
        assertEquals(1, plan.revised)
        assertEquals(1, plan.added.size)
        assertTrue(plan.steps.last() is WebStoryRevision.Step.Keep)
        assertTrue(plan.summary().contains("incomplete download"))
    }

    @Test
    fun editedChapterWithAPreciseQuoteIsReplacedAndReanchored() {
        val old = "Chapter 1 Opening line. $passage Closing line."
        val new = "Chapter 1 A brand new opening paragraph was added here. $passage Closing line, revised."
        val mark = highlight("chapter-0001.xhtml", "every wheel left a pale scar", before = "at dawn, and", after = "behind it.")
        val plan = WebStoryRevision.plan(listOf(saved("1", 1, old)), listOf(remote("1", new)), listOf(mark))

        assertTrue(plan.steps.single() is WebStoryRevision.Step.Replace)
        assertEquals(1, plan.revised)
        assertTrue(plan.kept.isEmpty())
        val move = plan.moves.single()
        assertEquals(mark.key, move.key)
        val locator = Json.parseToJsonElement(move.locatorJson).jsonObject
        val locations = locator.getValue("locations").jsonObject
        assertFalse("cssSelector" in locations)
        assertFalse("position" in locations)
        assertFalse("totalProgression" in locations)
        val expected = new.indexOf("every wheel").toDouble() / new.length
        assertEquals(expected, locations.getValue("progression").jsonPrimitive.content.toDouble(), 1e-9)
        assertEquals(expected, move.progression!!, 1e-9)
        assertEquals("every wheel left a pale scar", locator.getValue("text").jsonObject.getValue("highlight").jsonPrimitive.content)
        assertEquals("OEBPS/chapter-0001.xhtml#frag", locator.getValue("href").jsonPrimitive.content)
    }

    @Test
    fun ambiguousDeletedOrUnanchoredMarksKeepTheOldChapterWhileOthersUpdate() {
        val repeated = "He said yes. She said no. He said yes."
        val plan = WebStoryRevision.plan(
            saved = listOf(saved("1", 1, "Chapter 1 $repeated"), saved("2", 2, "Chapter 2 $passage"), saved("3", 3, "Chapter 3 plain"), saved("4", 4, "Chapter 4 same")),
            remote = listOf(
                remote("1", "Chapter 1 $repeated Then he said yes."),
                remote("2", "Chapter 2 The passage was rewritten entirely."),
                remote("3", "Chapter 3 plain and edited"),
                remote("4", "Chapter 4 same"),
            ),
            marks = listOf(
                highlight("chapter-0001.xhtml", "He said yes."),
                highlight("chapter-0002.xhtml", "every wheel left a pale scar"),
                ReaderMark("bookmark", """{"href":"chapter-0004.xhtml","locations":{"progression":0.3}}""", null, null, null, 0.3),
            ),
        )
        assertEquals(
            listOf(WebStoryRevision.Step.Keep::class, WebStoryRevision.Step.Keep::class, WebStoryRevision.Step.Replace::class, WebStoryRevision.Step.Keep::class),
            plan.steps.map { it::class },
        )
        assertEquals(listOf("Chapter 1", "Chapter 2"), plan.kept)
        assertTrue(plan.moves.isEmpty())
        assertTrue(plan.summary().contains("kept your marked version of Chapter 1, Chapter 2"))
    }

    @Test
    fun unanchoredMarkInAChangedChapterKeepsIt() {
        val plan = WebStoryRevision.plan(
            listOf(saved("1", 1, "old text")),
            listOf(remote("1", "new text")),
            listOf(ReaderMark("reading-position", """{"href":"chapter-0001.xhtml","locations":{"progression":0.5}}""", null, null, null, null)),
        )
        assertTrue(plan.steps.single() is WebStoryRevision.Step.Keep)
        assertEquals(listOf("Chapter 1"), plan.kept)
        assertFalse(plan.changed)
    }

    @Test
    fun locatorHrefIgnoresDirectoriesAndFragments() {
        assertEquals("chapter-0002.xhtml", WebStoryRevision.locatorHref("""{"href":"/OEBPS/chapter-0002.xhtml?x=1#p"}"""))
        assertNull(WebStoryRevision.locatorHref("not json"))
    }
}
