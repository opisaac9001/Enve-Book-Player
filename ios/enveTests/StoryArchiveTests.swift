#if os(iOS)
import Foundation
import Testing
@testable import enve

@MainActor
@Suite(.serialized)
struct StoryArchiveTests {
    private let still = Data(##"{"format":"still-reader-backup","version":1,"library":[{"id":"fox","title":"Bright river","kind":"story","text":"🌊 River\n\nIn the quiet valley.\n\nSecond part\n\nFoxtrot came home.","updatedAt":"2025-04-05T12:01:05.000Z","chapters":[{"title":"River","start":0},{"title":"Second part","start":32}],"position":45,"bookmarks":[{"index":45,"note":"Meet here"}]},{"id":"plain","title":"Winter","kind":"text","text":"It began to snow."}],"settings":{"pronunciations":{"shared":[{"id":"st","from":"Dr.","to":"Doctor","caseSensitive":true}],"stories":{"fox":{"rules":[{"id":"test","from":"Foxtrot","to":"Fox trot"}],"disabled":[],"enabled":true}}}}}"##.utf8)
    private let sample = Data(##"{"format":"enve-stories","version":1,"device":"fixture","rules":[],"books":[{"id":"royalroad:42","title":"Lantern keeper","author":"Enve Tests","source":"https://www.royalroad.com/fiction/42/lantern","cover":null,"modified":1730000000000,"rules":[],"follow":{"kind":"royalRoad","url":"https://www.royalroad.com/fiction/42/lantern","feed":null,"automatic":false,"filter":"","unread":["202"]},"chapters":[{"id":"101","title":"One","text":"The first chapter starts at the gate.","local":false,"url":"https://www.royalroad.com/fiction/42/lantern/chapter/101/One"},{"id":"202","title":"Two","text":"Across the willow bridge stood a lantern.","local":false,"url":"https://www.royalroad.com/fiction/42/lantern/chapter/202/Two"}],"marks":[{"kind":"progress","id":"progress","chapter":"202","fraction":0.25,"percent":0.64,"quote":"the willow bridge","before":"Across ","after":" stood a lantern.","note":"","title":"Two","color":"","modified":1730000000000},{"kind":"bookmark","id":"b297bcab-2d71-4317-9375-1dd3f8973510","chapter":"202","fraction":0.25,"percent":0.64,"quote":"the willow bridge","before":"Across ","after":" stood a lantern.","note":"Go back","title":"Two","color":"","modified":1730000000000},{"kind":"highlight","id":"b297bcab-2d71-4317-9375-1dd3f8973511","chapter":"202","fraction":0.25,"percent":0.64,"quote":"the willow bridge","before":"Across ","after":" stood a lantern.","note":"","title":"Two","color":"#FFC107","modified":1730000000000},{"kind":"note","id":"b297bcab-2d71-4317-9375-1dd3f8973512","chapter":"202","fraction":0.25,"percent":0.64,"quote":"the willow bridge","before":"Across ","after":" stood a lantern.","note":"Kept across devices","title":"Two","color":"#FFC107","modified":1730000000000}]}]}"##.utf8)

    @Test func multiStoryMigrationUsesUTF16AndStableIdentifiers() throws {
        let decoded = try StoryArchiveCodec.decode(still)
        #expect(decoded.books.count == 2)
        #expect(decoded.books.first?.marks.first?.chapter == "c2")
        #expect(decoded.books.first?.marks.first?.quote == "Foxtrot came home.")
        #expect(decoded.books.first?.marks.first?.note == "Meet here")
        #expect(decoded.books.first?.rules.first?.to == "Fox trot")
        #expect(decoded.rules.first?.to == "Doctor")
        #expect(try StoryArchiveCodec.decode(still) == decoded)
    }

    @Test func matchesWatchPostsWithoutCountingTheStoryTitleAsAChapter() throws {
        let data = Data(##"{"format":"still-reader-backup","version":1,"library":[{"id":"test","title":"Lantern","text":"Lantern\n\nOne\nNext\nTwo\nEnd","chapters":[{"title":"One","start":9},{"title":"Two","start":18}],"position":20,"source":"https://www.royalroad.com/fiction/42/lantern"}],"watch":{"version":1,"stories":{"test":{"posts":[101,202],"fresh":[1],"auto":false}}}}"##.utf8)
        let library = try StoryArchiveCodec.decode(data)
        let story = try #require(library.books.first)
        #expect(story.id == "royalroad:42")
        #expect(story.chapters.first?.local == true)
        #expect(story.marks.first?.chapter == "202")
        #expect(story.follow?.unread == ["202"])
        #expect(story.follow?.automatic == false)
    }

    @Test func conflictsArePreservedAndAmbiguousEditsStopBeforeWriting() throws {
        let first = try StoryArchiveCodec.decode(sample)
        var other = first
        other.books[0].marks[3].note = "Changed offline"
        other.books[0].marks[3].modified += 1
        let both = try StoryLibraryMerge.merge(first, other)
        #expect(both.books[0].marks.count == 5)
        #expect(try StoryLibraryMerge.merge(both, other).books[0].marks.count == 5)
        other.books[0].modified += 1000
        other.books[0].chapters[1].text = "A different passage entirely."
        other.books[0].marks = []
        #expect(throws: StoryTransferError.self) { try StoryLibraryMerge.merge(first, other) }
    }

    @Test func crossDeviceArchiveReopensWithAllReadingData() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let suite = "story-test-" + UUID().uuidString
        let profile = FamilyProfile(id: UUID().uuidString, name: "Reader", role: .adult)
        let storage = ProfileStorageLocations(profileID: profile.id, documentsDirectory: root.appendingPathComponent("Documents"),
            applicationSupportDirectory: root.appendingPathComponent("Support"), cachesDirectory: root.appendingPathComponent("Caches"))
        let defaults = UserDefaults(suiteName: suite)
        let session = try ProfileSession(profile: profile, storage: storage, defaults: defaults)
        defer {
            UserDefaults.standard.removePersistentDomain(forName: suite)
            try? FileManager.default.removeItem(at: root)
        }
        let exchange = URL.cachesDirectory.appendingPathComponent("story-transfer-test", isDirectory: true)
        let transfer = StoryTransfer(session: session)
        _ = try await transfer.restore(still)
        var withHistory = try StoryArchiveCodec.decode(sample)
        var place = try #require(withHistory.books[0].marks.first { $0.kind == "progress" })
        place.id = StoryArchiveCodec.stableID("recent:\(place.modified):\(place.chapter)")
        place.kind = "recent"
        place.title = "Two"
        withHistory.books[0].recentPlaces = [place]
        _ = try await transfer.restore(StoryArchiveCodec.encode(withHistory))
        _ = try await transfer.restore(sample)
        let exported = try await transfer.export()
        let initial = try StoryArchiveCodec.decode(exported)
        #expect(initial.books.count == 3)
        #expect(initial.books.first { $0.id == "still:fox" }?.marks.count == 2)
        #expect(initial.books.first { $0.id == "still:fox" }?.rules.count == 1)
        #expect(initial.rules.count == 1)
        let serial = try #require(initial.books.first { $0.id == "royalroad:42" })
        #expect(serial.marks.count == 4)
        #expect(serial.follow?.unread == ["202"])
        var peer = initial
        peer.device = "android"
        var edited = serial
        edited.modified += 500
        edited.chapters.reverse()
        edited.chapters[0].text = "At sunset. " + edited.chapters[0].text
        edited.marks = []
        edited.recentPlaces = nil
        peer.books = [edited]
        var reply = try StoryArchiveCodec.encode(peer)
        let input = exchange.appendingPathComponent("android.json")
        if FileManager.default.fileExists(atPath: exchange.path) {
            try exported.write(to: exchange.appendingPathComponent("ios.json"), options: .atomic)
            var archived = try StoryArchiveCodec.decode(exported)
            archived.shelf[serial.id] = StoryShelfChange(archived: true, modified: 100)
            let compact = try StoryCheckpoint.make(StoryArchiveCodec.encode(archived), against: exported)
            let checkpoint = try #require(compact)
            try checkpoint.write(to: exchange.appendingPathComponent("ios-state.json"), options: .atomic)
            if FileManager.default.fileExists(atPath: input.path) {
                reply = try Data(contentsOf: input)
                let state = try Data(contentsOf: exchange.appendingPathComponent("android-state.json"))
                reply = try StoryCheckpoint.restore(state, against: reply)
                #expect(try StoryArchiveCodec.decode(reply).shelf[serial.id]?.archived == true)
            }
        }
        _ = try await transfer.sync([exported, reply])
        let roundTrip = try StoryArchiveCodec.decode(try await transfer.export())
        let restored = try #require(roundTrip.books.first { $0.id == serial.id })
        if FileManager.default.fileExists(atPath: input.path) {
            #expect(restored.chapters.map(\.id) == ["202", "303", "101"])
            #expect(restored.follow?.unread == ["303"])
        }
        #expect(restored.chapters.first?.id == "202")
        #expect(restored.chapters.first?.text.contains("At sunset.") == true)
        let recent = try #require(restored.recentPlaces?.first)
        #expect(recent.chapter == "202" && recent.fraction > 0.25 && recent.percent < 0.25)
        #expect(recent.quote == "the willow bridge" && recent.modified == place.modified)
        #expect(restored.marks.count == 4)
        #expect(restored.marks.allSatisfy { $0.chapter == "202" && $0.quote == "the willow bridge" })
        #expect(restored.marks.contains { $0.kind == "note" && $0.note == "Kept across devices" })
        #expect(restored.marks.contains { $0.kind == "bookmark" && $0.note == "Go back" })
        #expect(restored.marks.contains { $0.kind == "progress" && $0.fraction > 0.25 && $0.percent < 0.25 })
        #expect(restored.marks.contains { $0.kind == "highlight" })
        let shared = root.appendingPathComponent("Shared", isDirectory: true)
        try FileManager.default.createDirectory(at: shared, withIntermediateDirectories: true)
        let folder = StorySyncFolder(session: session)
        try folder.connect(shared)
        #expect(StorySyncFolder(session: session).pending)
        try await transfer.setArchived(true, id: serial.id)
        for _ in 0..<3 {
            await folder.syncNow()
            #expect(folder.lastStatus?.hasPrefix("Synced") == true)
        }
        let files = try FileManager.default.contentsOfDirectory(at: shared, includingPropertiesForKeys: nil)
        try #require(files.count == 2)
        let baseURL = try #require(files.first { $0.lastPathComponent.hasPrefix("enve-stories-") })
        let stateURL = try #require(files.first { $0.lastPathComponent.hasPrefix("enve-state-") })
        let full = try Data(contentsOf: baseURL)
        let state = try Data(contentsOf: stateURL)
        #expect(!String(decoding: state, as: UTF8.self).contains("\"chapters\""))
        let saved = try StoryArchiveCodec.decode(StoryCheckpoint.restore(state, against: full))
        #expect(saved.books.first { $0.id == serial.id }?.marks.count == 4)
        #expect(saved.shelf[serial.id]?.archived == true)
        #expect(try StoryCheckpoint.make(full, against: exported) == nil)
        #expect(throws: (any Error).self) { try StoryCheckpoint.restore(state, against: exported) }
        #expect(!folder.pending)
        let delayed = shared.appendingPathComponent("enve-state-00000000-0000-4000-8000-000000000001-5.json")
        try state.write(to: delayed)
        await folder.syncNow()
        let relaunched = StorySyncFolder(session: session)
        #expect(relaunched.pending)
        #expect(relaunched.summary.needsRetry)
        try FileManager.default.removeItem(at: delayed)
        await relaunched.syncNow()
        #expect(!folder.pending)
        try await transfer.setArchived(false, id: serial.id)
        #expect(!transfer.archivedIDs().contains(serial.id))
        #expect(folder.pending)
        folder.disconnect()
        #expect(!folder.isConnected)
        try await verifyRecoveryAndEditedCopy(session, transfer, roundTrip, restored)
        try await verifyArticle(session, transfer)
        await session.retire()
    }

    private func verifyArticle(_ session: ProfileSession, _ transfer: StoryTransfer) async throws {
        let url = try #require(URL(string: "https://example.com/post"))
        let article = PortableStory(
            id: "book:7f6b0f0e-8c64-4d0c-9c43-2f4c1f2b5a10", title: "Lantern", author: "",
            chapters: [StorySection(id: "local-post", title: "Lantern", text: "First paragraph.", url: url.absoluteString, local: true)],
            follow: nil, marks: [], rules: [], modified: 20, cover: nil, source: url.absoluteString
        )
        let archive = StoryArchive(format: "enve-stories", version: 1, device: "source", books: [article], rules: [])
        _ = try await transfer.restore(StoryArchiveCodec.encode(archive))
        let model = StoryManagement(session: session)
        try await model.load()
        #expect(model.refreshSource(article.id) == url)
        let saved = try #require(model.stories.first { $0.id == article.id })
        let text = "First paragraph.\n\nAdded paragraph."
        let check = WebArticleRefreshCheck(story: saved, outcome: WebArticleRefresh.plan(saved, fetched: text, url: url))
        _ = try await model.applyArticle(check)
        let updated = try #require(model.stories.first { $0.id == article.id })
        #expect(updated.chapters.count == 2)
        #expect(WebArticleRefresh.plan(updated, fetched: text, url: url) == .unchanged)
        let search = DownloadedBookSearch()
        await search.search(query: "paragraph", session: session)
        let hits = try #require(search.groups.first { $0.book.title == article.title })
        #expect(hits.unknown.count + hits.before.count + hits.ahead.count == 2)
        await #expect(throws: StoryTransferError.self) { _ = try await model.applyArticle(check) }
    }

    private func verifyRecoveryAndEditedCopy(_ session: ProfileSession, _ transfer: StoryTransfer,
                                             _ original: StoryArchive, _ story: PortableStory) async throws {
        let note = try #require(story.marks.first { $0.kind == "note" })
        var deleted = story
        deleted.marks.removeAll { $0.id == note.id }
        var remote = original
        remote.device = "peer"
        remote.books = [deleted]
        remote.deletions = [StoryDeletion(book: story.id, mark: note.id, modified: Int64(Date().timeIntervalSince1970 * 1000))]
        let data = try await transfer.sync([StoryArchiveCodec.encode(original), StoryArchiveCodec.encode(remote)])
        #expect(try StoryArchiveCodec.decode(data).deletions == remote.deletions)
        let after = try StoryArchiveCodec.decode(try await transfer.export())
        let marks = try #require(after.books.first { $0.id == story.id }?.marks)
        #expect(Set(marks.map(\.kind)) == ["progress", "bookmark", "highlight"])
        let review = StorySyncStateStore(storage: session.storage).load()
        let removal = try #require(review.removed.first)
        try await transfer.restoreRemoved(removal.id)
        let model = StoryManagement(session: session)
        try await model.load()
        let recovered = try #require(model.stories.first { $0.id == story.id })
        #expect(recovered.marks.count == 4)
        #expect(recovered.marks.first { $0.id == note.id }?.note == note.note)
        _ = try await model.editedCopy(story.id, title: "Evening edition", author: "Enve", cover: nil, cleanup: .init())
        let copy = try #require(model.stories.first { $0.title == "Evening edition" })
        #expect(copy.marks.count == 4)
        #expect(copy.recentPlaces?.first?.quote == "the willow bridge")
        #expect(copy.marks.allSatisfy { $0.quote == "the willow bridge" })
        #expect(model.stories.first { $0.id == story.id }?.marks.count == 4)
        let epub = try await model.epub(copy.id)
        #expect(epub.starts(with: Data("PK".utf8)))

        var divergent = recovered
        divergent.chapters[0].text = "Different edition. " + divergent.chapters[0].text
        let branch = StoryArchive(format: "enve-stories", version: 1, device: "offline", books: [divergent], rules: [])
        let incoming = try StoryArchiveCodec.encode(branch)
        let saved = try await transfer.sync([incoming])
        _ = try await transfer.sync([saved, incoming])
        try await model.load()
        let copies = model.stories.filter { $0.title.hasPrefix("Recovered · ") }
        #expect(copies.count == 1)
        #expect(copies.first?.chapters.first?.text.hasPrefix("Different edition.") == true)
        #expect(Set(copies.first?.marks.map(\.kind) ?? []) == ["progress", "bookmark", "highlight", "note"])
        #expect(model.stories.first { $0.id == story.id }?.marks.count == 4)
    }
}
#endif
