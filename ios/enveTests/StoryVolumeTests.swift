#if os(iOS)
import Foundation
import Testing
@testable import enve

@Suite
struct StoryVolumeTests {
    private func mark(_ kind: String, _ id: String, chapter: String, quote: String, before: String = "", note: String = "", modified: Int64 = 1) -> StoryMark {
        StoryMark(id: id, kind: kind, chapter: chapter, fraction: 0.1, percent: 0.1, quote: quote, before: before, after: "",
                  note: note, title: "", color: "", modified: modified)
    }

    private func story(_ id: String, title: String, chapters: [(String, String)], marks: [StoryMark] = []) -> PortableStory {
        PortableStory(
            id: id, title: title, author: "Enve Tests",
            chapters: chapters.map { StorySection(id: $0.0, title: "Chapter \($0.0)", text: $0.1, url: nil, local: false) },
            follow: nil, marks: marks,
            rules: [StoryRule(id: "b297bcab-2d71-4317-9375-1dd3f8973599", from: "Dr.", to: "Doctor", matchCase: true, enabled: true)],
            modified: 1, cover: nil, source: "https://example.com/story"
        )
    }

    private var lantern: PortableStory {
        story("book:6a0e3a5c-9d0b-4d7e-8a51-2f3c4b5d6e7f", title: "Lantern", chapters: [
            ("c1", "The gate opened at dawn.\n\nNext Chapter"),
            ("c2", "Across the willow bridge stood a lantern.\n\nA/N: thanks for reading"),
            ("c3", "The keeper slept until noon."),
        ], marks: [
            mark("progress", "progress", chapter: "c2", quote: "willow bridge", before: "Across the ", modified: 5),
            mark("note", "b297bcab-2d71-4317-9375-1dd3f8973512", chapter: "c3", quote: "keeper slept", before: "The ", note: "Lazy"),
        ])
    }

    @Test func copyRekeysEveryIdentifierAndKeepsTheOriginal() throws {
        let original = lantern
        let copy = try StoryVolume.copy(original, title: "Lantern (Edited)", author: "Someone", cover: nil)
        #expect(original == lantern)
        #expect(copy.id != original.id && copy.id.hasPrefix("book:"))
        #expect(copy.follow == nil)
        #expect(Set(copy.chapters.map(\.id)).isDisjoint(with: original.chapters.map(\.id)))
        #expect(copy.chapters.allSatisfy { $0.id.hasPrefix("local-") && $0.local })
        #expect(copy.marks.count == 2)
        #expect(copy.marks.first { $0.kind == "progress" }?.id == "progress")
        #expect(copy.marks.first { $0.kind == "note" }?.id != original.marks[1].id)
        #expect(copy.marks.allSatisfy { mark in copy.chapters.contains { $0.id == mark.chapter } })
        #expect(copy.rules.first?.id != original.rules.first?.id)
        #expect(try StoryVolume.copy(original, title: "Lantern (Edited)", author: "", cover: nil, id: copy.id).marks.map(\.id) == copy.marks.map(\.id))
    }

    @Test func mergeKeepsNewestPositionAndRetainsOthersAsBookmarks() throws {
        var second = story("book:7b1f4b6d-0e1c-4e8f-9b62-3a4d5c6e7f80", title: "Lantern II", chapters: [("c1", "A second night fell.")],
                           marks: [mark("progress", "progress", chapter: "c1", quote: "second night", before: "A ", modified: 9)])
        second.cover = Data([1, 2, 3]).base64EncodedString()
        let merged = try StoryVolume.merge([lantern, second], title: "Collected")
        #expect(merged.chapters.count == 4)
        #expect(merged.cover == second.cover)
        let progress = merged.marks.filter { $0.kind == "progress" }
        #expect(progress.count == 1)
        #expect(progress.first?.quote == "second night")
        #expect(merged.marks.contains { $0.kind == "bookmark" && $0.quote == "willow bridge" && $0.title.contains("Lantern") })
        #expect(merged.rules.count == 1)
        #expect((progress.first?.percent ?? 0) > 0.5)
    }

    @Test func splitSendsAnnotationsToTheirVolume() throws {
        let volumes = try StoryVolume.split(lantern, starts: [2])
        #expect(volumes.count == 2)
        #expect(volumes[0].chapters.count == 2 && volumes[1].chapters.count == 1)
        #expect(volumes[0].marks.map(\.kind) == ["progress"])
        #expect(volumes[1].marks.map(\.note) == ["Lazy"])
        #expect(volumes[1].title == "Lantern · Volume 2")
        #expect(Set(volumes.map(\.id)).count == 2)
        #expect(throws: StoryTransferError.self) { try StoryVolume.split(lantern, starts: [0]) }
    }

    @Test func cleanupRemovesNavigationAndNotesButProtectsMovedPassages() throws {
        var source = lantern
        source.marks.append(mark("highlight", "b297bcab-2d71-4317-9375-1dd3f8973513", chapter: "c1", quote: "Next Chapter"))
        let copy = try StoryVolume.copy(source, title: "Clean", author: "", cover: nil)
        let result = StoryVolume.clean(copy, StoryVolumeCleanup(recurringLines: false, navigation: true, authorNotes: true))
        #expect(result.protectedChapters == ["Chapter c1"])
        #expect(result.story.chapters[0].text == copy.chapters[0].text)
        #expect(result.story.chapters[1].text == "Across the willow bridge stood a lantern.")
        #expect(result.story.marks.first { $0.kind == "progress" }?.quote == "willow bridge")
        #expect(StoryVolume.clean(copy, StoryVolumeCleanup()).story == copy)
    }

    @Test func recurringBannersAreRemovedOnlyWhenTheyRepeat() {
        let banner = "Read this story on Example Fiction"
        let source = story("book:8c2a5c7e-1f2d-4a9b-8c73-4b5e6d7f8091", title: "Banners", chapters: [
            ("c1", "\(banner)\n\nOne."), ("c2", "\(banner)\n\nTwo."), ("c3", "\(banner)\n\nThree."), ("c4", "Four."),
        ])
        let result = StoryVolume.clean(source, StoryVolumeCleanup(recurringLines: true))
        #expect(result.story.chapters.map(\.text) == ["One.", "Two.", "Three.", "Four."])
    }

    @Test func duplicatesAreReclaimableOnlyWhenTheirReadingDataIsCovered() throws {
        let keeper = lantern
        var plain = try StoryVolume.copy(keeper, title: "Lantern copy", author: "", cover: nil)
        plain.marks = []
        var annotated = try StoryVolume.copy(keeper, title: "Lantern notes", author: "", cover: nil)
        annotated.marks.append(mark("bookmark", "b297bcab-2d71-4317-9375-1dd3f8973514", chapter: annotated.chapters[0].id, quote: "gate"))
        #expect(StoryVolume.isCovered(plain, by: keeper))
        #expect(!StoryVolume.isCovered(annotated, by: keeper))
        let entries = StoryManagement.analyze([keeper, plain, annotated], sizes: [plain.id: 2048])
        #expect(entries.first { $0.id == annotated.id }?.duplicateOf == nil)
        #expect(entries.first { $0.id == annotated.id }?.canReclaim == false)
        #expect(entries.first { $0.id == keeper.id }?.duplicateOf == "Lantern notes")
        #expect(entries.first { $0.id == plain.id }?.canReclaim == true)
        #expect(entries.first { $0.id == plain.id }?.bytes == 2048)
        #expect(entries.first { $0.id == plain.id }?.sharedChapters == 3)
    }
}
#endif
