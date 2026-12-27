import Foundation
import ReadiumZIPFoundation
@testable import StoryAlignCore
import Testing
@testable import enve

struct TemporaryStorageTests {
    private let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)

    @Test func launchRemovesOnlyAbandonedExtractionAndModelFiles() throws {
        let manager = FileManager.default
        defer { try? manager.removeItem(at: root) }
        let cover = root.appending(path: "enve-cover-\(UUID().uuidString)")
        let other = root.appending(path: "enve-cover-personal")
        let recent = root.appending(path: "enve-cover-\(UUID().uuidString)")
        let link = root.appending(path: "enve-cover-\(UUID().uuidString)")
        let model = root.appending(path: "onnxruntime-123.mlmodel")
        let compiled = root.appending(path: "onnxruntime-123.mlmodelc")
        for dir in [cover, other, compiled, recent] {
            try manager.createDirectory(at: dir, withIntermediateDirectories: true)
        }
        try Data([1]).write(to: model)
        try manager.createSymbolicLink(at: link, withDestinationURL: other)
        let launch = Date().addingTimeInterval(-60)
        for item in [cover, other, model, compiled] {
            try manager.setAttributes([.modificationDate: launch.addingTimeInterval(-60)], ofItemAtPath: item.path)
        }
        EnveApp.removeAbandonedFiles(in: root, before: launch)
        for item in [cover, model, compiled] { #expect(!manager.fileExists(atPath: item.path)) }
        for item in [recent, other, link] { #expect(manager.fileExists(atPath: item.path)) }
    }

    @Test func compiledCacheDropsOldVersionsAndOversizedGenerations() throws {
        let manager = FileManager.default
        defer { try? manager.removeItem(at: root) }
        let current = root.appending(path: "current")
        let old = root.appending(path: "old")
        let compiled = current.appending(path: "model.mlmodelc/weights")
        try manager.createDirectory(at: compiled.deletingLastPathComponent(), withIntermediateDirectories: true)
        try Data([1]).write(to: old)
        try Data(repeating: 1, count: 2048).write(to: compiled)
        QuartzNetModelPackage.trimCompiledModels(in: root, keeping: current)
        #expect(manager.fileExists(atPath: compiled.path))
        #expect(!manager.fileExists(atPath: old.path))
        QuartzNetModelPackage.trimCompiledModels(in: root, keeping: current, limit: 1024)
        #expect(!manager.fileExists(atPath: current.path))
    }

    @Test func coverDoesNotReadUnrelatedAudioAndChecksSelectedEntryCRC() async throws {
        let manager = FileManager.default
        defer { try? manager.removeItem(at: root) }
        let contents = root.appending(path: "contents")
        try manager.createDirectory(at: contents.appending(path: "META-INF"), withIntermediateDirectories: true)
        try manager.createDirectory(at: contents.appending(path: "OPS"), withIntermediateDirectories: true)
        let container = #"<container><rootfiles><rootfile full-path="OPS/package.opf"/></rootfiles></container>"#
        let manifest = #"<package><manifest><item id="cover" properties="cover-image" media-type="image/png" href="cover.png"/></manifest></package>"#
        try Data(container.utf8).write(to: contents.appending(path: "META-INF/container.xml"))
        try Data(manifest.utf8).write(to: contents.appending(path: "OPS/package.opf"))
        let cover = Data("unique-cover-payload".utf8)
        let audio = Data("unique-audio-payload".utf8)
        try cover.write(to: contents.appending(path: "OPS/cover.png"))
        try audio.write(to: contents.appending(path: "OPS/audio.m4a"))
        let epub = root.appending(path: "book.epub")
        try await manager.zipItem(at: contents, to: epub, shouldKeepParent: false, compressionMethod: .none)
        var data = try Data(contentsOf: epub)
        let audioRange = try #require(data.range(of: audio))
        data[audioRange.lowerBound] ^= 1
        try data.write(to: epub)
        let extracted = try #require(await EPUBOPFCoverExtractor.extractCover(epubURL: epub))
        #expect(extracted.bytes == cover)
        #expect(extracted.pathExtension == "png")
        let coverRange = try #require(data.range(of: cover))
        data[coverRange.lowerBound] ^= 1
        try data.write(to: epub)
        let corrupted = await EPUBOPFCoverExtractor.extractCover(epubURL: epub)
        #expect(corrupted == nil)
    }
}
