import Foundation
import Testing

@testable import enve

@MainActor
struct SeriesContinuationTests {
    private let home = UUID()
    private let elsewhere = UUID()

    @Test func offersTheNextUnfinishedEntryAndSkipsFinishedOnes() {
        let current = member("b1", "1")
        var finished = member("b2", "2")
        finished.isFinished = true
        let third = member("b3", "3")
        let plan = SeriesContinuationPlanner.plan(after: current, in: [third, finished, current], probe: probe())
        #expect(plan.next?.book.id == "b3")
        #expect(plan.missing.isEmpty)
        #expect(plan.requiresConfirmation == false)
    }

    @Test func finishedEditionSkipsTheSameInstallmentInOtherLibraries() {
        let current = member("b1", "1")
        var finished = member("b2", "2")
        finished.isFinished = true
        let duplicate = member("b2-copy", "2", provider: elsewhere)
        let plan = SeriesContinuationPlanner.plan(
            after: current, in: [duplicate, finished, member("b3", "3")], probe: probe(onDevice: ["b2-copy"]))
        #expect(plan.next?.book.id == "b3")
        #expect(plan.missing.isEmpty)
    }

    @Test func prefersALocalCopyOfTheSameEditionOverOtherSources() {
        let current = member("b1", "1")
        let remoteSame = member("b2-remote", "2")
        let localSame = member("b2-local", "2")
        let localOther = member("b2-other", "2", provider: elsewhere)
        let plan = SeriesContinuationPlanner.plan(
            after: current, in: [current, localOther, remoteSame, localSame],
            probe: probe(onDevice: ["b2-local", "b2-other"]))
        #expect(plan.next?.book.id == "b2-local")
        #expect(plan.next?.isOnDevice == true)
        #expect(plan.requiresConfirmation == false)

        let withoutLocal = SeriesContinuationPlanner.plan(
            after: current, in: [current, localOther, remoteSame], probe: probe(onDevice: ["b2-other"]))
        #expect(withoutLocal.next?.book.id == "b2-other")
        #expect(withoutLocal.next?.crossesSource == true)
        #expect(withoutLocal.requiresConfirmation)
    }

    @Test func prefersTheCopyWithExistingProgressAmongEqualEditions() {
        let current = member("b1", "1")
        let fresh = member("b2-a", "2")
        var started = member("b2-b", "2")
        started.ebookProgress = 0.4
        let plan = SeriesContinuationPlanner.plan(after: current, in: [current, fresh, started], probe: probe())
        #expect(plan.next?.book.id == "b2-b")
    }

    @Test func downloadingFirstRequiresConfirmation() {
        let current = member("b1", "1")
        let next = member("b2", "2")
        let plan = SeriesContinuationPlanner.plan(after: current, in: [current, next], probe: probe(downloads: true))
        #expect(plan.next?.downloads == true)
        #expect(plan.requiresConfirmation)

        let local = SeriesContinuationPlanner.plan(
            after: current, in: [current, next], probe: probe(onDevice: ["b2"], downloads: true))
        #expect(local.next?.downloads == false)
        #expect(local.requiresConfirmation == false)
    }

    @Test func marksGapsAndUnavailableEntries() {
        let current = member("b1", "1")
        let lost = member("b4", "4", provider: elsewhere)
        let five = member("b5", "5")
        let plan = SeriesContinuationPlanner.plan(
            after: current, in: [five, lost, current], probe: probe(reachable: [home]))
        #expect(plan.next?.book.id == "b5")
        #expect(plan.unavailable == [.init(label: "4", title: "Volume 4")])
        #expect(plan.missing == ["2", "3"])
    }

    @Test func reportsWhenNothingAfterTheGapCanOpen() {
        let current = member("b1", "1")
        let lost = member("b2", "2", provider: elsewhere)
        let plan = SeriesContinuationPlanner.plan(after: current, in: [current, lost], probe: probe(reachable: [home]))
        #expect(plan.next == nil)
        #expect(plan.unavailable.count == 1)
        #expect(!plan.isEmpty)
        #expect(SeriesContinuationPlanner.plan(after: current, in: [current], probe: probe()).isEmpty)
    }

    @Test func longRunsAreNotReportedAsMissing() {
        let current = member("b1", "1")
        let far = member("b40", "40")
        #expect(SeriesContinuationPlanner.plan(after: current, in: [current, far], probe: probe()).missing.isEmpty)
    }

