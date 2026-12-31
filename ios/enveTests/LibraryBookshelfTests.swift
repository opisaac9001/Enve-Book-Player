import CoreGraphics
import Foundation
import Testing

@testable import enve

@MainActor
struct LibraryBookshelfTests {
    private let providerId = UUID(uuidString: "11111111-2222-3333-4444-555555555555")!

    private func audiobook(
        _ id: String,
        listened: TimeInterval = 0,
        finished: Bool = false,
        touched: Date = Date(timeIntervalSince1970: 0)
    ) -> Book {
        Book(
            id: id, title: "Book \(id)", duration: 1_000, mediaType: .audiobook,
            currentTime: listened, isFinished: finished, lastUpdate: touched, providerId: providerId
        )
    }

    private func ebook(
        _ id: String,
        read: Double? = nil,
        finished: Bool = false,
        touched: Date = Date(timeIntervalSince1970: 0)
    ) -> Book {
        Book(
            id: id, title: "Book \(id)", mediaType: .ebook, ebookProgress: read,
            isFinished: finished, lastUpdate: touched, providerId: providerId
        )
    }

    private func single(_ book: Book) -> [Book] { [book] }

    @Test func progressSeparatesReadingListeningBothAndFinished() {
        let untouched = LibraryBookshelfProgress(members: [audiobook("a")])
        let listening = LibraryBookshelfProgress(members: [audiobook("a", listened: 370)])
        let reading = LibraryBookshelfProgress(members: [ebook("e", read: 0.42)])
        let both = LibraryBookshelfProgress(members: [audiobook("a", listened: 370), ebook("e", read: 0.42)])
        let finished = LibraryBookshelfProgress(members: [audiobook("a", listened: 1_000, finished: true)])
        let partial = LibraryBookshelfProgress(members: [audiobook("a", listened: 1_000, finished: true), ebook("e", read: 0.42)])
        #expect(partial.kind == .reading)
        #expect(partial.isInProgress)
        #expect(partial.accessibilityLabel == "Reading 42 percent")

        #expect(untouched.kind == .unstarted)
        #expect(untouched.accessibilityLabel == nil)
        #expect(!untouched.isInProgress)
        #expect(listening.kind == .listening)
        #expect(listening.accessibilityLabel == "Listening 37 percent")
        #expect(reading.kind == .reading)
        #expect(reading.accessibilityLabel == "Reading 42 percent")
        #expect(both.kind == .both)
        #expect(both.reading == 0.42)
        #expect(both.listening == 0.37)
        #expect(both.accessibilityLabel == "Reading 42 percent, listening 37 percent")
        #expect(finished.kind == .finished)
        #expect(!finished.isInProgress)
        #expect(finished.accessibilityLabel == "Finished")
    }

    @Test func aPairedFormatStartedInOneFormatReportsOnlyThatFormat() {
        let progress = LibraryBookshelfProgress(members: [audiobook("a"), ebook("e", read: 0.1)])

        #expect(progress.kind == .reading)
        #expect(progress.listening == nil)
        #expect(progress.accessibilityLabel == "Reading 10 percent")
    }

    @Test func rowsKeepTheirIdentityWhenAnotherPageArrives() {
        let firstPage = (0..<10).map { audiobook("\($0)") }
        let nextPage = (10..<17).map { audiobook("\($0)") }
        let before = LibraryBookshelfPlan.rows(of: firstPage, capacity: 4)
        let after = LibraryBookshelfPlan.rows(of: firstPage + nextPage, capacity: 4)

        #expect(before.map(\.range) == [0..<4, 4..<8, 8..<10])
        #expect(before.map(\.id) == [firstPage[0], firstPage[4], firstPage[8]].map(\.uniqueId))
        #expect(Array(after.prefix(2)) == Array(before.prefix(2)))
        #expect(after.map(\.id).prefix(3) == before.map(\.id).prefix(3))
        #expect(after.last?.range == 16..<17)
        #expect(LibraryBookshelfPlan.rows(of: [], capacity: 4).isEmpty)
        #expect(LibraryBookshelfPlan.rows(of: firstPage, capacity: 0).count == firstPage.count)
    }

