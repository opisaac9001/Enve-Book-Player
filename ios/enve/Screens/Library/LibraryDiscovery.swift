import Foundation

enum LibraryOfflineReadiness: Equatable {
    case complete
    case partial(missing: [String])
    case unavailable

    static func evaluate(
        book: Book,
        isDownloaded: Bool,
        missingTracks: Int = 0,
        companion: Book?,
        companionDownloaded: Bool,
        companionMissingTracks: Int = 0
    ) -> LibraryOfflineReadiness {
        guard isDownloaded else { return .unavailable }
        var missing: [String] = []
        if missingTracks > 0 {
            missing.append("\(trackCount(missingTracks)) missing or incomplete")
        }
        if let companion {
            let kind = companion.mediaType == .ebook ? "ebook" : "audiobook"
            if !companionDownloaded {
                missing.append("Linked \(kind) “\(companion.title)” isn’t downloaded")
            } else if companionMissingTracks > 0 {
                missing.append("Linked \(kind) “\(companion.title)” has \(trackCount(companionMissingTracks)) missing or incomplete")
            }
        }
        return missing.isEmpty ? .complete : .partial(missing: missing)
    }

    // A single file is a valid consolidated download of a multi-track book; a partial per-track set is not.
    static func missingTrackCount(expectedTracks: Int?, foundFiles: Int) -> Int {
        guard let expectedTracks, expectedTracks > 1, foundFiles != 1 else { return 0 }
        return max(expectedTracks - foundFiles, 0)
    }

    private static func trackCount(_ count: Int) -> String {
        count == 1 ? "1 audio track" : "\(count) audio tracks"
    }

    var explanation: String? {
        guard case .partial(let missing) = self else { return nil }
        return missing.joined(separator: ". ")
    }
}

struct LibraryChapterChoice: Equatable, Identifiable {
    let chapter: Chapter
    let elapsedAtEnd: TimeInterval
    var id: String { chapter.id }
}

enum LibraryChapterFit {
    static let breakMinutes = [10, 20, 30, 45, 60]

    /// Returns nil when an honest estimate isn't possible: no usable chapter timing, nothing playable, or no remaining chapters.
    static func choices(book: Book, rate: Double, breakDuration: TimeInterval, isAvailable: Bool) -> [LibraryChapterChoice]? {
        guard isAvailable, book.mediaType == .audiobook, rate > 0, breakDuration > 0,
            let chapters = book.chapters?.sorted(by: { $0.start < $1.start }), !chapters.isEmpty,
            chapters.allSatisfy({ $0.end > $0.start })
        else { return nil }
        let position = book.currentTime
        let remaining = chapters.filter { $0.end > position + 1 }
        guard !remaining.isEmpty else { return nil }
        var elapsed: TimeInterval = 0
        var fitted: [LibraryChapterChoice] = []
        for chapter in remaining {
            elapsed += (chapter.end - max(chapter.start, position)) / rate
            guard elapsed <= breakDuration else { break }
            fitted.append(LibraryChapterChoice(chapter: chapter, elapsedAtEnd: elapsed))
        }
        return fitted
    }
}

struct LibraryQuickActionPlan: Equatable {
    let canUseOffline: Bool
    let offersServerActions: Bool
    let serverNotice: String?

    static func make(book: Book, isDownloaded: Bool, isConnectionReachable: Bool) -> LibraryQuickActionPlan {
        let isLocal = book.source == .local
        let canUseOffline = isLocal || isDownloaded
        guard !isLocal else {
            return LibraryQuickActionPlan(canUseOffline: true, offersServerActions: false, serverNotice: nil)
        }
        return LibraryQuickActionPlan(
            canUseOffline: canUseOffline,
            offersServerActions: isConnectionReachable,
            serverNotice: isConnectionReachable
                ? nil
                : "\(book.backendName ?? "This server") is offline. Server actions return when it reconnects."
        )
    }
}

struct LibraryPersonalMatch: Identifiable, Equatable {
    enum Kind: Int, CaseIterable {
        case title, highlight, note, savedWord

        var title: String {
            switch self {
            case .title: "Titles"
            case .highlight: "Highlights"
            case .note: "Notes"
            case .savedWord: "Saved words"
            }
        }
    }

    let id: String
    let kind: Kind
    let book: Book?
    let text: String
    let detail: String?
    let locator: String?
    var position: TimeInterval?

    var opensAtMatch: Bool { kind == .title || locator != nil || position != nil }
}

enum LibraryPersonalSearchIndex {
    static func matches(
        query: String,
        books: [Book],
        annotationsByBook: [String: [ReaderAnnotation]],
        bookmarksByBook: [String: [Bookmark]] = [:],
        vocab: [VocabEntry]
    ) -> [LibraryPersonalMatch] {
        let query = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !query.isEmpty else { return [] }
        let booksById = Dictionary(books.map { ($0.stableId, $0) }, uniquingKeysWith: { first, _ in first })
        var results = books
            .filter { $0.title.localizedStandardContains(query) || ($0.author?.localizedStandardContains(query) ?? false) }
            .map { LibraryPersonalMatch(id: "title|\($0.stableId)", kind: .title, book: $0, text: $0.title, detail: $0.author, locator: nil) }
        for (stableId, annotations) in annotationsByBook.sorted(by: { $0.key < $1.key }) {
            let book = booksById[stableId]
            for annotation in annotations {
                if let note = annotation.note, note.localizedStandardContains(query) {
                    results.append(LibraryPersonalMatch(
                        id: "note|\(annotation.id)", kind: .note, book: book, text: note,
                        detail: annotation.text, locator: annotation.locator
                    ))
                } else if annotation.text.localizedStandardContains(query) {
                    results.append(LibraryPersonalMatch(
                        id: "highlight|\(annotation.id)", kind: .highlight, book: book, text: annotation.text,
                        detail: annotation.chapterTitle, locator: annotation.locator
                    ))
                }
            }
        }
        for (stableId, bookmarks) in bookmarksByBook.sorted(by: { $0.key < $1.key }) {
            for bookmark in bookmarks {
                guard let note = bookmark.note, note.localizedStandardContains(query) else { continue }
                let isAudio = bookmark.mediaType != .ebook
                results.append(LibraryPersonalMatch(
                    id: "bookmark|\(bookmark.id)", kind: .note, book: booksById[stableId], text: note,
                    detail: bookmark.chapterTitle ?? bookmark.title,
                    locator: isAudio ? nil : bookmark.locator,
                    position: isAudio ? bookmark.position : nil
                ))
            }
        }
        for entry in vocab where entry.word.localizedStandardContains(query)
            || entry.sentence.localizedStandardContains(query)
            || (entry.userNote?.localizedStandardContains(query) ?? false) {
            results.append(LibraryPersonalMatch(
                id: "word|\(entry.id)", kind: .savedWord, book: booksById[entry.bookStableId],
                text: entry.word, detail: entry.sentence, locator: entry.locator
            ))
        }
        return results
    }
}
