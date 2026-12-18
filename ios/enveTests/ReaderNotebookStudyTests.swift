import Foundation
import Testing

@testable import enve

@MainActor
@Suite(.timeLimit(.minutes(1)))
struct ReaderNotebookStudyTests {
    private func isolatedDefaults() -> UserDefaults {
        let suite = "ReaderNotebookStudyTests.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suite)!
        defaults.removePersistentDomain(forName: suite)
        return defaults
    }

    private func voiceNote(progress: Double?, chapter: String? = "One") -> ReaderVoiceNote {
        ReaderVoiceNote(
            id: UUID(),
            createdAt: Date(timeIntervalSince1970: 100),
            duration: 9,
            locatorJSON: #"{"href":"c.xhtml"}"#,
            excerpt: "A spoken thought",
            chapterTitle: chapter,
            narrationTime: 61,
            narrationBookID: "audio",
            progress: progress
        )
    }

    @Test func clipsUseBookmarkDetailsAndProportionalPosition() {
        let clip = AudiobookClip(id: "m", bookId: "audio", bookmarkId: "m", startTime: 300, endTime: 330, transcript: "Call me")
        let mark = Bookmark(id: "m", bookId: "audio", position: 300, title: "Opening", note: "  Lovely  ", chapterTitle: "One")
        let mapped = ReaderNotebook.clips([clip], audiobookStableID: "audio", audiobookDuration: 1200, bookmarks: [mark])

        #expect(mapped.first?.position == 0.25)
        #expect(mapped.first?.title == "Opening")
        #expect(mapped.first?.note == "Lovely")
        #expect(ReaderNotebook.clips([clip], audiobookStableID: "audio", audiobookDuration: nil, bookmarks: []).first?.title == "Narrator clip")
        #expect(ReaderNotebook.clips([clip], audiobookStableID: "audio", audiobookDuration: 0, bookmarks: []).first?.position == nil)
    }

    @Test func recordingsAndClipsJoinReadingOrderAndStayDistinct() {
        let clip = ReaderNotebook.clips(
            [AudiobookClip(id: "c", bookId: "audio", bookmarkId: "c", startTime: 600, endTime: 610)],
            audiobookStableID: "audio",
            audiobookDuration: 1000,
            bookmarks: []
        )
        let note = voiceNote(progress: 0.3)
        let entries = ReaderNotebook.entries(bookmarks: [], annotations: [], words: [], clips: clip, voiceNotes: [note])

        #expect(entries.map(\.id) == ["voice-\(note.id.uuidString)", "clip-c"])
        #expect(ReaderNotebookKind.recordings.includes(entries[0]))
        #expect(!ReaderNotebookKind.clips.includes(entries[0]))
        #expect(ReaderNotebookKind.clips.includes(entries[1]))
        #expect(entries[0].isPersonalRecording)
        #expect(!entries[1].isPersonalRecording)
    }

    @Test func recordingsWithoutPositionFallBackToChapters() {
        let reading = ReaderNotebookReadingPosition(progress: 0.2, chapterTitle: "One", chapterOrder: ["One", "Two"])
        #expect(ReaderNotebook.isAhead(ReaderNotebookEntry(content: .voiceNote(voiceNote(progress: nil, chapter: "Two"))), of: reading))
        #expect(!ReaderNotebook.isAhead(ReaderNotebookEntry(content: .voiceNote(voiceNote(progress: nil, chapter: "One"))), of: reading))
        #expect(ReaderNotebook.isAhead(ReaderNotebookEntry(content: .voiceNote(voiceNote(progress: 0.5))), of: reading))
    }

    @Test func packetIncludesRecordingsOnlyWhenRequested() {
        let note = voiceNote(progress: 0.1)
        let clip = ReaderNotebook.clips(
            [AudiobookClip(id: "c", bookId: "audio", bookmarkId: "c", startTime: 65, endTime: 70, transcript: "Heard")],
            audiobookStableID: "audio",
            audiobookDuration: 1000,
            bookmarks: []
        )
        let entries = ReaderNotebook.entries(bookmarks: [], annotations: [], words: [], clips: clip, voiceNotes: [note])
        let plain = ReaderNotebook.studyPacket(bookTitle: "T", author: nil, bookStableID: "book", entries: entries, location: { _ in "p" })
        let full = ReaderNotebook.studyPacket(
            bookTitle: "T", author: nil, bookStableID: "book", entries: entries, includesRecordings: true, location: { _ in "p" }
        )

        #expect(!plain.contains("My recording"))
        #expect(plain.contains("**Narrator clip: Narrator clip**"))
        #expect(plain.contains("enve-book://player?bookID=audio&timestamp=65"))
        #expect(plain.contains("> Heard"))
        #expect(full.contains("My recording"))
        #expect(full.contains("Attached: \(ReaderNotebook.recordingFileName(for: note))"))
    }

