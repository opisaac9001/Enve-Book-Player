#if !os(tvOS)
import Foundation

nonisolated enum StillReaderStory {
    private struct Backup: Decodable {
        let format: String
        let version: Int
        let library: [Story]
    }

    private struct Story: Decodable {
        let kind: String
        let title: String
        let author: String?
        let text: String
        let chapters: [Heading]?
    }

    private struct Heading: Decodable {
        let title: String
        let start: Int
    }

    enum ImportError: LocalizedError {
        case invalid
        var errorDescription: String? { "Choose a Still Reader v1 JSON backup containing one story." }
    }

    static func draft(from data: Data) throws -> TextBookDraft {
        guard data.count <= TextBookDraft.maxBytes, let backup = try? JSONDecoder().decode(Backup.self, from: data),
              backup.format == "still-reader-backup", backup.version == 1, backup.library.count == 1,
              let story = backup.library.first, story.kind == "story", !story.text.contains("\0")
        else { throw ImportError.invalid }
        var draft = try TextBookDraft(text: story.text, format: .plain, suggestedTitle: story.title)
        draft.title = story.title
        draft.author = story.author ?? ""
        guard let headings = story.chapters, !headings.isEmpty else { return draft }
        guard headings.count <= 5000 else { throw ImportError.invalid }
        let text = story.text as NSString
        var chapters: [TextBookChapterDraft] = []
        var previous = -1
        for (index, heading) in headings.enumerated() {
            let start = heading.start
            let end = index + 1 < headings.count ? headings[index + 1].start : text.length
            guard start > previous, start < end, end <= text.length,
                  !(0xdc00...0xdfff).contains(text.character(at: start)),
                  !heading.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, heading.title.utf16.count <= 250
            else { throw ImportError.invalid }
            if index == 0 && start > 0 {
                chapters.append(.init(title: story.title, body: text.substring(to: start)))
            }
            let body = text.substring(with: NSRange(location: start, length: end - start))
            chapters.append(.init(title: heading.title, body: body))
            previous = start
        }
        draft.chapters = chapters
        return draft
    }
}
#endif
