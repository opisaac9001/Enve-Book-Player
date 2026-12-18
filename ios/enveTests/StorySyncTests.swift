#if os(iOS)
import Foundation
import Testing
@testable import enve

@Suite
struct StorySyncTests {
    private let sample = Data(##"{"format":"enve-stories","version":1,"device":"a","rules":[],"books":[{"id":"royalroad:42","title":"Lantern keeper","author":"Enve Tests","source":"https://www.royalroad.com/fiction/42/lantern","cover":null,"modified":1730000000000,"rules":[],"follow":null,"chapters":[{"id":"101","title":"One","text":"The first chapter starts at the gate.","local":false,"url":null},{"id":"202","title":"Two","text":"Across the willow bridge stood a lantern.","local":false,"url":null}],"marks":[{"kind":"progress","id":"progress","chapter":"202","fraction":0.25,"percent":0.64,"quote":"the willow bridge","before":"Across ","after":" stood a lantern.","note":"","title":"Two","color":"","modified":1730000000000},{"kind":"bookmark","id":"b297bcab-2d71-4317-9375-1dd3f8973510","chapter":"202","fraction":0.25,"percent":0.64,"quote":"the willow bridge","before":"Across ","after":" stood a lantern.","note":"Go back","title":"Two","color":"","modified":1730000000000},{"kind":"highlight","id":"b297bcab-2d71-4317-9375-1dd3f8973511","chapter":"202","fraction":0.25,"percent":0.64,"quote":"the willow bridge","before":"Across ","after":" stood a lantern.","note":"","title":"Two","color":"#FFC107","modified":1730000000000},{"kind":"note","id":"b297bcab-2d71-4317-9375-1dd3f8973512","chapter":"202","fraction":0.25,"percent":0.64,"quote":"the willow bridge","before":"Across ","after":" stood a lantern.","note":"Kept across devices","title":"Two","color":"#FFC107","modified":1730000000000}]}]}"##.utf8)

    private let book = "royalroad:42"
    private let bookmark = "b297bcab-2d71-4317-9375-1dd3f8973510"
    private let highlight = "b297bcab-2d71-4317-9375-1dd3f8973511"
    private let now: Int64 = 1_740_000_000_000

    private func archive(device: String = "a") throws -> StoryArchive {
        var value = try StoryArchiveCodec.decode(sample)
        value.device = device
        return value
    }

    private func removing(_ id: String, from archive: StoryArchive) -> StoryArchive {
        var copy = archive
        copy.books[0].marks.removeAll { $0.id == id }
        return copy
    }

    private func ids(_ archive: StoryArchive) -> Set<String> { Set(archive.books[0].marks.map(\.id)) }

    @Test func offlineEditsAndReorderConvergeAcrossTwoThousandChapters() throws {
        var base = try archive()
        let text = String(repeating: "The lantern shines on the river. ", count: 12)
        base.books[0].chapters += (0..<1998).map {
            StorySection(id: "extra\($0)", title: "Part \($0)", text: text, url: nil, local: true)
        }
        var later = base
        later.books[0].modified += 20
        later.books[0].chapters[0].text += " At midnight."
        var earlier = base
        earlier.device = "b"
        earlier.books[0].modified += 10
        earlier.books[0].chapters[1].text = "Before sunrise. " + base.books[0].chapters[1].text
        earlier.books[0].chapters[0].title = "At the gate"
        earlier.books[0].chapters.reverse()

        let result = try StoryLibraryMerge.merge(later, earlier, base: base)
        let peer = try StoryLibraryMerge.merge(earlier, later, base: base)
        let book = try StoryArchiveCodec.decode(StoryArchiveCodec.encode(result)).books[0]
        #expect(book.chapters == peer.books[0].chapters)
        #expect(book.chapters.map(\.id) == earlier.books[0].chapters.map(\.id))
        #expect(book.chapters.last?.title == "At the gate")
        #expect(book.chapters.last?.text == later.books[0].chapters[0].text)
        #expect(book.chapters[1998].text.hasPrefix("Before sunrise."))
        #expect(ids(result) == ids(base))
        #expect(book.marks.allSatisfy { $0.chapter == "202" && $0.quote == "the willow bridge" })
        let replay = try StoryLibraryMerge.merge(result, later, base: result)
        #expect(replay.books[0].chapters == book.chapters)
        later.books[0].chapters.swapAt(1, 2)
        #expect(throws: StoryTransferError.self) { try StoryLibraryMerge.merge(later, earlier, base: base) }
    }

    @Test func legacyArchiveDecodesWithoutDeletionsAndKeepsTheV1Shape() throws {
        let legacy = try archive()
        #expect(legacy.deletions.isEmpty)
        let encoded = String(decoding: try StoryArchiveCodec.encode(legacy), as: UTF8.self)
        #expect(!encoded.contains("deletions"))

        var current = legacy
        current.deletions = [StoryDeletion(book: book, mark: bookmark, modified: now)]
        let decoded = try StoryArchiveCodec.decode(try StoryArchiveCodec.encode(current))
        #expect(decoded == current)
        #expect(String(decoding: try StoryArchiveCodec.encode(current), as: UTF8.self).contains(#""deletions":[{"book":"royalroad:42""#))
    }

    @Test func malformedDeletionsAreRejected() throws {
        var value = try archive()
        value.deletions = [StoryDeletion(book: book, mark: "progress", modified: now)]
        #expect(throws: StoryTransferError.self) { try StoryArchiveCodec.encode(value) }
        value.deletions = [StoryDeletion(book: "", mark: bookmark, modified: now)]
        #expect(throws: StoryTransferError.self) { try StoryArchiveCodec.encode(value) }
    }

    @Test func localDeletionIsComparedOnlyWithThisDevicesLastSnapshot() throws {
        let base = try archive()
        let local = removing(bookmark, from: base)
        let plan = try StorySyncPlanner.plan(local: local, peers: [], base: base, tombstones: [], now: now)
        #expect(plan.tombstones == [StoryDeletion(book: book, mark: bookmark, modified: now)])
        #expect(plan.archive.deletions == plan.tombstones)
        #expect(plan.removals.isEmpty)

        let first = try StorySyncPlanner.plan(local: local, peers: [], base: nil, tombstones: [], now: now)
        #expect(first.tombstones.isEmpty)

        var gone = base
        gone.books.removeAll()
        #expect(StorySyncPlanner.localDeletions(local: gone, base: base, known: [], now: now).isEmpty)
    }

    @Test func peerDeletionRemovesOnlyPreviouslySyncedMarksAndKeepsThemRecoverable() throws {
        let local = try archive()
        var peer = removing(highlight, from: try archive(device: "b"))
        peer.deletions = [StoryDeletion(book: book, mark: highlight, modified: now)]

        let plan = try StorySyncPlanner.plan(local: local, peers: [peer], base: local, tombstones: [], now: now)
        #expect(!ids(plan.archive).contains(highlight))
        #expect(plan.removals[book]?.map(\.id) == [highlight])
        #expect(plan.archive.deletions == peer.deletions)

        let unsynced = try StorySyncPlanner.plan(local: local, peers: [peer], base: nil, tombstones: [], now: now)
        #expect(ids(unsynced.archive).contains(highlight))
        #expect(unsynced.removals.isEmpty)
    }

    @Test func newerEditsAndProgressSurviveDeletions() throws {
        var local = try archive()
        local.books[0].marks[2].modified = now + 1
        var peer = removing(highlight, from: try archive(device: "b"))
        peer.deletions = [StoryDeletion(book: book, mark: highlight, modified: now)]
        let plan = try StorySyncPlanner.plan(local: local, peers: [peer], base: try archive(), tombstones: [], now: now)
        #expect(ids(plan.archive).contains(highlight))
        #expect(plan.removals.isEmpty)

        let progress = try StorySyncPlanner.plan(local: try archive(), peers: [], base: try archive(),
                                                 tombstones: [StoryDeletion(book: book, mark: "progress", modified: now)], now: now)
        #expect(ids(progress.archive).contains("progress"))
    }

    @Test func ownTombstoneStopsAPeerFromRestoringADeletedMark() throws {
        let local = removing(bookmark, from: try archive())
        let tombstone = StoryDeletion(book: book, mark: bookmark, modified: now)
        let plan = try StorySyncPlanner.plan(local: local, peers: [try archive(device: "b")], base: local,
                                             tombstones: [tombstone], now: now)
        #expect(!ids(plan.archive).contains(bookmark))
        #expect(plan.tombstones == [tombstone])
        #expect(plan.removals.isEmpty)

        let expired = try StorySyncPlanner.plan(local: local, peers: [try archive(device: "b")], base: local,
                                                tombstones: [tombstone], now: now + StorySyncPlanner.retention + 1)
        #expect(expired.tombstones.isEmpty)
        #expect(ids(expired.archive).contains(bookmark))
    }

    @Test func conflictingStoryKeepsTheLocalCopyAndIsReported() throws {
        let base = try archive()
        var local = base
        local.books[0].chapters[0].text = "The first chapter starts at the old gate."
        var peer = try archive(device: "b")
        peer.books[0].chapters[0].text = "The first chapter starts at the new gate."
        #expect(throws: StoryTransferError.self) { try StoryLibraryMerge.merge(local, peer, base: base) }

        let plan = try StorySyncPlanner.plan(local: local, peers: [peer], base: base, tombstones: [], now: now)
        #expect(plan.archive.books.first == local.books.first)
        #expect(plan.archive.books.count == 2)
        #expect(plan.archive.books.last?.chapters == peer.books.first?.chapters)
        #expect(plan.archive.books.last?.marks.count == peer.books.first?.marks.count)
        let replay = try StorySyncPlanner.plan(local: plan.archive, peers: [peer], base: plan.archive, tombstones: [], now: now)
        #expect(replay.archive.books == plan.archive.books)
        let reciprocal = try StorySyncPlanner.plan(local: peer, peers: [plan.archive], base: base, tombstones: [], now: now)
        #expect(reciprocal.archive.books.count == 2)
        #expect(reciprocal.archive.books.first == peer.books.first)
        #expect(reciprocal.archive.books.last?.chapters == local.books.first?.chapters)
        let returned = try StorySyncPlanner.plan(local: plan.archive, peers: [reciprocal.archive], base: plan.archive, tombstones: [], now: now)
        #expect(returned.archive.books == plan.archive.books)
        #expect(plan.conflicts.map(\.kind) == [.story])
        #expect(plan.conflicts.first?.book == book)
    }

    @Test func competingNotesProduceADeterministicReportedCopy() throws {
        let base = try archive()
        var local = base
        local.books[0].marks[3].note = "Local thought"
        local.books[0].marks[3].modified += 1
        var peer = try archive(device: "b")
        peer.books[0].marks[3].note = "Remote thought"
        peer.books[0].marks[3].modified += 2

        let first = try StorySyncPlanner.plan(local: local, peers: [peer], base: base, tombstones: [], now: now)
        let second = try StorySyncPlanner.plan(local: local, peers: [peer], base: base, tombstones: [], now: now)
        #expect(first.archive == second.archive)
        #expect(first.conflicts.map(\.kind) == [.note])
        let notes = first.archive.books[0].marks.filter { $0.kind == "note" }.map(\.note).sorted()
        #expect(notes == ["Local thought", "Remote thought"])
    }

    @Test func reviewStateKeepsRemovalsAndHonoursDismissals() throws {
        let mark = try archive().books[0].marks[2]
        var state = StorySyncState()
        state.record(removals: [book: [mark]], titles: [book: "Lantern keeper"], now: now)
        state.record(removals: [book: [mark]], titles: [book: "Lantern keeper"], now: now)
        #expect(state.removed.count == 1)
        #expect(state.removed.first?.mark == mark)

        let conflict = StoryConflict(id: "c1", book: book, title: "Lantern keeper", kind: .story, detail: "", created: now)
        state.record(conflicts: [conflict])
        state.record(conflicts: [conflict])
        #expect(state.conflicts == [conflict])
        state.dismiss("c1")
        state.record(conflicts: [conflict])
        #expect(state.conflicts.isEmpty)
        #expect(StorySyncSummary(state).recoverable == 1)
    }

    @Test func onlyTransientFailuresAreRetried() {
        #expect(StorySyncFolder.isTransient(StoryTransferError.busy))
        #expect(StorySyncFolder.isTransient(StoryTransferError.changed))
        #expect(StorySyncFolder.isTransient(WebStoryRevisionError.readerOpen))
        #expect(StorySyncFolder.isTransient(CocoaError(.fileLocking)))
        #expect(StorySyncFolder.isTransient(NSError(domain: NSPOSIXErrorDomain, code: Int(EBUSY))))
        #expect(!StorySyncFolder.isTransient(StoryTransferError.invalid))
        #expect(!StorySyncFolder.isTransient(StorySyncFolder.FolderError.unavailable))
        #expect(!StorySyncFolder.isTransient(NSError(domain: NSPOSIXErrorDomain, code: Int.max)))
    }
}
#endif
