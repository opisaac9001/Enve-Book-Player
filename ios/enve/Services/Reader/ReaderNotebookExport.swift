#if !os(tvOS)
import Foundation

nonisolated enum ReaderNotebookExport {
    struct Recording: Equatable, Sendable {
        let name: String
        let source: URL
    }

    static func write(packet: String, bookTitle: String, recordings: [Recording], into directory: URL) throws -> [URL] {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let markdown = directory.appending(path: fileName(for: bookTitle))
        try Data(packet.utf8).write(to: markdown, options: .atomic)
        var urls = [markdown]
        for recording in recordings where FileManager.default.fileExists(atPath: recording.source.path) {
            let target = directory.appending(path: recording.name)
            try FileManager.default.copyItem(at: recording.source, to: target)
            urls.append(target)
        }
        return urls
    }

    static func fileName(for bookTitle: String) -> String {
        let cleaned = bookTitle
            .components(separatedBy: CharacterSet(charactersIn: "/\\:?%*|\"<>").union(.newlines))
            .joined(separator: " ")
            .trimmingCharacters(in: .whitespaces)
        return (cleaned.isEmpty ? "Study packet" : "\(cleaned.prefix(80)) study packet") + ".md"
    }
}
#endif
