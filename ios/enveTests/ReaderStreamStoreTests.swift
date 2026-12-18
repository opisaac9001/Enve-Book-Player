#if os(iOS)
import Foundation
import Testing
@testable import enve

@MainActor
struct ReaderStreamStoreTests {
    private struct Denied: Error {}

    private func makeStore(authorize: @escaping () throws -> Void = {}) -> (ReaderStreamStore, UserDefaults) {
        let defaults = UserDefaults(suiteName: "ReaderStreamStoreTests-\(UUID().uuidString)")!
        return (ReaderStreamStore(defaults: { defaults }, authorize: authorize), defaults)
    }

    @Test(arguments: [
        "https://radio.example.com/live.mp3",
        "  https://stream.example.org:8443/ambient  ",
    ])
    func acceptsPublicHTTPS(_ address: String) {
        #expect(ReaderStreamSource.publicHTTPSURL(from: address) != nil)
    }

    @Test(arguments: [
        "http://radio.example.com/live.mp3",
        "https://user:pass@radio.example.com/live",
        "https://radio.example.com/live?token=abc",
        "https://radio.example.com/live#frag",
        "https://192.168.1.4/live",
        "https://[::1]/live",
        "https://localhost/live",
        "https://nas.local/live",
        "https://media.lan/live",
        "file:///tmp/a.mp3",
        "not a url",
    ])
    func rejectsUnsafeAddresses(_ address: String) {
        #expect(ReaderStreamSource.publicHTTPSURL(from: address) == nil)
    }

    @Test func savesAndRemovesStreams() throws {
        let (store, defaults) = makeStore()
        let saved = try store.add(title: "  Rain  ", address: "https://radio.example.com/rain")
        #expect(saved.title == "Rain")
        #expect(store.streams == [saved])

        let reloaded = ReaderStreamStore(defaults: { defaults }, authorize: {})
        #expect(reloaded.streams == [saved])

        try store.remove(id: saved.id)
        #expect(store.streams.isEmpty)
    }

    @Test func emptyTitleFallsBackToHost() throws {
        let (store, _) = makeStore()
        #expect(try store.add(title: " ", address: "https://radio.example.com/rain").title == "radio.example.com")
    }

    @Test func rejectsDuplicatesAndInvalidAddresses() throws {
        let (store, _) = makeStore()
        try store.add(title: "Rain", address: "https://radio.example.com/rain")
        #expect(throws: ReaderStreamStore.SaveError.duplicate) {
            try store.add(title: "Again", address: "https://radio.example.com/rain")
        }
        #expect(throws: ReaderStreamStore.SaveError.invalidAddress) {
            try store.add(title: "Bad", address: "https://radio.example.com/rain?key=1")
        }
        #expect(store.streams.count == 1)
    }

    @Test func restrictedProfileCannotChangeStreams() throws {
        var allowed = true
        let (store, _) = makeStore { if !allowed { throw Denied() } }
        let saved = try store.add(title: "Rain", address: "https://radio.example.com/rain")
        allowed = false
        #expect(throws: Denied.self) { try store.add(title: "Sea", address: "https://radio.example.com/sea") }
        #expect(throws: Denied.self) { try store.remove(id: saved.id) }
        #expect(store.streams == [saved])
    }

    private func makeLocalStore(authorize: @escaping () throws -> Void = {}) -> ReaderStreamStore {
        let defaults = UserDefaults(suiteName: "ReaderStreamStoreTests-\(UUID().uuidString)")!
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("ReaderSounds-\(UUID().uuidString)", isDirectory: true)
        return ReaderStreamStore(defaults: { defaults }, directory: { directory }, authorize: authorize)
    }

    private func makeSourceFile(named name: String) throws -> URL {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let url = folder.appendingPathComponent(name)
        try Data("RIFF".utf8).write(to: url)
        return url
    }

    @Test func importsAudioFileForOfflinePlayback() throws {
        let store = makeLocalStore()
        let sound = try store.importLocalSound(from: makeSourceFile(named: "Night Rain.wav"))
        #expect(sound.title == "Night Rain")
        #expect(store.localSounds == [sound])
        #expect(store.isAvailable(sound))

        try store.removeLocalSound(id: sound.id)
        #expect(store.localSounds.isEmpty)
        #expect(!FileManager.default.fileExists(atPath: store.fileURL(for: sound).path))
    }

    @Test func rejectsNonAudioFiles() throws {
        let store = makeLocalStore()
        let source = try makeSourceFile(named: "notes.txt")
        #expect(throws: ReaderStreamStore.SaveError.unsupportedFile) { try store.importLocalSound(from: source) }
        #expect(store.localSounds.isEmpty)
    }

    @Test func missingFileIsReportedUnavailable() throws {
        let store = makeLocalStore()
        let sound = try store.importLocalSound(from: makeSourceFile(named: "sea.mp3"))
        try FileManager.default.removeItem(at: store.fileURL(for: sound))
        #expect(!store.isAvailable(sound))
    }

    @Test func restrictedProfileCannotImportSounds() throws {
        let store = makeLocalStore { throw Denied() }
        let source = try makeSourceFile(named: "sea.mp3")
        #expect(throws: Denied.self) { try store.importLocalSound(from: source) }
        #expect(store.localSounds.isEmpty)
    }

    @Test func profilesKeepSeparateStreams() throws {
        let (first, _) = makeStore()
        let (second, _) = makeStore()
        try first.add(title: "Rain", address: "https://radio.example.com/rain")
        #expect(second.streams.isEmpty)
    }
}
#endif
