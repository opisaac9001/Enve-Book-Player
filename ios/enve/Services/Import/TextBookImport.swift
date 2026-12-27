#if !os(tvOS)
import Foundation
import SwiftUI

nonisolated enum TextBookFormat: String, CaseIterable, Sendable {
    case plain, markdown, html

    init?(fileExtension: String) {
        switch fileExtension.lowercased() {
        case "txt", "text": self = .plain
        case "md", "markdown", "mdown", "mkd": self = .markdown
        case "html", "htm", "xhtml": self = .html
        default: return nil
        }
    }
}

nonisolated enum TextBookImportError: LocalizedError {
    case tooLarge, unreadable, empty, unsanitized

    var errorDescription: String? {
        switch self {
        case .unsanitized: "An edited chapter couldn't be prepared for reading. Check its HTML and try again."
        case .tooLarge: "This text is too large to import."
        case .unreadable: "Enve couldn't read this file's text encoding."
        case .empty: "There's no text to import."
        }
    }
}

nonisolated struct TextBookChapterDraft: Identifiable, Hashable, Sendable {
    let id = UUID()
    var title: String
    var body: String
    var isIncluded = true
    // HTML bodies typed by the user must be re-sanitized before they reach the EPUB.
    var needsSanitizing = false
}

nonisolated struct TextBookSplitPoint: Identifiable, Hashable, Sendable {
    let offset: Int
    let preview: String

    var id: Int { offset }
}

