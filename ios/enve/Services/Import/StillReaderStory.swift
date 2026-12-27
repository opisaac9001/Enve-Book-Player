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
        let annotations: [StoryVisualRange.Entry]?
    }

    private struct Heading: Decodable {
        let title: String
        let start: Int
    }

    enum ImportError: LocalizedError {
        case invalid
        var errorDescription: String? { "Choose a Still Reader story or a v1 backup containing one story." }
    }

    static func draft(from data: Data) throws -> TextBookDraft {
        guard data.count <= TextBookDraft.maxBytes else { throw ImportError.invalid }
        let decoder = JSONDecoder()
        let story: Story
        if let backup = try? decoder.decode(Backup.self, from: data) {
            guard backup.format == "still-reader-backup", backup.version == 1, backup.library.count == 1,
                  let first = backup.library.first else { throw ImportError.invalid }
            story = first
        } else if let single = try? decoder.decode(Story.self, from: data) {
            story = single
        } else { throw ImportError.invalid }
        guard story.kind == "story", !story.text.contains("\0"),
              !story.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              !story.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { throw ImportError.invalid }
        let visuals = story.annotations?.compactMap(\.range)
        var headings = story.chapters ?? []
        if headings.isEmpty && visuals?.isEmpty != false {
            var draft = try TextBookDraft(text: story.text, format: .plain, suggestedTitle: story.title)
            draft.title = story.title
            draft.author = story.author ?? ""
            return draft
        }
        if headings.first?.start != 0 { headings.insert(Heading(title: story.title, start: 0), at: 0) }
        guard headings.count <= 5000 else { throw ImportError.invalid }
        let text = story.text as NSString
        let ranges = StoryVisualRange.chapters(visuals, text: text, starts: headings.map(\.start))
        let rich = ranges.contains { !$0.isEmpty }
        let chapters = try headings.enumerated().map { index, heading -> TextBookChapterDraft in
            let start = heading.start
            let end = index + 1 < headings.count ? headings[index + 1].start : text.length
            guard start >= 0, start < end, end <= text.length,
                  !(0xdc00...0xdfff).contains(text.character(at: start)),
                  !heading.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, heading.title.utf16.count <= 250
            else { throw ImportError.invalid }
            let body = text.substring(with: NSRange(location: start, length: end - start))
            return .init(title: heading.title, body: rich ? StoryVisualRange.xhtml(body, annotations: ranges[index]) : body)
        }
        return try TextBookDraft(title: story.title, author: story.author ?? "", format: rich ? .html : .plain, chapters: chapters)
    }
}
#endif