    @Test func comicsContinueWithComicsInTheSameSectionByIssueOrder() {
        let current = issue("c1", order: 1, label: "1")
        let special = issue("special", order: 2, label: "Special 1", section: .specials)
        let novel = member("novel", "2")
        let two = issue("c2", order: 2, label: "2")
        let plan = SeriesContinuationPlanner.plan(after: current, in: [special, novel, two, current], probe: probe())
        #expect(plan.next?.book.id == "c2")
        #expect(plan.next?.label == "2")
    }

    @Test func comicContinuationStopsWhereTheReaderMustDecide() {
        let current = issue("c1", order: 1, label: "1")
        let two = issue("c2", order: 2, label: "2")

        let direct = SeriesContinuationPlanner.plan(after: current, in: [current, two], probe: probe())
        #expect(direct.stop(after: current, isOnline: true) == nil)
        #expect(direct.stop(after: current, isOnline: false) == .requiredDownload)

        let onDevice = SeriesContinuationPlanner.plan(after: current, in: [current, two], probe: probe(onDevice: ["c2"]))
        #expect(onDevice.stop(after: current, isOnline: false) == nil)

        let gap = SeriesContinuationPlanner.plan(
            after: current, in: [current, issue("c4", order: 4, label: "4")], probe: probe())
        #expect(gap.stop(after: current, isOnline: true) == .gap)

        let longGap = SeriesContinuationPlanner.plan(
            after: current, in: [current, issue("c40", order: 40, label: "40")], probe: probe())
        #expect(longGap.missing.isEmpty)
        #expect(longGap.stop(after: current, isOnline: true) == .gap)

        let special = SeriesContinuationPlanner.plan(
            after: current, in: [current, issue("c1.5", order: 1.5, label: "1.5")], probe: probe())
        #expect(special.stop(after: current, isOnline: true) == .special)

        let editions = SeriesContinuationPlanner.plan(
            after: current, in: [current, two, issue("c2-variant", order: 2, label: "2")], probe: probe())
        #expect(editions.hasAmbiguousEdition)
        #expect(editions.stop(after: current, isOnline: true) == .ambiguousEdition)

        let elsewhereOnly = SeriesContinuationPlanner.plan(
            after: current, in: [current, issue("c2-other", order: 2, label: "2", provider: elsewhere)], probe: probe())
        #expect(elsewhereOnly.stop(after: current, isOnline: true) == .newSource)

        let denied = SeriesContinuationPlanner.plan(
            after: current, in: [current, issue("c2-lost", order: 2, label: "2", provider: elsewhere)],
            probe: probe(reachable: [home]))
        #expect(denied.next == nil)
        #expect(denied.stop(after: current, isOnline: true) == .deniedAccess)

        let download = SeriesContinuationPlanner.plan(after: current, in: [current, two], probe: probe(downloads: true))
        #expect(download.stop(after: current, isOnline: true) == .requiredDownload)
    }

    @Test func aStartedCopyIsNotAnAmbiguousEdition() {
        let current = issue("c1", order: 1, label: "1")
        var started = issue("c2-started", order: 2, label: "2")
        started.ebookProgress = 0.4
        let plan = SeriesContinuationPlanner.plan(
            after: current, in: [current, issue("c2", order: 2, label: "2"), started], probe: probe())
        #expect(plan.next?.book.id == "c2-started")
        #expect(!plan.hasAmbiguousEdition)
    }

