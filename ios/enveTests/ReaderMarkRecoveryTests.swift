import Foundation
@preconcurrency import ReadiumShared
@preconcurrency import ReadiumStreamer
import Testing
@testable import enve

@MainActor
struct ReaderMarkRecoveryTests {
    @Test func revisionsStayBoundToOriginalMarks() throws {
        let suite = UUID().uuidString
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        func session(_ revision: String, book: String = "a", readOnly: Bool = false) -> ReaderMarkRecovery {
            ReaderMarkRecovery(revision: revision, bookID: book, defaults: defaults, readOnly: readOnly, hrefs: ["text/p1.xhtml"])
        }
        let original = #"{"href":"text/p1.xhtml","locations":{"fragments":["sentence-1"]}}"#
        let missing = #"{"href":"removed.xhtml"}"#
        let preview = session("preview", readOnly: true)
        #expect(!preview.needsRecovery(original))
        let first = session("first")
        #expect(!first.needsRecovery(original))
        #expect(first.needsRecovery(missing))
        let saved = first.stamp(original, anchor: #"{"text":{"highlight":"The moon was high."}}"#)
        #expect(!first.needsRecovery(saved))
        let next = session("reordered")
        #expect(next.needsRecovery(saved))
        #expect(next.needsRecovery(original))
        #expect(!next.needsRecovery(next.stamp(original)))
        #expect(!session("reordered", book: "b").needsRecovery(original))
        #expect(session("reordered").needsRecovery(original))
        #expect(!session("first").needsRecovery(original))
        #expect(ReaderMarkRecovery.Quote(locatorJSON: saved, selectedText: nil)?.query == "The moon was high.")
        #expect(ReaderMarkRecovery.Quote(locatorJSON: original, selectedText: nil) == nil)
        #expect(ReaderMarkRecovery.Quote(locatorJSON: original, selectedText: "the") == nil)
    }

    @Test func repeatedSentenceNeedsContextAcrossChapters() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let source = try #require(URL(string: "https://example.org/book"))
        let chapters = ["Orchard", "Bridge"].map { WebStoryChapter(title: $0, url: source.appendingPathComponent($0)) }
        let preview = WebStoryPreview(
            title: "Rivers", author: nil, siteName: "Reader", sourceURL: source, excerpt: "", wordCount: 0,
            chapters: chapters, currentChapterIndex: 0, isStoryIndex: true, isDirectFile: false, followSource: nil
        )
        let builder = try await WebStoryEPUBBuilder(directory: directory, preview: preview)
        for chapter in chapters {
            try await builder.append(
                title: chapter.title, bodyXHTML: "<p>Near the \(chapter.title) the water rose. We turned back.</p>",
                language: "en", sourceID: chapter.title, url: chapter.url
            )
        }
        let file = try await builder.finish()
        let fingerprint = await ReaderMarkRecovery.revision(fileURL: file)
        #expect(fingerprint?.count == 64)
        let url = try #require(FileURL(url: file))
        let http = DefaultHTTPClient()
        let retriever = AssetRetriever(httpClient: http)
        let opener = PublicationOpener(
            parser: DefaultPublicationParser(httpClient: http, assetRetriever: retriever, pdfFactory: DefaultPDFDocumentFactory()),
            onCreatePublication: TokenSearchInstaller.publicationTransform
        )
        let asset = try await retriever.retrieve(url: url).get()
        let publication = try await opener.open(asset: asset, allowUserInteraction: false).get()
        let ambiguous = #"{"href":"chapter-1.xhtml","text":{"highlight":"the water rose."}}"#
        let specific = #"{"href":"chapter-1.xhtml","text":{"before":"the Bridge ","highlight":"the water rose.","after":" We turned"}}"#
        let duplicate = await ReaderMarkRecovery.resolve(locatorJSON: ambiguous, in: publication)
        let match = await ReaderMarkRecovery.resolve(locatorJSON: specific, in: publication)
        let missing = await ReaderMarkRecovery.resolve(locatorJSON: nil, selectedText: "A missing sentence.", in: publication)
        #expect(duplicate == nil)
        #expect(match?.href.string.hasSuffix("chapter-2.xhtml") == true)
        #expect(match?.text.highlight == "the water rose.")
        #expect(missing == nil)
    }
}
