import AVFoundation
import Foundation
import Logging

extension LocalLibraryService {
    nonisolated func hasUsableChapters(_ chapters: [LocalChapter]?) -> Bool {
        chapters?.contains { $0.duration > 0 && $0.endTime > $0.startTime } ?? false
    }

    /// Chapters from sibling CUE sheets or OverDrive MediaMarkers, used only when every file is covered.
    func detectedChapters(
        for files: [(url: URL, duration: TimeInterval)],
        includeFolderSheets: Bool
    ) async -> [LocalChapter]? {
        guard !files.isEmpty, files.allSatisfy({ $0.duration.isFinite && $0.duration > 0 }) else { return nil }

        var markers: [[AudiobookChapterDetection.Marker]?] = Array(repeating: nil, count: files.count)
        let fileNames = files.map { $0.url.lastPathComponent }

        for sheetURL in cueSheetCandidateURLs(forAudioURLs: files.map { $0.url }, includeFolderSheets: includeFolderSheets) {
            guard markers.contains(where: { $0 == nil }) else { break }
            guard let text = cueSheetText(at: sheetURL) else { continue }
            let sheetName = sheetURL.deletingPathExtension().lastPathComponent
            let namedIndex = files.firstIndex {
                $0.url.lastPathComponent == sheetName || $0.url.deletingPathExtension().lastPathComponent == sheetName
            }
            guard
                let assigned = AudiobookChapterDetection.assign(
                    AudiobookChapterDetection.cueSections(from: text),
                    toFileNames: fileNames,
                    sheetNamedFor: namedIndex
                )
            else { continue }
            for (index, fileMarkers) in assigned where markers[index] == nil {
                markers[index] = fileMarkers
            }
        }

        for index in files.indices where markers[index] == nil {
            guard let found = await overDriveMediaMarkers(in: files[index].url) else { return nil }
            markers[index] = found
        }

        let chapters = AudiobookChapterDetection.chapters(
            from: zip(files, markers).map { (duration: $0.duration, markers: $1 ?? []) }
        )
        guard chapters.count >= 2 else { return nil }
        AppLogger.network.info("Detected \(chapters.count) chapters from CUE sheets or MediaMarkers across \(files.count) file(s)")
        return chapters
    }

    /// Embedded container chapters stay authoritative for a single file; playback reads them when the
    /// book carries no chapters of its own.
    func detectedSingleFileChapters(
        at url: URL,
        knownDuration: TimeInterval?,
        includeFolderSheets: Bool
    ) async -> [LocalChapter]? {
        guard url.pathExtension.lowercased() == "mp3"
            || !cueSheetCandidateURLs(forAudioURLs: [url], includeFolderSheets: includeFolderSheets).isEmpty
        else { return nil }
        var duration = knownDuration ?? 0
        if !duration.isFinite || duration <= 0 {
            duration = (try? await AVURLAsset(url: url).load(.duration).seconds) ?? 0
        }
        guard let chapters = await detectedChapters(for: [(url: url, duration: duration)], includeFolderSheets: includeFolderSheets)
        else { return nil }
        if await hasEmbeddedChapters(at: url) { return nil }
        return chapters
    }

    private nonisolated func hasEmbeddedChapters(at url: URL) async -> Bool {
        let asset = AVURLAsset(url: url)
        guard let locales = try? await asset.load(.availableChapterLocales) else { return false }
        for locale in locales {
            let groups = try? await asset.loadChapterMetadataGroups(withTitleLocale: locale, containingItemsWithCommonKeys: [])
            if (groups?.count ?? 0) > 1 { return true }
        }
        return false
    }

    /// Libby/OverDrive MP3 parts carry their chapter list as XML in an ID3 TXXX frame.
    private nonisolated func overDriveMediaMarkers(in url: URL) async -> [AudiobookChapterDetection.Marker]? {
        guard url.pathExtension.lowercased() == "mp3",
            let items = try? await AVURLAsset(url: url).load(.metadata)
        else { return nil }
        for item in items where item.identifier == .id3MetadataUserText {
            guard let text = try? await item.load(.stringValue), text.contains("<Marker") else { continue }
            let markers = AudiobookChapterDetection.mediaMarkers(fromXML: text)
            if !markers.isEmpty { return markers }
        }
        return nil
    }
}
