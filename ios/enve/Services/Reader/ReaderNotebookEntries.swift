#if !os(tvOS)
import Foundation

struct ReaderNotebookClip: Identifiable, Equatable {
    let clip: AudiobookClip
    let audiobookStableID: String
    let title: String
    let note: String?
    let chapterTitle: String?
    let position: Double?

    var id: String { clip.id }
}

struct ReaderNotebookEntry: Identifiable, Equatable {
    enum Content: Equatable {
        case bookmark(Bookmark)
        case annotation(ReaderAnnotation)
        case word(VocabEntry)
        case clip(ReaderNotebookClip)
        case voiceNote(ReaderVoiceNote)
    }

    let content: Content

    var id: String {
        switch content {
        case .bookmark(let bookmark): "bookmark-\(bookmark.id)"
        case .annotation(let annotation): "annotation-\(annotation.id)"
        case .word(let word): "word-\(word.id)"
        case .clip(let clip): "clip-\(clip.id)"
        case .voiceNote(let note): "voice-\(note.id.uuidString)"
        }
    }

    var position: Double {
        switch content {
        case .bookmark(let bookmark): bookmark.position
        case .annotation(let annotation): annotation.position
        case .word(let word): word.position
        case .clip(let clip): clip.position ?? 0
        case .voiceNote(let note): note.progress ?? 0
        }
    }

    var locator: String? {
        switch content {
        case .bookmark(let bookmark): bookmark.locator
        case .annotation(let annotation): annotation.locator
        case .word(let word): word.locator
        case .clip: nil
        case .voiceNote(let note): note.locatorJSON
        }
    }

    var chapterTitle: String? {
        let title: String? = switch content {
        case .bookmark(let bookmark): bookmark.chapterTitle
        case .annotation(let annotation): annotation.chapterTitle
        case .word(let word): word.chapterTitle
        case .clip(let clip): clip.chapterTitle
        case .voiceNote(let note): note.chapterTitle
        }
        return title?.isEmpty == false ? title : nil
    }

    var date: Date {
        switch content {
        case .bookmark(let bookmark): bookmark.timestamp
        case .annotation(let annotation): annotation.createdAt
        case .word(let word): word.lookedUpAt
        case .clip(let clip): clip.clip.createdAt
        case .voiceNote(let note): note.createdAt
        }
    }

    var meaning: ReaderInkMeaning? {
        guard case .annotation(let annotation) = content else { return nil }
        return ReaderInkMeaning(hex: annotation.colorHex)
    }

    var hasPrecisePosition: Bool {
        switch content {
        case .clip(let clip): clip.position != nil
        case .voiceNote(let note): note.progress != nil
        default: locator != nil || position > 0
        }
    }

    var isPersonalRecording: Bool {
        if case .voiceNote = content { return true }
        return false
    }

    var searchableText: [String?] {
        switch content {
        case .bookmark(let bookmark): [bookmark.title, bookmark.note, chapterTitle]
        case .annotation(let annotation): [annotation.text, annotation.note, chapterTitle, meaning?.title]
        case .word(let word): [word.word, word.sentence, word.definitionSnapshot, word.userNote, chapterTitle]
        case .clip(let clip): [clip.title, clip.note, clip.clip.transcript, chapterTitle]
        case .voiceNote(let note): [note.excerpt, chapterTitle]
        }
    }
}

enum ReaderNotebookKind: String, CaseIterable, Identifiable {
    case all, passages, bookmarks, words, clips, recordings

    var id: Self { self }

    var title: String {
        switch self {
        case .all: "Everything"
        case .passages: "Passages"
        case .bookmarks: "Bookmarked"
        case .words: "Words"
        case .clips: "Narrator clips"
        case .recordings: "My recordings"
        }
    }

    func includes(_ entry: ReaderNotebookEntry) -> Bool {
        switch (self, entry.content) {
        case (.all, _), (.passages, .annotation), (.bookmarks, .bookmark), (.words, .word), (.clips, .clip), (.recordings, .voiceNote): true
        default: false
        }
    }
}

