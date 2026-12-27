#if os(iOS)
import Foundation
@preconcurrency import ReadiumShared

struct StorySnapshot {
    let sections: [StoryGuideSection]
    let lastChapter: StoryGuideSection?
    let passage: String
    let highlights: String

    nonisolated init(sections: [StoryGuideSection], lastChapter: StoryGuideSection?) {
        self.sections = sections
        self.lastChapter = lastChapter
        var recent: [String] = []
        for section in sections.reversed() {
            recent = Self.sentences(String(section.text.suffix(5000))).filter { $0 != section.chapter } + recent
            if recent.count >= 6 { break }
        }
        passage = String(recent.suffix(6).joined(separator: " ").suffix(1600))
        let lines = Self.sentences(lastChapter?.text ?? "")
        let selected = lines.count <= 3 ? lines :
            (try? LibrarianEvidence.select([lastChapter?.text ?? ""], question: "Summary", limit: 3).map(\.text)) ?? []
        highlights = String(selected.joined(separator: " … ").prefix(800))
    }

    private nonisolated static func sentences(_ text: String) -> [String] {
        var result: [String] = []
        text.enumerateSubstrings(in: text.startIndex..., options: .bySentences) { sentence, _, _, _ in
            if let line = sentence?.trimmingCharacters(in: .whitespacesAndNewlines), !line.isEmpty { result.append(line) }
        }
        return result
    }

    static func load(book: Book, session: ProfileSession, reading: LibrarianReadingContext?) async throws -> StorySnapshot {
        guard session.isOwner, !session.isRetired else { throw CancellationError() }
        if let reading {
            let resource = reading.locator.href.removingFragment()
            let order = reading.publication.readingOrder
            let matches = order.indices.filter { AnyURL(string: order[$0].href)?.removingFragment() == resource }
            guard case .relative = resource, matches.count == 1, let current = matches.first else { throw EbookContextError.emptyText }
            var completed: StoryGuideSection?
            var sections: [StoryGuideSection] = []
            for i in 0...current {
                try Task.checkCancellation()
                let link = order[i]
                guard let href = AnyURL(string: link.href), case .relative = href else { continue }
                var passages = try await reading.passages(in: link)
                if i == current {
                    passages = LibrarianReadingContext.bounded(passages, at: reading.locator, includesSelection: false)
                }
                guard !passages.isEmpty else { continue }
                let title = link.title ?? "Section \(i + 1)"
                let text = passages.map(\.text).joined(separator: "\n")
                let count = sections.count
                StoryChapters.append(StoryChapters.sections(title, text), title: title, text: text, to: &sections)
                if i < current { completed = sections.last }
                else if sections.count > count { completed = sections.dropLast().last }
            }
            return StorySnapshot(sections: sections, lastChapter: completed)
        }
        if book.mediaType == .ebook {
            guard book.canonicalEbookProgress > 0 else { throw EbookContextError.emptyText }
            let manifest = EbookContextStore.shared.manifest(bookStableId: book.stableId)
            if manifest?.status != .ready {
                guard session.ebooks.resolveExistingLocalEbookURL(for: book) != nil else { throw EbookContextError.missingFile }
                try await EbookContextService.shared.prepareContext(for: book)
            } else if manifest?.preservesParagraphs != true,
                      session.ebooks.resolveExistingLocalEbookURL(for: book)?.pathExtension.lowercased() == "epub" {
                try await EbookContextService.shared.prepareContext(for: book, refreshParagraphs: true)
            }
            let chunks = EbookContextStore.shared.loadContext(bookStableId: book.stableId)?.chunks ?? []
            let completed = chunks.sorted { $0.index < $1.index }
                .prefix { $0.endProgress <= book.canonicalEbookProgress && $0.endProgress > $0.startProgress }
            var sections: [StoryGuideSection] = []
            for chunk in completed {
                try Task.checkCancellation()
                let title = chunk.title ?? "Section \(chunk.index + 1)"
                StoryChapters.append(StoryChapters.sections(title, chunk.text), title: title, text: chunk.text, to: &sections)
            }
            return StorySnapshot(sections: sections, lastChapter: sections.last)
        }
        let playback = session.playback
        let active = playback.controller.snapshot.currentBook?.stableId == book.stableId
        let position = active ? playback.controller.snapshot.position : book.currentTime
        var lines: [(TimeInterval, TimeInterval, String)] = []
        if active, let timeline = playback.mediaOverlay.activeResult?.timeline,
            let file = session.ebooks.resolveEbookForOverlay(book: book) {
            var current = ""
            var fragments: [String: String] = [:]
            for (clip, timing) in zip(timeline.clips, timeline.clipTimings) where timing.audioEnd <= position {
                try Task.checkCancellation()
                if current != clip.textHref {
                    current = clip.textHref
                    let html = await ReadAloudLyricsBuilder.chapterHTML(epubURL: file, href: current)
                    fragments = html.map { ReadAloudLyricsBuilder.elementTexts(inHTML: $0) } ?? [:]
                }
                if let text = fragments[clip.fragmentId] { lines.append((timing.audioStart, timing.audioEnd, text)) }
            }
        }
        if lines.isEmpty {
            let transcript = BookTranscriptStore.shared.loadTranscript(bookStableId: book.stableId)
            lines = (transcript?.segments ?? []).map { ($0.startTime, $0.endTime, $0.text) }
        }
        return listening(lines: lines, chapters: book.chapters ?? [], position: position)
    }

    static func listening(lines: [(TimeInterval, TimeInterval, String)], chapters: [Chapter], position: TimeInterval) -> StorySnapshot {
        let ordered = chapters.sorted { $0.start < $1.start }
        var groups: [Int: [String]] = [:]
        var index = -1
        for (start, end, text) in lines.sorted(by: { $0.0 < $1.0 }) where start >= 0 && end > start && end <= position {
            while index + 1 < ordered.count && ordered[index + 1].start <= start { index += 1 }
            groups[index, default: []].append(text)
        }
        func section(_ index: Int) -> StoryGuideSection {
            let label = index < 0 ? "Earlier audio" : ordered[index].title
            return StoryGuideSection(chapter: label, text: (groups[index] ?? []).joined(separator: "\n"))
        }
        let completed = ordered.indices.last { ordered[$0].end > ordered[$0].start && ordered[$0].end <= position }
        return StorySnapshot(sections: groups.keys.sorted().map(section), lastChapter: completed.map(section))
    }
}

extension Book {
    var needsStoryReminder: Bool {
        !isFinished && !isPodcastEpisode && (mediaType == .ebook ? canonicalEbookProgress > 0 : currentTime > 0)
            && lastUpdate.timeIntervalSinceNow <= -72 * 3600
    }
}
#endif
