import Foundation

@MainActor
final class BookContextRetriever {
    static let shared = BookContextRetriever()

    private let transcriptStore = BookTranscriptStore.shared
    private let ebookContextStore = EbookContextStore.shared

    private init() {}

    func context(for book: Book, scope: BookIntelligenceScope, currentTime: TimeInterval) -> BookContextResult {
        context(for: book, scope: scope, range: contextRange(for: book, scope: scope, currentTime: currentTime))
    }

    func context(for book: Book, scope: BookIntelligenceScope, range: ClosedRange<TimeInterval>) -> BookContextResult {
        if book.mediaType == .ebook {
            return ebookContext(for: book, scope: scope, range: range)
        }

        let transcript = transcriptStore.loadTranscript(bookStableId: book.stableId)

        let selectedSegments = (transcript?.segments ?? [])
            .filter { $0.endTime > range.lowerBound && $0.startTime < range.upperBound && $0.endTime <= range.upperBound }
            .sorted { $0.startTime < $1.startTime }

        let text =
            selectedSegments
            .map { "[\(PlaybackTime.clock($0.startTime))] \($0.text)" }
            .joined(separator: "\n")

        return BookContextResult(
            scope: scope,
            source: .audiobookTranscript,
            range: range,
            text: trimmedContext(text),
            segmentCount: selectedSegments.count
        )
    }

    #if os(iOS)
    func recapGroups(
        for book: Book, scope: BookIntelligenceScope, position: Double,
        preferred: ClosedRange<Double>?, session: ClosedRange<Double>?
    ) async throws -> [[String]] {
        let range = preferred ?? contextRange(for: book, scope: scope, currentTime: position)
        if book.mediaType == .ebook, session == nil, scope == .currentChapterSoFar || scope == .previousChapter {
            return try await Self.ebookSections(ebookChunks(for: book), scope: scope, progress: position, range: range)
                .map { $0.text.components(separatedBy: "\n") }
        }
        let end = min(position, session?.upperBound ?? range.upperBound)
        let start = session?.lowerBound ?? (scope == .bookSoFar ? 0 : range.lowerBound)
        guard start < end else { return [] }
        if book.mediaType == .ebook {
            return try await Self.recapSections(ebookChunks(for: book), range: start...end, scope: scope)
        }
        let segments = transcriptSegments(for: book).filter {
            $0.startTime >= start && $0.endTime <= end && $0.endTime > $0.startTime
        }.sorted { $0.startTime < $1.startTime }
        let chapters = normalizedChapters(for: book, duration: book.duration ?? position)
        var groups = [[String]]()
        var previous: String?
        for segment in segments {
            try Task.checkCancellation()
            let key = segment.chapterId ?? chapter(at: segment.startTime, chapters: chapters)?.id ?? String(segment.trackIndex)
            if previous != key { groups.append([]) }
            groups[groups.count - 1].append(segment.text)
            previous = key
        }
        guard let last = segments.last, last.endTime > (session?.lowerBound ?? range.lowerBound) else { return [] }
        return groups
    }

    @concurrent
    private static func recapSections(
        _ chunks: [EbookContextChunk], range: ClosedRange<Double>, scope: BookIntelligenceScope
    ) async throws -> [[String]] {
        var sections = [StoryGuideSection]()
        for chunk in chunks.sorted(by: { $0.startProgress < $1.startProgress }) {
            try Task.checkCancellation()
            guard chunk.startProgress < range.upperBound, chunk.endProgress > range.lowerBound else { continue }
            let text = boundedText(for: chunk, in: range)
            let title = chunk.title ?? ""
            StoryChapters.append(StoryChapters.sections(title, text), title: title, text: text, to: &sections)
        }
        if scope == .currentChapterSoFar || scope == .previousChapter { sections = Array(sections.suffix(1)) }
        return sections.map { $0.text.components(separatedBy: "\n") }
    }

