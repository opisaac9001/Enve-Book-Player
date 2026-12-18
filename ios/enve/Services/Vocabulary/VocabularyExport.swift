#if os(iOS)
import Foundation
import SwiftUI
import UniformTypeIdentifiers

struct VocabularyExport: FileDocument {
    static let readableContentTypes = [UTType.plainText]
    let data: Data

    init(entries: [VocabEntry], titles: [String: String]) {
        var output = "#separator:tab\n#html:true\n#columns:Front\tBack\n"
        let groups = Dictionary(grouping: entries) { card in
            let language = card.sourceLanguage?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""
            return card.word.lowercased() + (language.isEmpty ? "" : " [\(language)]")
        }
        for key in groups.keys.sorted() {
            guard let cards = groups[key], let first = cards.first else { continue }
            let answers = cards.map { card in
                let source = [titles[card.bookStableId], card.chapterTitle].compactMap { $0 }.joined(separator: " · ")
                return [card.definitionSnapshot, card.sentence, card.userNote, source]
                    .compactMap { $0 }.filter { !$0.isEmpty }.map(Self.escape).joined(separator: "<br>")
            }
            let language = first.sourceLanguage?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""
            let front = first.word + (language.isEmpty ? "" : " [\(language)]")
            output += Self.escape(front) + "\t" + answers.joined(separator: "<hr>") + "\n"
        }
        data = Data(output.utf8)
    }

    private static func escape(_ text: String) -> String {
        text.replacingOccurrences(of: "&", with: "&amp;")
            .replacingOccurrences(of: "<", with: "&lt;")
            .replacingOccurrences(of: ">", with: "&gt;")
            .replacingOccurrences(of: "\"", with: "&quot;")
            .replacingOccurrences(of: "#", with: "&#35;")
            .replacingOccurrences(of: "\t", with: " ")
            .components(separatedBy: .newlines).joined(separator: "<br>")
    }

    init(configuration: ReadConfiguration) throws {
        guard let contents = configuration.file.regularFileContents else { throw CocoaError(.fileReadCorruptFile) }
        data = contents
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: data)
    }
}
#endif
