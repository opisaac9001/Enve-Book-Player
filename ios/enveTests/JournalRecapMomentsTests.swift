import Foundation
import Testing

@testable import enve

@MainActor
struct JournalRecapMomentsTests {
    private let utc: Calendar = {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        return calendar
    }()

    @Test func picksOneMomentOfEachKindFromTheMonth() {
        let november = JournalRecapPeriod.containing(date("2026-11-15T12:00:00Z"), scope: .month, calendar: utc)
        let artifacts = JournalRecapArtifacts(
            annotations: ["book": [
                ReaderAnnotation(id: "plain", bookId: "book", text: "Later   plain\nline", createdAt: date("2026-11-20T00:00:00Z")),
                ReaderAnnotation(id: "noted", bookId: "book", text: "Noted line", note: "Loved this", createdAt: date("2026-11-02T00:00:00Z")),
                ReaderAnnotation(id: "october", bookId: "book", text: "Earlier", note: "Old", createdAt: date("2026-10-31T23:59:59Z")),
                ReaderAnnotation(id: "placeholder", bookId: "book", text: "Remote", note: "x", createdAt: date("2026-11-03T00:00:00Z"), isRemotePlaceholder: true),
            ]],
            bookmarks: ["audio": [
                Bookmark(id: "ebook", bookId: "audio", position: 0.5, title: "Page", timestamp: date("2026-11-25T00:00:00Z"), mediaType: .ebook),
                Bookmark(id: "listen", bookId: "audio", position: 3_725, title: "Bookmark", timestamp: date("2026-11-10T00:00:00Z"), chapterTitle: "Chapter 4"),
            ]],
            words: [
                VocabEntry(id: "new", bookStableId: "book", word: "liminal", sentence: "", lookedUpAt: date("2026-11-28T00:00:00Z")),
                VocabEntry(id: "studied", bookStableId: "book", word: " sonder ", sentence: "", lookedUpAt: date("2026-11-05T00:00:00Z"), reviewStreak: 3),
                VocabEntry(id: "december", bookStableId: "book", word: "later", sentence: "", lookedUpAt: date("2026-12-01T00:00:00Z"), reviewStreak: 9),
            ]
        )

        let moments = JournalInsightsPolicy.moments(artifacts, period: november)
        #expect(moments.map(\.kind) == [.passage, .bookmark, .word])
        #expect(moments.map(\.sourceID) == ["noted", "listen", "studied"])
        #expect(moments[1].text == "Chapter 4")
        #expect(moments[1].position == 3_725)
        #expect(moments[1].shareLine == "Listening bookmark: Chapter 4")
        #expect(moments[2].text == "sonder")
    }

    @Test func passagesAreCollapsedAndYearRecapsHaveNoMoments() throws {
        let november = JournalRecapPeriod.containing(date("2026-11-15T12:00:00Z"), scope: .month, calendar: utc)
        let long = String(repeating: "word ", count: 100)
        let artifacts = JournalRecapArtifacts(
            annotations: ["book": [ReaderAnnotation(id: "a", bookId: "book", text: "  \n" + long, createdAt: date("2026-11-02T00:00:00Z"))]]
        )
        let passage = try #require(JournalInsightsPolicy.moments(artifacts, period: november).first)
        #expect(passage.text.hasSuffix("…"))
        #expect(!passage.text.contains("\n"))
        #expect(passage.shareLine.hasPrefix("Favorite passage: \u{201C}word word"))

        let year = JournalRecapPeriod.containing(date("2026-11-15T12:00:00Z"), scope: .year, calendar: utc)
        #expect(JournalInsightsPolicy.moments(artifacts, period: year).isEmpty)
    }

    @Test func passagesAndWordsKeepTheirExactReaderLocation() throws {
        let november = JournalRecapPeriod.containing(date("2026-11-15T12:00:00Z"), scope: .month, calendar: utc)
        let ebook = Book(id: "ebook", title: "Paper", source: .audiobookshelf, mediaType: .ebook)
        let audio = Book(id: "audio", title: "Spoken", source: .audiobookshelf, mediaType: .audiobook)
        var artifacts = JournalRecapArtifacts(
            annotations: ["paper": [ReaderAnnotation(id: "a", bookId: "paper", locator: "{\"href\":\"ch3.xhtml\"}", text: "Line", createdAt: date("2026-11-02T00:00:00Z"))]],
            bookmarks: ["spoken": [Bookmark(id: "b", bookId: "spoken", position: 90, title: "Mark", timestamp: date("2026-11-03T00:00:00Z"))]],
            words: [VocabEntry(id: "w", bookStableId: "paper", word: "sonder", sentence: "", locator: "{\"href\":\"ch4.xhtml\"}", lookedUpAt: date("2026-11-04T00:00:00Z"))],
            books: ["paper": ebook, "spoken": audio]
        )
        let moments = JournalInsightsPolicy.moments(artifacts, period: november)
        #expect(moments.map(\.readerLocator) == ["{\"href\":\"ch3.xhtml\"}", nil, "{\"href\":\"ch4.xhtml\"}"])
        #expect(moments[1].book?.title == "Spoken")

        artifacts.books["paper"] = audio
        #expect(JournalInsightsPolicy.moments(artifacts, period: november).allSatisfy { $0.readerLocator == nil })
        artifacts.books["paper"] = ebook
        artifacts.annotations["paper"]?[0].locator = ""
        #expect(try #require(JournalInsightsPolicy.moments(artifacts, period: november).first).readerLocator == nil)
    }

    @Test func emptyArtifactsProduceNoMoments() {
        let november = JournalRecapPeriod.containing(date("2026-11-15T12:00:00Z"), scope: .month, calendar: utc)
        #expect(JournalInsightsPolicy.moments(JournalRecapArtifacts(), period: november).isEmpty)
    }

    private func date(_ string: String) -> Date { ISO8601DateFormatter().date(from: string)! }
}
