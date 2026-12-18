import Foundation
import Logging

final class LocalStorageManager {
    static let shared = LocalStorageManager()

    nonisolated private let storage: ProfileStorageLocations
    private let isDownloadActive: @MainActor (String) -> Bool

    nonisolated var profileStorageLocations: ProfileStorageLocations { storage }

    func hasActiveDownload(for book: Book) -> Bool {
        isDownloadActive(book.downloadKey)
    }

    func completedAudiobookFiles(for book: Book) throws -> [URL] {
        guard !hasActiveDownload(for: book) else { throw ProfileDownloadImportError.incompleteDownload }
        guard let files = localAudiobookFilesIfExists(for: book), !files.isEmpty else {
            throw ProfileDownloadImportError.missingMedia
        }
        if let tracks = book.audioTracks, tracks.count > 1, files.count != tracks.count {
            throw ProfileDownloadImportError.missingMedia
        }
        for file in files {
            guard let root = candidateAudiobooksDirectories().first(where: {
                file.standardizedFileURL.path.hasPrefix($0.standardizedFileURL.path + "/")
            }) else { throw ProfileDownloadImportError.invalidMediaPath }
            let boundary = root == audiobooksDirectory
                ? storage.applicationSupportDirectory : storage.documentsDirectory
            try Self.validateImportPath(file, within: boundary)
            let values = try file.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey])
            guard values.isRegularFile == true, values.isSymbolicLink != true else {
                throw ProfileDownloadImportError.invalidMediaPath
            }
        }
        return files
    }

    static func validateImportPath(_ url: URL, within root: URL) throws {
        let root = root.standardizedFileURL
        let url = url.standardizedFileURL
        guard url.path == root.path || url.path.hasPrefix(root.path + "/") else {
            throw ProfileDownloadImportError.invalidMediaPath
        }
        var component = url
        while component.path.count >= root.path.count {
            if FileManager.default.fileExists(atPath: component.path) {
                let values = try component.resourceValues(forKeys: [.isSymbolicLinkKey])
                guard values.isSymbolicLink != true else { throw ProfileDownloadImportError.invalidMediaPath }
            }
            if component == root { break }
            component.deleteLastPathComponent()
        }
        let resolvedRoot = root.resolvingSymlinksInPath().path
        let resolved = url.resolvingSymlinksInPath().path
        guard resolved == resolvedRoot || resolved.hasPrefix(resolvedRoot + "/") else {
            throw ProfileDownloadImportError.invalidMediaPath
        }
    }

    nonisolated var audiobooksDirectory: URL {
        storage.applicationSupportDirectory.appendingPathComponent("Enve/Audiobooks", isDirectory: true)
    }

    nonisolated private var legacyDocumentsAudiobooksDirectory: URL? {
        guard storage.profileID == FamilyProfile.ownerID else { return nil }
        return storage.documentsDirectory.appendingPathComponent("Enve/Audiobooks", isDirectory: true)
    }

    nonisolated private var metadataDirectory: URL {
        storage.applicationSupportDirectory.appendingPathComponent("Enve/Metadata", isDirectory: true)
    }

    private var playbackStateDirectory: URL {
        storage.applicationSupportDirectory.appendingPathComponent("Enve/PlaybackState", isDirectory: true)
    }

    nonisolated private var coverOverridesDirectory: URL {
        storage.applicationSupportDirectory.appendingPathComponent("Enve/Covers", isDirectory: true)
    }

    private var storageDirectories: [URL] {
        [audiobooksDirectory, metadataDirectory, playbackStateDirectory]
    }

    nonisolated(unsafe) private let fileManager = FileManager.default
    private let operationQueue = DispatchQueue(label: "com.enve.LocalStorageManager", attributes: .concurrent)

    nonisolated(unsafe) private var needsReVerification: Set<String> = []
    private let reVerificationQueue = DispatchQueue(label: "com.enve.reVerification", attributes: .concurrent)

    private init() {
        storage = .owner
        isDownloadActive = { UnifiedDownloadService.shared.hasActiveTaskForBookId($0) }
        createDirectoriesIfNeeded()
        let center = NotificationCenter.default
        center.addObserver(
            forName: UnifiedDownloadService.downloadCompletedNotification,
            object: nil,
            queue: nil
        ) { [weak self] _ in self?.invalidateDownloadedIdsCache() }
        center.addObserver(
            forName: UnifiedDownloadService.downloadFailedNotification,
            object: nil,
            queue: nil
        ) { [weak self] _ in self?.invalidateDownloadedIdsCache() }
    }

    init(
        storage: ProfileStorageLocations,
        isDownloadActive: @escaping @MainActor (String) -> Bool
    ) throws {
        self.storage = storage
        self.isDownloadActive = isDownloadActive
        for directory in storageDirectories {
            try fileManager.createDirectory(at: directory, withIntermediateDirectories: true)
        }
    }

    nonisolated private func candidateAudiobooksDirectories() -> [URL] {
        var dirs: [URL] = [audiobooksDirectory]
        if let legacy = legacyDocumentsAudiobooksDirectory {
            dirs.append(legacy)
        }
        return dirs
    }

    private func createDirectoriesIfNeeded() {
        for directory in storageDirectories {
            do {
                try fileManager.createDirectory(at: directory, withIntermediateDirectories: true, attributes: nil)
                AppLogger.network.info("Storage directory ready: \(directory.lastPathComponent)")
            } catch {
                AppLogger.network.error(
                    "Failed to create storage directory pathDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: directory.standardizedFileURL.path)): \(error)"
                )
            }
        }
    }

    nonisolated static func sanitizedId(for bookId: String) -> String {
        let sanitized = bookId
            .replacingOccurrences(of: "/", with: "-")
            .replacingOccurrences(of: "\\", with: "-")
            .replacingOccurrences(of: ":", with: "-")
            .replacingOccurrences(of: "?", with: "-")
            .replacingOccurrences(of: "&", with: "-")
            .replacingOccurrences(of: "=", with: "-")
        return sanitized.isEmpty || sanitized == "." || sanitized == ".." ? "_" : sanitized
    }

    nonisolated func bookAudioDirectory(for bookId: String) -> URL {
        bookAudioDirectory(for: bookId, in: audiobooksDirectory)
    }

    nonisolated private func bookAudioDirectory(for bookId: String, in audiobooksRoot: URL) -> URL {
        audiobooksRoot.appendingPathComponent(LocalStorageManager.sanitizedId(for: bookId), isDirectory: true)
    }

    nonisolated private func candidateBookIds(for book: Book) -> [String] {
        var ids: [String] = []

        func appendUnique(_ value: String?) {
            guard let value, !value.isEmpty else { return }
            if !ids.contains(value) { ids.append(value) }
        }

        appendUnique(book.downloadKey)
        appendUnique(book.stableId)
        appendUnique(book.id)
        appendUnique(book.ratingKey)

        switch book.source {
        case .plex:
            appendUnique("plex:\(book.id)")
            appendUnique("plex:\(book.ratingKey)")
        case .audiobookshelf, .webdav, .jellyfin, .emby, .booklore, .realdebrid, .komga, .kavita, .opds, .storyteller, .enveLibrary, .bookOrbit, .silo, .oneDrive,
            .torbox:
            appendUnique("\(book.source.rawValue):\(book.backendId ?? "unknown"):\(book.id)")
            appendUnique("\(book.source.rawValue):\(book.providerId.uuidString):\(book.id)")
        case .local:
            appendUnique("local:unknown:\(book.id)")
            appendUnique("local:\(book.backendId ?? "unknown"):\(book.id)")
        case .smb:
            appendUnique("smb:unknown:\(book.id)")
            appendUnique("smb:\(book.backendId ?? "unknown"):\(book.id)")
        }

        return ids
    }

    nonisolated func ownedCandidateBookIds(for book: Book, downloadedIds: Set<String>? = nil) -> [String] {
        if book.libraryId == "rescued-downloads" {
            var ids = [book.downloadKey]
            if book.stableId != book.downloadKey { ids.append(book.stableId) }
            if let partKey = book.partKey, !partKey.isEmpty, !ids.contains(partKey) {
                ids.append(partKey)
            }
            return ids
        }

        let rawLegacyIds = Set([book.id, book.ratingKey].filter { !$0.isEmpty })

        return candidateBookIds(for: book).filter { candidateId in
            if let downloadedIds, !downloadedIds.contains(Self.sanitizedId(for: candidateId)) {
                return false
            }
            guard rawLegacyIds.contains(candidateId),
                candidateId != book.downloadKey,
                candidateId != book.stableId
            else {
                return true
            }

            guard let metadata = try? loadMetadataOverride(OfflineBookMetadata.self, for: candidateId) else {
                return false
            }
            return metadata.stableId == book.stableId
        }
    }

    private static func isStoredAudioFile(_ url: URL, size: Int64) -> Bool {
        if size >= 102_400 { return true }
        // Only trust short chapters from atomically published downloads.
        guard size > 1024, url.lastPathComponent.hasPrefix("chapter_"),
            AtomicDownloadDirectory.attemptID(in: url.deletingLastPathComponent()) != nil,
            let format = UnifiedDownloadService.detectExtensionFromMagicBytes(at: url)
        else { return false }
        return AudiobookFormat.from(fileExtension: format) != nil
    }

    func isAudiobookDownloaded(_ bookId: String) -> Bool {
        if isDownloadActive(bookId) {
            return false
        }

        let extensions = Set(AudiobookFormat.allExtensions + ["dat"])

        for audiobooksRoot in candidateAudiobooksDirectories() {
            let bookDir = bookAudioDirectory(for: bookId, in: audiobooksRoot)
            var isDir: ObjCBool = false
            let bookDirPath = bookDir.path
            guard fileManager.fileExists(atPath: bookDirPath, isDirectory: &isDir), isDir.boolValue else {
                continue
            }

            for ext in extensions {
                let url = bookDir.appendingPathComponent("chapter_0.\(ext)")
                var isDir: ObjCBool = false
                if fileManager.fileExists(atPath: url.path, isDirectory: &isDir), !isDir.boolValue {
                    if let attrs = try? fileManager.attributesOfItem(atPath: url.path),
                        let size = attrs[.size] as? Int64, Self.isStoredAudioFile(url, size: size)
                    {
                        return true
                    }
                }
            }

            let urls =
                (try? fileManager.contentsOfDirectory(at: bookDir, includingPropertiesForKeys: [.isDirectoryKey, .fileSizeKey])) ?? []
            if urls.contains(where: { url in
                guard extensions.contains(url.pathExtension.lowercased()) else { return false }
                let values = try? url.resourceValues(forKeys: [.isDirectoryKey, .fileSizeKey])
                let isDir = values?.isDirectory ?? false
                let size = Int64(values?.fileSize ?? 0)
                return !isDir && Self.isStoredAudioFile(url, size: size)
            }) {
                return true
            }
        }

        return false
    }

    func deleteDownloadedAudiobook(_ bookId: String) throws {
        var deletedAny = false
        var lastError: Error?

        for audiobooksRoot in candidateAudiobooksDirectories() {
            let bookDir = bookAudioDirectory(for: bookId, in: audiobooksRoot)

            if fileManager.fileExists(atPath: bookDir.path) {
                do {
                    try fileManager.removeItem(at: bookDir)
                    deletedAny = true
                    AppLogger.network.info(
                        "Deleted audiobook directory pathDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: bookDir.standardizedFileURL.path))"
                    )
                } catch {
                    lastError = error
                    AppLogger.network.error(
                        "Failed to delete audiobook directory pathDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: bookDir.standardizedFileURL.path)): \(error.localizedDescription)"
                    )
                }
            }
        }

        if deletedAny { invalidateDownloadedIdsCache() }

        if !deletedAny, let error = lastError {
            throw error
        }
    }

    func localAudiobookFilesIfExists(bookId: String) -> [URL]? {
        let extensions = Set(AudiobookFormat.allExtensions + ["dat"])
        for audiobooksRoot in candidateAudiobooksDirectories() {
            let bookDir = bookAudioDirectory(for: bookId, in: audiobooksRoot)
            var isDir: ObjCBool = false
            guard fileManager.fileExists(atPath: bookDir.path, isDirectory: &isDir), isDir.boolValue else {
                continue
            }

            let allURLs =
                (try? fileManager.contentsOfDirectory(
                    at: bookDir,
                    includingPropertiesForKeys: [.isDirectoryKey, .fileSizeKey]
                )) ?? []

            let audioFiles = allURLs.filter { url in
                guard extensions.contains(url.pathExtension.lowercased()) else { return false }
                let values = try? url.resourceValues(forKeys: [.isDirectoryKey, .fileSizeKey])
                let isDirectory = values?.isDirectory ?? false
                let size = Int64(values?.fileSize ?? 0)
                return !isDirectory && Self.isStoredAudioFile(url, size: size)
            }

            guard !audioFiles.isEmpty else { continue }

            let chapterFiles = audioFiles.filter {
                $0.deletingPathExtension().lastPathComponent.hasPrefix("chapter_")
            }.sorted { a, b in
                let aName = a.deletingPathExtension().lastPathComponent
                let bName = b.deletingPathExtension().lastPathComponent
                let aIdx = Int(aName.dropFirst("chapter_".count)) ?? 0
                let bIdx = Int(bName.dropFirst("chapter_".count)) ?? 0
                return aIdx < bIdx
            }

            if !chapterFiles.isEmpty {
                return chapterFiles
            }

            return audioFiles.sorted { $0.lastPathComponent < $1.lastPathComponent }
        }

        return nil
    }

    func localAudiobookFilesIfExists(for book: Book) -> [URL]? {
        for id in ownedCandidateBookIds(for: book) {
            if let files = localAudiobookFilesIfExists(bookId: id), !files.isEmpty {
                if book.source == .plex, let tracks = book.audioTracks, tracks.count > 1,
                    files.count != tracks.count { continue }
                return files
            }
        }
        return nil
    }

    func unsupportedLocalPlaybackReason(for book: Book) -> String? {
        guard let files = localAudiobookFilesIfExists(for: book), !files.isEmpty else {
            return nil
        }

        for fileURL in files {
            if let reason = unsupportedLocalPlaybackReason(forFileAt: fileURL) {
                return reason
            }
        }

        return nil
    }

    nonisolated private func unsupportedLocalPlaybackReason(forFileAt fileURL: URL) -> String? {
        let lowercasedExtension = fileURL.pathExtension.lowercased()
        if ["mkv", "mka", "webm"].contains(lowercasedExtension) {
            return "The download uses a Matroska/WebM container, which iOS cannot play locally."
        }

        guard let handle = try? FileHandle(forReadingFrom: fileURL) else {
            return nil
        }
        defer { try? handle.close() }

        let header = (try? handle.read(upToCount: 64)) ?? Data()
        guard header.count >= 4 else { return nil }

        if header[0] == 0x1A,
            header[1] == 0x45,
            header[2] == 0xDF,
            header[3] == 0xA3
        {
            return "The download uses a Matroska/WebM container, which iOS cannot play locally."
        }

        return nil
    }

    func isAudiobookDownloaded(_ book: Book) -> Bool {
        for id in ownedCandidateBookIds(for: book) {
            if isAudiobookDownloaded(id) {
                return true
            }
        }
        return false
    }

    nonisolated func isAudiobookDownloaded(_ book: Book, downloadedIds: Set<String>) -> Bool {
        ownedCandidateBookIds(for: book, downloadedIds: downloadedIds).contains { downloadedIds.contains(Self.sanitizedId(for: $0)) }
    }

    @discardableResult
    func deleteAudiobook(_ book: Book) -> Bool {
        let ids = ownedCandidateBookIds(for: book)
        var removedAny = false

        for id in ids {
            if deleteAudiobook(id) {
                removedAny = true
            }
        }

        if !removedAny {
            AppLogger.network.warning(
                "No local audiobook data found bookDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: book.stableId)) candidates=\(ids.count)"
            )
        }
        return removedAny
    }

    func localAudiobookFileURLIfExists(bookId: String) -> URL? {

        let extensions = Set(AudiobookFormat.allExtensions + ["dat"])

        for audiobooksRoot in candidateAudiobooksDirectories() {
            let bookDir = bookAudioDirectory(for: bookId, in: audiobooksRoot)
            var isDir: ObjCBool = false
            guard fileManager.fileExists(atPath: bookDir.path, isDirectory: &isDir), isDir.boolValue else {
                continue
            }

            for ext in extensions {
                let url = bookDir.appendingPathComponent("chapter_0.\(ext)")
                var isDir: ObjCBool = false
                if fileManager.fileExists(atPath: url.path, isDirectory: &isDir), !isDir.boolValue {
                    return url
                }
            }

            let urls = (try? fileManager.contentsOfDirectory(at: bookDir, includingPropertiesForKeys: [.isDirectoryKey])) ?? []
            if let match = urls.first(where: { url in
                guard extensions.contains(url.pathExtension.lowercased()) else { return false }
                let isDir = (try? url.resourceValues(forKeys: [.isDirectoryKey]).isDirectory) ?? false
                return !isDir
            }) {
                return match
            }
        }

        return nil
    }

    nonisolated func sizeOfAudiobook(_ bookId: String) -> Int64 {
        var totalSize: Int64 = 0

        for audiobooksRoot in candidateAudiobooksDirectories() {
            let bookDir = bookAudioDirectory(for: bookId, in: audiobooksRoot)
            guard let enumerator = fileManager.enumerator(atPath: bookDir.path) else { continue }

            for case let file as String in enumerator {
                let filePath = bookDir.appendingPathComponent(file)
                if let attributes = try? fileManager.attributesOfItem(atPath: filePath.path),
                    let size = attributes[.size] as? Int64
                {
                    totalSize += size
                }
            }
        }

        return totalSize
    }

    @discardableResult
    func deleteAudiobook(_ bookId: String) -> Bool {
        var removedAny = false
        var lastError: Error?

        for audiobooksRoot in candidateAudiobooksDirectories() {
            let bookDir = bookAudioDirectory(for: bookId, in: audiobooksRoot)
            guard fileManager.fileExists(atPath: bookDir.path) else { continue }
            do {
                try fileManager.removeItem(at: bookDir)
                removedAny = true
            } catch {
                lastError = error
            }
        }

        if removedAny {
            AppLogger.network.info("Deleted audiobook: \(bookId)")
            invalidateDownloadedIdsCache()
            return true
        }

        if let lastError {
            AppLogger.network.error("Failed to delete audiobook \(bookId): \(lastError)")
        }
        return false
    }

    nonisolated func downloadedAudiobookIds() -> [String] {
        downloadedIdsCacheLock.lock()
        if let cached = cachedDownloadedIds {
            downloadedIdsCacheLock.unlock()
            return cached
        }
        downloadedIdsCacheLock.unlock()

        var ids: [String] = []

        for audiobooksRoot in candidateAudiobooksDirectories() {
            do {
                let items = try fileManager.contentsOfDirectory(at: audiobooksRoot, includingPropertiesForKeys: nil)
                let rootIds =
                    items
                    .filter { url in
                        guard !url.lastPathComponent.hasPrefix(".enve-download-") else { return false }
                        var isDir: ObjCBool = false
                        return fileManager.fileExists(atPath: url.path, isDirectory: &isDir) && isDir.boolValue
                    }
                    .map { $0.lastPathComponent }

                ids.append(contentsOf: rootIds)
            } catch {
                continue
            }
        }

        let result = Array(Set(ids)).sorted()
        downloadedIdsCacheLock.lock()
        cachedDownloadedIds = result
        downloadedIdsCacheLock.unlock()
        return result
    }

    nonisolated func invalidateDownloadedIdsCache() {
        downloadedIdsCacheLock.lock()
        cachedDownloadedIds = nil
        downloadedIdsCacheLock.unlock()
    }

    nonisolated(unsafe) private var cachedDownloadedIds: [String]?
    nonisolated private let downloadedIdsCacheLock = NSLock()

    nonisolated func getOldestDownloadedBookIds() -> [(bookId: String, date: Date)] {
        var result: [(String, Date)] = []

        for audiobooksRoot in candidateAudiobooksDirectories() {
            guard
                let items = try? fileManager.contentsOfDirectory(
                    at: audiobooksRoot,
                    includingPropertiesForKeys: [.creationDateKey, .isDirectoryKey]
                )
            else {
                continue
            }

            for item in items {
                guard !item.lastPathComponent.hasPrefix(".enve-download-") else { continue }
                if let values = try? item.resourceValues(forKeys: [.isDirectoryKey]),
                    values.isDirectory == true
                {
                    if let values = try? item.resourceValues(forKeys: [.creationDateKey]),
                        let date = values.creationDate
                    {
                        result.append((item.lastPathComponent, date))
                    }
                }
            }
        }

        return result.sorted { $0.1 < $1.1 }
    }

    nonisolated func totalEbookSize() -> Int64 {
        let roots = [storage.documentsDirectory.appendingPathComponent("Ebooks", isDirectory: true),
            storage.cachesDirectory.appendingPathComponent("ReaderEbooks", isDirectory: true),
            storage.cachesDirectory.appendingPathComponent("StreamedEpubs", isDirectory: true)]
        var bytes: Int64 = 0
        for root in roots {
            guard (try? root.resourceValues(forKeys: [.isSymbolicLinkKey]).isSymbolicLink) != true,
                let enumerator = fileManager.enumerator(at: root,
                includingPropertiesForKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey]) else { continue }
            for case let file as URL in enumerator {
                guard let values = try? file.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey]) else { continue }
                if values.isSymbolicLink == true { enumerator.skipDescendants(); continue }
                if values.isRegularFile == true { bytes += Int64(values.fileSize ?? 0) }
            }
        }
        return bytes
    }

    nonisolated func totalDownloadedMediaSize() -> Int64 {
        totalAudiobooksSize() + totalEbookSize()
    }

    nonisolated func totalAudiobooksSize() -> Int64 {
        return downloadedAudiobookIds().reduce(0) { total, bookId in
            total + sizeOfAudiobook(bookId)
        }
    }

    nonisolated func metadataOverridePath(for bookId: String) -> URL {
        let safeId = LocalStorageManager.sanitizedId(for: bookId)
        return metadataDirectory.appendingPathComponent("\(safeId)_metadata.json", isDirectory: false)
    }

    func saveMetadataOverride<T: Encodable>(_ metadata: T, for bookId: String) throws {
        let path = metadataOverridePath(for: bookId)
        let encoded = try JSONEncoder().encode(metadata)
        try encoded.write(to: path, options: .atomic)
    }

    nonisolated func loadMetadataOverride<T: Decodable>(_ type: T.Type, for bookId: String) throws -> T {
        let override = metadataOverridePath(for: bookId)
        let path = fileManager.fileExists(atPath: override.path)
            ? override
            : bookAudioDirectory(for: bookId).appendingPathComponent("profile-import-metadata.json")
        let data = try Data(contentsOf: path)
        return try JSONDecoder().decode(type, from: data)
    }

    func deleteMetadataOverride(for bookId: String) throws {
        let path = metadataOverridePath(for: bookId)
        try fileManager.removeItem(at: path)
    }

    func playbackStatePath(for bookId: String) -> URL {
        return playbackStateDirectory.appendingPathComponent("\(bookId)_playback.json", isDirectory: false)
    }

    func savePlaybackState<T: Encodable>(_ state: T, for bookId: String) throws {
        let path = playbackStatePath(for: bookId)
        let encoded = try JSONEncoder().encode(state)
        try encoded.write(to: path, options: .atomic)
    }

    func loadPlaybackState<T: Decodable>(_ type: T.Type, for bookId: String) throws -> T {
        let path = playbackStatePath(for: bookId)
        let data = try Data(contentsOf: path)
        return try JSONDecoder().decode(type, from: data)
    }

    func deletePlaybackState(for bookId: String) throws {
        let path = playbackStatePath(for: bookId)
        try fileManager.removeItem(at: path)
    }

    nonisolated private func formatBytes(_ bytes: Int64) -> String {
        let formatter = ByteCountFormatter()
        formatter.allowedUnits = [.useGB, .useMB, .useKB, .useBytes]
        formatter.countStyle = .file
        return formatter.string(fromByteCount: bytes)
    }

    func markNeedsReVerification(bookId: String) {
        reVerificationQueue.async(flags: .barrier) {
            self.needsReVerification.insert(bookId)
        }
    }

    func needsReVerification(bookId: String) -> Bool {
        return reVerificationQueue.sync {
            return needsReVerification.contains(bookId)
        }
    }

    // Unlike reassociateDownload, never replaces existing destination data; false means retry later.
    func migrateDownloadedAudiobook(from oldKey: String, to newKey: String) -> Bool {
        let oldSanitized = LocalStorageManager.sanitizedId(for: oldKey)
        let newSanitized = LocalStorageManager.sanitizedId(for: newKey)
        guard oldSanitized != newSanitized else { return true }

        let fm = FileManager.default
        var movedAudio = false
        for audiobooksRoot in candidateAudiobooksDirectories() {
            let destinations = DownloadDestinationFileSystem(audiobooksRoot: audiobooksRoot)
            do {
                guard try destinations.moveBookDirectory(from: oldKey, to: newKey) else { continue }
                movedAudio = true
                break
            } catch {
                AppLogger.network.error(
                    "Download migration blocked for bookDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: newKey)): \(error.localizedDescription)"
                )
                return false
            }
        }
        guard movedAudio else { return true }

        let sidecars = [
            (metadataOverridePath(for: oldKey), metadataOverridePath(for: newKey)),
            (coverOverridePath(for: oldKey), coverOverridePath(for: newKey)),
            (coverOverridePath(for: oldKey).appendingPathExtension("revision"), coverOverridePath(for: newKey).appendingPathExtension("revision")),
            (playbackStatePath(for: oldKey), playbackStatePath(for: newKey)),
        ]
        for (oldFile, newFile) in sidecars
        where fm.fileExists(atPath: oldFile.path) && !fm.fileExists(atPath: newFile.path) {
            try? fm.moveItem(at: oldFile, to: newFile)
        }

        invalidateDownloadedIdsCache()
        AppLogger.network.info("Migrated download: \(oldSanitized) -> \(newSanitized)")
        return true
    }

    @discardableResult
    func reassociateDownload(from oldKey: String, to newKey: String) -> Bool {
        let oldSanitized = LocalStorageManager.sanitizedId(for: oldKey)
        let newSanitized = LocalStorageManager.sanitizedId(for: newKey)
        guard oldSanitized != newSanitized else { return true }

        let fm = FileManager.default
        var movedAudio = false

        for audiobooksRoot in candidateAudiobooksDirectories() {
            let oldDir = audiobooksRoot.appendingPathComponent(oldSanitized, isDirectory: true)
            let newDir = audiobooksRoot.appendingPathComponent(newSanitized, isDirectory: true)
            if fm.fileExists(atPath: oldDir.path) {
                if fm.fileExists(atPath: newDir.path) {
                    try? fm.removeItem(at: newDir)
                }
                do {
                    try fm.moveItem(at: oldDir, to: newDir)
                    movedAudio = true
                    AppLogger.network.info("Moved audio: \(oldSanitized) -> \(newSanitized)")
                } catch {
                    AppLogger.network.error("Failed to move audio dir: \(error)")
                }
                break
            }
        }

        guard movedAudio else { return false }

        let oldMeta = metadataOverridePath(for: oldKey)
        let newMeta = metadataOverridePath(for: newKey)
        if fm.fileExists(atPath: oldMeta.path) {
            try? fm.removeItem(at: newMeta)
            try? fm.moveItem(at: oldMeta, to: newMeta)
            AppLogger.network.info("Moved metadata: \(oldSanitized) -> \(newSanitized)")
        }

        let oldCover = coverOverridePath(for: oldKey)
        let newCover = coverOverridePath(for: newKey)
        if fm.fileExists(atPath: oldCover.path) {
            try? fm.removeItem(at: newCover)
            try? fm.moveItem(at: oldCover, to: newCover)
            let oldRevision = oldCover.appendingPathExtension("revision")
            let newRevision = newCover.appendingPathExtension("revision")
            try? fm.removeItem(at: newRevision)
            if fm.fileExists(atPath: oldRevision.path) { try? fm.moveItem(at: oldRevision, to: newRevision) }
            AppLogger.network.info("Moved cover: \(oldSanitized) -> \(newSanitized)")
        }

        let oldPlayback = playbackStatePath(for: oldKey)
        let newPlayback = playbackStatePath(for: newKey)
        if fm.fileExists(atPath: oldPlayback.path) {
            try? fm.removeItem(at: newPlayback)
            try? fm.moveItem(at: oldPlayback, to: newPlayback)
            AppLogger.network.info("Moved playback state: \(oldSanitized) -> \(newSanitized)")
        }

        return true
    }

    nonisolated func coverOverridePath(for bookId: String) -> URL {
        let fileName = "\(LocalStorageManager.sanitizedId(for: bookId)).jpg"
        return coverOverridesDirectory.appendingPathComponent(fileName, isDirectory: false)
    }

    nonisolated struct CoverOverride: Equatable, Sendable {
        private let fileNumber: UInt64?
        private let modifiedAt: Date?
        private let source: String?

        init(at url: URL) {
            let attributes = try? FileManager.default.attributesOfItem(atPath: url.path)
            fileNumber = (attributes?[.systemFileNumber] as? NSNumber)?.uint64Value
            modifiedAt = attributes?[.modificationDate] as? Date
            source = attributes == nil ? nil : try? String(contentsOf: url.appendingPathExtension("revision"), encoding: .utf8)
        }

        static let manualMarker = "enve-manual-cover-v1"
        static func remoteMarker(for url: URL) -> String { "sha256:" + DiskImageCache.artworkIdentifier(for: url) }

        var isManual: Bool { source == Self.manualMarker }

        func isCurrent(for url: URL) -> Bool {
            guard let modifiedAt else { return false }
            if isManual { return true }
            if let source, source.hasPrefix("sha256:") { return source == Self.remoteMarker(for: url) }
            let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems
            if let revision = query?.first(where: { $0.name == "enveCoverRevision" })?.value { return source == revision }
            guard source == nil else { return false }
            if let version = query?.first(where: { $0.name == "v" })?.value, let updatedAt = FlexibleDate.parse(version) {
                return modifiedAt >= updatedAt
            }
            // Older unmarked files may be the user's only full-size or hand-picked cover.
            return true
        }
    }

    @discardableResult
    func saveCoverOverride(for bookId: String, imageData: Data, sourceURL: URL? = nil) throws -> URL {
        try FileManager.default.createDirectory(at: coverOverridesDirectory, withIntermediateDirectories: true)
        let url = coverOverridePath(for: bookId)
        if sourceURL != nil, CoverOverride(at: url).isManual { return url }
        let revisionURL = url.appendingPathExtension("revision")
        if FileManager.default.fileExists(atPath: revisionURL.path) {
            try FileManager.default.removeItem(at: revisionURL)
        }
        try imageData.write(to: url, options: .atomic)
        let marker = sourceURL.map(CoverOverride.remoteMarker(for:)) ?? CoverOverride.manualMarker
        try Data(marker.utf8).write(to: revisionURL, options: .atomic)
        AppLogger.network.info("Saved cover override \(DiagnosticLogSanitizer.fileDescriptor(for: url))")
        return url
    }

    nonisolated func coverOverridesDiskBytes() async -> Int64 {
        let directory = coverOverridesDirectory
        return await Task.detached(priority: .utility) {
            Self.directorySize(at: directory)
        }.value
    }

    nonisolated private static func directorySize(at directory: URL) -> Int64 {
        guard let enumerator = FileManager.default.enumerator(
            at: directory,
            includingPropertiesForKeys: [.isRegularFileKey, .fileSizeKey],
            options: [.skipsHiddenFiles]
        ) else {
            return 0
        }

        var total: Int64 = 0
        for case let url as URL in enumerator {
            guard let values = try? url.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey]),
                values.isRegularFile == true,
                let fileSize = values.fileSize
            else {
                continue
            }
            total += Int64(fileSize)
        }
        return total
    }

    func clearCoverOverrides() async {
        let directory = coverOverridesDirectory
        await Task.detached(priority: .utility) {
            try? FileManager.default.removeItem(at: directory)
        }.value
    }

    func saveCoverOverride(from remoteURL: URL, for bookId: String) async throws -> URL {
        let (data, response) = try await URLSession.shared.data(from: remoteURL)
        if let http = response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            throw URLError(.badServerResponse)
        }
        return try saveCoverOverride(for: bookId, imageData: data)
    }
}
