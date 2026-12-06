import AVFoundation
import Foundation
import Logging
import UIKit

extension UnifiedDownloadService {
    func cacheAssetsForOffline(book: Book) async {
        guard !isRetired, !Task.isCancelled else { return }
        let bookId = book.downloadKey
        let diagnosticID = DiagnosticLogSanitizer.identifier(for: book.stableId)

        do {
            try persistOfflineMetadata(for: book)
            acknowledgeOfflineAudioMetadata(bookId: bookId)
        } catch {
            AppLogger.network.error("Could not persist offline download metadata")
        }

        let saved = storageManager.coverOverridePath(for: bookId)
        let original = LocalStorageManager.CoverOverride(at: saved)
        if let coverURL = book.coverURL, !original.isCurrent(for: coverURL) {
            do {
                if !imageCache.hasImage(for: coverURL) {
                    let coverData: Data?
                    if book.source == .booklore,
                        let provider = providerConnections.provider(for: book) as? BookloreProvider,
                        BookloreTransport.origin(for: provider.connection.url)?.matches(coverURL) == true
                    {
                        let (fetched, _) = try await provider.fetchImageData(url: coverURL)
                        coverData = UIImage(data: fetched) != nil ? fetched : nil
                    } else {
                        let config = NetworkPolicyService.shared.makeSessionConfiguration(
                            allowCellular: true,
                            isolatesCredentials: storageManager.profileStorageLocations.profileID != FamilyProfile.ownerID
                        )
                        config.timeoutIntervalForRequest = 15
                        let session = URLSession(configuration: config)
                        let (fetched, _) = try await session.data(from: coverURL)
                        coverData = fetched
                    }
                    guard !Task.isCancelled, !isRetired else { return }
                    if let data = coverData, let image = UIImage(data: data) {
                        imageCache.save(image, for: coverURL)
                        if LocalStorageManager.CoverOverride(at: saved) == original {
                            _ = try? storageManager.saveCoverOverride(for: bookId, imageData: data, sourceURL: coverURL)
                        }
                        AppLogger.network.debug("[Download] Cover cached bookDiagnosticID=\(diagnosticID)")
                    }
                } else if let image = await imageCache.image(for: coverURL),
                    !Task.isCancelled, !isRetired, LocalStorageManager.CoverOverride(at: saved) == original,
                    let data = image.jpegData(compressionQuality: 0.85)
                {
                    _ = try? storageManager.saveCoverOverride(for: bookId, imageData: data, sourceURL: coverURL)
                    AppLogger.network.debug("[Download] Cover promoted bookDiagnosticID=\(diagnosticID)")
                }
            } catch {
                AppLogger.network.error(
                    "Failed to cache cover bookDiagnosticID=\(diagnosticID), code=\((error as NSError).code)"
                )
            }
        }

        guard !Task.isCancelled, !isRetired else { return }
        await refreshOfflineMetadataFromDownloadedFiles(book: book, bookId: bookId)
    }

    func persistOfflineMetadata(for book: Book) throws {
        let metadata = OfflineBookMetadata(
            id: book.id, stableId: book.stableId, title: book.title, author: book.author,
            narrator: book.narrator, duration: book.duration, chapters: book.chapters,
            audioTracks: book.audioTracks, coverURLString: book.coverURL?.absoluteString, source: book.source
        )
        try storageManager.saveMetadataOverride(metadata, for: book.downloadKey)
    }

