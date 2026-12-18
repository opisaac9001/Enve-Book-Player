import Foundation
import Testing

@testable import enve

@Suite(.timeLimit(.minutes(1)))
struct ReaderVoiceNoteStoreTests {
    private let root = FileManager.default.temporaryDirectory.appending(path: "ReaderVoiceNoteStoreTests-\(UUID().uuidString)")

    private func note(createdAt: Date = .now) -> ReaderVoiceNote {
        ReaderVoiceNote(
            id: UUID(),
            createdAt: createdAt,
            duration: 12,
            locatorJSON: #"{"href":"chapter1.xhtml"}"#,
            excerpt: "It was a bright cold day",
            chapterTitle: "One",
            narrationTime: 84
        )
    }

    private func draft(_ store: ReaderVoiceNoteStore, bookID: String) throws -> URL {
        let url = try store.draftURL(bookID: bookID)
        try Data("audio".utf8).write(to: url)
        return url
    }

    @Test func savesMovesDraftAndListsNewestFirst() throws {
        let store = ReaderVoiceNoteStore(root: root)
        let older = note(createdAt: .now.addingTimeInterval(-60))
        let newer = note()
        try store.save(older, recordingAt: draft(store, bookID: "book"), bookID: "book")
        let draftURL = try draft(store, bookID: "book")
        try store.save(newer, recordingAt: draftURL, bookID: "book")

        #expect(store.notes(forBook: "book") == [newer, older])
        #expect(FileManager.default.fileExists(atPath: store.audioURL(for: newer, bookID: "book").path))
        #expect(!FileManager.default.fileExists(atPath: draftURL.path))
    }

    @Test func notesAreScopedPerBook() throws {
        let store = ReaderVoiceNoteStore(root: root)
        let saved = note()
        try store.save(saved, recordingAt: draft(store, bookID: "a"), bookID: "a")

        #expect(store.notes(forBook: "b").isEmpty)
        #expect(ReaderVoiceNoteStore(root: root).notes(forBook: "a") == [saved])
    }

    @Test func deleteRemovesRecordingAndEntry() throws {
        let store = ReaderVoiceNoteStore(root: root)
        let kept = note()
        let removed = note()
        try store.save(kept, recordingAt: draft(store, bookID: "book"), bookID: "book")
        try store.save(removed, recordingAt: draft(store, bookID: "book"), bookID: "book")

        let remaining = try store.delete(removed, bookID: "book")

        #expect(remaining == [kept])
        #expect(store.notes(forBook: "book") == [kept])
        #expect(!FileManager.default.fileExists(atPath: store.audioURL(for: removed, bookID: "book").path))
    }

    @Test func storageIsExcludedFromBackup() throws {
        let store = ReaderVoiceNoteStore(root: root)
        _ = try store.draftURL(bookID: "book")

        #expect(try root.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup == true)
    }

    @Test func meterLevelsAreClamped() {
        #expect(ReaderVoiceRecorder.level(fromDecibels: -160) == 0)
        #expect(ReaderVoiceRecorder.level(fromDecibels: -25) == 0.5)
        #expect(ReaderVoiceRecorder.level(fromDecibels: 3) == 1)
        #expect(ReaderVoiceRecorder.level(fromDecibels: -.infinity) == 0)
    }
}