    func answerContext(
        for book: Book, question: String, scope: BookIntelligenceScope, currentTime: TimeInterval,
        preferredRange: ClosedRange<TimeInterval>?
    ) async throws -> BookContextResult {
        let range = preferredRange ?? contextRange(for: book, scope: scope, currentTime: currentTime)
        if book.mediaType == .ebook {
            let chunks = ebookChunks(for: book)
            return try await Self.ebookAnswer(chunks, question: question, scope: scope, progress: currentTime, range: range)
        }
        let isRecap = LibrarianEvidence.intent(question) == .recap
        let permitted = scope == .bookSoFar && !isRecap ? 0...max(0, currentTime) : range
        let segments = transcriptSegments(for: book).filter {
            $0.endTime > permitted.lowerBound && $0.startTime < permitted.upperBound && $0.endTime <= permitted.upperBound
        }.sorted { $0.startTime < $1.startTime }
        let hits = try await LibrarianEvidence.ranked(segments.map(\.text), question: question)
        let text = hits.map { isRecap ? $0.text : "[\(PlaybackTime.clock(segments[$0.source].startTime))] \($0.text)" }.joined(separator: "\n")
        return .init(scope: scope, source: .audiobookTranscript, range: permitted, text: text, segmentCount: hits.count)
    }

    @concurrent
    private static func ebookAnswer(
        _ chunks: [EbookContextChunk], question: String, scope: BookIntelligenceScope, progress: Double,
        range: ClosedRange<Double>
    ) async throws -> BookContextResult {
        let sections = try await ebookSections(chunks, scope: scope, progress: progress, range: range)
        let hits = try LibrarianEvidence.select(sections.map(\.text), question: question, limit: 6)
        let isRecap = LibrarianEvidence.intent(question) == .recap
        let text = hits.map { hit in
            let title = sections[hit.source].chapter
            return isRecap || title.isEmpty ? hit.text : "[\(title)] \(hit.text)"
        }.joined(separator: "\n")
        return .init(scope: scope, source: .ebookText, range: range, text: text, segmentCount: hits.count)
    }

    @concurrent
    private static func ebookSections(
        _ chunks: [EbookContextChunk], scope: BookIntelligenceScope, progress: Double, range: ClosedRange<Double>
    ) async throws -> [StoryGuideSection] {
        let chapterScope = scope == .currentChapterSoFar
        let sorted = chunks.sorted { $0.startProgress < $1.startProgress }
        let current = sorted.lastIndex { $0.startProgress <= progress }
        if scope == .previousChapter {
            guard let current else { return [] }
            for i in (0...current).reversed() {
                try Task.checkCancellation()
                let chunk = sorted[i]
                guard chunk.startProgress < progress else { continue }
                let text = boundedText(for: chunk, in: 0...progress)
                var parts = StoryChapters.sections(chunk.title ?? "", text)
                if i == current, !parts.isEmpty { parts.removeLast() }
                if let prior = parts.last(where: { StoryChapters.hasNarrative($0.text) }) { return [prior] }
            }
            return []
        }
        var sections: [StoryGuideSection] = []
        for (i, chunk) in sorted.enumerated() {
            try Task.checkCancellation()
            if chapterScope && i < (current ?? 0) - 1 { continue }
            if !chapterScope && chunk.endProgress <= range.lowerBound { continue }
            guard chunk.startProgress < progress else { continue }
            let bounds = chapterScope ? 0...max(0, progress) : range
            let text = boundedText(for: chunk, in: bounds)
            let title = chunk.title ?? ""
            StoryChapters.append(StoryChapters.sections(title, text), title: title, text: text, to: &sections)
        }
        let inside = current.map { sorted[$0].startProgress < progress } ?? false
        if scope == .currentChapterSoFar { sections = inside ? Array(sections.suffix(1)) : [] }
        return sections
    }
    #endif

