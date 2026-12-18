import Foundation
import Testing
@preconcurrency import ReadiumShared
@preconcurrency import ReadiumStreamer
@testable import enve

@MainActor
struct ReaderToolsTests {
    @Test func stillReaderStoryUsesUTF16Offsets() throws {
        let data = #"{"format":"still-reader-backup","version":1,"library":[{"kind":"story","title":"East","text":"🚉GoWest","chapters":[{"title":"First","start":0},{"title":"Last","start":4}]}]}"#
        let draft = try StillReaderStory.draft(from: Data(data.utf8))
        #expect(draft.chapters.map(\.body) == ["🚉Go", "West"])
        #expect(throws: StillReaderStory.ImportError.invalid) {
            try StillReaderStory.draft(from: Data(data.replacingOccurrences(of: ":4", with: ":1").utf8))
        }
    }

    @Test func placesAreBoundedAndIsolated() throws {
        let suite = UUID().uuidString
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = ReaderRecentPlaces(bookID: "a", defaults: defaults)
        for i in Array(0...10) + [6] {
            store.record(.init(locator: "\(i)", chapter: nil, progress: nil, visited: Date()))
        }
        #expect(ReaderRecentPlaces(bookID: "a", defaults: defaults).places.map(\.locator) == ["6","10","9","8","7","5","4","3"])
        #expect(ReaderRecentPlaces(bookID: "b", defaults: defaults).places.isEmpty)
    }

    @Test func pronunciationMapsLengthChangesToOriginalText() throws {
        let anchor = EbookTTSStartAnchor()
        let suite = UUID().uuidString
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let dictionary = ReaderPronunciations(bookID: "a", defaults: defaults)
        dictionary.save(.init(spelling: "NY", replacement: "New York"), forBook: false)
        dictionary.save(.init(spelling: "NY", replacement: "New Yawk", matchCase: true), forBook: true)
        dictionary.save(.init(spelling: "Station", replacement: "stop"), forBook: true)
        anchor.pronunciations = dictionary
        anchor.prepare(fragment: "NY Station")
        let slice = try #require(anchor.slice(for: "🚉 One. NY Station near Albany, ny."))
        #expect(slice.spoken == "New Yawk stop near Albany, New York.")
        for (spoken, original) in [("Yawk", "NY"), ("stop", "Station"), ("Albany", "Albany"), ("York", "ny")] {
            let range = try #require(slice.spoken.range(of: spoken))
            #expect(String(slice.original[slice.originalRange(for: range)]) == original)
        }
        dictionary.setRule(try #require(dictionary.shared.first).id, enabled: false)
        let restored = ReaderPronunciations(bookID: "a", defaults: defaults)
        #expect(restored.matcher.apply(to: "ny NY").text == "ny New Yawk")
        restored.setEnabled(false)
        #expect(restored.matcher.apply(to: "NY Station").text == "NY Station")
        let other = ReaderPronunciations(bookID: "b", defaults: defaults)
        #expect(other.matcher.apply(to: "NY Station").text == "New York Station")
    }

    @Test func copyAndFindUseTheOriginalChapter() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let source = try #require(URL(string: "https://www.royalroad.com/fiction/42/rivers"))
        let chapters = ["Orchard", "Bridge", "Station"].enumerated().map { index, title in
            WebStoryChapter(title: title, url: source.appendingPathComponent("chapter/\(index + 1)"))
        }
        let preview = WebStoryPreview(title: "Rivers", author: nil, siteName: "Royal Road", sourceURL: source,
            excerpt: "", wordCount: 0, chapters: chapters, currentChapterIndex: 0, isStoryIndex: true, isDirectFile: false,
            followSource: .royalRoad(fictionURL: source))
        let builder = try await WebStoryEPUBBuilder(directory: root, preview: preview)
        for chapter in chapters {
            try await builder.append(page: WebStoryPage(url: chapter.url, title: chapter.title,
                storyTitle: preview.title, author: nil, siteName: preview.siteName, language: "en",
                excerpt: "", html: "<p>Welcome to the \(chapter.title) on a summer morning.</p>",
                wordCount: 8, storyURL: source, chapters: []))
        }
        let file = try await builder.finish()
        let saved = try await SavedRoyalRoadStory.read(file: file, preview: preview)
        #expect(saved.manifest == builder.manifest)
        var reordered = chapters
        reordered.swapAt(0, 1)
        let changed = WebStoryPreview(title: preview.title, author: nil, siteName: preview.siteName, sourceURL: source,
            excerpt: "", wordCount: 0, chapters: reordered, currentChapterIndex: 0, isStoryIndex: true, isDirectFile: false,
            followSource: preview.followSource)
        await #expect(throws: WebStoryUpdateRejection.reorderedChapters) {
            try await SavedRoyalRoadStory.read(file: file, preview: changed)
        }
        let url = try #require(FileURL(url: file))
        let http = DefaultHTTPClient()
        let retriever = AssetRetriever(httpClient: http)
        let opener = PublicationOpener(
            parser: DefaultPublicationParser(httpClient: http, assetRetriever: retriever, pdfFactory: DefaultPDFDocumentFactory()),
            onCreatePublication: TokenSearchInstaller.publicationTransform
        )
        let asset = try await retriever.retrieve(url: url).get()
        let publication = try await opener.open(asset: asset, allowUserInteraction: false).get()
        let text = try await ReaderCopySheet.extract(publication, range: 1..<2)
        #expect(text.contains("the Bridge"))
        #expect(!text.contains("Orchard"))
        #expect(!text.contains("Station"))
        let full = try await ReaderCopySheet.extract(publication, range: 0..<3)
        #expect(full.contains("the Orchard"))
        #expect(full.contains("the Station"))
        let service = try #require(publication.findService(SearchService.self))
        let iterator = try await service.search(query: "Bridge", options: nil).get()
        let results = try await iterator.next().get()
        let hit = try #require(results?.locators.first)
        #expect(hit.href.string.hasSuffix("chapter-2.xhtml"))
        let revised = root.appendingPathComponent("next")
        try FileManager.default.createDirectory(at: revised, withIntermediateDirectories: true)
        let next = try await WebStoryEPUBBuilder(directory: revised, preview: preview, identifier: saved.manifest.identifier)
        try await next.carry(from: file, manifest: saved.manifest)
        try await next.append(title: "River", bodyXHTML: "<p>The river changes.</p>", language: "en",
                              sourceID: "four", url: source.appendingPathComponent("chapter/4"))
        let revision = try await next.finish()
        try await WebStoryRevisionValidator.validate(revision, manifest: next.manifest)
        let nextURL = try #require(FileURL(url: revision))
        let nextAsset = try await retriever.retrieve(url: nextURL).get()
        let updated = try await opener.open(asset: nextAsset, allowUserInteraction: false).get()
        #expect(updated.readingOrder.count == 4)
        #expect(updated.metadata.identifier == publication.metadata.identifier)
        let restored = try #require(updated.content(from: hit)?.iterator())
        let paragraph = try await restored.next()
        #expect(paragraph?.locator.href == hit.href)
        #expect(try await ReaderCopySheet.extract(updated, range: 1..<2) == text)
    }
}
