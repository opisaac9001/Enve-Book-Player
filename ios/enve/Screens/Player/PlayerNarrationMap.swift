import Foundation

struct PlayerNarrationMap: Equatable {
    struct Sentence: Equatable {
        let start: TimeInterval
        let end: TimeInterval
        let paragraph: String?
        let text: String?
    }

    struct Passage: Equatable {
        let start: TimeInterval
        let end: TimeInterval
        let text: String?
    }

    static let pickUpWindow: TimeInterval = 10 * 60

    let sentences: [Sentence]
    let paragraphs: [Passage]

    init(sentences: [Sentence]) {
        let ordered = sentences.filter { $0.end > $0.start }.sorted { $0.start < $1.start }
        self.sentences = ordered
        var paragraphs: [Passage] = []
        var run: [Sentence] = []
        func flush() {
            guard let first = run.first, let last = run.last else { return }
            let texts = run.compactMap(\.text).filter { !$0.isEmpty }
            paragraphs.append(Passage(start: first.start, end: last.end, text: texts.isEmpty ? nil : texts.joined(separator: " ")))
            run = []
        }
        for sentence in ordered {
            guard let key = sentence.paragraph else {
                flush()
                continue
            }
            if run.last?.paragraph != key { flush() }
            run.append(sentence)
        }
        flush()
        self.paragraphs = paragraphs
    }

    var hasParagraphs: Bool { !paragraphs.isEmpty }

    func boundaries(for step: PlayerSkipStep) -> [TimeInterval] {
        switch step {
        case .sentence: sentences.map(\.start)
        case .paragraph: paragraphs.map(\.start)
        case .chapter, .seconds: []
        }
    }

    func sentence(at time: TimeInterval) -> Passage? {
        guard let sentence = sentences.last(where: { $0.start <= time }), time < sentence.end else { return nil }
        return Passage(start: sentence.start, end: sentence.end, text: sentence.text)
    }

    func paragraph(at time: TimeInterval) -> Passage? {
        paragraphs.last { $0.start <= time && time < $0.end }
    }

    // Only a paragraph the listener finished qualifies, so no text from beyond the saved point is shown.
    func lastCompletedParagraph(before saved: TimeInterval) -> Passage? {
        guard let paragraph = paragraphs.last(where: { $0.end <= saved }),
            saved - paragraph.start <= Self.pickUpWindow
        else { return nil }
        return paragraph
    }
}

enum PlayerParagraphIndex {
    private static let blockTags: Set<String> = [
        "p", "div", "li", "blockquote", "h1", "h2", "h3", "h4", "h5", "h6", "dd", "dt", "figcaption", "pre", "td", "th",
    ]
    private static let voidTags: Set<String> = [
        "br", "hr", "img", "meta", "link", "input", "col", "area", "base", "wbr", "source", "embed", "param", "track",
    ]

    /// Maps every element id to the ordinal of its innermost enclosing block element.
    static func blocks(inHTML html: String) -> [String: Int] {
        var result: [String: Int] = [:]
        var stack: [(name: String, block: Int?)] = []
        var ordinal = 0
        var cursor = html.startIndex

        while let open = html[cursor...].firstIndex(of: "<") {
            guard let close = html[open...].firstIndex(of: ">") else { break }
            let raw = html[html.index(after: open)..<close]
            cursor = html.index(after: close)
            guard let first = raw.first, first != "!", first != "?" else { continue }

            if first == "/" {
                let name = localName(raw.dropFirst())
                if let index = stack.lastIndex(where: { $0.name == name }) {
                    stack.removeSubrange(index...)
                }
                continue
            }

            let name = localName(raw)
            let isBlock = blockTags.contains(name)
            if isBlock { ordinal += 1 }
            let block = isBlock ? ordinal : stack.last(where: { $0.block != nil })?.block
            if let id = identifier(in: raw), let block {
                result[id] = block
            }
            if !raw.hasSuffix("/"), !voidTags.contains(name) {
                stack.append((name, isBlock ? ordinal : nil))
            }
        }
        return result
    }

    private static func localName(_ raw: Substring) -> String {
        let token = raw.prefix { !$0.isWhitespace && $0 != "/" }
        return String(token.split(separator: ":").last ?? token).lowercased()
    }

    private static func identifier(in raw: Substring) -> String? {
        var search = raw.startIndex
        while let range = raw[search...].range(of: "id=") {
            search = range.upperBound
            guard range.lowerBound > raw.startIndex, raw[raw.index(before: range.lowerBound)].isWhitespace else { continue }
            let rest = raw[range.upperBound...]
            guard let quote = rest.first, quote == "\"" || quote == "'" else { continue }
            let value = rest.dropFirst().prefix { $0 != quote }
            return value.isEmpty ? nil : String(value)
        }
        return nil
    }
}

#if os(iOS)
extension PlayerNarrationMap {
    /// The text document narrated at `time`, used to reload paragraph boundaries as narration moves.
    static func anchor(book: Book, session: ProfileSession?, at time: TimeInterval) -> String? {
        guard let timeline = session?.playback.mediaOverlay.narrationTimeline(for: book),
            let index = timeline.clipIndex(atAudioTime: time)
        else { return nil }
        return ReadAloudLyricsBuilder.normalized(timeline.clips[index].textHref)
    }

    // Paragraphs are resolved for the narrated document and its neighbours; the rest keeps sentence timing only.
    static func load(book: Book, session: ProfileSession?, around time: TimeInterval) async -> PlayerNarrationMap? {
        guard let session, let timeline = session.playback.mediaOverlay.narrationTimeline(for: book),
            !timeline.clips.isEmpty
        else { return nil }
        var documents: [String] = []
        var seen = Set<String>()
        for clip in timeline.clips {
            let href = ReadAloudLyricsBuilder.normalized(clip.textHref)
            if seen.insert(href).inserted { documents.append(href) }
        }
        let current = timeline.clipIndex(atAudioTime: time)
            .flatMap { documents.firstIndex(of: ReadAloudLyricsBuilder.normalized(timeline.clips[$0].textHref)) } ?? 0
        let nearby = documents[max(0, current - 1)...min(documents.count - 1, current + 1)]

        var blocks: [String: [String: Int]] = [:]
        var texts: [String: [String: String]] = [:]
        if let url = session.ebooks.resolveEbookForOverlay(book: book) {
            for href in nearby {
                guard let html = await ReadAloudLyricsBuilder.chapterHTML(epubURL: url, href: href) else { continue }
                guard !Task.isCancelled else { return nil }
                blocks[href] = PlayerParagraphIndex.blocks(inHTML: html)
                texts[href] = ReadAloudLyricsBuilder.elementTexts(inHTML: html)
            }
        }

        let sentences = timeline.clips.indices.map { index in
            let clip = timeline.clips[index]
            let timing = timeline.clipTimings[index]
            let href = ReadAloudLyricsBuilder.normalized(clip.textHref)
            return Sentence(
                start: timing.audioStart,
                end: timing.audioEnd,
                paragraph: blocks[href]?[clip.fragmentId].map { "\(href)|\($0)" },
                text: texts[href]?[clip.fragmentId]
            )
        }
        return PlayerNarrationMap(sentences: sentences)
    }
}
#endif