    func contextRange(for book: Book, scope: BookIntelligenceScope, currentTime: TimeInterval) -> ClosedRange<TimeInterval> {
        if book.mediaType == .ebook {
            let chunks = ebookChunks(for: book).sorted { $0.startProgress < $1.startProgress }
            return ebookRangeForScope(scope, currentProgress: min(max(currentTime, 0), 1), chunks: chunks)
        }

        let transcript = transcriptStore.loadTranscript(bookStableId: book.stableId)
        let duration = transcript?.manifest.duration ?? book.duration ?? currentTime
        let chapters = normalizedChapters(for: book, duration: duration)
        return rangeForScope(scope, currentTime: currentTime, duration: duration, chapters: chapters)
    }

    func catchUpRange(for book: Book, currentTime: TimeInterval) -> ClosedRange<TimeInterval> {
        let end = max(0, currentTime)
        if book.mediaType == .ebook {
            let progress = min(1, end)
            return max(0, progress - 0.05)...progress
        }
        return max(0, end - 180)...end
    }

    func librarianRange(
        for book: Book,
        question: String,
        scope: BookIntelligenceScope,
        currentTime: TimeInterval,
        preferredRange: ClosedRange<TimeInterval>? = nil
    ) -> ClosedRange<TimeInterval> {
        guard book.mediaType == .audiobook else {
            return preferredRange ?? contextRange(for: book, scope: scope, currentTime: currentTime)
        }

        let baseRange = preferredRange ?? contextRange(for: book, scope: scope, currentTime: currentTime)
        #if os(iOS)
        if scope == .lastTenMinutes, LibrarianEvidence.intent(question) == .recap {
            return preferredRange ?? catchUpRange(for: book, currentTime: currentTime)
        }
        #endif

        switch scope {
        case .previousChapter:
            return trailingWindow(in: baseRange, maxDuration: 240)
        case .currentChapterSoFar:
            return trailingWindow(in: baseRange, maxDuration: 180)
        case .lastTenMinutes:
            return trailingWindow(in: baseRange, maxDuration: 120)
        case .bookSoFar:
            return trailingWindow(in: baseRange, maxDuration: 240)
        }
    }

    func transcriptSegments(for book: Book) -> [TranscriptSegment] {
        transcriptStore.loadTranscript(bookStableId: book.stableId)?.segments ?? []
    }

    func ebookChunks(for book: Book) -> [EbookContextChunk] {
        ebookContextStore.loadContext(bookStableId: book.stableId)?.chunks ?? []
    }

    private func ebookContext(for book: Book, scope: BookIntelligenceScope, range: ClosedRange<Double>) -> BookContextResult {
        let chunks = (ebookContextStore.loadContext(bookStableId: book.stableId)?.chunks ?? [])
            .sorted { $0.startProgress < $1.startProgress }
        let selectedChunks = chunks.filter { $0.endProgress >= range.lowerBound && $0.startProgress <= range.upperBound }

        let textChunks =
            selectedChunks
            .compactMap { chunk -> String? in
                let bounded = Self.boundedText(for: chunk, in: range).split(whereSeparator: \.isWhitespace).joined(separator: " ")
                guard !bounded.isEmpty else { return nil }
                let title = chunk.title?.trimmingCharacters(in: .whitespacesAndNewlines)
                let label = title?.isEmpty == false ? "[\(title!)] " : ""
                return label + bounded
            }

        return BookContextResult(
            scope: scope,
            source: .ebookText,
            range: range,
            text: trimmedContext(textChunks.joined(separator: "\n\n")),
            segmentCount: textChunks.count
        )
    }

    private func rangeForScope(
        _ scope: BookIntelligenceScope,
        currentTime: TimeInterval,
        duration: TimeInterval,
        chapters: [Chapter]
    ) -> ClosedRange<TimeInterval> {
        let clampedCurrent = min(max(0, currentTime), max(duration, currentTime))

        switch scope {
        case .lastTenMinutes:
            return max(0, clampedCurrent - 600)...clampedCurrent
        case .bookSoFar:
            return 0...clampedCurrent
        case .currentChapterSoFar:
            guard let chapter = chapter(at: clampedCurrent, chapters: chapters) else {
                return max(0, clampedCurrent - 600)...clampedCurrent
            }
            return chapter.start...min(clampedCurrent, chapter.end)
        case .previousChapter:
            guard let currentIndex = chapters.lastIndex(where: { $0.start <= clampedCurrent }),
                currentIndex > 0
            else {
                return 0...clampedCurrent
            }
            let previous = chapters[currentIndex - 1]
            return previous.start...previous.end
        }
    }

