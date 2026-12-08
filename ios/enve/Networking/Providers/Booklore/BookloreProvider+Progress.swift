import Foundation
import Logging

extension BookloreProvider {
    nonisolated func grimmoryNumericId(_ book: Book) -> String {
        if book.id.hasPrefix(Self.companionAudiobookIDPrefix) {
            return String(book.id.dropFirst(Self.companionAudiobookIDPrefix.count))
        }
        return book.id
    }

    func resolveGrimmoryBookId(for book: Book) -> Int? {
        if let directId = Int(grimmoryNumericId(book)), directId > 0 {
            return directId
        }

        guard let sourceStableId = book.readAloudSourceStableId,
            let sourceIdPart = sourceStableId.split(separator: ":").last,
            let sourceBookId = Int(sourceIdPart),
            sourceBookId > 0
        else {
            return nil
        }

        AppLogger.network.debug(
            "[Booklore] Resolved Read Aloud source bookDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: book.stableId))"
        )
        return sourceBookId
    }

    func updateEbookProgress(for book: Book, progress: Double, epubLocator: String?) async throws {
        try await updateEbookProgress(
            for: book,
            progress: progress,
            epubLocator: epubLocator,
            sourceEngine: nil
        )
    }

    func updateEbookProgress(
        for book: Book,
        progress: Double,
        epubLocator: String?,
        sourceEngine: ReaderEngineKind?
    ) async throws {
        guard !useLegacyRestAPI, !useKomgaFallback else {
            AppLogger.network.debug(
                "[Booklore] Ebook progress push unsupported for active API tier bookDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: book.stableId))"
            )
            throw ProviderError.notImplemented
        }

        if book.epub3Features?.hasMediaOverlay == true {
            AppLogger.network.debug(
                "[Booklore] Syncing reading position only for media-overlay bookDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: book.stableId))"
            )
        }

        guard let bookId = resolveGrimmoryBookId(for: book) else {
            AppLogger.network.error(
                "[Booklore] Ebook progress push skipped; invalid bookDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: book.stableId))"
            )
            throw ProviderError.invalidResponse
        }

        let resource = try await resolveGrimmoryEbookResource(for: book)
        try await progressClient.updateEbookProgress(
            for: book,
            bookId: bookId,
            resourceFileId: resource?.fileId,
            resourceFormat: resource?.format,
            progress: progress,
            epubLocator: epubLocator,
            sourceEngine: sourceEngine
        )
    }

    func ebookReadingSession(
        for book: Book,
        startTime: Date,
        endTime: Date,
        activeSeconds: Int,
        startProgress: Double,
        endProgress: Double,
        epubLocator: String?
    ) -> GrimmoryEbookReadingSession? {
        guard acceptsReadingSessions, let bookId = resolveGrimmoryBookId(for: book) else { return nil }
        return BookloreReadingSessionClient.ebookSession(
            for: book,
            bookId: bookId,
            startTime: startTime,
            endTime: endTime,
            activeSeconds: activeSeconds,
            startProgress: startProgress,
            endProgress: endProgress,
            locator: epubLocator
        )
    }

    enum GrimmoryReadStatus: String {
        case reading = "READING"
        case abandoned = "ABANDONED"
        case read = "READ"
        case unread = "UNREAD"
    }

    func updateReadStatus(for book: Book, status: GrimmoryReadStatus) async throws {
        guard !useLegacyRestAPI, !useKomgaFallback else {
            throw ProviderError.notImplemented
        }

        struct StatusRequest: Encodable {
            let bookIds: [Int]
            let status: String
        }

        guard let bookId = resolveGrimmoryBookId(for: book) else {
            throw ProviderError.invalidResponse
        }
        var request = try makeRequest(path: "/api/v1/books/status", method: "POST")
        request.httpBody = try JSONEncoder().encode(StatusRequest(bookIds: [bookId], status: status.rawValue))
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")

        let (_, response) = try await performAuthorizedRequest(request)
        guard (200...204).contains(response.statusCode) else {
            throw ProviderError.serverError("Failed to update Grimmory read status (HTTP \(response.statusCode))")
        }

        AppLogger.network.info("Updated read status to \(status.rawValue) for \(book.title)")
    }