    func refreshOfflineMetadataFromDownloadedFiles(book: Book, bookId: String) async {
        let diagnosticID = DiagnosticLogSanitizer.identifier(for: book.stableId)

        #if os(iOS)
        guard let localFiles = storageManager.localAudiobookFilesIfExists(for: book),
            let primaryFile = localFiles.first,
            !localFiles.isEmpty
        else {
            return
        }

        do {
            let primaryMetadata = try await localMetadata.loadMetadataForDownloadedAudio(at: primaryFile.path)

            var sessionFallbackDurations: [Int: TimeInterval] = [:]
            if book.source == .booklore,
                let provider = providerConnections.provider(for: book) as? BookloreProvider,
                let session = try? await provider.startPlaybackSession(for: book)
            {
                for track in session.audioTracks {
                    let duration = max(track.duration, 0)
                    if duration > 0 {
                        sessionFallbackDurations[track.index] = duration
                    }
                }
            }

            var rebuiltTracks: [AudioTrack] = []
            rebuiltTracks.reserveCapacity(localFiles.count)

            let orderedBookTracks = (book.audioTracks ?? []).sorted {
                $0.startOffset == $1.startOffset ? $0.index < $1.index : $0.startOffset < $1.startOffset
            }
            var runningOffset: TimeInterval = 0
            for (index, fileURL) in localFiles.enumerated() {
                let fileMetadata = try? await localMetadata.loadMetadataForDownloadedAudio(at: fileURL.path)
                let fallbackDuration = index < orderedBookTracks.count ? orderedBookTracks[index].duration : 0
                let sessionDuration = sessionFallbackDurations[index] ?? 0
                let probedDuration = localAudioDuration(for: fileURL) ?? 0
                let duration = max(probedDuration, fileMetadata?.duration ?? 0, fallbackDuration, sessionDuration)
                let title =
                    fileMetadata?.title.isEmpty == false
                    ? fileMetadata?.title
                    : fileURL.deletingPathExtension().lastPathComponent

                rebuiltTracks.append(
                    AudioTrack(
                        id: "\(bookId)_track_\(index)",
                        index: index,
                        title: title,
                        filePath: fileURL.path,
                        contentUrl: nil,
                        duration: duration,
                        startOffset: runningOffset,
                        format: fileURL.pathExtension
                    )
                )
                runningOffset += duration
            }

            let synthesizedTrackChapters: [Chapter] = rebuiltTracks.enumerated().map { index, track in
                Chapter(
                    id: "offline_track_\(index)",
                    start: track.startOffset,
                    end: track.startOffset + max(track.duration, 0),
                    title: track.title ?? "Chapter \(index + 1)",
                    index: index
                )
            }

            let embeddedChapters = primaryMetadata.chapters?.enumerated().map { index, chapter in
                Chapter(
                    id: chapter.id,
                    start: chapter.startTime,
                    end: chapter.endTime,
                    title: chapter.title,
                    index: index
                )
            }

            let resolvedDuration: TimeInterval = {
                let summed = rebuiltTracks.reduce(0) { $0 + max($1.duration, 0) }
                if summed > 0 { return summed }
                if let d = book.duration, d > 0 { return d }
                return primaryMetadata.duration ?? 0
            }()

            let resolvedChapters: [Chapter]? = {
                if let existing = book.chapters, existing.count > 1 { return existing }
                if let embeddedChapters, !embeddedChapters.isEmpty { return embeddedChapters }
                return synthesizedTrackChapters.isEmpty ? nil : synthesizedTrackChapters
            }()

            let metadata = OfflineBookMetadata(
                id: book.id,
                stableId: book.stableId,
                title: book.title,
                author: primaryMetadata.author ?? book.author,
                narrator: primaryMetadata.narrator ?? book.narrator,
                duration: resolvedDuration > 0 ? resolvedDuration : nil,
                chapters: resolvedChapters,
                audioTracks: rebuiltTracks.isEmpty ? book.audioTracks : rebuiltTracks,
                coverURLString: primaryMetadata.coverImagePath ?? book.thumb,
                source: book.source
            )

            guard !Task.isCancelled, !isRetired else { return }
            try storageManager.saveMetadataOverride(metadata, for: bookId)
            AppLogger.network.debug("Refreshed offline metadata bookDiagnosticID=\(diagnosticID)")
        } catch {
            AppLogger.network.error(
                "Failed to refresh downloaded metadata bookDiagnosticID=\(diagnosticID): \(error.localizedDescription)"
            )
        }
        #endif
    }

    private func localAudioDuration(for fileURL: URL) -> TimeInterval? {
        guard let player = try? AVAudioPlayer(contentsOf: fileURL) else { return nil }
        let seconds = player.duration
        guard seconds.isFinite, seconds > 0 else { return nil }
        return seconds
    }
}