    @Test func aFeaturedBookOutranksRecentActivity() {
        let recent = audiobook("recent", listened: 200, touched: Date(timeIntervalSince1970: 900))
        let featured = audiobook("featured")
        let row = [audiobook("first"), recent, featured]

        let pick = LibraryBookshelfPlan.faceOutID(in: row, featuredIDs: [featured.uniqueId], members: single)

        #expect(pick == featured.uniqueId)
        #expect(LibraryBookshelfPlan.faceOutID(
            in: row, featuredIDs: [featured.uniqueId, recent.uniqueId], members: single
        ) == recent.uniqueId)
    }

    @Test func theMostRecentUnfinishedBookFacesOutWhenNothingIsFeatured() {
        let older = audiobook("older", listened: 200, touched: Date(timeIntervalSince1970: 100))
        let newer = ebook("newer", read: 0.3, touched: Date(timeIntervalSince1970: 500))
        let finished = audiobook("finished", listened: 1_000, finished: true, touched: Date(timeIntervalSince1970: 900))
        let untouched = audiobook("untouched", touched: Date(timeIntervalSince1970: 950))
        let row = [older, finished, untouched, newer]

        #expect(LibraryBookshelfPlan.faceOutID(in: row, featuredIDs: [], members: single) == newer.uniqueId)
    }

    @Test func recentActivityCountsEveryFormatOfAPairedBook() {
        let paired = audiobook("paired", touched: Date(timeIntervalSince1970: 10))
        let companion = ebook("paired-ebook", read: 0.5, touched: Date(timeIntervalSince1970: 800))
        let other = audiobook("other", listened: 100, touched: Date(timeIntervalSince1970: 400))

        let pick = LibraryBookshelfPlan.faceOutID(in: [other, paired], featuredIDs: []) { book in
            book.uniqueId == paired.uniqueId ? [paired, companion] : [book]
        }

        #expect(pick == paired.uniqueId)
    }

    @Test func theFallbackPickIgnoresOrderAndSurvivesRelaunch() {
        let row = (0..<6).map { audiobook("\($0)") }
        let pick = LibraryBookshelfPlan.faceOutID(in: row, featuredIDs: [], members: single)

        #expect(pick != nil)
        #expect(LibraryBookshelfPlan.faceOutID(in: row.reversed(), featuredIDs: [], members: single) == pick)
        #expect(LibraryBookshelfPlan.faceOutID(in: [], featuredIDs: [], members: single) == nil)
        // FNV-1a reference vectors; a per-launch hash would reshuffle the shelf.
        #expect(LibraryBookshelfPlan.stableHash("") == 0xcbf2_9ce4_8422_2325)
        #expect(LibraryBookshelfPlan.stableHash("a") == 0xaf63_dc4c_8601_ec8c)
    }

    @Test func spineStylesAreStableAndWithinTheirRanges() {
        for index in 0..<200 {
            let style = LibraryBookshelfSpineStyle(seed: "book-\(index)")
            #expect(style == LibraryBookshelfSpineStyle(seed: "book-\(index)"))
            #expect((0..<LibraryBookshelfSpineStyle.clothCount).contains(style.clothIndex))
            #expect((0.819...1.221).contains(style.widthWeight))
            #expect((0.799...1.001).contains(style.heightFraction))
        }
        let cloths = Set((0..<200).map { LibraryBookshelfSpineStyle(seed: "book-\($0)").clothIndex })
        #expect(cloths.count > 6)
    }

    @Test func authorMarksUseTheFirstAuthorsSurnameAndInitials() {
        #expect(LibraryBookshelfAuthorMark.surname("Ursula K. Le Guin") == "Le Guin")
        #expect(LibraryBookshelfAuthorMark.initials("Ursula K. Le Guin") == "UG")
        #expect(LibraryBookshelfAuthorMark.surname("Tolkien, J. R. R.") == "Tolkien")
        #expect(LibraryBookshelfAuthorMark.initials("Tolkien, J. R. R.") == "JT")
        #expect(LibraryBookshelfAuthorMark.surname("Neil Gaiman, Terry Pratchett") == "Gaiman")
        #expect(LibraryBookshelfAuthorMark.initials("Neil Gaiman & Terry Pratchett") == "NG")
        #expect(LibraryBookshelfAuthorMark.surname("Martin Luther King, Jr.") == "King")
        #expect(LibraryBookshelfAuthorMark.initials("Octavia E. Butler") == "OEB")
        #expect(LibraryBookshelfAuthorMark.surname("Homer") == "Homer")
        #expect(LibraryBookshelfAuthorMark.surname("  ") == nil)
        #expect(LibraryBookshelfAuthorMark.initials(nil) == nil)
    }

    @Test func metricsAdaptCapacityToWidthStyleAndTextSize() {
        let phone = LibraryBookshelfMetrics(width: 390, isAccessibilitySize: false)
        let tablet = LibraryBookshelfMetrics(width: 1_024, isAccessibilitySize: false)
        let largeText = LibraryBookshelfMetrics(width: 390, isAccessibilitySize: true)

        #expect(phone.capacity(for: .spines) == 10)
        #expect(phone.capacity(for: .mixed) == 7)
        #expect(tablet.capacity(for: .spines) > phone.capacity(for: .spines))
        #expect(tablet.spineHeight > phone.spineHeight)
        #expect(largeText.spineWidth >= 44)
        #expect(largeText.capacity(for: .spines) < phone.capacity(for: .spines))
        #expect(LibraryBookshelfMetrics(width: 120, isAccessibilitySize: true).capacity(for: .mixed) >= 2)
        #expect(LibraryBookshelfMetrics(width: 120, isAccessibilitySize: true).capacity(for: .spines) >= 3)
    }

    @Test func spinesFillAFullRowAndNeverOverflowAShortOne() {
        let metrics = LibraryBookshelfMetrics(width: 390, isAccessibilitySize: false)
        let slots = metrics.capacity(for: .spines)
        let heavy = Array(repeating: CGFloat(1.22), count: slots)
        let light = Array(repeating: CGFloat(0.82), count: slots)
        let gaps = CGFloat(slots - 1) * metrics.spineGap

        let heavyWidths = metrics.spineWidths(weights: heavy, slots: slots, available: metrics.interiorWidth)
        let lightWidths = metrics.spineWidths(weights: light, slots: slots, available: metrics.interiorWidth)
        let shortWidths = metrics.spineWidths(weights: [1, 1], slots: slots, available: metrics.interiorWidth)

        #expect(abs(heavyWidths.reduce(0, +) + gaps - metrics.interiorWidth) < 0.001)
        #expect(lightWidths.reduce(0, +) + gaps <= metrics.interiorWidth)
        #expect(shortWidths == [shortWidths[0], shortWidths[0]])
        #expect(abs(shortWidths[0] - (metrics.interiorWidth - gaps) / CGFloat(slots)) < 0.001)
        #expect(metrics.spineWidths(weights: [], slots: slots, available: metrics.interiorWidth).isEmpty)
    }

    @Test func ribbonsLengthenWithProgressAndAlwaysFitTheirSymbol() {
        let short = LibraryBookshelfRibbonMetrics.length(fraction: 0, stripWidth: 12, maximum: 44)
        let half = LibraryBookshelfRibbonMetrics.length(fraction: 0.5, stripWidth: 12, maximum: 44)
        let full = LibraryBookshelfRibbonMetrics.length(fraction: 3, stripWidth: 12, maximum: 44)

        #expect(short >= 12 * 1.9 - 0.001)
        #expect(short < half)
        #expect(half < full)
        #expect(abs(full - 44) < 0.001)
        #expect(LibraryBookshelfRibbonMetrics.length(fraction: 1, stripWidth: 40, maximum: 30) == 30)
    }

    @Test func preferencesPersistPerDefaultsSuiteAndDefaultToMixed() throws {
        let defaults = try isolatedDefaults()
        let otherProfile = try isolatedDefaults()
        let store = LibraryBookshelfPreferencesStore(defaults: defaults)

        #expect(store.style == .mixed)
        #expect(store.featuredIDs.isEmpty)

        store.select(.spines)
        store.setFeatured(true, bookID: "one")
        store.setFeatured(true, bookID: "two")
        store.setFeatured(false, bookID: "one")

        let reopened = LibraryBookshelfPreferencesStore(defaults: defaults)
        #expect(reopened.style == .spines)
        #expect(reopened.featuredIDs == ["two"])
        #expect(reopened.isFeatured("two"))
        #expect(!reopened.isFeatured("one"))
        #expect(LibraryBookshelfPreferencesStore(defaults: otherProfile).featuredIDs.isEmpty)
        #expect(LibraryBookshelfPreferencesStore(defaults: otherProfile).style == .mixed)
    }

    @Test func theShelfLayoutPersistsWithoutChangingTheListDefault() throws {
        let defaults = try isolatedDefaults()

        #expect(LibraryBrowsePreferences.load(media: .all, source: .all, defaults: defaults).layout == .list)

        LibraryBrowsePreferences.save(layout: .shelf, media: .all, source: .all, defaults: defaults)

        #expect(LibraryBrowsePreferences.load(media: .all, source: .all, defaults: defaults).layout == .shelf)
        #expect(LibraryBrowsePreferences.load(media: .comics, source: .all, defaults: defaults).layout == .shelf)
    }

    private func isolatedDefaults() throws -> UserDefaults {
        let suite = "LibraryBookshelfTests.\(UUID().uuidString)"
        return try #require(UserDefaults(suiteName: suite))
    }
}
