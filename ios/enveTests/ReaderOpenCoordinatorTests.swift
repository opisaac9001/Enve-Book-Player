import Foundation
import Testing

@testable import enve

@MainActor
struct ReaderOpenCoordinatorTests {
    @Test(arguments: [false, true])
    func downloadedEbookUsesSavedPositionWhenRemoteSyncIsSlow(slowSync: Bool) async throws {
        let id = UUID().uuidString
        let file = FileManager.default.temporaryDirectory.appendingPathComponent(id).appendingPathExtension("epub")
        try Data().write(to: file)
        defer { try? FileManager.default.removeItem(at: file) }
        let saved = Book(
            id: id, title: "Downloaded EPUB", source: .audiobookshelf, mediaType: .ebook,
            epubLocator: #"{"href":"chapter1.xhtml","locations":{"totalProgression":0.25}}"#,
            ebookProgress: 0.25, ebookFileURL: file, lastUpdate: .now
        )
        var remote = saved
        remote.epubLocator = #"{"href":"chapter2.xhtml","locations":{"totalProgression":0.5}}"#
        remote.ebookProgress = 0.5
        remote.lastUpdate = saved.lastUpdate.addingTimeInterval(60)

        let appState = AppState.shared
        appState.hotCache.insert(saved)
        defer { appState.hotCache.remove(uniqueId: saved.uniqueId) }
        var presented: Book?
        var pullWasCancelled = false
        let queue = PerBookSerialQueue()
        let coordinator = ReaderOpenCoordinator(
            present: { presented = $0 },
            pullRemoteProgress: { _ in
                if slowSync {
                    await queue.enqueue(bookId: saved.stableId, cancelWithCaller: true) {
                        do { try await Task.sleep(for: .seconds(30)) }
                        catch { pullWasCancelled = Task.isCancelled }
                    }
                }
                guard !Task.isCancelled else { return }
                appState.hotCache.insert(remote)
            },
            localProgressWait: 0.1
        )
        defer { coordinator.cancel() }

        coordinator.open(saved)
        for _ in 0..<200 where presented == nil || (slowSync && !pullWasCancelled) {
            try await Task.sleep(for: .milliseconds(10))
        }

        #expect(presented?.epubLocator == (slowSync ? saved.epubLocator : remote.epubLocator))
        #expect(presented?.lastUpdate == (slowSync ? saved.lastUpdate : remote.lastUpdate))
        #expect(pullWasCancelled == slowSync)
    }

    @Test func openingAStaleCopyKeepsTheStoredPositionAndTimestamp() async {
        let savedAt = Date(timeIntervalSince1970: 1_790_000_000)
        let stored = Book(
            id: "reader-open-stale-copy-\(UUID().uuidString)",
            title: "Stale Copy",
            source: .local,
            mediaType: .ebook,
            epubLocator: #"{"href":"chapter1.xhtml","locations":{"fragments":["sentence260"],"totalProgression":0.113}}"#,
            ebookProgress: 0.113,
            lastUpdate: savedAt
        )
        var staleCopy = stored
        staleCopy.epubLocator = #"{"href":"chapter1.xhtml","locations":{"fragments":["sentence206"],"totalProgression":0.105}}"#
        staleCopy.ebookProgress = 0.105
        staleCopy.lastUpdate = savedAt.addingTimeInterval(-600)

        let appState = AppState.shared
        appState.hotCache.insert(stored)
        defer { appState.hotCache.remove(uniqueId: stored.uniqueId) }

        var presented: Book?
        let coordinator = ReaderOpenCoordinator(present: { presented = $0 })
        coordinator.open(staleCopy)
        for _ in 0..<1000 where presented == nil {
            try? await Task.sleep(for: .milliseconds(10))
        }

        #expect(presented?.epubLocator == stored.epubLocator)
        #expect(presented?.lastUpdate == savedAt)
        let current = appState.bookInMemory(uniqueId: stored.uniqueId)
        #expect(current?.epubLocator == stored.epubLocator)
        #expect(current?.lastUpdate == savedAt)
    }
}