nonisolated struct TextBookDraft: Sendable {
    static let maxBytes = 32 * 1024 * 1024

    var title: String
    var author: String
    let format: TextBookFormat
    var chapters: [TextBookChapterDraft]
    var saveImages = false

    var hasImageMarkers: Bool {
        format == .html && chapters.contains { $0.isIncluded && $0.body.contains("<span data-enve-image=\"") }
    }

    var includedChapters: [TextBookChapterDraft] {
        chapters.filter { $0.isIncluded && !$0.body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
    }

    init(text: String, format: TextBookFormat, suggestedTitle: String) throws {
        guard text.utf8.count <= Self.maxBytes else { throw TextBookImportError.tooLarge }
        guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { throw TextBookImportError.empty }
        self.format = format
        author = ""
        let detected = format == .markdown ? TextBookChapterDetector.markdownChapters(in: text) : TextBookChapterDetector.plainChapters(in: text)
        title = detected.title ?? suggestedTitle
        chapters = detected.chapters.isEmpty ? [TextBookChapterDraft(title: title, body: text)] : detected.chapters
    }

    init(sanitizedXHTML: String, suggestedTitle: String) throws {
        format = .html
        author = ""
        title = suggestedTitle
        chapters = TextBookHTMLSplitter.split(sanitizedXHTML, fallbackTitle: suggestedTitle)
        guard !chapters.isEmpty else { throw TextBookImportError.empty }
    }

    init(title: String, author: String, format: TextBookFormat, chapters: [TextBookChapterDraft]) throws {
        guard !chapters.isEmpty else { throw TextBookImportError.empty }
        self.title = title
        self.author = author
        self.format = format
        self.chapters = chapters
    }

    mutating func setBody(_ body: String, of id: UUID) {
        guard let index = chapters.firstIndex(where: { $0.id == id }), chapters[index].body != body else { return }
        chapters[index].body = body
        if format == .html { chapters[index].needsSanitizing = true }
    }

    @discardableResult
    mutating func insertChapter(after id: UUID?) -> UUID {
        let chapter = TextBookChapterDraft(title: "Chapter \(chapters.count + 1)", body: "", needsSanitizing: format == .html)
        let index = id.flatMap { id in chapters.firstIndex { $0.id == id }.map { $0 + 1 } } ?? chapters.count
        chapters.insert(chapter, at: index)
        return chapter.id
    }

    mutating func move(fromOffsets source: IndexSet, toOffset destination: Int) {
        chapters.move(fromOffsets: source, toOffset: destination)
    }

    mutating func remove(_ id: UUID) {
        guard chapters.count > 1 else { return }
        chapters.removeAll { $0.id == id }
    }

    func splitPoints(of id: UUID) -> [TextBookSplitPoint] {
        guard let chapter = chapters.first(where: { $0.id == id }) else { return [] }
        return format == .html ? TextBookSplitter.htmlPoints(chapter.body) : TextBookSplitter.textPoints(chapter.body)
    }

    @discardableResult
    mutating func split(_ id: UUID, at offset: Int, title: String) -> UUID? {
        guard let index = chapters.firstIndex(where: { $0.id == id }),
            splitPoints(of: id).contains(where: { $0.offset == offset })
        else { return nil }
        let (head, tail) = format == .html
            ? TextBookSplitter.splitHTML(chapters[index].body, at: offset)
            : TextBookSplitter.splitText(chapters[index].body, at: offset)
        chapters[index].body = head
        let next = TextBookChapterDraft(
            title: title, body: tail, isIncluded: chapters[index].isIncluded, needsSanitizing: chapters[index].needsSanitizing
        )
        chapters.insert(next, at: index + 1)
        return next.id
    }

    mutating func mergeWithPrevious(_ id: UUID) {
        guard let index = chapters.firstIndex(where: { $0.id == id }), index > 0 else { return }
        let chapter = chapters.remove(at: index)
        let heading: String
        switch format {
        case .plain: heading = chapter.title
        case .markdown: heading = "## \(chapter.title)"
        case .html: heading = "<h2>\(WebStoryXML.escape(chapter.title))</h2>"
        }
        chapters[index - 1].body += "\n\n\(heading)\n\n\(chapter.body)"
        chapters[index - 1].needsSanitizing = chapters[index - 1].needsSanitizing || chapter.needsSanitizing
    }

    func xhtml(for chapter: TextBookChapterDraft) -> String {
        switch format {
        case .plain: TextBookXHTML.plain(chapter.body)
        case .markdown: TextBookXHTML.markdown(chapter.body)
        case .html: chapter.body
        }
    }

    static func decode(_ data: Data) throws -> String {
        guard data.count <= maxBytes else { throw TextBookImportError.tooLarge }
        if data.starts(with: [0xEF, 0xBB, 0xBF]) { return String(decoding: data.dropFirst(3), as: UTF8.self) }
        if data.starts(with: [0xFF, 0xFE]) || data.starts(with: [0xFE, 0xFF]) {
            guard let text = String(data: data, encoding: .utf16) else { throw TextBookImportError.unreadable }
            return text
        }
        if let text = String(data: data, encoding: .utf8) { return text }
        guard let text = String(data: data, encoding: .windowsCP1252) else { throw TextBookImportError.unreadable }
        return text
    }
}

nonisolated enum TextBookChapterDetector {
    private static let numberWords = "one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety|hundred"
    private static let roman = "(?=[IVXLCDM])(?-i:M{0,4}(?:CM|CD|D?C{0,3})(?:XC|XL|L?X{0,3})(?:IX|IV|V?I{0,3}))"
    private static let number = "(?:\\d{1,4}(?:\\.\\d{1,3})*|\(roman)|(?:\(numberWords))(?:[ -](?:one|two|three|four|five|six|seven|eight|nine))?)"
    private static let titleTail = "(?:\\s*[:.\\-–—]\\s*\\S.{0,150}|\\s+\\p{Lu}.{0,150})?"

    nonisolated struct HeadingPatterns {
        private let named = try! NSRegularExpression(
            pattern: "^(?i:chapter|chap\\.?|ch\\.|part|book|volume|arc)\\s+\(number)\\b\(titleTail)$", options: [.caseInsensitive])
        private let special = try! NSRegularExpression(
            pattern: "^(?i:prologue|epilogue|interlude|introduction|foreword|afterword|preface|appendix)(?:\\s*[:.\\-–—]\\s*\\S.{0,150}|\\s+(?:\\d{1,4}|\(roman)))?$",
            options: [.caseInsensitive])
        private let numbered = try! NSRegularExpression(pattern: "^\\d{1,4}(?:\\.\\d{1,3})*(?:\\s*[:\\-–—]\\s*|[.)]\\s+)\\p{Lu}[^.!?]{0,150}$")

        func isHeading(_ line: String, previousBlank: Bool, nextBlank: Bool) -> Bool {
            let line = line.trimmingCharacters(in: .whitespaces)
            guard !line.isEmpty, line.count <= 160, line.split(separator: " ").count <= 24, previousBlank else { return false }
            let range = NSRange(line.startIndex..., in: line)
            if named.firstMatch(in: line, range: range) != nil || special.firstMatch(in: line, range: range) != nil { return true }
            return nextBlank && numbered.firstMatch(in: line, range: range) != nil
        }
    }

    static func plainChapters(in text: String) -> (title: String?, chapters: [TextBookChapterDraft]) {
        let lines = text.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n")
            .components(separatedBy: "\n")
        let patterns = HeadingPatterns()
        var headings: [Int] = []
        for (index, line) in lines.enumerated() {
            let previousBlank = index == 0 || lines[index - 1].trimmingCharacters(in: .whitespaces).isEmpty
            let nextBlank = index == lines.count - 1 || lines[index + 1].trimmingCharacters(in: .whitespaces).isEmpty
            if patterns.isHeading(line, previousBlank: previousBlank, nextBlank: nextBlank) { headings.append(index) }
        }
        guard headings.count >= 2 else { return (nil, []) }
        return (nil, sections(lines: lines, headings: headings) { lines[$0].trimmingCharacters(in: .whitespaces) })
    }

    static func markdownChapters(in text: String) -> (title: String?, chapters: [TextBookChapterDraft]) {
        var lines = text.replacingOccurrences(of: "\r\n", with: "\n").components(separatedBy: "\n")
        var fence: String?
        var headings: [(index: Int, level: Int, title: String)] = []
        for (index, line) in lines.enumerated() {
            let trimmed = line.trimmingCharacters(in: .whitespaces)
            if let marker = ["```", "~~~"].first(where: { trimmed.hasPrefix($0) }) {
                fence = fence == nil ? marker : (fence == marker ? nil : fence)
                continue
            }
            guard fence == nil, let match = line.wholeMatch(of: /\s{0,3}(#{1,6})\s+(.+?)\s*#*\s*/) else { continue }
            headings.append((index, match.1.count, String(match.2)))
        }
        let levels = Dictionary(grouping: headings, by: \.level)
        guard let splitLevel = levels.keys.sorted().first(where: { (levels[$0]?.count ?? 0) >= 2 }) else {
            let fallback = plainChapters(in: text)
            return (headings.first { $0.level == 1 }?.title, fallback.chapters)
        }
        let split = headings.filter { $0.level == splitLevel }
        // A single higher-level heading ahead of the chapters is the book's title, not front matter.
        let titleHeading = headings.filter { $0.level < splitLevel }
        var title: String?
        if titleHeading.count == 1, titleHeading[0].index < split[0].index {
            title = titleHeading[0].title
            lines[titleHeading[0].index] = ""
        }
        let titles = Dictionary(uniqueKeysWithValues: split.map { ($0.index, $0.title) })
        return (title, sections(lines: lines, headings: split.map(\.index)) { titles[$0] ?? "" })
    }

    private static func sections(lines: [String], headings: [Int], title: (Int) -> String) -> [TextBookChapterDraft] {
        var chapters: [TextBookChapterDraft] = []
        let opening = lines[0..<headings[0]].joined(separator: "\n")
        let openingLength = opening.trimmingCharacters(in: .whitespacesAndNewlines).count
        if openingLength > 0 {
            chapters.append(TextBookChapterDraft(title: "Opening", body: opening, isIncluded: openingLength >= 200))
        }
        for (offset, start) in headings.enumerated() {
            let end = offset + 1 < headings.count ? headings[offset + 1] : lines.count
            chapters.append(TextBookChapterDraft(title: title(start), body: lines[(start + 1)..<end].joined(separator: "\n")))
        }
        return chapters
    }
}

nonisolated enum TextBookSplitter {
    private static let blockTags: Set<String> = [
        "p", "div", "blockquote", "ul", "ol", "pre", "table", "h1", "h2", "h3", "h4", "h5", "h6", "section", "article", "figure", "hr",
    ]
    private static let paragraphBreak = try! NSRegularExpression(pattern: #"\n[ \t]*\n\s*"#)
    private static let tag = try! NSRegularExpression(pattern: #"<(/?)([A-Za-z][A-Za-z0-9:-]*)((?:\s[^>]*?)?)(/?)>"#)

    // Offsets are UTF-16 so they survive round trips through NSRange.
    static func textPoints(_ body: String) -> [TextBookSplitPoint] {
        let text = body as NSString
        let breaks = paragraphBreak.matches(in: body, range: NSRange(location: 0, length: text.length))
        return breaks.enumerated().compactMap { index, match in
            let offset = match.range.location + match.range.length
            guard offset < text.length else { return nil }
            let end = index + 1 < breaks.count ? breaks[index + 1].range.location : text.length
            let paragraph = text.substring(with: NSRange(location: offset, length: end - offset))
            return TextBookSplitPoint(offset: offset, preview: preview(paragraph))
        }
    }

    static func splitText(_ body: String, at offset: Int) -> (String, String) {
        let text = body as NSString
        return (text.substring(to: offset), text.substring(from: offset))
    }

    static func htmlPoints(_ body: String) -> [TextBookSplitPoint] {
        let text = body as NSString
        var points: [TextBookSplitPoint] = []
        var depth = 0
        for match in tag.matches(in: body, range: NSRange(location: 0, length: text.length)) {
            let name = text.substring(with: match.range(at: 2)).lowercased()
            let isClosing = match.range(at: 1).length > 0
            let isEmpty = match.range(at: 4).length > 0
            if isClosing { depth -= 1 } else if !isEmpty { depth += 1 }
            let offset = match.range.location + match.range.length
            guard (isClosing || isEmpty) && blockTags.contains(name) && depth >= 0 && depth <= 3, offset < text.length else { continue }
            let rest = text.substring(from: offset).replacingOccurrences(of: "<[^>]+>", with: " ", options: .regularExpression)
            guard !rest.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { continue }
            points.append(TextBookSplitPoint(offset: offset, preview: preview(rest)))
        }
        return points
    }

    // Containers still open at the cut are closed on the first half and reopened on the second so both stay well formed.
    static func splitHTML(_ body: String, at offset: Int) -> (String, String) {
        let text = body as NSString
        var open: [(name: String, tag: String)] = []
        for match in tag.matches(in: body, range: NSRange(location: 0, length: offset)) {
            let name = text.substring(with: match.range(at: 2))
            if match.range(at: 1).length > 0 {
                if let index = open.lastIndex(where: { $0.name == name }) { open.removeSubrange(index...) }
            } else if match.range(at: 4).length == 0 {
                open.append((name, text.substring(with: match.range)))
            }
        }
        let head = text.substring(to: offset) + open.reversed().map { "</\($0.name)>" }.joined()
        let tail = open.map(\.tag).joined() + text.substring(from: offset)
        return (head, tail)
    }

    private static func preview(_ text: String) -> String {
        text.split(whereSeparator: \.isWhitespace).prefix(10).joined(separator: " ")
    }
}

nonisolated enum TextBookXHTML {
    static func plain(_ text: String) -> String {
        let normalized = text.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n")
        let hasBlankLines = normalized.range(of: #"\n[ \t]*\n"#, options: .regularExpression) != nil
        let paragraphs = hasBlankLines
            ? normalized.split(separator: /\n[ \t]*\n/).map { $0.split(separator: "\n").map { WebStoryXML.escape(String($0)) }.joined(separator: "<br/>") }
            : normalized.split(separator: "\n").map { WebStoryXML.escape(String($0)) }
        return paragraphs.map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }.map { "<p>\($0)</p>" }.joined()
    }

    static func markdown(_ text: String, depth: Int = 0) -> String {
        let lines = text.replacingOccurrences(of: "\r\n", with: "\n").components(separatedBy: "\n")
        var output = ""
        var paragraph: [String] = []
        var index = 0
        func flush() {
            guard !paragraph.isEmpty else { return }
            output += "<p>\(inline(paragraph.joined(separator: " ")))</p>"
            paragraph.removeAll()
        }
        while index < lines.count {
            let line = lines[index]
            let trimmed = line.trimmingCharacters(in: .whitespaces)
            if let fence = ["```", "~~~"].first(where: { trimmed.hasPrefix($0) }) {
                flush()
                var code: [String] = []
                index += 1
                while index < lines.count, !lines[index].trimmingCharacters(in: .whitespaces).hasPrefix(fence) {
                    code.append(lines[index])
                    index += 1
                }
                output += "<pre><code>\(WebStoryXML.escape(code.joined(separator: "\n")))</code></pre>"
            } else if trimmed.isEmpty {
                flush()
            } else if let heading = line.wholeMatch(of: /\s{0,3}(#{1,6})\s+(.+?)\s*#*\s*/) {
                flush()
                let level = min(6, heading.1.count + 1)
                output += "<h\(level)>\(inline(String(heading.2)))</h\(level)>"
            } else if trimmed.wholeMatch(of: /([-*_])(\s*\1){2,}/) != nil {
                flush()
                output += "<hr/>"
            } else if trimmed.hasPrefix(">") {
                flush()
                var quoted: [String] = []
                while index < lines.count, lines[index].trimmingCharacters(in: .whitespaces).hasPrefix(">") {
                    quoted.append(String(lines[index].trimmingCharacters(in: .whitespaces).dropFirst().drop { $0 == " " }))
                    index += 1
                }
                let inner = depth < 8 ? markdown(quoted.joined(separator: "\n"), depth: depth + 1) : "<p>\(inline(quoted.joined(separator: " ")))</p>"
                output += "<blockquote>\(inner)</blockquote>"
                continue
            } else if let kind = listKind(line) {
                flush()
                var items: [String] = []
                while index < lines.count, listKind(lines[index]) == kind {
                    items.append("<li>\(inline(listText(lines[index])))</li>")
                    index += 1
                }
                output += kind == "ol" ? "<ol>\(items.joined())</ol>" : "<ul>\(items.joined())</ul>"
                continue
            } else {
                paragraph.append(trimmed)
            }
            index += 1
        }
        flush()
        return output
    }

    private static func listKind(_ line: String) -> String? {
        if line.wholeMatch(of: /\s{0,3}[-*+]\s+.+/) != nil { return "ul" }
        if line.wholeMatch(of: /\s{0,3}\d{1,9}[.)]\s+.+/) != nil { return "ol" }
        return nil
    }

    private static func listText(_ line: String) -> String {
        line.replacing(/^\s{0,3}(?:[-*+]|\d{1,9}[.)])\s+/, with: "")
    }

    static func inline(_ text: String) -> String {
        text.components(separatedBy: "`").enumerated().map { offset, segment in
            let escaped = WebStoryXML.escape(segment)
            guard offset.isMultiple(of: 2) else { return "<code>\(escaped)</code>" }
            return escaped
                .replacingOccurrences(of: #"\[([^\]<>]+)\]\((https?://[^\s()<>]+)\)"#, with: "<a href=\"$2\">$1</a>", options: .regularExpression)
                .replacingOccurrences(of: #"\*\*([^*<>]+?)\*\*"#, with: "<strong>$1</strong>", options: .regularExpression)
                .replacingOccurrences(of: #"(?<![\w*])__([^_<>]+?)__(?![\w])"#, with: "<strong>$1</strong>", options: .regularExpression)
                .replacingOccurrences(of: #"\*(?!\s)([^*<>]+?)(?<!\s)\*"#, with: "<em>$1</em>", options: .regularExpression)
                .replacingOccurrences(of: #"(?<![\w_])_(?!\s)([^_<>]+?)(?<!\s)_(?![\w])"#, with: "<em>$1</em>", options: .regularExpression)
        }.joined()
    }
}

nonisolated enum TextBookHTMLSplitter {
    static func split(_ xhtml: String, fallbackTitle: String) -> [TextBookChapterDraft] {
        let h1 = xhtml.matches(of: /<h1[\s>]/).count
        let h2 = xhtml.matches(of: /<h2[\s>]/).count
        let level = h1 >= 2 ? "h1" : (h2 >= 2 ? "h2" : nil)
        let delegate = Delegate(level: level)
        let parser = XMLParser(data: Data(xhtml.utf8))
        parser.shouldResolveExternalEntities = false
        parser.delegate = delegate
        guard parser.parse() else { return [] }
        delegate.finishChunk()
        var chapters = delegate.chunks.map { TextBookChapterDraft(title: $0.title ?? fallbackTitle, body: $0.body) }
        if chapters.count > 1, delegate.chunks[0].title == nil {
            chapters[0].title = "Opening"
            chapters[0].isIncluded = delegate.chunks[0].textLength >= 200
        }
        return chapters
    }

    private nonisolated final class Delegate: NSObject, XMLParserDelegate {
        nonisolated struct Chunk {
            var title: String?
            var body: String
            var textLength: Int
        }

        let level: String?
        var chunks: [Chunk] = []
        private var current = Chunk(title: nil, body: "", textLength: 0)
        private var open: [(name: String, attributes: String)] = []
        private var depth = 0
        private var headingDepth: Int?
        private var headingText = ""

        init(level: String?) { self.level = level }

        func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?, qualifiedName: String?, attributes: [String: String] = [:]) {
            depth += 1
            guard depth > 1 else { return }
            if headingDepth != nil { return }
            if elementName == level {
                finishChunk()
                current = Chunk(title: nil, body: open.map { "<\($0.name)\($0.attributes)>" }.joined(), textLength: 0)
                headingDepth = depth
                headingText = ""
                return
            }
            let attributes = attributes.filter { $0.key != "xmlns" }.sorted { $0.key < $1.key }
                .map { " \($0.key)=\"\(WebStoryXML.escape($0.value))\"" }.joined()
            if !["br", "hr"].contains(elementName) { open.append((elementName, attributes)) }
            current.body += ["br", "hr"].contains(elementName) ? "<\(elementName)\(attributes)/>" : "<\(elementName)\(attributes)>"
        }

        func parser(_ parser: XMLParser, foundCharacters string: String) {
            if headingDepth != nil {
                headingText += string
            } else if depth > 1 {
                current.body += WebStoryXML.escape(string)
                current.textLength += string.trimmingCharacters(in: .whitespacesAndNewlines).count
            }
        }

        func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName: String?) {
            defer { depth -= 1 }
            if let headingDepth {
                if depth == headingDepth {
                    self.headingDepth = nil
                    let title = headingText.split(whereSeparator: \.isWhitespace).joined(separator: " ")
                    current.title = title.isEmpty ? nil : title
                }
                return
            }
            guard depth > 1, !["br", "hr"].contains(elementName) else { return }
            open.removeLast()
            current.body += "</\(elementName)>"
        }

        func finishChunk() {
            let closing = open.reversed().map { "</\($0.name)>" }.joined()
            if current.title != nil || current.textLength > 0 {
                chunks.append(Chunk(title: current.title, body: current.body + closing, textLength: current.textLength))
            }
            current = Chunk(title: nil, body: "", textLength: 0)
        }
    }
}

@MainActor
enum TextBookEPUB {
    static func stage(_ draft: TextBookDraft) async throws -> WebStoryStaging {
        let chapters = draft.includedChapters
        guard !chapters.isEmpty else { throw TextBookImportError.empty }
        guard !chapters.contains(where: \.needsSanitizing) else { throw TextBookImportError.unsanitized }
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("TextImport-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        do {
            let language = Locale.current.language.languageCode?.identifier ?? "en"
            let title = draft.title.trimmingCharacters(in: .whitespacesAndNewlines)
            let author = draft.author.trimmingCharacters(in: .whitespacesAndNewlines)
            let builder = try await WebStoryEPUBBuilder(
                directory: directory,
                metadata: WebStoryEPUBMetadata(title: title.isEmpty ? "Untitled" : title, author: author.isEmpty ? nil : author,
                    sourceURL: nil, description: "", language: language),
                saveImages: draft.saveImages
            )
            for (index, chapter) in chapters.enumerated() {
                try Task.checkCancellation()
                let chapterTitle = chapter.title.trimmingCharacters(in: .whitespacesAndNewlines)
                try await builder.append(
                    title: chapterTitle.isEmpty ? "Chapter \(index + 1)" : chapterTitle,
                    bodyXHTML: draft.xhtml(for: chapter), language: language, sourceID: "text:\(index)", url: nil
                )
            }
            return WebStoryStaging(url: try await builder.finish(), directory: directory, manifest: builder.manifest)
        } catch {
            try? FileManager.default.removeItem(at: directory)
            throw error
        }
    }

    static func sanitized(_ draft: TextBookDraft, renderer: WebStoryImportService) async throws -> TextBookDraft {
        var draft = draft
        for index in draft.chapters.indices where draft.chapters[index].needsSanitizing && draft.chapters[index].isIncluded {
            try Task.checkCancellation()
            let body = draft.chapters[index].body
            var html = ""
            if !body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                do {
                    html = try await renderer.render(html: "<article>\(body)</article>", baseURL: nil).html
                } catch WebStoryImportError.accessRequired {
                    html = ""
                }
                guard html.isEmpty || XMLParser(data: Data(html.utf8)).parse() else { throw TextBookImportError.unsanitized }
            }
            draft.chapters[index].body = html
            draft.chapters[index].needsSanitizing = false
        }
        return draft
    }
}
#endif
