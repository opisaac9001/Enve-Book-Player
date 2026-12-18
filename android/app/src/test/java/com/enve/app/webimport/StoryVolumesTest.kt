package com.enve.app.webimport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryVolumesTest {
    private fun mark(id: String, kind: String, chapter: String, quote: String = "", note: String = "", modified: Long = 1L, fraction: Double = 0.5) =
        StoryMark(id, kind, chapter, fraction, 0.5, quote, "", "", note, "", "", modified)

    private fun story(id: String, chapters: List<Pair<String, String>>, marks: List<StoryMark> = emptyList()) = PortableStory(
        id = id,
        title = "Lantern",
        author = "Ada",
        chapters = chapters.map { (key, text) -> StorySection(key, "Chapter $key", text, null, false) },
        follow = null,
        marks = marks,
        rules = listOf(StoryRule(StoryArchiveCodec.stableID("rule:$id"), "Dr.", "Doctor", true, true)),
        modified = 1L,
        cover = null,
        source = null,
    )

    private fun valid(vararg stories: PortableStory) =
        StoryArchiveCodec.encode(StoryArchive("enve-stories", 1, "device", stories.toList(), emptyList()))

    @Test
    fun mergeRekeysChaptersAndMarksAndKeepsOlderPositionsAsBookmarks() {
        val noteId = StoryArchiveCodec.stableID("note")
        val first = story("book:11111111-1111-4111-8111-111111111111", listOf("c1" to "One river."), listOf(
            mark("progress", "progress", "c1", modified = 5L),
            mark(noteId, "note", "c1", "river", "Remember"),
        ))
        val second = story("book:22222222-2222-4222-8222-222222222222", listOf("c1" to "Two hills."), listOf(
            mark("progress", "progress", "c1", modified = 9L),
            mark(noteId, "note", "c1", "hills", "Again"),
        ))
        val merged = StoryVolumes.merge(listOf(first, second), "Lantern Omnibus")
        valid(merged)
        assertEquals(listOf("c1", "v2-c1"), merged.chapters.map { it.id })
        assertEquals("v2-c1", merged.marks.single { it.kind == PROGRESS_MARK }.chapter)
        assertEquals("c1", merged.marks.single { it.title == "Previous reading position" }.chapter)
        assertEquals(4, merged.marks.map { it.id }.toSet().size)
        assertTrue(merged.marks.none { it.id == noteId })
        assertEquals(1, merged.rules.size)
        assertTrue(merged.marks.single { it.kind == PROGRESS_MARK }.percent > 0.5)
    }

    @Test
    fun splitPlacesMarksInTheirVolumes() {
        val bookmark = StoryArchiveCodec.stableID("bookmark")
        val source = story(
            "book:33333333-3333-4333-8333-333333333333",
            listOf("c1" to "Alpha.", "c2" to "Beta.", "c3" to "Gamma.", "c4" to "Delta."),
            listOf(mark("progress", "progress", "c3"), mark(bookmark, "bookmark", "c1")),
        )
        val volumes = StoryVolumes.split(source, setOf(2))
        valid(*volumes.toTypedArray())
        assertEquals(listOf(listOf("c1", "c2"), listOf("c3", "c4")), volumes.map { book -> book.chapters.map { it.id } })
        assertEquals(listOf("bookmark"), volumes[0].marks.map { it.kind })
        assertEquals(listOf(PROGRESS_MARK), volumes[1].marks.map { it.kind })
        assertEquals(0.25, volumes[1].marks.single().percent, 0.05)
        assertNotEquals(volumes[0].id, volumes[1].id)
        assertTrue(volumes.all { it.id != source.id && it.title.contains("Volume") })
    }

    @Test
    fun cleanupRemovesRepeatedEdgesAndProtectsUnmatchedMarks() {
        fun chapter(body: String) = "Support the author on Patreon\n\n$body\n\nPrevious Chapter | Next Chapter"
        val highlight = StoryArchiveCodec.stableID("highlight")
        val lost = StoryArchiveCodec.stableID("lost")
        val source = story(
            "book:44444444-4444-4444-8444-444444444444",
            listOf("c1" to chapter("The fox ran."), "c2" to chapter("The owl flew home."), "c3" to chapter("The cat slept.")),
            listOf(mark(highlight, "highlight", "c2", "owl flew"), mark(lost, "bookmark", "c3", "Patreon")),
        )
        val result = StoryVolumes.cleanup(source, StoryCleanupOptions())
        valid(result.story)
        assertEquals(4, result.removed)
        assertEquals(1, result.protectedChapters)
        assertEquals("The fox ran.", result.story.chapters[0].text)
        assertEquals("The owl flew home.", result.story.chapters[1].text)
        assertEquals(source.chapters[2].text, result.story.chapters[2].text)
        val moved = result.story.marks.single { it.quote == "owl flew" }
        assertEquals(4.0 / 18.0, moved.fraction, 0.0001)
    }

    @Test
    fun duplicateIsReclaimableOnlyWhenTheKeeperHasItsReadingData() {
        val shared = mark(StoryArchiveCodec.stableID("a"), "bookmark", "c1", "fox")
        val keeper = story("book:55555555-5555-4555-8555-555555555555", listOf("c1" to "The fox ran."), listOf(shared))
        val copy = story("book:66666666-6666-4666-8666-666666666666", listOf("x1" to "The fox ran."), listOf(shared.copy(chapter = "x1")))
        assertTrue(StoryVolumes.covers(keeper, copy.copy(chapters = copy.chapters.map { it.copy(title = "Chapter c1") })))
        val annotated = copy.copy(
            chapters = copy.chapters.map { it.copy(title = "Chapter c1") },
            marks = copy.marks + mark(StoryArchiveCodec.stableID("b"), "note", "x1", "ran", "Only here"),
        )
        assertFalse(StoryVolumes.covers(keeper, annotated))
    }

    @Test
    fun editedCopyIsLabeledAndKeepsPositions() {
        val source = story("book:77777777-7777-4777-8777-777777777777", listOf("c1" to "Words."), listOf(mark("progress", "progress", "c1")))
        val copy = StoryVolumes.edited(source, source.title, "New Author", null)
        valid(copy)
        assertEquals("Lantern (edited)", copy.title)
        assertEquals("New Author", copy.author)
        assertEquals(source.marks.single().fraction, copy.marks.single().fraction, 0.0)
    }
}
