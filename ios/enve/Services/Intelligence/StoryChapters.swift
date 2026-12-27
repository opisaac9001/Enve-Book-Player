#if os(iOS)
import Foundation

nonisolated enum StoryChapters {
    private static let heading = StoryPattern(#"(?im)^[ \t]*chapter *(?:[ivxlcdm]+|\d+|one|two|three|four|five|six|seven|eight|nine|ten)\b(?:[.:—-][^\n]{0,90})?[ \t]*$"#)
    private static let front = StoryPattern(#"(?im)^(?:table of contents|contents|list of illustrations|preface|foreword|introduction|copyright|acknowledgments|dedication|the project gutenberg ebook of|editor’s note|author’s note)\b"#)
    private static let end = StoryPattern(#"(?im)^(?:\*+ *END OF THE PROJECT GUTENBERG|THE FULL PROJECT GUTENBERG|ENDNOTES$|ABOUT THE AUTHOR$|AFTERWORD$)"#)
    private static let part = StoryPattern(#"(?im)^\s*part +(?:[ivxlcdm]+|\d+)\b"#)
    private static let ornament = StoryPattern(#"(?im)^\[(?:Copyright|Illustration)[^\n]*]\s*$"#)

    static func hasNarrative(_ text: String) -> Bool {
        guard text.contains(where: \.isLetter) else { return false }
        return text.count >= 80 || text.rangeOfCharacter(from: CharacterSet(charactersIn: ".!?。！？")) != nil
    }

    static func sections(_ title: String, _ text: String) -> [StoryGuideSection] {
        let body = String(text[..<(end.ranges(text).first?.lowerBound ?? text.endIndex)])
        let headers = heading.ranges(body)
        let editorial = front.has(title) || front.has(String(body.prefix(1200)))
        guard let first = headers.first else {
            if editorial || (body.count < 250 && part.has(body)) { return [] }
            let clean = ornament.removingMatches(body)
            return clean.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? [] : [.init(chapter: title, text: clean)]
        }
        var sections: [StoryGuideSection] = []
        if !editorial {
            let prefix = ornament.removingMatches(String(body[..<first.lowerBound])).trimmingCharacters(in: .whitespacesAndNewlines)
            if prefix.count > 240 { sections.append(.init(chapter: title, text: prefix)) }
        }
        for (i, header) in headers.enumerated() {
            let next = i + 1 < headers.count ? headers[i + 1].lowerBound : body.endIndex
            var content = ornament.removingMatches(String(body[header.upperBound..<next])).trimmingCharacters(in: .whitespacesAndNewlines)
            guard !content.isEmpty else { continue }
            if editorial && sections.isEmpty && !String(content.prefix(400)).components(separatedBy: "\n").prefix(3).contains(where: { $0.count > 80 }) { continue }
            if let newline = content.firstIndex(of: "\n") {
                let subtitle = content[..<newline]
                if (2...84).contains(subtitle.count) && (subtitle == subtitle.uppercased() || title.hasSuffix(subtitle)) {
                    content = content[newline...].trimmingCharacters(in: .whitespacesAndNewlines)
                }
            }
            let label = "Chapter " + body[header].trimmingCharacters(in: .whitespaces).dropFirst(7).trimmingCharacters(in: .whitespaces)
            let key = title.count <= 100 && title.lowercased().hasPrefix(label.lowercased()) ? title : label
            sections.append(.init(chapter: key, text: content))
        }
        return sections
    }

    static func append(_ parts: [StoryGuideSection], title: String, text: String, to target: inout [StoryGuideSection]) {
        if parts.count > 1, let first = parts.first, first.chapter == title, let previous = target.last,
           !heading.has(String(text.prefix(100))) {
            target[target.count - 1] = .init(chapter: previous.chapter, text: previous.text + "\n" + first.text)
            target.append(contentsOf: parts.dropFirst())
        } else {
            target.append(contentsOf: parts)
        }
    }
}
#endif
