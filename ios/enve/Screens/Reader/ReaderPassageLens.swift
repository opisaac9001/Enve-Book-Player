#if os(iOS)
@preconcurrency import ReadiumShared
import SwiftUI

nonisolated final class ReaderPassageText: NSObject, XMLParserDelegate {
    private var body = false
    private var skip = 0
    private var text = ""

    static func extract(from data: Data) -> String? {
        guard data.count <= 2_000_000 else { return nil }
        let delegate = ReaderPassageText()
        let parser = XMLParser(data: data)
        parser.shouldResolveExternalEntities = false
        parser.delegate = delegate
        guard parser.parse(), !delegate.text.isEmpty else { return nil }
        let text = delegate.text.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        return text.isEmpty ? nil : text
    }

    static func passage(in text: String, progress: Double) -> String {
        let offset = min(max(0, text.count - 128), Int(Double(text.count) * min(1, max(0, progress))))
        let start = text.index(text.startIndex, offsetBy: offset)
        var window = text[start...].prefix(200)
        if offset > 0, let boundary = window.prefix(20).firstIndex(of: " ") {
            window = window[window.index(after: boundary)...]
        }
        return String(window)
    }

    func parser(_ parser: XMLParser, didStartElement name: String, namespaceURI: String?,
                qualifiedName: String?, attributes: [String: String]) {
        if skip > 0 || ["style", "script", "svg", "nav", "noscript"].contains(name)
            || attributes["hidden"] != nil || attributes["aria-hidden"] == "true" {
            skip += 1
        } else if name == "body" {
            body = true
        } else if body, ["br", "p", "h1", "h2", "h3", "li", "div", "section"].contains(name) {
            text.append(" ")
        }
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        if body && skip == 0 {
            if text.utf8.count > 2_000_000 { parser.abortParsing(); return }
            text.append(string)
        }
    }

    func parser(_ parser: XMLParser, didEndElement name: String, namespaceURI: String?, qualifiedName: String?) {
        if skip > 0 { skip -= 1 }
        else if name == "body" { body = false }
    }
}

struct ReaderPassageLens: View {
    let model: ClassicReaderModel
    let fraction: Double?
    @State private var preview: (fraction: Double, text: String)?
    @State private var cached: (href: String, text: String)?

    var body: some View {
        ZStack {
            if let preview, preview.fraction == fraction {
                Text(preview.text)
                    .font(.system(.body, design: .serif))
                    .lineLimit(5)
                    .padding(16)
                    .frame(maxWidth: 292, alignment: .leading)
                    .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16))
                    .padding(.horizontal)
            }
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
        .task(id: fraction) {
            guard let fraction else { preview = nil; return }
            try? await Task.sleep(for: .milliseconds(165))
            guard !Task.isCancelled, let locator = model.progressLocatorAtOrBefore(progression: fraction) else { return }
            let href = locator.href.string
            if cached?.href != href {
                guard let data = await model.passageResource(href: href), !Task.isCancelled,
                      let text = await Task.detached(priority: .utility, operation: {
                          ReaderPassageText.extract(from: data)
                      }).value, !Task.isCancelled else { return }
                cached = (href, text)
            }
            guard let text = cached?.text else { return }
            let progress = locator.locations.progression ?? 0
            let passage = await Task.detached(priority: .utility) {
                ReaderPassageText.passage(in: text, progress: progress)
            }.value
            if !Task.isCancelled { preview = (fraction, passage) }
        }
    }
}
#endif
