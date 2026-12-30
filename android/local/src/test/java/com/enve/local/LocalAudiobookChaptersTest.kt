package com.enve.local

import com.enve.core.data.model.AudioTrack
import com.enve.core.data.model.Chapter
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalAudiobookChaptersTest {
    private val parts = listOf(
        track(0, "Part 1.mp3", "Part 1", durationMs = 600_000L, startMs = 0L),
        track(1, "Part 2.mp3", "Part 2", durationMs = 600_000L, startMs = 600_000L),
    )

    @Test
    fun resolve_mapsMultiFileCueAndMergesExplicitContinuation() {
        val cue = CueSheetParser.parse(
            "Book.cue",
            """
            FILE "Part 1.mp3" MP3
              TRACK 01 AUDIO
                TITLE "Chapter 1"
                INDEX 01 00:00:00
              TRACK 02 AUDIO
                TITLE "Chapter 2: Arrival"
                INDEX 01 07:00:00
            FILE "Part 2.mp3" MP3
              TRACK 03 AUDIO
                TITLE "Chapter 2 (continued)"
                INDEX 01 00:00:00
              TRACK 04 AUDIO
                TITLE "Chapter 3"
                INDEX 01 04:00:00
            """.trimIndent(),
        )

        assertEquals(
            listOf(
                Chapter(0, "Chapter 1", 0L, 420L),
                Chapter(1, "Chapter 2: Arrival", 420L, 840L),
                Chapter(2, "Chapter 3", 840L, 1_200L),
            ),
            LocalAudiobookChapters.resolve(parts, listOf(cue), emptyMap()),
        )
    }

    @Test
    fun resolve_ignoresCueEntriesForFilesOutsideTheBook() {
        val cue = CueSheetParser.parse(
            "Other.cue",
            "FILE \"../Other.mp3\" MP3\nTRACK 01 AUDIO\nINDEX 01 00:00:00\nTRACK 02 AUDIO\nINDEX 01 01:00:00\n",
        )

        assertEquals(
            listOf(Chapter(0, "Part 1", 0L, 600L), Chapter(1, "Part 2", 600L, 1_200L)),
            LocalAudiobookChapters.resolve(parts, listOf(cue), emptyMap()),
        )
    }

    @Test
    fun resolve_usesSameNamedSingleFileCueEvenWhenItReferencesTheOriginalRip() {
        val book = listOf(track(0, "Book.m4b", "Book", durationMs = 72_000L, startMs = 0L))
        val cue = CueSheetParser.parse(
            "book.cue",
            "FILE \"Book.wav\" WAVE\nTRACK 01 AUDIO\nTITLE \"One\"\nINDEX 01 00:00:00\nTRACK 02 AUDIO\nTITLE \"Two\"\nINDEX 01 00:36:00\nTRACK 03 AUDIO\nINDEX 01 02:00:00\n",
        )

        assertEquals(
            listOf(Chapter(0, "One", 0L, 36L), Chapter(1, "Two", 36L, 72L)),
            LocalAudiobookChapters.resolve(book, listOf(cue), emptyMap()),
        )
    }

    @Test
    fun resolve_ignoresUnrelatedCueForSingleFile() {
        val book = listOf(track(0, "Book.mp3", "Book", durationMs = 72_000L, startMs = 0L))
        val cue = CueSheetParser.parse(
            "Other.cue",
            "FILE \"Other.wav\" WAVE\nTRACK 01 AUDIO\nINDEX 01 00:00:00\nTRACK 02 AUDIO\nINDEX 01 00:36:00\n",
        )

        assertEquals(emptyList<Chapter>(), LocalAudiobookChapters.resolve(book, listOf(cue), emptyMap()))
    }

    @Test
    fun resolve_buildsLibbyChaptersAcrossPartsFromMediaMarkers() {
        val markers = mapOf(
            "Part 1.mp3" to listOf(MediaMarker("Chapter 1", 0L), MediaMarker("Chapter 2", 450_500L)),
            "Part 2.mp3" to listOf(MediaMarker("Chapter 2 continued", 0L), MediaMarker("Chapter 3", 300_000L)),
        )

        assertEquals(
            listOf(
                Chapter(0, "Chapter 1", 0L, 450L),
                Chapter(1, "Chapter 2", 450L, 900L),
                Chapter(2, "Chapter 3", 900L, 1_200L),
            ),
            LocalAudiobookChapters.resolve(parts, emptyList(), markers),
        )
    }

    @Test
    fun resolve_addsLeadingChapterWhenFirstMarkerIsLate() {
        val book = listOf(track(0, "Book.mp3", "Book Title", durationMs = 120_000L, startMs = 0L))

        assertEquals(
            listOf(Chapter(0, "Book Title", 0L, 30L), Chapter(1, "Chapter 1", 30L, 120L)),
            LocalAudiobookChapters.resolve(book, emptyList(), mapOf("Book.mp3" to listOf(MediaMarker("Chapter 1", 30_000L)))),
        )
    }

    @Test
    fun resolve_fallsBackToFilesWhenMarkersAreIncomplete() {
        val markers = mapOf("Part 1.mp3" to listOf(MediaMarker("Chapter 1", 0L), MediaMarker("Chapter 2", 60_000L)))

        assertEquals(
            listOf(Chapter(0, "Part 1", 0L, 600L), Chapter(1, "Part 2", 600L, 1_200L)),
            LocalAudiobookChapters.resolve(parts, emptyList(), markers),
        )
    }

    @Test
    fun resolve_mergesContinuedFileTitlesButKeepsDiscontinuedWords() {
        val tracks = listOf(
            track(0, "01.mp3", "Chapter 4", durationMs = 100_000L, startMs = 0L),
            track(1, "02.mp3", "Chapter 4 (Cont'd)", durationMs = 100_000L, startMs = 100_000L),
            track(2, "03.mp3", "Discontinued", durationMs = 100_000L, startMs = 200_000L),
            track(3, "04.mp3", null, durationMs = 100_000L, startMs = 300_000L),
        )

        assertEquals(
            listOf(
                Chapter(0, "Chapter 4", 0L, 200L),
                Chapter(1, "Discontinued", 200L, 300L),
                Chapter(2, "04", 300L, 400L),
            ),
            LocalAudiobookChapters.resolve(tracks, emptyList(), emptyMap()),
        )
    }

    @Test
    fun resolve_leavesSingleFileWithoutSidecarsToEmbeddedProbe() {
        val book = listOf(track(0, "Book.m4b", "Book", durationMs = 72_000L, startMs = 0L))

        assertEquals(emptyList<Chapter>(), LocalAudiobookChapters.resolve(book, emptyList(), emptyMap()))
    }

    private fun track(index: Int, fileName: String, title: String?, durationMs: Long, startMs: Long) =
        AudioTrack(
            index = index,
            fileName = fileName,
            title = title,
            durationMs = durationMs,
            cumulativeStartMs = startMs,
            fileId = fileName,
            contentUrl = fileName,
        )
}
