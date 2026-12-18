import Foundation

nonisolated struct BookAnalysisMarkupLexer {
    nonisolated enum Token: Equatable {
        case start(name: String, attributes: [String: String], selfClosing: Bool)
        case end(name: String)
        case text(String)
    }

    private static let rawTextElements: Set<String> = ["script", "style"]

    private let bytes: [UInt8]
    private var index = 0
    private var rawTextElement: String?

    init(data: Data) {
        bytes = Self.utf8Bytes(from: data)
    }

    mutating func next() -> Token? {
        if let element = rawTextElement {
            rawTextElement = nil
            let start = index
            index = rawTextEnd(for: element, from: start)
            if index > start {
                return .text(String(decoding: bytes[start..<index], as: UTF8.self))
            }
        }

        while index < bytes.count {
            guard bytes[index] == ascii("<") else {
                let start = index
                while index < bytes.count, bytes[index] != ascii("<") { index += 1 }
                return .text(Self.decodeEntities(bytes[start..<index]))
            }
            switch parseMarkup() {
            case .token(let token):
                return token
            case .skipped:
                continue
            case .literal:
                index += 1
                return .text("<")
            }
        }
        return nil
    }

    private nonisolated enum MarkupResult {
        case token(Token)
        case skipped
        case literal
    }

    private mutating func parseMarkup() -> MarkupResult {
        if hasPrefix("<!--") {
            index = position(after: Array("-->".utf8), from: index + 4)
            return .skipped
        }
        if hasPrefix("<![CDATA[") {
            let start = index + 9
            let end = position(of: Array("]]>".utf8), from: start) ?? bytes.count
            index = min(end + 3, bytes.count)
            return .token(.text(String(decoding: bytes[start..<end], as: UTF8.self)))
        }
        if hasPrefix("<!") || hasPrefix("<?") {
            index = position(after: [ascii(">")], from: index + 2)
            return .skipped
        }

        var cursor = index + 1
        let closing = cursor < bytes.count && bytes[cursor] == ascii("/")
        if closing { cursor += 1 }
        guard cursor < bytes.count, isASCIILetter(bytes[cursor]) else { return .literal }

        let nameStart = cursor
        while cursor < bytes.count, isNameByte(bytes[cursor]) { cursor += 1 }
        let name = Self.localName(String(decoding: bytes[nameStart..<cursor], as: UTF8.self))

        if closing {
            index = position(after: [ascii(">")], from: cursor)
            return .token(.end(name: name))
        }

        var attributes: [String: String] = [:]
        var selfClosing = false
        while cursor < bytes.count {
            let byte = bytes[cursor]
            if isWhitespace(byte) {
                cursor += 1
            } else if byte == ascii(">") {
                cursor += 1
                break
            } else if byte == ascii("/") {
                cursor += 1
                if cursor < bytes.count, bytes[cursor] == ascii(">") {
                    selfClosing = true
                    cursor += 1
                    break
                }
            } else {
                let attributeStart = cursor
                while cursor < bytes.count, !isWhitespace(bytes[cursor]),
                    bytes[cursor] != ascii("="), bytes[cursor] != ascii(">"), bytes[cursor] != ascii("/")
                {
                    cursor += 1
                }
                let attributeName = String(decoding: bytes[attributeStart..<cursor], as: UTF8.self).lowercased()
                while cursor < bytes.count, isWhitespace(bytes[cursor]) { cursor += 1 }

                var value = ""
                if cursor < bytes.count, bytes[cursor] == ascii("=") {
                    cursor += 1
                    while cursor < bytes.count, isWhitespace(bytes[cursor]) { cursor += 1 }
                    if cursor < bytes.count, bytes[cursor] == ascii("\"") || bytes[cursor] == ascii("'") {
                        let quote = bytes[cursor]
                        let valueStart = cursor + 1
                        cursor = valueStart
                        while cursor < bytes.count, bytes[cursor] != quote { cursor += 1 }
                        value = Self.decodeEntities(bytes[valueStart..<cursor])
                        cursor = min(cursor + 1, bytes.count)
                    } else {
                        let valueStart = cursor
                        while cursor < bytes.count, !isWhitespace(bytes[cursor]), bytes[cursor] != ascii(">") { cursor += 1 }
                        value = Self.decodeEntities(bytes[valueStart..<cursor])
                    }
                }
                if !attributeName.isEmpty, attributes[attributeName] == nil {
                    attributes[attributeName] = value
                }
            }
        }

        index = cursor
        if !selfClosing, Self.rawTextElements.contains(name) {
            rawTextElement = name
        }
        return .token(.start(name: name, attributes: attributes, selfClosing: selfClosing))
    }

    private func rawTextEnd(for element: String, from start: Int) -> Int {
        let needle = Array("</\(element)".utf8)
        var cursor = start
        while cursor + needle.count <= bytes.count {
            if bytes[cursor] == ascii("<"), matchesCaseInsensitive(needle, at: cursor) {
                return cursor
            }
            cursor += 1
        }
        return bytes.count
    }

    private func hasPrefix(_ prefix: String) -> Bool {
        let needle = Array(prefix.utf8)
        return index + needle.count <= bytes.count && matchesCaseInsensitive(needle, at: index)
    }

    private func matchesCaseInsensitive(_ needle: [UInt8], at offset: Int) -> Bool {
        for (position, expected) in needle.enumerated() where lowercasedASCII(bytes[offset + position]) != lowercasedASCII(expected) {
            return false
        }
        return true
    }

    private func position(of needle: [UInt8], from start: Int) -> Int? {
        guard needle.count <= bytes.count else { return nil }
        var cursor = start
        while cursor + needle.count <= bytes.count {
            if bytes[cursor] == needle[0], Array(bytes[cursor..<cursor + needle.count]) == needle {
                return cursor
            }
            cursor += 1
        }
        return nil
    }

    private func position(after needle: [UInt8], from start: Int) -> Int {
        guard let found = position(of: needle, from: start) else { return bytes.count }
        return found + needle.count
    }

    private func ascii(_ character: Unicode.Scalar) -> UInt8 { UInt8(character.value) }
    private func isASCIILetter(_ byte: UInt8) -> Bool { (65...90).contains(byte) || (97...122).contains(byte) }
    private func lowercasedASCII(_ byte: UInt8) -> UInt8 { (65...90).contains(byte) ? byte + 32 : byte }
    private func isWhitespace(_ byte: UInt8) -> Bool { byte == 0x20 || byte == 0x09 || byte == 0x0A || byte == 0x0D || byte == 0x0C }

    private func isNameByte(_ byte: UInt8) -> Bool {
        isASCIILetter(byte) || (48...57).contains(byte) || byte == ascii("-") || byte == ascii("_")
            || byte == ascii(":") || byte == ascii(".") || byte >= 0x80
    }

    static func localName(_ qualifiedName: String) -> String {
        let lowered = qualifiedName.lowercased()
        guard let colon = lowered.lastIndex(of: ":") else { return lowered }
        return String(lowered[lowered.index(after: colon)...])
    }

    static func utf8Bytes(from data: Data) -> [UInt8] {
        if data.starts(with: [0xEF, 0xBB, 0xBF]) {
            return Array(data.dropFirst(3))
        }
        if data.starts(with: [0xFF, 0xFE]) || data.starts(with: [0xFE, 0xFF]) {
            return Array((String(data: data, encoding: .utf16) ?? "").utf8)
        }
        if declaresSingleByteEncoding(data) || String(data: data, encoding: .utf8) == nil {
            return Array((String(data: data, encoding: .windowsCP1252) ?? String(decoding: data, as: UTF8.self)).utf8)
        }
        return Array(data)
    }

    private static func declaresSingleByteEncoding(_ data: Data) -> Bool {
        let head = String(decoding: data.prefix(1024), as: UTF8.self).lowercased()
        return ["iso-8859-1", "latin1", "latin-1", "windows-1252", "cp1252"].contains { head.contains("\"\($0)\"") || head.contains("'\($0)'") || head.contains("charset=\($0)") }
    }

    static func decodeEntities(_ slice: ArraySlice<UInt8>) -> String {
        guard slice.contains(0x26) else { return String(decoding: slice, as: UTF8.self) }

        var output = String.UnicodeScalarView()
        var pending: [UInt8] = []
        func flushPending() {
            output.append(contentsOf: String(decoding: pending, as: UTF8.self).unicodeScalars)
            pending.removeAll(keepingCapacity: true)
        }

        var cursor = slice.startIndex
        while cursor < slice.endIndex {
            let byte = slice[cursor]
            guard byte == 0x26,
                let semicolon = slice[cursor..<min(cursor + 34, slice.endIndex)].firstIndex(of: 0x3B),
                let scalars = entityScalars(String(decoding: slice[(cursor + 1)..<semicolon], as: UTF8.self))
            else {
                pending.append(byte)
                cursor += 1
                continue
            }
            flushPending()
            output.append(contentsOf: scalars)
            cursor = semicolon + 1
        }
        flushPending()
        return String(output)
    }

    private static func entityScalars(_ name: String) -> [Unicode.Scalar]? {
        if name.hasPrefix("#") {
            let digits = name.dropFirst()
            let value: UInt32? =
                digits.first == "x" || digits.first == "X"
                ? UInt32(digits.dropFirst(), radix: 16)
                : UInt32(digits, radix: 10)
            guard let value else { return nil }
            return [Unicode.Scalar(value) ?? "\u{FFFD}"]
        }
        return namedEntities[name].map { [$0] }
    }

    private static let namedEntities: [String: Unicode.Scalar] = {
        var table: [String: Unicode.Scalar] = [
            "amp": "&", "lt": "<", "gt": ">", "quot": "\"", "apos": "'",
            "OElig": "\u{152}", "oelig": "\u{153}", "Scaron": "\u{160}", "scaron": "\u{161}", "Yuml": "\u{178}",
            "fnof": "\u{192}", "circ": "\u{2C6}", "tilde": "\u{2DC}",
            "ensp": "\u{2002}", "emsp": "\u{2003}", "thinsp": "\u{2009}", "zwnj": "\u{200C}", "zwj": "\u{200D}",
            "lrm": "\u{200E}", "rlm": "\u{200F}", "ndash": "\u{2013}", "mdash": "\u{2014}",
            "lsquo": "\u{2018}", "rsquo": "\u{2019}", "sbquo": "\u{201A}", "ldquo": "\u{201C}", "rdquo": "\u{201D}",
            "bdquo": "\u{201E}", "dagger": "\u{2020}", "Dagger": "\u{2021}", "bull": "\u{2022}", "hellip": "\u{2026}",
            "permil": "\u{2030}", "prime": "\u{2032}", "Prime": "\u{2033}", "lsaquo": "\u{2039}", "rsaquo": "\u{203A}",
            "euro": "\u{20AC}", "trade": "\u{2122}",
        ]
        // HTML Latin-1 entity names in code-point order from U+00A0.
        let latin1 = """
            nbsp iexcl cent pound curren yen brvbar sect uml copy ordf laquo not shy reg macr \
            deg plusmn sup2 sup3 acute micro para middot cedil sup1 ordm raquo frac14 frac12 frac34 iquest \
            Agrave Aacute Acirc Atilde Auml Aring AElig Ccedil Egrave Eacute Ecirc Euml Igrave Iacute Icirc Iuml \
            ETH Ntilde Ograve Oacute Ocirc Otilde Ouml times Oslash Ugrave Uacute Ucirc Uuml Yacute THORN szlig \
            agrave aacute acirc atilde auml aring aelig ccedil egrave eacute ecirc euml igrave iacute icirc iuml \
            eth ntilde ograve oacute ocirc otilde ouml divide oslash ugrave uacute ucirc uuml yacute thorn yuml
            """
        for (offset, name) in latin1.split(separator: " ").enumerated() {
            table[String(name)] = Unicode.Scalar(UInt32(0xA0 + offset))
        }
        return table
    }()
}

