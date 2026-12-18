import Foundation
import Testing
@testable import enve

@MainActor
struct FolderImportPlanTests {
    private func plan(_ files: [String], existing: [String] = []) -> FolderImportPlan {
        FolderImportPlan.make(
            rootName: "Library",
            relativeFiles: files,
            existingTitles: existing,
            isAudio: { ["mp3", "m4b"].contains($0) },
            isEbook: { ["epub", "pdf"].contains($0) }
        )
    }

    @Test func nestedFoldersBecomeShelves() {
        let result = plan([
            "Fantasy/Dune_Messiah/01.mp3",
            "Fantasy/Dune_Messiah/02.mp3",
            "Fantasy/Hobbit.epub",
            "Loose.pdf",
            "Sci-Fi/Space/Solaris.epub",
        ])

        #expect(result.shelves.map(\.name) == ["Library", "Fantasy", "Sci-Fi / Space"])
        let fantasy = result.shelves[1]
        #expect(fantasy.items.map(\.title) == ["Dune Messiah", "Hobbit"])
        #expect(fantasy.items[0].kind == .audiobook)
        #expect(fantasy.items[0].relativeFiles == ["Fantasy/Dune_Messiah/01.mp3", "Fantasy/Dune_Messiah/02.mp3"])
    }

    @Test func rootAudioUsesRootNameAsBook() {
        let result = plan(["01.mp3", "02.mp3"])

        #expect(result.shelves.count == 1)
        #expect(result.shelves[0].items.map(\.title) == ["Library"])
    }

    @Test func duplicatesAgainstLibraryAndWithinFolder() {
        let result = plan(["A/Émma.epub", "B/emma.pdf", "B/Persuasion.epub"], existing: ["PERSUASION"])

        #expect(result.duplicates.map(\.id) == ["B/emma.pdf", "B/Persuasion.epub"])
        #expect(result.items.filter { !$0.isDuplicate }.map(\.id) == ["A/Émma.epub"])
    }

    @Test func discFoldersCombineIntoOneBookInDiscOrder() {
        let result = plan([
            "Fiction/Middlemarch/Disc 10/01.mp3",
            "Fiction/Middlemarch/CD2/01.mp3",
            "Fiction/Middlemarch/disc_1/02.mp3",
            "Fiction/Middlemarch/disc_1/01.mp3",
            "Fiction/Middlemarch/Intro.mp3",
        ])

        #expect(result.shelves.map(\.name) == ["Fiction"])
        let book = result.shelves[0].items
        #expect(book.map(\.title) == ["Middlemarch"])
        #expect(book[0].discs == 3)
        #expect(book[0].spansFolders)
        #expect(book[0].relativeFiles == [
            "Fiction/Middlemarch/Intro.mp3",
            "Fiction/Middlemarch/disc_1/01.mp3",
            "Fiction/Middlemarch/disc_1/02.mp3",
            "Fiction/Middlemarch/CD2/01.mp3",
            "Fiction/Middlemarch/Disc 10/01.mp3",
        ])
    }

    @Test func rootDiscFoldersUseRootName() {
        let result = plan(["Disc 1/01.mp3", "Disc 2/01.mp3"])

        #expect(result.shelves.map(\.name) == ["Library"])
        #expect(result.items.map(\.title) == ["Library"])
        #expect(result.items[0].discs == 2)
    }

    @Test func discNumberRecognisesOnlyDiscFolders() {
        #expect(FolderImportPlan.discNumber("Disc 1") == 1)
        #expect(FolderImportPlan.discNumber("CD02") == 2)
        #expect(FolderImportPlan.discNumber("disk-3 - The Return") == 3)
        #expect(FolderImportPlan.discNumber("Discworld 1") == nil)
        #expect(FolderImportPlan.discNumber("CD1a") == nil)
        #expect(FolderImportPlan.discNumber("Chapter 1") == nil)
        #expect(FolderImportPlan.discNumber("Disc 1234") == nil)
    }

    @Test func stagedNamesPreserveCombinedOrder() {
        let names = (0..<12).map { FolderImportPlan.stagedFileName(index: $0, relativePath: "Book/Disc \($0)/track.mp3") }
        #expect(names.first == "001 track.mp3")
        #expect(names == names.sorted { $0.localizedStandardCompare($1) == .orderedAscending })
    }

    @Test func singleFolderBookDoesNotSpanFolders() {
        let result = plan(["Fantasy/Dune/01.mp3", "Fantasy/Dune/02.mp3"])

        #expect(result.items[0].discs == 0)
        #expect(!result.items[0].spansFolders)
    }

    @Test func skippedFilesAreReported() {
        let result = plan(["cover.jpg", "Pack.zip", "Books/.Draft.epub.icloud", ".DS_Store"])

        #expect(result.shelves.isEmpty)
        #expect(result.skipped.map(\.reason) == [.notDownloaded, .unsupported, .archive])
    }
}
