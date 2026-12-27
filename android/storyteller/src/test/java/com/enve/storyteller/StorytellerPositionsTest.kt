package com.enve.storyteller

import com.enve.core.data.sync.AudioLocatorPosition
import com.enve.core.reader.EpubBridgeCheckpointCodec
import com.enve.storyteller.dto.StorytellerAudioItemDto
import com.enve.storyteller.dto.StorytellerAudioManifestDto
import com.enve.storyteller.dto.StorytellerPositionResponse
import com.enve.storyteller.dto.StorytellerProgressDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class StorytellerPositionsTest {
    private val manifest = StorytellerAudioManifestDto(listOf(
        StorytellerAudioItemDto("part1.mp3", duration = 60.25),
        StorytellerAudioItemDto("https://example.org/part%202.m4b?key=private", duration = 40.0),
    ))
    private val timeline = requireNotNull(StorytellerAudioTimeline.from(manifest))

    @Test
    fun narratedCheckpointExportsOnlyThePortableLocator() {
        val locator = """{"type":"application/xhtml+xml","href":"Text/a.xhtml","locations":{"fragments":["s12"],"progression":0.7,"totalProgression":0.5}}"""
        val checkpoint = EpubBridgeCheckpointCodec.fromReadiumLocator(locator, "private-edition", null, 7L, 3L, 900L)!!
        val wire = storytellerTextLocator(EpubBridgeCheckpointCodec.encode(checkpoint), 0.5f)
        assertEquals(storytellerTextLocator(locator, 0.5f), wire)
        assertFalse(wire.toString().contains("private-edition"))
    }

    @Test
    fun roundTripKeepsTrackRelativeSecondsAndOmitsQueryParameters() {
        val locator = timeline.locator(61_750L, 0.6f)
        val position = StorytellerPositionResponse(timestamp = 85L, locator = locator).toEbookSnapshot()!!
        assertEquals("part%202.m4b", position.audioHref())
        assertFalse(locator.toString().contains("private"))
        assertEquals(1_500L, AudioLocatorPosition.parse(position.locatorJson)?.timeMs)
        assertEquals(61_750L, position.absoluteAudioMs(timeline))
        assertEquals(60_250L, timeline.absoluteMs("part 2.m4b#t=0"))
        assertEquals(100_250L, timeline.absoluteMs("part%202.m4b#t=40"))
    }

    @Test
    fun mappedPositionMustMatchARealTrackAndBeAtLeastAsNewAsTheText() {
        val mapped = StorytellerProgressDocument("1970-01-01T00:00:05Z", 0.3, listOf("part 2.m4b#t=1.750,2"))
        val position = mapped.mappedAudio(timeline, 5_000L)!!
        assertEquals(62_000L, position.positionMs)
        assertEquals(62_000f / 100_250, position.percentage, 0.00001f)
        assertNull(mapped.mappedAudio(timeline, 5_001L))
        assertNull(mapped.copy(references = listOf("part3.mp3#t=10")).mappedAudio(timeline, 0))
        assertNull(mapped.copy(references = listOf("part1.mp3#t=61")).mappedAudio(timeline, 0))
        assertNull(mapped.copy(modified = "invalid").mappedAudio(timeline, 0))
    }

    @Test
    fun ambiguousAndIncompleteEditionsCannotSupplyAnAbsoluteTime() {
        val ambiguous = StorytellerAudioManifestDto(listOf(
            StorytellerAudioItemDto("a/track.mp3", duration = 8.0),
            StorytellerAudioItemDto("b/track.mp3", duration = 6.0),
        ))
        val tracks = StorytellerAudioTimeline.from(ambiguous)!!
        assertNull(tracks.absoluteMs("track.mp3#t=3"))
        assertEquals(11_000L, tracks.absoluteMs("b/track.mp3#t=3"))
        assertNull(tracks.absoluteMs("a/track.mp3#t=NaN"))
        assertNull(StorytellerAudioTimeline.from(StorytellerAudioManifestDto(listOf(StorytellerAudioItemDto("part1.mp3")))))
    }
}
