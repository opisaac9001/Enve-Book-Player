import CryptoKit
import Foundation

nonisolated struct ReaderVoiceNote: Codable, Identifiable, Equatable, Sendable {
    let id: UUID
    let createdAt: Date
    let duration: TimeInterval
    let locatorJSON: String
    let excerpt: String?
    let chapterTitle: String?
    let narrationTime: TimeInterval?
    var narrationBookID: String?
    var progress: Double?

    var fileName: String { "\(id.uuidString).m4a" }
}

nonisolated struct ReaderVoiceNoteAnchor: Equatable, Sendable {
    let narrationTime: TimeInterval?
    let narrationBookID: String?

    // A linked audiobook's live position is still the narrator's time for this text.
    static func capture(readerBookID: String, linkedAudiobookID: String?, playingBookID: String?, position: TimeInterval) -> Self {
        guard let playingBookID, playingBookID == readerBookID || playingBookID == linkedAudiobookID else {
            return Self(narrationTime: nil, narrationBookID: nil)
        }
        return Self(narrationTime: max(0, position), narrationBookID: playingBookID)
    }
}

nonisolated struct ReaderVoiceNoteStore: Sendable {
    private let root: URL

    init(root: URL) {
        self.root = root
    }

    init(profileStorage: ProfileStorageLocations) {
        self.init(root: profileStorage.applicationSupportDirectory.appending(path: "ReaderVoiceNotes", directoryHint: .isDirectory))
    }

    func notes(forBook bookID: String) -> [ReaderVoiceNote] {
        guard let data = try? Data(contentsOf: indexURL(bookID)),
              let notes = try? JSONDecoder().decode([ReaderVoiceNote].self, from: data)
        else { return [] }
        return notes.sorted { $0.createdAt > $1.createdAt }
    }

    func audioURL(for note: ReaderVoiceNote, bookID: String) -> URL {
        directory(bookID).appending(path: note.fileName)
    }

    func draftURL(bookID: String) throws -> URL {
        try preparedDirectory(bookID).appending(path: "draft.m4a")
    }

    @discardableResult
    func save(_ note: ReaderVoiceNote, recordingAt draft: URL, bookID: String) throws -> [ReaderVoiceNote] {
        _ = try preparedDirectory(bookID)
        let saved = audioURL(for: note, bookID: bookID)
        try FileManager.default.copyItem(at: draft, to: saved)
        let updated = [note] + notes(forBook: bookID).filter { $0.id != note.id }
        do {
            try write(updated, bookID: bookID)
        } catch {
            try? FileManager.default.removeItem(at: saved)
            throw error
        }
        try? FileManager.default.removeItem(at: draft)
        return updated
    }

    @discardableResult
    func delete(_ note: ReaderVoiceNote, bookID: String) throws -> [ReaderVoiceNote] {
        let url = audioURL(for: note, bookID: bookID)
        if FileManager.default.fileExists(atPath: url.path) {
            try FileManager.default.removeItem(at: url)
        }
        let remaining = notes(forBook: bookID).filter { $0.id != note.id }
        try write(remaining, bookID: bookID)
        return remaining
    }

    private func write(_ notes: [ReaderVoiceNote], bookID: String) throws {
        try JSONEncoder().encode(notes).write(to: indexURL(bookID), options: [.atomic, .completeFileProtectionUnlessOpen])
    }

    private func indexURL(_ bookID: String) -> URL {
        directory(bookID).appending(path: "notes.json")
    }

    private func directory(_ bookID: String) -> URL {
        let digest = SHA256.hash(data: Data(bookID.utf8)).map { String(format: "%02x", $0) }.joined()
        return root.appending(path: digest, directoryHint: .isDirectory)
    }

    // Recordings stay on this device: the root is excluded from backup and files inherit unless-open protection so a lock mid-recording doesn't fail the write.
    private func preparedDirectory(_ bookID: String) throws -> URL {
        let folder = directory(bookID)
        try FileManager.default.createDirectory(
            at: folder,
            withIntermediateDirectories: true,
            attributes: [.protectionKey: FileProtectionType.completeUnlessOpen]
        )
        var rootURL = root
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try rootURL.setResourceValues(values)
        return folder
    }
}
