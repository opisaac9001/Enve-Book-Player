#if os(iOS)
import Foundation
import NaturalLanguage

struct BilingualPage: Equatable, Identifiable {
    let id: String
    let sentences: [String]

    init(text: String, id: String = UUID().uuidString) {
        self.id = id
        let tokenizer = NLTokenizer(unit: .sentence)
        var result: [String] = []
        for line in text.split(whereSeparator: \.isNewline) {
            let paragraph = line.split(whereSeparator: \.isWhitespace).joined(separator: " ")
            guard !paragraph.isEmpty else { continue }
            tokenizer.string = paragraph
            tokenizer.enumerateTokens(in: paragraph.startIndex..<paragraph.endIndex) { range, _ in
                var remaining = paragraph[range].trimmingCharacters(in: .whitespaces)[...]
                while remaining.count > 1000 {
                    let prefix = remaining.prefix(1000)
                    let end = prefix.lastIndex(of: " ") ?? prefix.endIndex
                    result.append(String(remaining[..<end]))
                    remaining = remaining[end...].drop(while: \.isWhitespace)
                }
                if !remaining.isEmpty { result.append(String(remaining)) }
                return true
            }
        }
        sentences = result
    }
}

extension ClassicReaderModel {
    func bilingualPage(turn forward: Bool? = nil) async -> BilingualPage? {
        guard let adapter = activeReaderEngineAdapter else { return nil }
        let origin = adapter.currentLocatorJSON
        let initial = await adapter.currentPageText()
        guard let forward else { return initial.map { BilingualPage(text: $0) } }
        guard !Task.isCancelled else { return nil }
        if forward { await pageForward() } else { await pageBackward() }

        var last: String?
        for attempt in 0..<28 {
            try? await Task.sleep(for: .milliseconds(90))
            guard !Task.isCancelled, adapter === activeReaderEngineAdapter else { return nil }
            guard let text = await adapter.currentPageText() else {
                last = nil
                continue
            }
            // Readium can report an empty viewport for several frames during a turn.
            let newText = text != initial && text.contains { !$0.isWhitespace }
            let moved = attempt >= 6 && adapter.currentLocatorJSON != origin
            if text == last, newText || moved {
                return BilingualPage(text: text)
            }
            last = text
        }
        return nil
    }
}
#endif
