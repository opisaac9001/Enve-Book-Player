package com.enve.app.readium

import com.enve.core.data.model.AudioTrack
import com.enve.core.data.model.Chapter
import com.enve.core.reader.EpubArchive
import com.enve.core.reader.MediaOverlayTimeline
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AlignedAudioChaptersTest {
    private val timeline = MediaOverlayTimeline(listOf(
        MediaOverlayTimeline.Clip("one", "Text/book.xhtml", "Audio/a.mp3", 0.0, 12.0),
        MediaOverlayTimeline.Clip("two", "Text/book.xhtml", "Audio/a.mp3", 14.0, 30.0),
        MediaOverlayTimeline.Clip("one", "Text/end.xhtml", "Audio/b.mp3", 3.0, 10.0),
    ))
    private val chapters = listOf(
        Chapter(0, "Opening", 0, 14),
        Chapter(1, "Turn", 14, 33),
        Chapter(2, "Ending", 33, 40),
    )

    @Test
    fun readsNestedNavigationAndResolvesFragmentsWithinTheirOwnDocument() {
        val epub = File.createTempFile("chapters", ".epub")
        try {
            ZipOutputStream(epub.outputStream()).use { zip ->
                fun entry(path: String, value: String) {
                    zip.putNextEntry(ZipEntry(path))
                    zip.write(value.toByteArray())
                    zip.closeEntry()
                }
                entry("META-INF/container.xml", """<container><rootfile full-path="package.opf"/></container>""")
                entry("package.opf", """
                    <package><manifest>
                      <item id="toc" properties="nav scripted" href="Nav/toc.xhtml"/>
                      <item id="text" href="Text/book.xhtml" media-overlay="smil"/>
                      <item id="smil" href="Audio/book.smil"/>
                    </manifest><spine><itemref idref="text"/></spine></package>
                """)
                entry("Nav/toc.xhtml", """
                    <nav epub:type="landmarks"><a href="../Text/book.xhtml">Ignore</a></nav>
                    <nav epub:type="toc"><ol>
                      <li><a href="../Text/book.xhtml#one">Opening</a>
                        <ol><li><a href="../Text/book.xhtml#two">Turn</a></li></ol></li>
                      <li><a href="../Text/book.xhtml#missing">Missing</a></li>
                      <li><a href="../Text/book.xhtml#two">Duplicate</a></li>
                      <li><a href="../Text/end.xhtml">Ending</a></li>
                    </ol></nav>
                """)
                entry("Audio/book.smil", """
                    <smil><body><seq>
                      <par><text src="../Text/book.xhtml#one"/><audio src="a.mp3" clipBegin="0s" clipEnd="12s"/></par>
                      <par><text src="../Text/book.xhtml#two"/><audio src="a.mp3" clipBegin="14s" clipEnd="30s"/></par>
                      <par><text src="../Text/end.xhtml#one"/><audio src="b.mp3" clipBegin="3s" clipEnd="10s"/></par>
                    </seq></body></smil>
                """)
            }
            EpubArchive.open(epub).use { archive ->
                val parsed = requireNotNull(MediaOverlayTimeline.load(archive, includeTextProgressions = false))
                assertEquals(chapters, AlignedAudioChapters.build(parsed, AlignedAudioChapters.navigation(archive)))
            }
        } finally {
            epub.delete()
        }
    }

    @Test
    fun requiresMatchingTrackNamesOrderAndDurations() {
        val first = AudioTrack(0, "a.mp3", durationMs = 30000)
        val second = AudioTrack(1, "b.mp3", durationMs = 10000)
        assertNotNull(AlignedAudioChapters.matchingTimeline(timeline, listOf(first, second)))
        assertNull(AlignedAudioChapters.matchingTimeline(timeline, listOf(first)))
        assertNull(AlignedAudioChapters.matchingTimeline(timeline, listOf(first, second.copy(fileName = "other.mp3"))))
        assertNull(AlignedAudioChapters.matchingTimeline(timeline, listOf(first, second.copy(durationMs = 15000))))
    }

    @Test
    fun fillsMissingBoundariesWithoutReplacingProviderTitles() {
        val existing = listOf(Chapter(0, "a.mp3", 0, 33), Chapter(1, "Afterword", 33, 40))
        val merged = AlignedAudioChapters.merge(existing, chapters)
        assertEquals(chapters.take(2) + chapters.last().copy(title = "Afterword"), merged)
        assertEquals(existing, AlignedAudioChapters.merge(existing, emptyList()))
        assertEquals(merged, AlignedAudioChapters.merge(merged, chapters))
    }
}
