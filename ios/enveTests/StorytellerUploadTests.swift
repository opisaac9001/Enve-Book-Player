#if os(iOS)
import Foundation
import ReadiumZIPFoundation
import Testing

@testable import enve

struct StorytellerUploadTests {
    private let bookID = "9a5d38e8-9ca0-4f8a-a3cc-16aafe4aee8d"

    private func metadata(_ value: String) throws -> [String: String] {
        try Dictionary(uniqueKeysWithValues: value.split(separator: ",").map { field in
            let parts = field.split(separator: " ", maxSplits: 1)
            let data = try #require(Data(base64Encoded: String(parts[1])))
            return (String(parts[0]), String(decoding: data, as: UTF8.self))
        })
    }

    private func fixture() throws -> URL {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try Data([1, 2, 3]).write(to: url)
        return url
    }

    @Test func newBookUsesOneUUIDAndTotalCount() throws {
        let file = try fixture()
        defer { try? FileManager.default.removeItem(at: file) }
        let plan = try StorytellerUploadPlan(assets: [
            .init(file: file, format: .ebook, filename: "Book.epub"),
            .init(file: file, format: .audiobook, filename: "Hélice 01.m4b"),
        ], replacing: nil)
        let ebook = try metadata(plan.metadata(plan.items[0]))
        let audio = try metadata(plan.metadata(plan.items[1]))
        #expect(plan.path == "/api/v2/books/upload")
        #expect(plan.total == 6)
        #expect(ebook["bookUuid"] == plan.bookID)
        #expect(audio["bookUuid"] == plan.bookID)
        #expect(audio["filename"] == "Hélice 01.m4b")
        #expect(ebook["totalFiles"] == "2")
        #expect(audio["totalAudioFiles"] == "1")
        #expect(audio["filetype"] == "audio/mp4")
        #expect(ebook["batchId"] == nil)
    }

    @Test func replacementKeepsMetadataAndGroupsAudioTracks() throws {
        let file = try fixture()
        defer { try? FileManager.default.removeItem(at: file) }
        let plan = try StorytellerUploadPlan(assets: [
            .init(file: file, format: .audiobook, filename: "01.m4b"),
            .init(file: file, format: .audiobook, filename: "02.mp3"),
        ], replacing: bookID)
        let first = try metadata(plan.metadata(plan.items[0]))
        let second = try metadata(plan.metadata(plan.items[1]))
        #expect(plan.path == "/api/v2/books/\(bookID)/replace-asset/upload")
        #expect(first["bookUuid"] == bookID)
        #expect(first["batchId"] != nil)
        #expect(first["batchId"] == second["batchId"])
        #expect(first["totalAudioFiles"] == "2")
        #expect(first["format"] == "audiobook")
        #expect(first["metadataFieldOverrides"]?.contains(#""title":"skip""#) == true)
        let narrated = try StorytellerUploadPlan(assets: [
            .init(file: file, format: .readaloud, filename: "Narrated.epub"),
        ], replacing: bookID)
        let fields = try metadata(narrated.metadata(narrated.items[0]))
        #expect(fields["format"] == "readaloud")
        #expect(fields["filetype"] == "application/epub+zip")
    }

    @Test func rejectsUnsafePathsAndIncompatibleBatches() throws {
        let file = try fixture()
        defer { try? FileManager.default.removeItem(at: file) }
        let ebook = StorytellerUploadAsset(file: file, format: .ebook, filename: "Book.epub")
        let narrated = StorytellerUploadAsset(file: file, format: .readaloud, filename: "Narrated.epub")
        let audio = StorytellerUploadAsset(file: file, format: .audiobook, filename: "Track.mp3")
        for assets in [[ebook, narrated], [audio, audio], [narrated, audio], [ebook, audio],
                       [.init(file: file, format: .ebook, filename: "../Book.epub")],
                       [.init(file: file, format: .readaloud, filename: "Wrong.mp3")]] {
            #expect(throws: StorytellerUploadError.self) { try StorytellerUploadPlan(assets: assets, replacing: bookID) }
        }
        #expect(throws: StorytellerUploadError.self) { try StorytellerUploadPlan(assets: [ebook], replacing: "../invalid") }
    }

    @Test(arguments: [false, true])
    func narratedEPUBNeedsAudioAndSMIL(includeAudio: Bool) async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let input = root.appendingPathComponent("input", isDirectory: true)
        try FileManager.default.createDirectory(at: input.appendingPathComponent("META-INF"), withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        for name in ["META-INF/container.xml", "content.opf", "chapter.smil"] {
            try Data("<fixture/>".utf8).write(to: input.appendingPathComponent(name))
        }
        if includeAudio { try Data([0xff, 0xfb]).write(to: input.appendingPathComponent("chapter.mp3")) }
        let file = root.appendingPathComponent("narrated.epub")
        try await FileManager.default.zipItem(at: input, to: file, shouldKeepParent: false)
        let plan = try StorytellerUploadPlan(assets: [.init(file: file, format: .readaloud)], replacing: bookID)
        if includeAudio {
            try await plan.validateEPUBs()
        } else {
            await #expect(throws: StorytellerUploadError.self) { try await plan.validateEPUBs() }
        }
    }

    @Test func uploadLocationCannotChangeTheOriginOrTargetBook() throws {
        let file = try fixture()
        defer { try? FileManager.default.removeItem(at: file) }
        let plan = try StorytellerUploadPlan(assets: [.init(file: file, format: .ebook, filename: "Book.epub")], replacing: bookID)
        let endpoint = try #require(URL(string: "https://library.test/base\(plan.path)"))
        let id = String(repeating: "a", count: 32) + ".epub"
        for location in [id, "\(plan.path)/\(id)", "\(endpoint.absoluteString)/\(id)"] {
            #expect(try plan.resource(location, endpoint: endpoint) == "\(plan.path)/\(id)")
        }
        for location in ["https://other.test\(plan.path)/\(id)", "//other.test\(plan.path)/\(id)",
                         "\(plan.path)/../\(id)", "\(plan.path)/\(id)?query", "/other/\(id)", "invalid", "%2e%2e"] {
            #expect(throws: StorytellerUploadError.self) { try plan.resource(location, endpoint: endpoint) }
        }
    }
}
#endif
