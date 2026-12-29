import Foundation
import Testing

@testable import enve

@MainActor
struct PlayerChapterOutlineTests {
    private func chapters(_ titles: [String]) -> [Chapter] {
        titles.enumerated().map { index, title in
            Chapter(id: "\(index)", start: Double(index * 60), end: Double(index * 60 + 60), title: title, index: index)
        }
    }

    private func flattenedIndices(_ outline: PlayerChapterOutline) -> [Int] {
        outline.items.flatMap { item -> [Int] in
            switch item {
            case .chapter(let row): [row.index]
            case .group(let group): group.rows.map(\.index)
            }
        }
    }

    private func groupList(_ outline: PlayerChapterOutline) -> [PlayerChapterOutline.Group] {
        outline.items.compactMap { if case .group(let group) = $0 { group } else { nil } }
    }

    @Test func plainChaptersStayFlat() {
        let outline = PlayerChapterOutline(chapters: chapters(["Opening Credits", "Chapter 1", "", "Chapter 3"]))

        #expect(!outline.isNested)
        #expect(flattenedIndices(outline) == [0, 1, 2, 3])
        if case .chapter(let row) = outline.items[2] {
            #expect(row.title == "Chapter 3")
        } else {
            Issue.record("Expected a flat chapter row")
        }
    }

    @Test func headingRowsStartGroupsAndStayPlayable() {
        let source = chapters([
            "Opening Credits",
            "Part One",
            "Chapter 1",
            "Chapter 2",
            "Part Two: The Return",
            "Chapter 3",
            "Chapter 4",
        ])
        let outline = PlayerChapterOutline(chapters: source)
        let groups = groupList(outline)

        #expect(outline.isNested)
        #expect(flattenedIndices(outline) == Array(source.indices))
        #expect(groups.count == 2)
        #expect(groups[0].heading?.index == 1)
        #expect(groups[0].heading?.chapter == source[1])
        #expect(groups[0].members.map(\.index) == [2, 3])
        #expect(groups[1].title == "Part Two: The Return")
        #expect(groups[1].members.map(\.index) == [5, 6])
        #expect(outline.group(containing: 5)?.id == 4)
        #expect(outline.group(containing: 0) == nil)
    }

    @Test func headingNumbersAcceptRomanAndWrittenForms() {
        let roman = PlayerChapterOutline(chapters: chapters(["Book I", "Chapter 1", "Book II", "Chapter 2", "Book IV", "Chapter 3"]))
        #expect(groupList(roman).count == 3)

        let written = PlayerChapterOutline(
            chapters: chapters(["Part Twenty", "One", "Two", "Part Twenty-One", "Three", "Vol. 3", "Four"])
        )
        #expect(groupList(written).map(\.id) == [0, 3])
    }

    @Test func outermostHeadingLabelWins() {
        let outline = PlayerChapterOutline(
            chapters: chapters(["Book One", "Part One", "Chapter 1", "Part Two", "Chapter 2", "Book Two", "Part Three", "Chapter 3"])
        )
        let groups = groupList(outline)

        #expect(groups.map(\.title) == ["Book One", "Book Two"])
        #expect(groups[0].members.map(\.title) == ["Part One", "Chapter 1", "Part Two", "Chapter 2"])
    }

    @Test func repeatedDelimitedPrefixesGroupWithoutHeadingRows() {
        let source = chapters([
            "Part One > Chapter 1",
            "Part One > Chapter 2",
            "Part Two > Chapter 3",
            "Part Two > Chapter 4",
            "Afterword",
        ])
        let outline = PlayerChapterOutline(chapters: source)
        let groups = groupList(outline)

        #expect(flattenedIndices(outline) == Array(source.indices))
        #expect(groups.map(\.title) == ["Part One", "Part Two"])
        #expect(groups.allSatisfy { $0.heading == nil })
        #expect(groups[1].members.map(\.title) == ["Chapter 3", "Chapter 4"])
        #expect(groups[1].members.map(\.chapter) == [source[2], source[3]])
    }

    @Test func numberedLabelsSplitOnColonsAndDashes() {
        let outline = PlayerChapterOutline(
            chapters: chapters(["Book 1 - Arrival", "Book 1 - Departure", "Book 2: Storm", "Book 2: Calm"])
        )

        #expect(groupList(outline).map(\.title) == ["Book 1", "Book 2"])
    }

    @Test func incidentalMatchesStayFlat() {
        let cases: [[String]] = [
            ["Part 1", "Part 2", "Part 3", "Part 4"],
            ["Prologue", "Part One", "Chapter 1", "Chapter 2"],
            ["Part 1", "Chapter 1", "Part 1", "Chapter 2"],
            ["Book Club Interview", "Chapter 1", "Part of the Plan", "Chapter 2"],
            ["Dune - Chapter 1", "Dune - Chapter 2", "Dune - Chapter 3"],
            ["Chapter 1: Arrival", "Chapter 1: Arrival", "Chapter 2: Storm", "Chapter 2: Storm"],
            ["Love / Hate", "War / Peace", "Night / Day", "Chapter 4"],
            ["Interlude > A", "Interlude > B", "Coda > C", "Interlude > D"],
            ["Part Mix", "Chapter 1", "Part Did", "Chapter 2"],
        ]

        for titles in cases {
            let outline = PlayerChapterOutline(chapters: chapters(titles))
            #expect(!outline.isNested, "Unexpected grouping for \(titles)")
            #expect(flattenedIndices(outline) == Array(titles.indices))
        }
    }
}