    func fetchEbookProgressState(for book: Book) async throws -> ProviderEbookProgress? {
        guard !useLegacyRestAPI, !useKomgaFallback else { return nil }

        guard let bookId = resolveGrimmoryBookId(for: book) else { return nil }
        let detail = try await fetchGrimmoryBook(bookId: String(bookId))
        let resource = try selectedGrimmoryEbookResource(
            for: book,
            bookId: bookId,
            detail: detail
        )
        if let resource {
            cacheGrimmoryResource(resource, for: book)
        }
        return BookloreProgressClient.ebookProgress(
            for: book,
            from: detail,
            usesEpubProgress: resource.flatMap(\.format).map {
                ![EbookFormat.pdf.rawValue, EbookFormat.cbz.rawValue, EbookFormat.cbr.rawValue,
                  EbookFormat.imagefolder.rawValue].contains($0)
            } ?? false
        )
    }

    func fetchEbookProgress(for book: Book) async throws -> (progress: Double, locator: String?, updatedAt: Date?, isFinished: Bool)? {
        guard let result = try await fetchEbookProgressState(for: book) else { return nil }
        return (result.progress, result.locator, result.updatedAt, result.readState.isFinished)
    }

    func fetchAudiobookProgressState(for book: Book) async throws -> ProviderAudiobookProgress? {
        guard !useLegacyRestAPI, !useKomgaFallback else { return nil }
        return await progressClient.fetchAudiobookProgress(
            for: book,
            bookId: grimmoryNumericId(book)
        )
    }

    func fetchAudiobookProgress(
        for book: Book
    ) async throws -> (positionSeconds: TimeInterval, percentage: Double, trackIndex: Int?, updatedAt: Date?, isFinished: Bool)? {
        guard let result = try await fetchAudiobookProgressState(for: book) else { return nil }
        return (
            result.positionSeconds,
            result.percentage,
            result.trackIndex,
            result.updatedAt,
            result.readState.isFinished
        )
    }
}

extension BookloreProvider: GrimmoryReadingSessionEndpoint {
    var acceptsReadingSessions: Bool { !useLegacyRestAPI && !useKomgaFallback }

    var readingSessionServerKey: String { ServerMirrorFingerprint.cursor(connection.url) }

    func readingSessionAccount() async throws -> (id: String, username: String) {
        let user = try await fetchCurrentUser()
        return (String(user.id), user.username)
    }

    func uploadEbookReadingSession(_ session: GrimmoryEbookReadingSession) async throws {
        try await readingSessionClient.uploadEbookSession(session)
    }

    func containsEbookReadingSession(_ session: GrimmoryEbookReadingSession) async throws -> Bool {
        try await readingSessionClient.containsEbookSession(session)
    }
}

extension BookloreProvider: ReadStatusEditingProvider {
    func updateReadStatus(for book: Book, rawStatus: String) async throws {
        guard let status = GrimmoryReadStatus(rawValue: rawStatus.uppercased()) else {
            throw ProviderError.invalidResponse
        }
        if status == .unread {
            _ = try await resetEbookReadStatus(for: book, isCurrent: { true })
        } else {
            try await updateReadStatus(for: book, status: status)
        }
    }

    func resetEbookReadStatus(for book: Book, isCurrent: () async -> Bool) async throws -> Bool {
        guard !useLegacyRestAPI, !useKomgaFallback, book.mediaType == .ebook else {
            throw ProviderError.notImplemented
        }
        guard await isCurrent() else { return false }
        guard let resource = try await resolveGrimmoryEbookResource(for: book) else {
            throw ProviderError.invalidResponse
        }

        // Grimmory's BOOKLORE reset removes progress for every file, including audiobooks.
        guard await isCurrent() else { return false }
        try await progressClient.updateEbookProgress(
            for: book, bookId: resource.bookId, resourceFileId: resource.fileId,
            resourceFormat: resource.format, progress: 0, epubLocator: nil, sourceEngine: nil
        )

        guard await isCurrent() else { return false }
        let request = try makeRequest(
            path: "/api/v1/books/reset-progress",
            method: "POST",
            queryItems: [URLQueryItem(name: "type", value: "KOREADER")],
            body: JSONEncoder().encode([resource.bookId]),
            contentType: "application/json"
        )
        let (_, response) = try await performAuthorizedRequest(request)
        guard (200...204).contains(response.statusCode) else {
            throw ProviderError.serverError("Failed to reset Grimmory KOReader progress (HTTP \(response.statusCode))")
        }

        guard await isCurrent() else { return false }
        try await updateReadStatus(for: book, status: .unread)
        return true
    }
}
