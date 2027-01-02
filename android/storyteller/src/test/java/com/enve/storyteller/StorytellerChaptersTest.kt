package com.enve.storyteller

import com.enve.core.data.model.AudioTrack
import com.enve.core.data.model.Chapter
import com.enve.storyteller.dto.StorytellerAudioItemDto
import com.enve.storyteller.dto.StorytellerAudioManifestDto
import com.enve.storyteller.dto.StorytellerTocItemDto
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StorytellerChaptersTest {
    @Test
    fun preservesNamedChaptersWithinOneRecording() {
        val manifest = Json.decodeFromString<StorytellerAudioManifestDto>(
            """
            {
              "readingOrder": [{"href":"a.m4b","duration":600}],
              "toc": [
                {"href":"a.m4b#t=0","title":"Opening"},
                {"href":"a.m4b#t=120","title":"Middle"},
                {"href":"a.m4b#t=360","title":"Finale"}
              ]
            }
            """.trimIndent()
        )
        val chapters = manifest.chapters()
        assertEquals(listOf("Opening", "Middle", "Finale"), chapters.map { it.title })
        assertTimes(chapters, 0, 120, 360, 600)
    }

    @Test
    fun addsOffsetsRelativeToEachTrack() {
        val manifest = manifest("a.mp3#t=0", "a.mp3#t=120", "b.mp3#t=0", "b.mp3#t=200")
        assertTimes(manifest.chapters(), 0, 120, 600, 800, 1200)
    }

    @Test
    fun addsFractionalTimesBeforeConvertingToWholeSeconds() {
        val manifest = StorytellerAudioManifestDto(
            readingOrder = listOf(
                StorytellerAudioItemDto("a.mp3", duration = 60.75),
                StorytellerAudioItemDto("Part + 2.mp3", duration = 60.25),
            ),
            toc = listOf(
                StorytellerTocItemDto("a.mp3"),
                StorytellerTocItemDto(children = listOf(
                    StorytellerTocItemDto("./Part%20+%202.mp3#id=two&t=10.5,20", "Two"),
                )),
            ),
        )
        val chapters = manifest.chapters()
        assertTimes(chapters, 0, 71, 121)
        assertEquals("Two", chapters.last().title)
    }

    @Test
    fun ignoresInvalidEntriesAndCombinesDuplicateStartsInPlaybackOrder() {
        val manifest = manifest(
            "unknown.mp3", "b.mp3#t=10", "a.mp3#t=-1", "a.mp3#t=NaN", "a.mp3#t=600",
            "b.mp3#t=bad", "b.mp3#t=900", "a.mp3#t=15", "a.mp3#t=15.1", "a.mp3#t=0",
        )
        val chapters = manifest.chapters()
        assertTimes(chapters, 0, 15, 610, 1200)
        assertEquals(listOf("Name 9", "Name 7", "Name 1"), chapters.map { it.title })
    }

    @Test
    fun keepsNamedTracksAndFallsBackWhenTocIsInsufficient() {
        val ordinary = manifest("a.mp3", "b.mp3").chapters()
        assertTimes(ordinary, 0, 600, 1200)
        assertEquals(listOf("Name 0", "Name 1"), ordinary.map { it.title })
        for (manifest in listOf(manifest(), manifest("a.mp3", "a.mp3#t=0"), manifest("missing"))) {
            val chapters = manifest.chapters()
            assertTimes(chapters, 0, 600, 1200)
            assertEquals(listOf("Chapter 1", "Chapter 2"), chapters.map { it.title })
        }
        assertTrue(manifest().copy(readingOrder = manifest().readingOrder.take(1), toc = null).chapters().isEmpty())
    }

    private fun manifest(vararg refs: String) = StorytellerAudioManifestDto(
        readingOrder = listOf("a.mp3", "b.mp3").map { StorytellerAudioItemDto(it, duration = 600.0) },
        toc = refs.mapIndexed { index, ref -> StorytellerTocItemDto(ref, "Name $index") },
    )

    private fun StorytellerAudioManifestDto.chapters(): List<Chapter> {
        var start = 0L
        return toChapters(readingOrder.mapIndexed { index, item ->
            val duration = (requireNotNull(item.duration) * 1000).toLong()
            AudioTrack(
                index = index,
                fileName = item.href,
                durationMs = duration,
                cumulativeStartMs = start,
                contentUrl = item.href,
            ).also { start += duration }
        })
    }

    private fun assertTimes(chapters: List<Chapter>, vararg boundaries: Long) {
        assertEquals(chapters.indices.toList(), chapters.map { it.index })
        assertEquals(boundaries.dropLast(1), chapters.map { it.startTime })
        assertEquals(boundaries.drop(1), chapters.map { it.endTime })
    }
}