struct ReaderNotebookReadingPosition: Equatable {
    var progress: Double?
    var chapterTitle: String?
    var chapterOrder: [String]
}

enum ReaderNotebook {
    static let aheadTolerance = 0.0005

    static func entries(
        bookmarks: [Bookmark],
        annotations: [ReaderAnnotation],
        words: [VocabEntry],
        clips: [ReaderNotebookClip] = [],
        voiceNotes: [ReaderVoiceNote] = []
    ) -> [ReaderNotebookEntry] {
        let all =
            bookmarks.filter { $0.mediaType == .ebook }.map { ReaderNotebookEntry(content: .bookmark($0)) }
            + annotations.map { ReaderNotebookEntry(content: .annotation($0)) }
            + words.map { ReaderNotebookEntry(content: .word($0)) }
            + clips.map { ReaderNotebookEntry(content: .clip($0)) }
            + voiceNotes.map { ReaderNotebookEntry(content: .voiceNote($0)) }
        return all.sorted { lhs, rhs in
            lhs.position == rhs.position ? lhs.date < rhs.date : lhs.position < rhs.position
        }
    }

    // Narration time maps onto the text only proportionally, so clips sort by their share of the audiobook.
    static func clips(
        _ clips: [AudiobookClip],
        audiobookStableID: String,
        audiobookDuration: TimeInterval?,
        bookmarks: [Bookmark]
    ) -> [ReaderNotebookClip] {
        let marks = Dictionary(bookmarks.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        return clips.map { clip in
            let mark = marks[clip.bookmarkId]
            let position = audiobookDuration.flatMap { $0 > 0 ? min(max(clip.startTime / $0, 0), 1) : nil }
            return ReaderNotebookClip(
                clip: clip,
                audiobookStableID: audiobookStableID,
                title: trimmed(mark?.title) ?? "Narrator clip",
                note: trimmed(mark?.note),
                chapterTitle: mark?.chapterTitle,
                position: position
            )
        }
    }

    static func caption(_ entry: ReaderNotebookEntry, location: (Double) -> String) -> String {
        var parts: [String] = []
        switch entry.content {
        case .annotation(let annotation): parts.append(entry.meaning?.title ?? annotation.style.label)
        case .bookmark: parts.append("Bookmark")
        case .word(let word): parts.append(word.isDue ? "Word · due for review" : "Word")
        case .clip(let clip):
            parts.append("Narrator clip")
            parts.append("\(PlaybackTime.clock(clip.clip.startTime))–\(PlaybackTime.clock(clip.clip.endTime))")
        case .voiceNote(let note):
            parts.append("Your recording")
            parts.append(PlaybackTime.clock(note.duration))
            if let time = note.narrationTime { parts.append("narration \(PlaybackTime.clock(time))") }
        }
        if entry.hasPrecisePosition { parts.append(location(entry.position)) }
        if let chapter = entry.chapterTitle { parts.append(chapter) }
        return parts.joined(separator: " · ")
    }

    static func recordingFileName(for note: ReaderVoiceNote) -> String {
        "Voice note \(note.id.uuidString.prefix(8)).m4a"
    }

    // Entries without a locator fall back to chapter order so unresolved synced notes still respect spoilers.
    static func isAhead(_ entry: ReaderNotebookEntry, of reading: ReaderNotebookReadingPosition) -> Bool {
        guard let progress = reading.progress else { return false }
        if entry.hasPrecisePosition {
            return entry.position > progress + aheadTolerance
        }
        guard let chapter = entry.chapterTitle,
            let current = reading.chapterTitle,
            let entryIndex = reading.chapterOrder.firstIndex(of: chapter),
            let currentIndex = reading.chapterOrder.firstIndex(of: current)
        else { return false }
        return entryIndex > currentIndex
    }

    static func chapterGroups(_ entries: [ReaderNotebookEntry]) -> [(chapter: String?, entries: [ReaderNotebookEntry])] {
        var groups: [(chapter: String?, entries: [ReaderNotebookEntry])] = []
        for entry in entries {
            if let last = groups.indices.last, groups[last].chapter == entry.chapterTitle {
                groups[last].entries.append(entry)
            } else {
                groups.append((entry.chapterTitle, [entry]))
            }
        }
        return groups
    }

    static func studyPacket(
        bookTitle: String,
        author: String?,
        bookStableID: String,
        entries: [ReaderNotebookEntry],
        trails: [ReaderNotebookTrails.Link] = [],
        includesRecordings: Bool = false,
        location: (Double) -> String
    ) -> String {
        var md = "# \(bookTitle)\n"
        if let author, !author.isEmpty { md += "*\(author)*\n" }
        md += "\n[Open in Enve](\(EnveBookLink.readerURL(bookID: bookStableID, locator: nil).absoluteString))\n\n"

        let exported = includesRecordings ? entries : entries.filter { !$0.isPersonalRecording }
        for group in chapterGroups(exported) {
            md += "## \(group.chapter ?? "Untitled section")\n\n"
            for entry in group.entries {
                md += packetBlock(entry, bookStableID: bookStableID, trails: trails, location: location)
            }
        }
        return md
    }

    private static func packetBlock(
        _ entry: ReaderNotebookEntry,
        bookStableID: String,
        trails: [ReaderNotebookTrails.Link],
        location: (Double) -> String
    ) -> String {
        let link = EnveBookLink.readerURL(
            bookID: bookStableID,
            locator: EpubLocationBridge.compactReturnLocator(from: entry.locator)
        ).absoluteString
        let reference = entry.hasPrecisePosition ? location(entry.position) : (entry.chapterTitle ?? "Open")
        var block = ""
        switch entry.content {
        case .annotation(let annotation):
            let meaning = entry.meaning?.title ?? annotation.style.label
            block += "**\(meaning)** · [\(reference)](\(link))\n\n"
            block += quoted(annotation.text)
            if let note = trimmed(annotation.note) { block += "\(note)\n\n" }
            let passage = ReaderNotebookTrails.Passage(bookStableID: bookStableID, annotationID: annotation.id)
            for trail in trails {
                guard let other = trail.other(than: passage) else { continue }
                block += "Linked to “\(other.excerpt)” in *\(other.bookTitle)* · [Open](\(EnveBookLink.readerURL(bookID: other.bookStableID, locator: other.locator).absoluteString))\n\n"
            }
        case .bookmark(let bookmark):
            block += "**Bookmark: \(bookmark.title)** · [\(reference)](\(link))\n\n"
            if let note = trimmed(bookmark.note) { block += "\(note)\n\n" }
        case .word(let word):
            block += "**Word: \(word.word)** · [\(reference)](\(link))\n\n"
            if let definition = trimmed(word.definitionSnapshot) { block += "\(definition)\n\n" }
            if !word.sentence.isEmpty { block += quoted(word.sentence) }
            if let note = trimmed(word.userNote) { block += "\(note)\n\n" }
        case .clip(let clip):
            let player = EnveBookLink.playerURL(bookID: clip.audiobookStableID, timestamp: clip.clip.startTime).absoluteString
            let range = "\(PlaybackTime.clock(clip.clip.startTime))–\(PlaybackTime.clock(clip.clip.endTime))"
            block += "**Narrator clip: \(clip.title)** · [\(range)](\(player))\n\n"
            if let transcript = trimmed(clip.clip.transcript) { block += quoted(transcript) }
            if let note = clip.note { block += "\(note)\n\n" }
        case .voiceNote(let note):
            block += "**My recording** · \(PlaybackTime.clock(note.duration)) · [\(reference)](\(link))\n\n"
            if let excerpt = trimmed(note.excerpt) { block += quoted(excerpt) }
            block += "Attached: \(recordingFileName(for: note))\n\n"
        }
        return block
    }

    private static func quoted(_ text: String) -> String {
        text.split(separator: "\n", omittingEmptySubsequences: false)
            .map { $0.isEmpty ? ">" : "> \($0)" }
            .joined(separator: "\n") + "\n\n"
    }

    private static func trimmed(_ text: String?) -> String? {
        guard let value = text?.trimmingCharacters(in: .whitespacesAndNewlines), !value.isEmpty else { return nil }
        return value
    }
}
#endif
