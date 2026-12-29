import Foundation
import Observation

struct FindNarrationMatch: Identifiable, Equatable, Sendable {
    enum Source: Sendable {
        case transcript, library, chapter
    }

    let id: String
    let source: Source
    let text: String
    let start: TimeInterval
}

struct FindNarrationCoverage: Equatable, Sendable {
    enum Library: Equatable, Sendable {
        case notApplicable, searched, failed
    }

    var transcriptThrough: TimeInterval?
    var transcriptComplete = false
    var library: Library = .notApplicable
}

enum FindNarrationSearch {
    static let maximumQueryLength = 200
    static let resultLimit = 50

    static func normalizedQuery(_ raw: String) -> String? {
        let collapsed = raw.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        guard collapsed.count >= 2 else { return nil }
        return String(collapsed.prefix(maximumQueryLength))
    }

    // A segment is only offered once all of it has been heard, so no unheard words surface.
    static func transcriptMatches(
        _ segments: [TranscriptSegment],
        query: String,
        heardThrough: TimeInterval?
    ) -> [FindNarrationMatch] {
        var matches: [FindNarrationMatch] = []
        for segment in segments where matches.count < resultLimit {
            if let heardThrough, segment.endTime > heardThrough { continue }
            guard contains(segment.text, query) else { continue }
            matches.append(FindNarrationMatch(id: "transcript-\(segment.id)", source: .transcript, text: segment.text, start: segment.startTime))
        }
        return matches
    }

    static func chapterMatches(_ chapters: [Chapter], query: String, heardThrough: TimeInterval?) -> [FindNarrationMatch] {
        chapters
            .filter { chapter in heardThrough.map { chapter.start <= $0 } ?? true }
            .filter { contains($0.title, query) }
            .prefix(resultLimit)
            .map { FindNarrationMatch(id: "chapter-\($0.id)", source: .chapter, text: $0.title, start: $0.start) }
    }

    static func libraryMatches(_ items: [EnveLibraryProvider.SpokenTextPage.Item]) -> [FindNarrationMatch] {
        items.map {
            FindNarrationMatch(id: "library-\($0.id)", source: .library, text: $0.text, start: TimeInterval($0.startMs) / 1000)
        }
    }

    static func merged(_ groups: [FindNarrationMatch]...) -> [FindNarrationMatch] {
        var seen = Set<String>()
        return groups.joined()
            .filter { seen.insert($0.id).inserted }
            .sorted { $0.start == $1.start ? $0.id < $1.id : $0.start < $1.start }
    }

    static func milliseconds(_ time: TimeInterval) -> Int64? {
        guard time.isFinite else { return nil }
        return Int64((max(0, time) * 1000).rounded(.down))
    }

    private static func contains(_ text: String, _ query: String) -> Bool {
        text.range(of: query, options: [.caseInsensitive, .diacriticInsensitive]) != nil
    }
}

@MainActor
@Observable
final class FindNarrationModel {
    private(set) var matches: [FindNarrationMatch] = []
    private(set) var coverage: FindNarrationCoverage?
    private(set) var isSearching = false
    private(set) var nextCursor: Int64?

    private let book: Book
    private let chapters: [Chapter]
    private let library: EnveLibraryProvider?
    private var transcript: BookTranscript?
    private var transcriptLoaded = false
    private var request: (query: String, heardThroughMs: Int64?, id: UUID)?

    init(book: Book, chapters: [Chapter], library: EnveLibraryProvider?) {
        self.book = book
        self.chapters = chapters
        self.library = library
    }

    func search(_ raw: String, heardThrough: TimeInterval?) async {
        guard let query = FindNarrationSearch.normalizedQuery(raw) else {
            request = nil
            isSearching = false
            matches = []
            coverage = nil
            nextCursor = nil
            return
        }
        let id = UUID()
        let heardThroughMs = heardThrough.flatMap(FindNarrationSearch.milliseconds)
        let bound = heardThroughMs.map { TimeInterval($0) / 1000 }
        request = (query, heardThroughMs, id)
        isSearching = true
        nextCursor = nil

        if !transcriptLoaded {
            transcript = BookTranscriptStore.shared.loadTranscript(bookStableId: book.stableId)
            transcriptLoaded = true
        }
        let segments = transcript?.segments ?? []
        var found = FindNarrationSearch.transcriptMatches(segments, query: query, heardThrough: bound)
        var coverage = FindNarrationCoverage(
            transcriptThrough: segments.map(\.endTime).max(),
            transcriptComplete: transcript?.manifest.status == .ready
        )

        var cursor: Int64?
        if let library {
            do {
                let page = try await library.searchSpokenText(for: book, phrase: query, heardThroughMs: heardThroughMs, after: nil)
                found += FindNarrationSearch.libraryMatches(page.items)
                cursor = page.next
                coverage.library = .searched
            } catch {
                coverage.library = .failed
            }
        }
        guard request?.id == id else { return }

        found += FindNarrationSearch.chapterMatches(chapters, query: query, heardThrough: bound)
        matches = FindNarrationSearch.merged(found)
        self.coverage = coverage
        nextCursor = cursor
        isSearching = false
    }

    func loadMore() async {
        guard let library, let request, let cursor = nextCursor, !isSearching else { return }
        isSearching = true
        let page = try? await library.searchSpokenText(
            for: book, phrase: request.query, heardThroughMs: request.heardThroughMs, after: cursor
        )
        guard self.request?.id == request.id else { return }
        isSearching = false
        guard let page else { return }
        matches = FindNarrationSearch.merged(matches, FindNarrationSearch.libraryMatches(page.items))
        nextCursor = page.next
    }
}