    @Test func revealsPersistPerBookAndPrunePassedEntries() {
        let defaults = isolatedDefaults()
        let book = ReaderNotebookSpoilers(defaults: defaults, bookStableID: "book")
        let other = ReaderNotebookSpoilers(defaults: defaults, bookStableID: "other")

        book.reveal(["a", "b"])
        other.reveal(["z"])
        #expect(ReaderNotebookSpoilers(defaults: defaults, bookStableID: "book").revealed == ["a", "b"])

        book.prune(keeping: ["b", "c"])
        #expect(book.revealed == ["b"])
        book.conceal("b")
        #expect(book.revealed.isEmpty)
        #expect(other.revealed == ["z"])
        other.concealAll()
        #expect(defaults.dictionary(forKey: "reader.notebook.revealedAhead") == nil)
    }

    @Test func trailReturnsStackAcrossBooksPerProfile() {
        let defaults = isolatedDefaults()
        let trails = ReaderNotebookTrails(defaults: defaults)
        let first = ReaderNotebookTrails.Return(bookStableID: "a", bookTitle: "A", label: "One", locator: "{}")
        let second = ReaderNotebookTrails.Return(bookStableID: "b", bookTitle: "B", label: "Two", locator: nil)
        trails.pin(.init(bookStableID: "a", annotationID: "x"))

        trails.pushReturn(first)
        trails.pushReturn(first)
        trails.pushReturn(second)
        #expect(ReaderNotebookTrails(defaults: defaults).returns == [first, second])
        #expect(ReaderNotebookTrails(defaults: isolatedDefaults()).returns.isEmpty)

        #expect(trails.popReturn() == second)
        #expect(trails.popReturn() == first)
        #expect(trails.popReturn() == nil)
        #expect(trails.pinned?.annotationID == "x")

        for index in 0..<(ReaderNotebookTrails.returnLimit + 5) {
            trails.pushReturn(.init(bookStableID: "a", bookTitle: "A", label: "\(index)", locator: nil))
        }
        #expect(trails.returns.count == ReaderNotebookTrails.returnLimit)
        #expect(trails.returns.last?.label == "\(ReaderNotebookTrails.returnLimit + 4)")
    }

    @Test func voiceNotesCaptureNarrationOnlyForThisTitle() {
        let own = ReaderVoiceNoteAnchor.capture(readerBookID: "ebook", linkedAudiobookID: "audio", playingBookID: "audio", position: 42)
        #expect(own == ReaderVoiceNoteAnchor(narrationTime: 42, narrationBookID: "audio"))
        let unrelated = ReaderVoiceNoteAnchor.capture(readerBookID: "ebook", linkedAudiobookID: "audio", playingBookID: "other", position: 42)
        #expect(unrelated.narrationTime == nil)
        let idle = ReaderVoiceNoteAnchor.capture(readerBookID: "ebook", linkedAudiobookID: nil, playingBookID: nil, position: 42)
        #expect(idle.narrationBookID == nil)
    }

    @Test func legacyVoiceNotesDecodeWithoutNewFields() throws {
        let json = #"[{"id":"\#(UUID().uuidString)","createdAt":0,"duration":3,"locatorJSON":"{}","narrationTime":null}]"#
        let notes = try JSONDecoder().decode([ReaderVoiceNote].self, from: Data(json.utf8))
        #expect(notes.first?.progress == nil)
        #expect(notes.first?.narrationBookID == nil)
    }

    @Test func recentInksLeadThePaletteWithoutDuplicates() {
        let recents = ReaderInkRecents(defaults: isolatedDefaults())
        recents.record("#111111")
        recents.record("#222222")
        let updated = recents.record("#111111")
        #expect(updated == ["#111111", "#222222"])

        let palette = ReaderInkRecents.palette(recent: updated, selected: "#222222", slots: 3)
        #expect(palette == ["#222222", "#111111", ReaderInkMeaning.allCases[0].hex])
        #expect(ReaderInkRecents.palette(recent: [], selected: "#abc", slots: 0) == ["#abc"])
    }

    @Test func paletteSlotsFitTheAvailableWidth() {
        #expect(ReaderInkRecents.slots(width: 330, actionCount: 5, target: 44, spacing: 2) == 1)
        #expect(ReaderInkRecents.slots(width: 480, actionCount: 5, target: 44, spacing: 4) == 3)
        #expect(ReaderInkRecents.slots(width: 2000, actionCount: 5, target: 44, spacing: 4) == ReaderInkRecents.limit)
    }

    @Test func exportWritesPacketAndOnlyExistingRecordings() throws {
        let root = FileManager.default.temporaryDirectory.appending(path: "ReaderNotebookExport-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: root) }
        let source = FileManager.default.temporaryDirectory.appending(path: "voice-\(UUID().uuidString).m4a")
        try Data("audio".utf8).write(to: source)
        defer { try? FileManager.default.removeItem(at: source) }

        let urls = try ReaderNotebookExport.write(
            packet: "# Packet",
            bookTitle: "A/B: Title",
            recordings: [
                .init(name: "Voice note 1.m4a", source: source),
                .init(name: "Voice note 2.m4a", source: root.appending(path: "missing.m4a")),
            ],
            into: root
        )

        #expect(urls.map(\.lastPathComponent) == ["A B  Title study packet.md", "Voice note 1.m4a"])
        #expect(try String(contentsOf: urls[0], encoding: .utf8) == "# Packet")
        #expect(ReaderNotebookExport.fileName(for: "  ") == "Study packet.md")
    }
}
