import Foundation
import Testing

@testable import enve

@MainActor
struct AudiobookChapterDetectionTests {
    private typealias Detection = AudiobookChapterDetection

    @Test func singleFileCueSheetBuildsChaptersFromTrackIndexes() {
        let sheet = """
            \u{FEFF}REM GENRE Audiobook
            TITLE "The Whole Book"
            FILE "Book.wav" WAVE
              TRACK 01 AUDIO
                TITLE "Opening Credits"
                INDEX 01 00:00:00
              TRACK 02 AUDIO
                TITLE "Chapter One"
                INDEX 00 00:41:00
                INDEX 01 00:42:30
              TRACK 03 AUDIO
                INDEX 01 125:10:00
            """
        let sections = Detection.cueSections(from: sheet)
        #expect(sections.count == 1)
        #expect(sections[0].fileName == "Book.wav")
        #expect(sections[0].markers.map(\.title) == ["Opening Credits", "Chapter One", "Track 03"])
        #expect(abs(sections[0].markers[1].offset - 42.4) < 0.0001)
        #expect(sections[0].markers[2].offset == 7510)

        let assigned = Detection.assign(sections, toFileNames: ["Book.mp3"], sheetNamedFor: nil)
        let chapters = Detection.chapters(from: [(duration: 8000, markers: assigned?[0] ?? [])])
        #expect(chapters.map(\.title) == ["Opening Credits", "Chapter One", "Track 03"])
        #expect(chapters.map { ($0.startTime * 1000).rounded() / 1000 } == [0, 42.4, 7510])
        #expect(chapters.last?.endTime == 8000)
    }