    @Test func openingPagePrefetchNeedsConsentAnOfferAndEveryPolicy() {
        let current = issue("c1", order: 1, label: "1")
        let two = issue("c2", order: 2, label: "2")
        let plan = SeriesContinuationPlanner.plan(after: current, in: [current, two], probe: probe())
        let allowed = ComicContinuationConditions(
            optedIn: true, offerShown: true, isOnline: true, allowsData: true,
            isLowPowerMode: false, isUnderThermalPressure: false, availableMemory: nil)
        func allows(_ plan: SeriesContinuation, _ change: (inout ComicContinuationConditions) -> Void = { _ in }) -> Bool {
            var conditions = allowed
            change(&conditions)
            return ComicContinuationPrefetchPolicy.allowsPrefetch(of: plan, after: current, conditions: conditions)
        }

        #expect(allows(plan))
        #expect(!allows(plan) { $0.optedIn = false })
        #expect(!allows(plan) { $0.offerShown = false })
        #expect(!allows(plan) { $0.isOnline = false })
        #expect(!allows(plan) { $0.allowsData = false })
        #expect(!allows(plan) { $0.isLowPowerMode = true })
        #expect(!allows(plan) { $0.isUnderThermalPressure = true })
        #expect(!allows(plan) { $0.availableMemory = ComicContinuationPrefetchPolicy.minimumAvailableMemory - 1 })
        #expect(allows(plan) { $0.availableMemory = ComicContinuationPrefetchPolicy.minimumAvailableMemory })

        let onDevice = SeriesContinuationPlanner.plan(after: current, in: [current, two], probe: probe(onDevice: ["c2"]))
        #expect(!allows(onDevice))
        let gap = SeriesContinuationPlanner.plan(
            after: current, in: [current, issue("c4", order: 4, label: "4")], probe: probe())
        #expect(!allows(gap))
        let download = SeriesContinuationPlanner.plan(after: current, in: [current, two], probe: probe(downloads: true))
        #expect(!allows(download))
    }

    @Test func entriesWithoutPositionsFollowTheGivenOrder() {
        var current = member("a", "1")
        current.seriesSequence = nil
        var next = member("b", "1")
        next.seriesSequence = nil
        var earlier = member("z", "1")
        earlier.seriesSequence = nil
        let plan = SeriesContinuationPlanner.plan(after: current, in: [earlier, current, next], probe: probe())
        #expect(plan.next?.book.id == "b")
    }

    @Test func otherEditionsOfTheFinishedPositionAreNotOffered() {
        let current = member("b1", "1")
        let sibling = member("b1-other", "1", provider: elsewhere)
        let audio = member("b2-audio", "2", type: .audiobook)
        let plan = SeriesContinuationPlanner.plan(after: current, in: [current, sibling, audio], probe: probe())
        #expect(plan.next == nil)
        #expect(plan.unavailable.map(\.label) == ["2"])
    }

    @Test func deliberateFinishIsLatchedUntilTheReaderLeavesTheEnd() {
        let start = Date(timeIntervalSince1970: 1_800_000_000)
        var tracker = ReaderCompletionTracker()
        #expect(!tracker.reachedEndDeliberately)
        #expect(tracker.record(progress: 0.9, movement: .pageTurn, at: start) == false)
        #expect(tracker.record(progress: 1, movement: .pageTurn, at: start + 30) == true)
        #expect(tracker.reachedEndDeliberately)
        #expect(tracker.record(progress: 0.97, movement: .jump, at: start + 40) == false)
        #expect(tracker.reachedEndDeliberately)
        #expect(tracker.record(progress: 0.5, movement: .jump, at: start + 50) == false)
        #expect(!tracker.reachedEndDeliberately)

        var jumped = ReaderCompletionTracker()
        #expect(jumped.record(progress: 1, movement: .jump, at: start) == false)
        #expect(!jumped.reachedEndDeliberately)
    }

    private func probe(
        onDevice: Set<String> = [],
        reachable: Set<UUID>? = nil,
        downloads: Bool = false
    ) -> SeriesContinuationProbe {
        let home = home
        return SeriesContinuationProbe(
            isOnDevice: { onDevice.contains($0.id) },
            canOpen: { book in reachable.map { $0.contains(book.providerId) } ?? true },
            needsDownload: { _ in downloads },
            sourceName: { $0.providerId == home ? "Home" : "Elsewhere" }
        )
    }

    private func member(_ id: String, _ sequence: String, provider: UUID? = nil, type: AppMediaType = .ebook) -> Book {
        var book = Book(
            id: id, title: "Volume \(sequence)", source: .audiobookshelf, mediaType: type, ebookFormat: "epub",
            providerId: provider ?? home)
        book.series = "Saga"
        book.seriesSequence = sequence
        return book
    }

    private func issue(
        _ id: String, order: Double, label: String, section: ComicSection = .issues, provider: UUID? = nil
    ) -> Book {
        var book = Book(
            id: id, title: "Issue \(label)", source: .komga, mediaType: .ebook, ebookFormat: "cbz",
            comicMetadata: ComicMetadata(seriesID: "s", section: section, issueLabel: label, issueOrder: order),
            providerId: provider ?? home)
        book.series = "Run"
        return book
    }
}
