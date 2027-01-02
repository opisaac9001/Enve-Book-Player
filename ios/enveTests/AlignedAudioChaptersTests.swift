import Foundation
import Testing

@testable import enve

@MainActor
struct AlignedAudioChaptersTests {
    private let timeline = MediaOverlayTimeline(clips: [
        AudioOverlayClip(fragmentId: "one", textHref: "Text/book.xhtml", audioSrc: "Audio/a.mp3", clipBegin: 0, clipEnd: 12),
        AudioOverlayClip(fragmentId: "two", textHref: "Text/book.xhtml", audioSrc: "Audio/a.mp3", clipBegin: 14, clipEnd: 30),
        AudioOverlayClip(fragmentId: "one", textHref: "Text/end.xhtml", audioSrc: "Audio/b.mp3", clipBegin: 3, clipEnd: 10),
    ])
    private var chapters: [Chapter] {
        AlignedAudioChapters.build(timeline: timeline, toc: [
            ("Text/book.xhtml#one", "Opening"), ("Text/book.xhtml#one", "Duplicate"),
            ("Text/book.xhtml#two", "Turn"), ("Text/book.xhtml#missing", "Missing"),
            ("Text/end.xhtml", "Ending"),
        ], spine: [])
    }

    @Test func usesFragmentTimesAndIncludesSilenceBetweenFiles() {
        #expect(chapters.map(\.title) == ["Opening", "Turn", "Ending"])
        #expect(chapters.map(\.start) == [0, 14, 33])
        #expect(chapters.map(\.end) == [14, 33, 40])
    }

    @Test func requiresMatchingTrackNamesOrderAndDurations() {
        let first = AudioTrack(index: 0, filePath: "a.mp3", duration: 30, startOffset: 0)
        let second = AudioTrack(index: 1, filePath: "b.mp3", duration: 10, startOffset: 30)
        #expect(AlignedAudioChapters.matchingTimeline(timeline, tracks: [first, second]) != nil)
        for other in [
            AudioTrack(index: 1, filePath: "alternate.mp3", duration: 10, startOffset: 30),
            AudioTrack(index: 1, filePath: "b.mp3", duration: 15, startOffset: 30),
        ] {
            #expect(AlignedAudioChapters.matchingTimeline(timeline, tracks: [first, other]) == nil)
        }
        #expect(AlignedAudioChapters.matchingTimeline(timeline, tracks: [first]) == nil)
    }

    @Test func fillsMissingChaptersAndReusesProviderIdentity() {
        let existing = [
            Chapter(id: "a", start: 0, end: 33, title: "a.mp3"),
            Chapter(id: "b", start: 33, end: 40, title: "Afterword", index: 1),
        ]
        let result = AlignedAudioChapters.merge(existing, with: chapters)
        #expect(result.map(\.title) == ["Opening", "Turn", "Afterword"])
        #expect(result.map(\.id) == ["a", "overlay-1", "b"])
        #expect(result.map(\.end) == [14, 33, 40])
        #expect(AlignedAudioChapters.merge(existing, with: []) == existing)
        #expect(AlignedAudioChapters.merge(result, with: chapters) == result)
    }

    @Test func readsChapterTitlesFromNestedEPUBNavigation() async throws {
        let fixture = try EPUBFixture()
        let file = try await fixture.makeArchive("chapters.epub", entries: [
            "META-INF/container.xml": EPUBFixture.container,
            "OEBPS/content.opf": EPUBFixture.opf(language: "en", manifest: """
                <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                <item id="text" href="book.xhtml" media-type="application/xhtml+xml" media-overlay="smil"/>
                <item id="smil" href="book.smil" media-type="application/smil+xml"/>
                <item id="sound" href="a.mp3" media-type="audio/mpeg"/>
                """, spine: #"<itemref idref="text"/>"#),
            "OEBPS/nav.xhtml": """
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                <head><title>Contents</title></head><body><nav epub:type="toc"><ol>
                <li><a href="book.xhtml#one">Opening</a><ol><li><a href="book.xhtml#two">Turn</a></li></ol></li>
                </ol></nav></body></html>
                """,
            "OEBPS/book.xhtml": """
                <html xmlns="http://www.w3.org/1999/xhtml"><head><title>Book</title></head>
                <body><p id="one">Start</p><p id="two">Continue</p></body></html>
                """,
            "OEBPS/book.smil": """
                <smil xmlns="http://www.w3.org/ns/SMIL" version="3.0"><body><seq>
                <par><text src="book.xhtml#one"/><audio src="a.mp3" clipBegin="0s" clipEnd="12s"/></par>
                <par><text src="book.xhtml#two"/><audio src="a.mp3" clipBegin="14s" clipEnd="30s"/></par>
                </seq></body></smil>
                """
        ])
        let publication = try await MediaOverlayPlaybackService.openPublication(at: file)
        let clips = try await EPUB3SMILParser.parse(publication: publication, epubFileURL: file)
        let result = await MediaOverlayPlaybackService.buildOverlayChapters(
            publication: publication, timeline: MediaOverlayTimeline(clips: clips)
        )
        #expect(result.map(\.title) == ["Opening", "Turn"])
        #expect(result.map(\.start) == [0, 14])
        #expect(result.map(\.end) == [14, 30])
    }
}
