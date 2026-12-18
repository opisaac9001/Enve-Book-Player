#if !os(tvOS)
import Foundation
import ReadiumZIPFoundation

nonisolated enum BookAnalysisEPUBReader {
    private static let ratioCheckThreshold: UInt64 = 1024 * 1024

    @concurrent
    static func analyze(
        epubURL: URL,
        languageHint: String?,
        limits: BookAnalysisLimits,
        progress: @escaping @Sendable (Double) async -> Void
    ) async throws -> BookAnalysis {
        try Task.checkCancellation()
        let fileSize = (try FileManager.default.attributesOfItem(atPath: epubURL.path)[.size] as? NSNumber)?.int64Value ?? 0
        guard fileSize <= limits.maxArchiveBytes else { throw BookAnalysisError.fileTooLarge }

        let scratch = FileManager.default.temporaryDirectory
            .appendingPathComponent("enve-book-analysis-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: scratch, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: scratch) }

        let archive = try await ArchiveReader(url: epubURL, limits: limits, scratch: scratch)

        guard let containerData = try await archive.data(at: BookAnalysisPackage.containerPath, maxBytes: limits.maxPackageDocumentBytes),
            let opfPath = BookAnalysisPackage.rootfilePath(containerData: containerData),
            let opfData = try await archive.data(at: opfPath, maxBytes: limits.maxPackageDocumentBytes)
        else {
            throw BookAnalysisError.missingPackageDocument
        }
        let package = BookAnalysisPackage(opfData: opfData, opfPath: opfPath)
        guard !package.spine.isEmpty else { throw BookAnalysisError.missingSpine }

        if let encryptionData = try await archive.data(at: BookAnalysisPackage.encryptionPath, maxBytes: limits.maxPackageDocumentBytes) {
            let encrypted = BookAnalysisPackage.encryptedPaths(encryptionData: encryptionData)
            if package.spine.contains(where: encrypted.contains) { throw BookAnalysisError.encrypted }
        }

        var titles: [String: String] = [:]
        if let navPath = package.navPath,
            let navData = try await archive.data(at: navPath, maxBytes: limits.maxPackageDocumentBytes)
        {
            titles = BookAnalysisPackage.navigationTitles(navData: navData, navPath: navPath)
        }
        if titles.isEmpty, let ncxPath = package.ncxPath,
            let ncxData = try await archive.data(at: ncxPath, maxBytes: limits.maxPackageDocumentBytes)
        {
            titles = BookAnalysisPackage.ncxTitles(ncxData: ncxData, ncxPath: ncxPath)
        }

        let tocCoversSpine = package.spine.contains { titles[$0] != nil }
        var statistics = BookAnalysisStatistics(languageHint: languageHint, metadataLanguage: package.language)
        var contentBytes: UInt64 = 0
        for (offset, path) in package.spine.enumerated() {
            try Task.checkCancellation()
            guard let data = try await archive.data(at: path, maxBytes: limits.maxContentDocumentBytes) else { continue }
            contentBytes += UInt64(data.count)
            guard contentBytes <= limits.maxTotalContentBytes else { throw BookAnalysisError.resourceTooLarge(path: path) }

            let document = BookAnalysisDocumentText(data: data)
            // Spine documents without their own TOC entry continue the current chapter (split chapter files).
            if let title = titles[path] {
                statistics.beginChapter(title: title, href: path)
            } else if !tocCoversSpine || !statistics.hasChapter {
                statistics.beginChapter(title: document.heading ?? document.title, href: path)
            }
            for (blockIndex, block) in document.blocks.enumerated() {
                if blockIndex.isMultiple(of: 64) { try Task.checkCancellation() }
                statistics.consume(block)
            }
            await progress(Double(offset + 1) / Double(package.spine.count))
        }

        try Task.checkCancellation()
        let analysis = statistics.finish(analyzedAt: Date())
        guard analysis.totals.wordCount > 0 else { throw BookAnalysisError.noText }
        return analysis
    }

    private nonisolated struct ArchiveReader {
        private let archive: Archive
        private let entries: [String: Entry]
        private let caseInsensitiveEntries: [String: Entry]
        private let limits: BookAnalysisLimits
        private let scratch: URL

        init(url: URL, limits: BookAnalysisLimits, scratch: URL) async throws {
            let archive = try await Archive(url: url, accessMode: .read)
            let all = try await archive.entries()
            guard all.count <= limits.maxEntryCount else { throw BookAnalysisError.tooManyEntries }

            var entries: [String: Entry] = [:]
            var caseInsensitive: [String: Entry] = [:]
            for entry in all where entry.type == .file {
                guard let path = BookAnalysisPackage.resolve(href: entry.path.replacingOccurrences(of: "\\", with: "/"), relativeTo: "")
                else { continue }
                if entries[path] == nil { entries[path] = entry }
                if caseInsensitive[path.lowercased()] == nil { caseInsensitive[path.lowercased()] = entry }
            }
            self.archive = archive
            self.entries = entries
            caseInsensitiveEntries = caseInsensitive
            self.limits = limits
            self.scratch = scratch
        }

        /// Returns nil when the entry does not exist. Extracted bytes never outlive this call on disk.
        func data(at path: String, maxBytes: UInt64) async throws -> Data? {
            guard let entry = entries[path] ?? caseInsensitiveEntries[path.lowercased()] else { return nil }
            let declared = entry.uncompressedSize
            let exceedsRatio =
                declared > BookAnalysisEPUBReader.ratioCheckThreshold
                && declared / max(entry.compressedSize, 1) > limits.maxCompressionRatio
            guard declared <= maxBytes, !exceedsRatio else { throw BookAnalysisError.resourceTooLarge(path: path) }

            let destination = scratch.appendingPathComponent(UUID().uuidString)
            defer { try? FileManager.default.removeItem(at: destination) }
            _ = try await archive.extract(entry, to: destination)

            let extracted = (try FileManager.default.attributesOfItem(atPath: destination.path)[.size] as? NSNumber)?.uint64Value ?? 0
            guard extracted <= maxBytes else { throw BookAnalysisError.resourceTooLarge(path: path) }
            return try Data(contentsOf: destination)
        }
    }
}
#endif