nonisolated struct BookAnalysisDocumentText {
    nonisolated struct Block: Equatable {
        let text: String
        let isHeading: Bool
    }

    private static let skippedElements: Set<String> = [
        "head", "script", "style", "nav", "svg", "math", "rt", "rp", "template", "noscript", "iframe", "object",
    ]
    private static let skippedStructuralTypes: Set<String> = [
        "toc", "landmarks", "page-list", "pagebreak", "loi", "lot", "doc-toc", "doc-pagelist", "doc-pagebreak",
    ]
    private static let blockElements: Set<String> = [
        "address", "article", "aside", "blockquote", "body", "caption", "dd", "details", "dialog", "div", "dl", "dt",
        "fieldset", "figcaption", "figure", "footer", "form", "header", "hr", "html", "li", "main", "ol", "p", "pre",
        "section", "summary", "table", "tbody", "td", "tfoot", "th", "thead", "tr", "ul",
    ]
    private static let headingElements: Set<String> = ["h1", "h2", "h3", "h4", "h5", "h6"]
    private static let voidElements: Set<String> = [
        "area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr",
    ]

    let blocks: [Block]
    let heading: String?
    let title: String?

    init(data: Data) {
        var blocks: [Block] = []
        var heading: String?
        var title: String?
        var lexer = BookAnalysisMarkupLexer(data: data)
        var stack: [(name: String, skips: Bool)] = []
        var skipDepth = 0
        var headingDepth = 0
        var current = ""
        var titleBuffer: String?

        func flush() {
            let text = Self.normalized(current)
            current = ""
            guard !text.isEmpty else { return }
            let isHeading = headingDepth > 0
            if isHeading, heading == nil { heading = text }
            blocks.append(Block(text: text, isHeading: isHeading))
        }

        while let token = lexer.next() {
            switch token {
            case .start(let name, let attributes, let selfClosing):
                if selfClosing || Self.voidElements.contains(name) {
                    if skipDepth == 0 {
                        if name == "hr" { flush() } else if name == "br" { current += " " }
                    }
                    continue
                }
                let skips = Self.skippedElements.contains(name) || Self.isHidden(attributes)
                if skipDepth == 0, Self.blockElements.contains(name) || Self.headingElements.contains(name) {
                    flush()
                }
                stack.append((name, skips))
                if skips { skipDepth += 1 }
                if skipDepth == 0, Self.headingElements.contains(name) { headingDepth += 1 }
                if name == "title", title == nil, stack.contains(where: { $0.name == "head" }) { titleBuffer = "" }

            case .end(let name):
                guard let openIndex = stack.lastIndex(where: { $0.name == name }) else { continue }
                if skipDepth == 0, Self.blockElements.contains(name) || Self.headingElements.contains(name) {
                    flush()
                }
                for element in stack[openIndex...].reversed() {
                    if element.skips {
                        skipDepth -= 1
                    } else if skipDepth == 0, Self.headingElements.contains(element.name) {
                        headingDepth -= 1
                    }
                    if element.name == "title", let buffer = titleBuffer {
                        let text = Self.normalized(buffer)
                        title = text.isEmpty ? nil : text
                        titleBuffer = nil
                    }
                }
                stack.removeSubrange(openIndex...)

            case .text(let text):
                if titleBuffer != nil { titleBuffer? += text }
                if skipDepth == 0 { current += text }
            }
        }
        flush()
        self.blocks = blocks
        self.heading = heading
        self.title = title
    }

    private static func isHidden(_ attributes: [String: String]) -> Bool {
        if attributes["hidden"] != nil || attributes["aria-hidden"]?.lowercased() == "true" {
            return true
        }
        if let style = attributes["style"]?.lowercased().filter({ !$0.isWhitespace }), style.contains("display:none") {
            return true
        }
        let types = [attributes["epub:type"], attributes["role"]]
            .compactMap { $0?.lowercased() }
            .flatMap { $0.split(whereSeparator: \.isWhitespace).map(String.init) }
        return types.contains(where: skippedStructuralTypes.contains)
    }

    static func normalized(_ text: String) -> String {
        var output = String.UnicodeScalarView()
        var pendingSpace = false
        for scalar in text.unicodeScalars {
            switch scalar.value {
            case 0xAD, 0x200B, 0x2060, 0xFEFF:
                continue
            default:
                break
            }
            if scalar.properties.isWhitespace {
                pendingSpace = !output.isEmpty
                continue
            }
            if pendingSpace {
                output.append(" ")
                pendingSpace = false
            }
            output.append(scalar)
        }
        return String(output)
    }
}
