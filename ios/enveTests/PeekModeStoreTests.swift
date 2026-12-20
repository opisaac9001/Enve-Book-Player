import Foundation
import Testing
@testable import enve

@MainActor
struct PeekModeStoreTests {
    @Test func testPeekDoesNotCrossProfilesOrProviders() throws {
        let suite = "PeekMode." + UUID().uuidString
        let defaults = try #require(UserDefaults(suiteName: suite))
        let other = try #require(UserDefaults(suiteName: suite + ".other"))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = PeekModeStore(defaults: defaults)
        let book = Book(id: "one", title: "One", backendId: "server", mediaType: .ebook, ebookFormat: "EPUB")
        var copy = book
        copy.providerId = UUID()
        #expect(!store.isPeeking(book))
        defaults.set(true, forKey: store.key(for: book))
        #expect(store.isPeeking(book))
        #expect(!store.isPeeking(copy))
        #expect(!PeekModeStore(defaults: other).isPeeking(book))
        store.track(book)
        #expect(!store.isPeeking(book))
    }

    @Test func testPeekPreservesTheCheckpointAndActiveWriter() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = EpubBridgeCheckpointStore(directoryURL: directory)
        let writer = EpubBridgeSession(bookKey: "one", publicationFingerprint: "a", engine: .readium, store: store)
        let start = #"{"href":"chapter.xhtml","type":"application/xhtml+xml","locations":{"progression":0.5,"totalProgression":0.25}}"#
        let finish = #"{"href":"end.xhtml","type":"application/xhtml+xml","locations":{"totalProgression":1.0}}"#
        #expect(writer.confirmRestore(observedLocatorJSON: start, fallbackProgression: 0.25))
        writer.noteUserInteraction()
        let saved = try writer.commit(locatorJSON: start, fallbackProgression: 0.25, observedAt: .now)
        let preview = EpubBridgeSession(
            bookKey: "one", publicationFingerprint: "a", engine: .readium, readOnly: true, store: store
        )
        #expect(preview.confirmRestore(observedLocatorJSON: start, fallbackProgression: 0.25))
        preview.noteUserInteraction()
        #expect(throws: (any Error).self) { try preview.commit(locatorJSON: finish, fallbackProgression: 1, observedAt: .now) }
        preview.close()
        #expect(store.checkpoint(bookKey: "one", publicationFingerprint: "a") == saved)
        writer.noteUserInteraction()
        _ = try writer.commit(locatorJSON: finish, fallbackProgression: 1, observedAt: .now)
        writer.close()
    }

    @Test func testPeekDoesNotSaveJourney() throws {
        let suite = "PeekMode." + UUID().uuidString
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let preview = ReaderJourneyStore(bookID: "one", defaults: defaults, readOnly: true)
        preview.recordDeparture(from: .init(locator: "chapter", progress: 0.8, chapter: nil))
        #expect(!preview.back.isEmpty)
        #expect(ReaderJourneyStore(bookID: "one", defaults: defaults).back.isEmpty)
    }
}