    @Test func multiFileCueSheetAssignsTrackStartsToTheFileThatContainsThem() throws {
        let sheet = """
            FILE "Part 1.flac" WAVE
              TRACK 01 AUDIO
                TITLE "Chapter 1"
                INDEX 01 00:00:00
              TRACK 02 AUDIO
                TITLE "Chapter 2"
                INDEX 00 09:58:00
            FILE "Part 2.flac" WAVE
                INDEX 01 00:00:00
              TRACK 03 AUDIO
                TITLE "Chapter 3"
                INDEX 01 05:00:00
            """
        let assigned = try #require(
            Detection.assign(
                Detection.cueSections(from: sheet),
                toFileNames: ["Part 1.mp3", "Part 2.mp3"],
                sheetNamedFor: nil
            )
        )
        let chapters = Detection.chapters(from: [
            (duration: 600, markers: assigned[0] ?? []),
            (duration: 600, markers: assigned[1] ?? []),
        ])
        #expect(chapters.map(\.title) == ["Chapter 1", "Chapter 2", "Chapter 3"])
        #expect(chapters.map(\.startTime) == [0, 600, 900])
        #expect(chapters.last?.endTime == 1200)
    }

    @Test func cueSheetReferencingAnUnselectedFileIsRejected() {
        let sheet = """
            FILE "Part 1.mp3" MP3
              TRACK 01 AUDIO
                INDEX 01 00:00:00
            FILE "../Other Book/Part 9.mp3" MP3
              TRACK 02 AUDIO
                INDEX 01 00:00:00
            """
        let assigned = Detection.assign(
            Detection.cueSections(from: sheet),
            toFileNames: ["Part 1.mp3", "Part 2.mp3"],
            sheetNamedFor: nil
        )
        #expect(assigned == nil)
    }

    @Test func overDriveMediaMarkersParseNamesAndTimes() {
        let xml = """
            <Markers>
              <Marker><Name>Opening Credits</Name><Time>0:00.000</Time></Marker>
              <Marker><Name><![CDATA[Chapter 1 <Prologue>]]></Name><Time>1:05.500</Time></Marker>
              <Marker><Name>Tom &amp; Jerry</Name><Time>1:02:03.250</Time></Marker>
              <Marker><Name>Broken</Name><Time>soon</Time></Marker>
            </Markers>
            """
        let markers = Detection.mediaMarkers(fromXML: xml)
        #expect(markers.map(\.title) == ["Opening Credits", "Chapter 1 <Prologue>", "Tom & Jerry"])
        #expect(markers.map(\.offset) == [0, 65.5, 3723.25])
    }

    @Test func explicitContinuedChaptersMergeAcrossFiles() {
        let chapters = Detection.chapters(from: [
            (
                duration: 1000,
                markers: [
                    .init(title: "Chapter 1", offset: 0),
                    .init(title: "Chapter 2", offset: 400),
                ]
            ),
            (
                duration: 1000,
                markers: [
                    .init(title: "Chapter 2 (continued)", offset: 0),
                    .init(title: "Chapter 3", offset: 300),
                ]
            ),
            (
                duration: 500,
                markers: [
                    .init(title: "CHAPTER 3 - Cont.", offset: 0),
                    .init(title: "Chapter 4 (continued)", offset: 200),
                ]
            ),
        ])
        #expect(chapters.map(\.title) == ["Chapter 1", "Chapter 2", "Chapter 3", "Chapter 4 (continued)"])
        #expect(chapters.map(\.startTime) == [0, 400, 1300, 2200])
        #expect(chapters.map(\.endTime) == [400, 1300, 2200, 2500])
    }

    @Test func continuationRequiresAnExplicitSuffix() {
        #expect(Detection.continuationBase(of: "Chapter 7 (Continued)") == "Chapter 7")
        #expect(Detection.continuationBase(of: "Chapter 7, cont'd") == "Chapter 7")
        #expect(Detection.continuationBase(of: "Continued") == "")
        #expect(Detection.continuationBase(of: "The Discontinued Line") == nil)
        #expect(Detection.continuationBase(of: "Chapter 7") == nil)
    }

    @Test func leadingAudioBeforeTheFirstMarkerExtendsThePreviousChapter() {
        let chapters = Detection.chapters(from: [
            (duration: 100, markers: [.init(title: "Intro", offset: 5)]),
            (duration: 100, markers: [.init(title: "Chapter 1", offset: 30), .init(title: "dup", offset: 30.1)]),
        ])
        #expect(chapters.map(\.title) == ["Intro", "Chapter 1"])
        #expect(chapters.map(\.startTime) == [0, 130])
        #expect(chapters.map(\.endTime) == [130, 200])
    }

    @Test func serviceCombinesSiblingSheetsAndIgnoresSheetsOutsideTheBookFolder() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let book = root.appendingPathComponent("Book", isDirectory: true)
        let outside = root.appendingPathComponent("Outside", isDirectory: true)
        try FileManager.default.createDirectory(at: book, withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: outside, withIntermediateDirectories: true)

        let first = book.appendingPathComponent("Part 1.m4a")
        let second = book.appendingPathComponent("Part 2.m4a")
        try Data([0]).write(to: first)
        try Data([0]).write(to: second)
        try """
            TRACK 01 AUDIO
              TITLE "One"
              INDEX 01 00:00:00
            TRACK 02 AUDIO
              TITLE "Two"
              INDEX 01 01:00:00
            """.write(to: book.appendingPathComponent("Part 1.cue"), atomically: true, encoding: .utf8)

        let escaped = outside.appendingPathComponent("Part 2.cue")
        try """
            TRACK 01 AUDIO
              TITLE "Escaped"
              INDEX 01 00:00:00
            """.write(to: escaped, atomically: true, encoding: .utf8)
        try FileManager.default.createSymbolicLink(
            at: book.appendingPathComponent("Part 2.m4a.cue"),
            withDestinationURL: escaped
        )

        let service = LocalLibraryService.shared
        let files = [(url: first, duration: 120.0), (url: second, duration: 120.0)]
        #expect(await service.detectedChapters(for: files, includeFolderSheets: true) == nil)

        try """
            TRACK 01 AUDIO
              TITLE "Two (continued)"
              INDEX 01 00:00:00
            TRACK 02 AUDIO
              TITLE "Three"
              INDEX 01 00:30:00
            """.write(to: book.appendingPathComponent("Part 2.cue"), atomically: true, encoding: .utf8)

        let chapters = try #require(await service.detectedChapters(for: files, includeFolderSheets: false))
        #expect(chapters.map(\.title) == ["One", "Two", "Three"])
        #expect(chapters.map(\.startTime) == [0, 60, 150])
        #expect(chapters.last?.endTime == 240)
    }
}
