package com.enve.local

import org.junit.Assert.assertEquals
import org.junit.Test

class CueSheetParserTest {
    @Test
    fun parse_readsMultiFileSheetWithIndexOnePreferredOverPregap() {
        val sheet = CueSheetParser.parse(
            "Book.cue",
            """
            REM GENRE Audiobook
            TITLE "Book"
            FILE "Disc 1\Part 1.mp3" MP3
              TRACK 01 AUDIO
                TITLE "Chapter 1"
                INDEX 01 00:00:00
              TRACK 02 AUDIO
                TITLE "Chapter 2"
                INDEX 00 05:10:00
                INDEX 01 05:12:30
            FILE "Part 2.mp3" MP3
              TRACK 03 AUDIO
                TITLE "Chapter 2 (continued)"
                INDEX 01 00:00:00
              TRACK 04 AUDIO
                INDEX 01 120:01:74
            """.trimIndent(),
        )

        assertEquals(
            listOf(
                CueEntry("Part 1.mp3", "Chapter 1", 0L),
                CueEntry("Part 1.mp3", "Chapter 2", 312_400L),
                CueEntry("Part 2.mp3", "Chapter 2 (continued)", 0L),
                CueEntry("Part 2.mp3", null, 7_201_986L),
            ),
            sheet.entries,
        )
        assertEquals(setOf("Part 1.mp3", "Part 2.mp3"), sheet.fileNames)
    }

    @Test
    fun parse_acceptsTabsUnquotedFilesAndLatin1Bytes() {
        val text = "FILE\tbook.m4b MP4\n\tTRACK 01 AUDIO\n\t\tTITLE \"Préface\"\n\t\tINDEX 01 00:00:00\n"
        val sheet = CueSheetParser.parse("book.cue", text.toByteArray(Charsets.ISO_8859_1))

        assertEquals(listOf(CueEntry("book.m4b", "Préface", 0L)), sheet.entries)
    }

    @Test
    fun parse_skipsTracksWithInvalidIndex() {
        val sheet = CueSheetParser.parse(
            "book.cue",
            "FILE \"a.mp3\" MP3\nTRACK 01 AUDIO\nINDEX 01 00:61:00\nTRACK 02 AUDIO\nINDEX 01 00:10:00\n",
        )

        assertEquals(listOf(CueEntry("a.mp3", null, 10_000L)), sheet.entries)
    }
}
