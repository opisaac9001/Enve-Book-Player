import Foundation
import Testing
@testable import enve

@MainActor
struct HardcoverComparisonTests {
    private func snapshot(status: Int? = nil, rating: Double? = nil, progress: Double? = nil,
                          id: Int? = nil, slug: String? = nil, protected: Bool = false) -> HardcoverLibrarySnapshot {
        HardcoverLibrarySnapshot(status: status, rating: rating, progress: progress, hardcoverBookId: id, hardcoverSlug: slug,
                                 updatedAt: "2026-04-08T10:00:00Z", protectedStatus: protected,
                                 canStatus: true, canRate: true, canProgress: true)
    }

    @Test func matchIsScopedAndDoesNotGuessBetweenVolumes() {
        let book = Book(id: "a", title: "River", author: "M. Doe", series: "Land", seriesNumber: 2)
        let first = HardcoverTransferBook(id: 1, title: "River", author: "M. Doe", series: "Land", seriesNumber: 1)
        let second = HardcoverTransferBook(id: 2, title: "River", slug: "river-2", author: "M. Doe", series: "Land", seriesNumber: 2)
        let compare = { (local: HardcoverLibrarySnapshot, saved: [String: Int], rejected: Set<String>) in
            HardcoverComparison.matches(books: [book], snapshots: [local], remote: [first, second],
                                        saved: saved, rejected: rejected)[0]
        }
        #expect(compare(snapshot(), [:], []).remoteId == 2)
        #expect(compare(snapshot(slug: "river-2"), [:], []).confident)
        #expect(compare(snapshot(id: 1, slug: "river-2"), [:], []).remoteId == nil)
        #expect(compare(snapshot(), [:], [book.stableId + ":2"]).remoteId == nil)
        #expect(compare(snapshot(), [book.stableId: 3], []).remoteId == nil)
        #expect(compare(snapshot(), [:], [book.stableId + ":*"]).remoteId == nil)
    }

    @Test func matchingUsesEquivalentISBNsAndChecksAudio() {
        let book = Book(id: "a", title: "New", narrator: "A", duration: 600, isbn: "0-306-40615-2")
        let record = HardcoverTransferBook(id: 3, title: "Old", narrator: "A", isbn: "9780306406157", seconds: 615)
        let mismatch = HardcoverTransferBook(id: 4, title: "Old", narrator: "B", isbn: "9780306406157", seconds: 615)
        for item in [record, mismatch] {
            let rows = HardcoverComparison.matches(books: [book], snapshots: [snapshot()], remote: [item], saved: [:], rejected: [])
            #expect(rows.first?.confident == (item.id == 3))
        }
    }

    @Test func rereadAndExplicitStatesAreNeverReset() {
        let remote = HardcoverTransferBook(id: 1, title: "River", status: 3, rating: 4.5, progress: 1)
        for local in [snapshot(status: 2, progress: 0.43), snapshot(protected: true)] {
            let rows = HardcoverComparison.changes(local: local, remote: remote, policy: "hardcover")
            #expect(rows.first { $0.field == "rating" }?.suggested == "import")
            #expect(!rows.contains { $0.field != "rating" && ($0.canImport || $0.canExport) })
        }
        let done = HardcoverComparison.changes(local: snapshot(), remote: remote, policy: "missing")
        #expect(done.first { $0.field == "status" }?.warning != nil)
    }

    @Test func policyNeverRewindsOrOverwritesRatingsSilently() {
        let remote = HardcoverTransferBook(id: 1, title: "River", userBookId: 11, editionId: 8, pages: 200,
                                           status: 2, rating: 4, progress: 0.7, updatedAt: "2026-04-09T00:00:00.123Z")
        let local = snapshot(status: 2, rating: 3, progress: 0.2)
        let rows = HardcoverComparison.changes(local: local, remote: remote, policy: "newest")
        #expect(rows.first { $0.field == "progress" }?.suggested == "import")
        #expect(rows.first { $0.field == "progress" }?.canExport == false)
        #expect(rows.first { $0.field == "rating" }?.suggested == nil)
        #expect(HardcoverComparison.changes(local: local, remote: remote, policy: "missing").allSatisfy { $0.suggested == nil })
        #expect(HardcoverComparison.changes(local: snapshot(status: 2, rating: 4, progress: 0.7), remote: remote, policy: "ask").isEmpty)
    }
}
