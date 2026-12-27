#if os(iOS)
import Foundation

nonisolated final class SpeechMarkup: NSObject, XMLParserDelegate {
    struct Line: Sendable {
        let key: String
        let box: Int?
        let single: Bool
        var closes = false
    }

    static let byteLimit = 2 * 1024 * 1024
    private static let blocks: Set<String> = [
        "article", "aside", "blockquote", "body", "div", "figcaption", "figure", "h1", "h2", "h3",
        "h4", "h5", "h6", "hr", "li", "ol", "p", "pre", "section", "table", "td", "th", "tr", "ul",
    ]
    private var lines: [Line] = []
    private var unique: [String: Int] = [:]
    private var body = false
    private var depth = 0
    private var boxDepth: Int?
    private var boxCount = 0
    private var breaks = 0
    private var key = ""
    private var lineBox: Int?

    static func parse(_ data: Data) -> [Line] {
        guard data.count <= byteLimit, data.range(of: Data("<!ENTITY".utf8)) == nil else { return [] }
        let scanner = SpeechMarkup()
        let parser = XMLParser(data: data)
        parser.shouldResolveExternalEntities = false
        parser.delegate = scanner
        guard parser.parse() else { return [] }
        if scanner.lines.last?.box != nil { scanner.lines[scanner.lines.count - 1].closes = true }
        return scanner.lines
    }

    func index(_ lines: [Line]) {
        self.lines = lines
        unique.removeAll()
        for (index, line) in lines.enumerated() {
            unique[line.key] = unique[line.key] == nil ? index : -1
        }
    }

    func match(_ text: String, progression: Double?) -> Line? {
        guard !lines.isEmpty else { return nil }
        let key = text.filter { !$0.isWhitespace }
        if let progression, (0...1).contains(progression) {
            let index = Int((progression * Double(lines.count)).rounded())
            if lines.indices.contains(index), lines[index].key == key { return lines[index] }
        }
        guard let index = unique[key], index >= 0 else { return nil }
        return lines[index]
    }

    func parser(
        _ parser: XMLParser, didStartElement name: String, namespaceURI: String?,
        qualifiedName: String?, attributes: [String: String] = [:]
    ) {
        if Task.isCancelled { parser.abortParsing(); return }
        if name == "body" { body = true }
        guard body else { return }
        depth += 1
        if Self.blocks.contains(name) || name == "br" || name == "img" {
            flush()
            breaks = name == "br" ? breaks + 1 : 2
        }
        if boxDepth == nil, name == "blockquote" || attributes["data-enve-style"] == "quote"
            || attributes["class"]?.split(separator: " ").contains("story-quote") == true {
            boxDepth = depth
            boxCount += 1
        }
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        guard body else { return }
        let text = string.filter { !$0.isWhitespace }
        guard !text.isEmpty else { return }
        let box = boxDepth == nil ? nil : boxCount
        lineBox = key.isEmpty || lineBox == box ? box : nil
        key += text
    }

    func parser(_ parser: XMLParser, didEndElement name: String, namespaceURI: String?, qualifiedName: String?) {
        guard body else { return }
        if Self.blocks.contains(name) {
            flush()
            breaks = 2
        }
        if boxDepth == depth { boxDepth = nil }
        if name == "body" { body = false }
        depth -= 1
    }

    private func flush() {
        guard !key.isEmpty else { return }
        if let last = lines.last?.box, last != lineBox {
            lines[lines.count - 1].closes = true
        }
        lines.append(Line(key: key, box: lineBox, single: breaks == 1))
        key = ""
        breaks = 0
    }
}
#endif
