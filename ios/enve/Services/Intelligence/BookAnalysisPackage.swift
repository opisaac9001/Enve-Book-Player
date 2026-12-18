import Foundation

nonisolated struct BookAnalysisPackage: Equatable {
    static let containerPath = "META-INF/container.xml"
    static let encryptionPath = "META-INF/encryption.xml"

    private typealias TitleEntry = (path: String, title: String)

    private static let contentMediaTypes: Set<String> = ["application/xhtml+xml", "text/html"]
    private static let contentExtensions: Set<String> = ["xhtml", "html", "htm"]
    private static let fontObfuscationAlgorithms: Set<String> = [
        "http://www.idpf.org/2008/embedding",
        "http://ns.adobe.com/pdf/enc#RC",
    ]

    let spine: [String]
    let language: String?
    let navPath: String?
    let ncxPath: String?

    init(opfData: Data, opfPath: String) {
        var items: [String: (path: String, mediaType: String, properties: Set<String>)] = [:]
        var itemrefs: [(idref: String, linear: Bool)] = []
        var tocID: String?
        var language: String?
        var inMetadata = false
        var languageBuffer: String?

        var lexer = BookAnalysisMarkupLexer(data: opfData)
        while let token = lexer.next() {
            switch token {
            case .start(let name, let attributes, let selfClosing):
                switch name {
                case "metadata":
                    inMetadata = !selfClosing
                case "language" where inMetadata && language == nil && !selfClosing:
                    languageBuffer = ""
                case "item":
                    guard let id = attributes["id"], let href = attributes["href"],
                        let path = Self.resolve(href: href, relativeTo: opfPath)
                    else { continue }
                    items[id] = (
                        path,
                        attributes["media-type"]?.lowercased() ?? "",
                        Set((attributes["properties"] ?? "").split(whereSeparator: \.isWhitespace).map(String.init))
                    )
                case "spine":
                    tocID = attributes["toc"]
                case "itemref":
                    if let idref = attributes["idref"] {
                        itemrefs.append((idref, attributes["linear"]?.lowercased() != "no"))
                    }
                default:
                    break
                }
            case .end(let name):
                if name == "metadata" {
                    inMetadata = false
                } else if name == "language", let buffer = languageBuffer {
                    let trimmed = buffer.trimmingCharacters(in: .whitespacesAndNewlines)
                    language = trimmed.isEmpty ? nil : trimmed
                    languageBuffer = nil
                }
            case .text(let text):
                if languageBuffer != nil { languageBuffer? += text }
            }
        }

        let nav = items.values.first { $0.properties.contains("nav") }
        navPath = nav?.path
        ncxPath =
            tocID.flatMap { items[$0]?.path }
            ?? items.values.first { $0.mediaType == "application/x-dtbncx+xml" }?.path
        self.language = language

        var seen = Set<String>()
        spine = itemrefs.compactMap { itemref in
            guard itemref.linear, let item = items[itemref.idref], !item.properties.contains("nav") else { return nil }
            let isContent =
                Self.contentMediaTypes.contains(item.mediaType)
                || (item.mediaType.isEmpty && Self.contentExtensions.contains((item.path as NSString).pathExtension.lowercased()))
            guard isContent, seen.insert(item.path).inserted else { return nil }
            return item.path
        }
    }

    static func rootfilePath(containerData: Data) -> String? {
        var lexer = BookAnalysisMarkupLexer(data: containerData)
        var fallback: String?
        while let token = lexer.next() {
            guard case .start("rootfile", let attributes, _) = token, let fullPath = attributes["full-path"],
                let path = resolve(href: fullPath, relativeTo: "")
            else { continue }
            if attributes["media-type"]?.lowercased() == "application/oebps-package+xml" { return path }
            if fallback == nil { fallback = path }
        }
        return fallback
    }

    static func navigationTitles(navData: Data, navPath: String) -> [String: String] {
        var lexer = BookAnalysisMarkupLexer(data: navData)
        var tocEntries: [TitleEntry] = []
        var fallbackEntries: [TitleEntry] = []
        var navEntries: [TitleEntry]?
        var navIsTOC = false
        var anchor: (href: String, text: String)?

        while let token = lexer.next() {
            switch token {
            case .start("nav", let attributes, false):
                let types = ((attributes["epub:type"] ?? "") + " " + (attributes["role"] ?? "")).lowercased()
                navIsTOC = types.split(whereSeparator: \.isWhitespace).contains { $0 == "toc" || $0 == "doc-toc" }
                navEntries = []
            case .start("a", let attributes, false) where navEntries != nil:
                anchor = attributes["href"].map { (href: $0, text: "") }
            case .text(let text) where anchor != nil:
                anchor?.text += text
            case .end("a"):
                if let current = anchor, let path = resolve(href: current.href, relativeTo: navPath) {
                    navEntries?.append((path: path, title: BookAnalysisDocumentText.normalized(current.text)))
                }
                anchor = nil
            case .end("nav"):
                if let entries = navEntries {
                    if navIsTOC, tocEntries.isEmpty {
                        tocEntries = entries
                    } else if fallbackEntries.isEmpty {
                        fallbackEntries = entries
                    }
                }
                navEntries = nil
            default:
                break
            }
        }
        return titleMap(tocEntries.isEmpty ? fallbackEntries : tocEntries)
    }

    static func ncxTitles(ncxData: Data, ncxPath: String) -> [String: String] {
        var lexer = BookAnalysisMarkupLexer(data: ncxData)
        var entries: [TitleEntry] = []
        var inNavMap = false
        var label: String?
        var pendingLabel: String?

        while let token = lexer.next() {
            switch token {
            case .start("navmap", _, false):
                inNavMap = true
            case .end("navmap"):
                inNavMap = false
            case .start("navlabel", _, false) where inNavMap:
                label = ""
            case .text(let text) where label != nil:
                label? += text
            case .end("navlabel"):
                pendingLabel = label.map(BookAnalysisDocumentText.normalized)
                label = nil
            case .start("content", let attributes, _) where inNavMap:
                if let title = pendingLabel, let src = attributes["src"], let path = resolve(href: src, relativeTo: ncxPath) {
                    entries.append((path: path, title: title))
                }
                pendingLabel = nil
            default:
                break
            }
        }
        return titleMap(entries)
    }

    static func encryptedPaths(encryptionData: Data) -> Set<String> {
        var lexer = BookAnalysisMarkupLexer(data: encryptionData)
        var paths = Set<String>()
        var algorithm: String?
        var uri: String?

        while let token = lexer.next() {
            switch token {
            case .start("encrypteddata", _, _):
                algorithm = nil
                uri = nil
            case .start("encryptionmethod", let attributes, _):
                algorithm = attributes["algorithm"]
            case .start("cipherreference", let attributes, _):
                uri = attributes["uri"]
            case .end("encrypteddata"):
                if let uri, !fontObfuscationAlgorithms.contains(algorithm ?? ""),
                    let path = resolve(href: uri, relativeTo: "")
                {
                    paths.insert(path)
                }
            default:
                break
            }
        }
        return paths
    }

    static func resolve(href: String, relativeTo documentPath: String) -> String? {
        var reference = href.trimmingCharacters(in: .whitespacesAndNewlines)
        if let cut = reference.firstIndex(where: { $0 == "#" || $0 == "?" }) {
            reference = String(reference[..<cut])
        }
        guard !reference.isEmpty else { return nil }
        if let colon = reference.firstIndex(of: ":"), !reference[..<colon].contains("/") {
            return nil
        }
        reference = reference.removingPercentEncoding ?? reference

        var components: [Substring] = []
        if !reference.hasPrefix("/") {
            components = Array(documentPath.split(separator: "/").dropLast())
        }
        for component in reference.split(separator: "/") {
            switch component {
            case ".":
                continue
            case "..":
                if !components.isEmpty { components.removeLast() }
            default:
                components.append(component)
            }
        }
        guard !components.isEmpty else { return nil }
        return components.joined(separator: "/")
    }

    private static func titleMap(_ entries: [TitleEntry]) -> [String: String] {
        var titles: [String: String] = [:]
        for entry in entries where !entry.title.isEmpty && titles[entry.path] == nil {
            titles[entry.path] = entry.title
        }
        return titles
    }
}
