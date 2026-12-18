import Foundation
import ReadiumShared
import ReadiumZIPFoundation
import Testing

@testable import enve

@MainActor
struct BookOrbitNarratedProgressTests {
    @Test func repeatedSentenceIDsInDifferentChaptersRemainDistinct() {
        let local = #"{"href":"","locations":{"fragments":["s2"],"enveSpineIndex":1}}"#
        let remote = #"{"href":"","locations":{"fragments":["s2"],"enveSpineIndex":2}}"#
        let date = Date(timeIntervalSince1970: 1_800_000_000)
        #expect(ProgressConflictResolver.resolve(
            localPosition: 0.6, localDate: date,
            serverPosition: 0.6, serverDate: date.addingTimeInterval(10),
            protectsAgainstBackwardProgress: true, localLocator: local, serverLocator: remote
        ) == .pull)
    }

    @Test func chapterOneTextAnchorCanHydrateAtZeroPercent() {
        let remote = #"{"href":"","locations":{"cfi":"epubcfi(/6/4!/4/2[s2]/1:11)","enveSourceEngine":"foliate","enveSpineIndex":1,"envePreferTextAnchor":true}}"#
        #expect(ProgressConflictResolver.resolve(
            localPosition: 0, localDate: .distantPast,
            serverPosition: 0, serverDate: Date(timeIntervalSince1970: 1_800_000_000),
            protectsAgainstBackwardProgress: true, serverLocator: remote
        ) == .pull)
    }

    @Test func narratedSentenceRoundTripsThroughBookOrbitAndThePublication() async throws {
        let fixture = BookOrbitFixtureServer([
            .init(status: 204, json: ""),
            .init(status: 200, json: #"{"percentage":60,"cfi":"epubcfi(/6/4!/4/2)","positionSeconds":34.25,"mediaOverlayFragment":"s2","mediaOverlaySectionIndex":2,"textUpdatedAt":"2026-12-01T12:00:00Z","narrationUpdatedAt":"2026-12-01T12:00:00Z"}"#),
        ])
        defer { fixture.close() }
        var book = Book(id: "41_ebook_412", title: "Narrated fixture", audioFileIno: "412", providerId: fixture.provider.connection.id, source: .bookOrbit)
        book.mediaType = .ebook
        book.epub3Features = EPUB3Features(hasMediaOverlay: true, estimatedAudioDuration: 60)
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let file = try await Self.epub(in: root)
        let cached = try LocalEbookImporter.shared.cacheRemoteEbook(tempURL: file, preferredFilename: "fixture.epub", bookIdentifier: book.ebookStorageID)
        defer { try? FileManager.default.removeItem(at: cached) }
        let timeline = MediaOverlayTimeline(clips: [
            AudioOverlayClip(fragmentId: "s2", textHref: "one.xhtml", audioSrc: "audio.mp3", clipBegin: 0, clipEnd: 30),
            AudioOverlayClip(fragmentId: "s2", textHref: "two.xhtml", audioSrc: "audio.mp3", clipBegin: 40, clipEnd: 70),
        ])
        let local = try #require(timeline.textLocatorJSONString(clipIndex: 1, audioTime: 44.25, totalProgression: 0.6, isNarration: true))
        #expect(EpubLocationBridge.epubCFI(from: local) == nil)
        try await fixture.provider.updateEbookProgress(for: book, progress: 0.6, epubLocator: local)
        let payload = try fixture.jsonBody(0)
        #expect(payload["source"] as? String == "narration")
        #expect(payload["positionSeconds"] as? Double == 34.25)
        #expect(payload["mediaOverlayFragment"] as? String == "two.xhtml#s2")
        #expect(payload["mediaOverlaySectionIndex"] as? Int == 2)
        let cfi = try #require(payload["cfi"] as? String)
        #expect(cfi.hasPrefix("epubcfi(/6/6"))

        let remote = try #require(await fixture.provider.fetchEbookProgress(for: book))
        let raw = try #require(remote.locator)
        #expect((try? Locator(jsonString: raw)) == nil)
        let resolved = try #require(await EpubCFI.resolvingMediaOverlayLocator(raw, epubFileURL: cached))
        let readium = try Locator(jsonString: resolved)
        #expect(readium.href.string == "two.xhtml")
        let position = try #require(timeline.resolveEPUB3Locator(locatorJSON: resolved))
        #expect(position.clipIndex == 1)
        #expect(position.audioTime == 44.25)
        #expect(remote.progress == 0.6)
        book.epubLocator = raw
        let player = MediaOverlayPlaybackService(profileSession: .owner)
        let prepared = MediaOverlayPlaybackService.OverlayAudioResult(
            tracks: [], totalDuration: 70, chapters: [], timeline: timeline, audioDirectory: root
        )
        #expect(await player.resumeTime(for: book, result: prepared) == 44.25)

        let textOnly = try #require(EpubLocationBridge.readiumLocator(href: nil, epubCFI: cfi, fraction: 0.6, sourceEngine: .foliate))
        let textResolved = try #require(await EpubCFI.resolvingMediaOverlayLocator(textOnly, epubFileURL: cached))
        #expect(try Locator(jsonString: textResolved).href.string == "two.xhtml")
        #expect(timeline.resolveEPUB3Locator(locatorJSON: textResolved)?.clipIndex == 1)
        book.epubLocator = textOnly
        #expect(await player.resumeTime(for: book, result: prepared) == 40)
    }

    @Test func webNarrationWithoutSecondsStillKeepsItsChapterAndSentence() async throws {
        let fixture = BookOrbitFixtureServer([.init(status: 200, json: #"{"percentage":60,"cfi":"epubcfi(/6/4!/4/2)","positionSeconds":null,"mediaOverlayFragment":"two.xhtml#s2","mediaOverlaySectionIndex":2,"textUpdatedAt":"2026-12-01T12:00:00Z","narrationUpdatedAt":"2026-12-01T12:01:00Z"}"#)])
        defer { fixture.close() }
        var book = Book(id: "41_ebook_412", title: "Fixture", audioFileIno: "412", providerId: fixture.provider.connection.id, source: .bookOrbit)
        book.mediaType = .ebook
        let remote = try #require(await fixture.provider.fetchEbookProgress(for: book))
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let file = try await Self.epub(in: root)
        let raw = try #require(remote.locator)
        let resolved = try #require(await EpubCFI.resolvingMediaOverlayLocator(raw, epubFileURL: file))
        let locator = try Locator(jsonString: resolved)
        #expect(locator.href.string == "two.xhtml")
        #expect(locator.locations.fragments == ["s2"])
        #expect(remote.updatedAt == ISO8601Timestamp.parse("2026-12-01T12:01:00Z"))
        let timeline = MediaOverlayTimeline(clips: [
            AudioOverlayClip(fragmentId: "s2", textHref: "one.xhtml", audioSrc: "audio.mp3", clipBegin: 0, clipEnd: 30),
            AudioOverlayClip(fragmentId: "s2", textHref: "two.xhtml", audioSrc: "audio.mp3", clipBegin: 30, clipEnd: 60),
        ])
        #expect(timeline.resolveEPUB3Locator(locatorJSON: resolved)?.audioTime == 30)
        let invalid = raw.replacingOccurrences(of: "\"enveSpineIndex\":2", with: "\"enveSpineIndex\":99")
        #expect(await EpubCFI.resolvingMediaOverlayLocator(invalid, epubFileURL: file) == nil)
        #expect(timeline.resolveEPUB3Locator(locatorJSON: invalid) == nil)
        let wrongChapter = raw.replacingOccurrences(of: "two.xhtml", with: "one.xhtml")
        #expect(wrongChapter != raw)
        #expect(await EpubCFI.resolvingMediaOverlayLocator(wrongChapter, epubFileURL: file) == nil)
        #expect(timeline.resolveEPUB3Locator(locatorJSON: wrongChapter) == nil)
        #expect(await EpubCFI.resolvingMediaOverlayLocator(resolved, epubFileURL: file) == resolved)
    }

    @Test func laterTextMoveWinsOverAnOlderNarrationMarker() async throws {
        let fixture = BookOrbitFixtureServer([.init(status: 200, json: #"{"percentage":25,"cfi":"epubcfi(/6/4!/4/2)","positionSeconds":45,"mediaOverlayFragment":"s2","mediaOverlaySectionIndex":2,"textUpdatedAt":"2026-12-01T12:01:00Z","narrationUpdatedAt":"2026-12-01T12:00:00Z"}"#)])
        defer { fixture.close() }
        var book = Book(id: "41_ebook_412", title: "Fixture", audioFileIno: "412", providerId: fixture.provider.connection.id, source: .bookOrbit)
        book.mediaType = .ebook
        let remote = try #require(await fixture.provider.fetchEbookProgress(for: book))
        #expect(EpubLocationBridge.epubCFI(from: remote.locator) == "epubcfi(/6/4!/4/2)")
        #expect(EpubLocationBridge.narratedAudioTime(from: remote.locator) == nil)
        #expect(remote.updatedAt == ISO8601Timestamp.parse("2026-12-01T12:01:00Z"))
    }

    @Test func textBookmarkWinsOverAnUntimedMarkerWithTheSameTimestamp() async throws {
        let fixture = BookOrbitFixtureServer([.init(status: 200, json: #"""
            {"percentage":60,"cfi":"epubcfi(/6/6!/4/2[s2]/1:11)","positionSeconds":null,"mediaOverlayFragment":"two.xhtml#s2",
             "mediaOverlaySectionIndex":2,"textUpdatedAt":"2026-12-01T12:01:00Z","narrationUpdatedAt":"2026-12-01T12:01:00Z"}
            """#)])
        defer { fixture.close() }
        var book = Book(id: "41_ebook_412", title: "Fixture", audioFileIno: "412", providerId: fixture.provider.connection.id, source: .bookOrbit)
        book.mediaType = .ebook
        let remote = try #require(await fixture.provider.fetchEbookProgress(for: book))
        let raw = try #require(remote.locator)
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let epub = try await Self.epub(in: root)
        let exact = try #require(await EpubCFI.resolvingExactTextBookmark(raw, epubFileURL: epub))
        let text = try Locator(jsonString: exact)
        #expect(text.href.string == "two.xhtml")
        #expect(text.text.highlight?.hasPrefix("sentence") == true)
        let marker = try #require(await EpubCFI.resolvingMediaOverlayLocator(raw, epubFileURL: epub))
        #expect(try Locator(jsonString: marker).locations.fragments == ["s2"])
    }

    @Test func ordinaryReadingDoesNotBecomeANarrationWrite() async throws {
        let fixture = BookOrbitFixtureServer([.init(status: 204, json: "")])
        defer { fixture.close() }
        var book = Book(id: "41_ebook_412", title: "Fixture", audioFileIno: "412", providerId: fixture.provider.connection.id, source: .bookOrbit)
        book.mediaType = .ebook
        let locator = #"{"href":"two.xhtml","locations":{"cfi":"epubcfi(/6/6!/4/2)","fragments":["s2","t=34.25"],"enveNarration":false}}"#
        try await fixture.provider.updateEbookProgress(for: book, progress: 0.6, epubLocator: locator)
        let payload = try fixture.jsonBody(0)
        #expect(payload["source"] == nil)
        #expect(payload["positionSeconds"] == nil)
        #expect(payload["mediaOverlayFragment"] == nil)
        #expect(payload["mediaOverlaySectionIndex"] == nil)
    }

    private static func epub(in root: URL) async throws -> URL {
        let contents = root.appendingPathComponent("contents")
        try FileManager.default.createDirectory(at: contents.appendingPathComponent("META-INF"), withIntermediateDirectories: true)
        let chapter = #"<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Fixture</title></head><body><p id="s2">A narrated sentence in this chapter.</p></body></html>"#
        let files = [
            "mimetype": "application/epub+zip",
            "META-INF/container.xml": #"<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0"><rootfiles><rootfile full-path="package.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"#,
            "package.opf": #"<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata/><manifest><item id="cover" href="cover.xhtml" media-type="application/xhtml+xml"/><item id="one" href="one.xhtml" media-type="application/xhtml+xml" media-overlay="smil1"/><item id="two" href="two.xhtml" media-type="application/xhtml+xml" media-overlay="smil2"/><item id="smil1" href="one.smil" media-type="application/smil+xml"/><item id="smil2" href="two.smil" media-type="application/smil+xml"/></manifest><spine><itemref idref="cover" linear="no"/><itemref idref="one"/><itemref idref="two"/></spine></package>"#,
            "cover.xhtml": chapter, "one.xhtml": chapter, "two.xhtml": chapter,
            "one.smil": #"<smil xmlns="http://www.w3.org/ns/SMIL"><body><seq><par><text src="one.xhtml#s2"/><audio src="audio.mp3" clipBegin="0s" clipEnd="30s"/></par></seq></body></smil>"#,
            "two.smil": #"<smil xmlns="http://www.w3.org/ns/SMIL"><body><seq><par><text src="two.xhtml#s2"/><audio src="audio.mp3" clipBegin="40s" clipEnd="70s"/></par></seq></body></smil>"#,
        ]
        for (path, value) in files { try Data(value.utf8).write(to: contents.appendingPathComponent(path)) }
        let file = root.appendingPathComponent("fixture.epub")
        try await FileManager.default.zipItem(at: contents, to: file, shouldKeepParent: false)
        return file
    }
}