    private func ebookRangeForScope(
        _ scope: BookIntelligenceScope,
        currentProgress: Double,
        chunks: [EbookContextChunk]
    ) -> ClosedRange<Double> {
        guard !chunks.isEmpty else { return currentProgress...currentProgress }
        let currentIndex = ebookChunkIndex(at: currentProgress, chunks: chunks) ?? 0
        let current = chunks[currentIndex]

        switch scope {
        case .lastTenMinutes:
            return max(0, currentProgress - 0.05)...currentProgress
        case .bookSoFar:
            return 0...currentProgress
        case .currentChapterSoFar:
            return min(current.startProgress, currentProgress)...min(currentProgress, current.endProgress)
        case .previousChapter:
            guard currentIndex > 0 else {
                return 0...currentProgress
            }
            let previous = chunks[currentIndex - 1]
            return previous.startProgress...previous.endProgress
        }
    }

    private func ebookChunkIndex(at progress: Double, chunks: [EbookContextChunk]) -> Int? {
        var best: Int?
        for index in chunks.indices {
            if chunks[index].startProgress <= progress + 0.0001 {
                best = index
            } else {
                break
            }
        }
        return best
    }

    private nonisolated static func boundedText(for chunk: EbookContextChunk, in range: ClosedRange<Double>) -> String {
        let span = chunk.endProgress - chunk.startProgress
        guard span > 0, range.lowerBound < range.upperBound else { return "" }
        if range.lowerBound <= chunk.startProgress && range.upperBound >= chunk.endProgress { return chunk.text }
        let words = chunk.text.split(whereSeparator: \.isWhitespace)
        let lowerFraction = min(max((range.lowerBound - chunk.startProgress) / span, 0), 1)
        let upperFraction = min(max((range.upperBound - chunk.startProgress) / span, 0), 1)
        let start = Int((Double(words.count) * lowerFraction).rounded(.down))
        let end = Int((Double(words.count) * upperFraction).rounded(.down))
        guard start < end else { return "" }
        return String(chunk.text[words[start].startIndex..<words[end - 1].endIndex])
    }

    private func chapter(at time: TimeInterval, chapters: [Chapter]) -> Chapter? {
        chapters.first { $0.start <= time && time < $0.end }
            ?? chapters.last { $0.start <= time }
    }

    private func normalizedChapters(for book: Book, duration: TimeInterval) -> [Chapter] {
        guard let chapters = book.chapters, !chapters.isEmpty else { return [] }
        let sorted = chapters.sorted { lhs, rhs in
            if lhs.start == rhs.start { return lhs.end < rhs.end }
            return lhs.start < rhs.start
        }

        return sorted.enumerated().map { index, chapter in
            let start = max(0, chapter.start)
            let nextStart = sorted.indices.contains(index + 1) ? max(sorted[index + 1].start, start) : nil
            let fallbackEnd = nextStart ?? (duration > 0 ? duration : start + 1)
            return Chapter(
                id: chapter.id,
                start: start,
                end: max(chapter.end, fallbackEnd, start + 1),
                title: chapter.title,
                index: chapter.index
            )
        }
    }

    private func trailingWindow(in range: ClosedRange<TimeInterval>, maxDuration: TimeInterval) -> ClosedRange<TimeInterval> {
        let upperBound = max(range.upperBound, range.lowerBound)
        return max(range.lowerBound, upperBound - maxDuration)...upperBound
    }

    private func trimmedContext(_ text: String) -> String {

        let maxCharacters = 24_000
        guard text.count > maxCharacters else { return text }
        return String(text.suffix(maxCharacters))
    }
}
