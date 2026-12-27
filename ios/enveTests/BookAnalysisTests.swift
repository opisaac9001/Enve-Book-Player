import Foundation
import NaturalLanguage
import ReadiumZIPFoundation
import Testing

@testable import enve

@MainActor
struct BookAnalysisMarkupTests {
    @Test func extractsVisibleBlocksAndSkipsMarkupNavigationAndHiddenContent() {
        let document = BookAnalysisDocumentText(data: Data("""
            <?xml version="1.0" encoding="utf-8"?><!DOCTYPE html>
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
            <head><title>Doc Title</title><style>p { color: red; }</style>
            <script>var x = "<p>hidden script</p>";</script></head>
            <body><nav epub:type="toc"><a href="#c">Contents link</a></nav>
            <h1>Chapter <em>One</em></h1>
            <p>Caf&eacute; &amp; cr&#232;me&#x2014;done.<br/>Next   line</p>
            <!-- <p>commented out</p> -->
            <div hidden="hidden">Secret</div><span epub:type="pagebreak" title="5">5</span>
            <p style="display: none">Invisible</p>
            <p>Ruby <ruby>漢<rt>kan</rt></ruby> text</p>
            <p>Unclosed <b>bold
            <p>a < b</p>
            </body></html>
            """.utf8))

        #expect(document.title == "Doc Title")
        #expect(document.heading == "Chapter One")
        #expect(document.blocks == [
            .init(text: "Chapter One", isHeading: true),
            .init(text: "Café & crème—done. Next line", isHeading: false),
            .init(text: "Ruby 漢 text", isHeading: false),
            .init(text: "Unclosed bold", isHeading: false),
            .init(text: "a < b", isHeading: false),
        ])
    }

    @Test func decodesDeclaredSingleByteEncodingsAndCDATA() throws {
        let latin = try #require("<?xml version=\"1.0\" encoding=\"windows-1252\"?><p>caf\u{E9} \u{201C}quoted\u{201D}</p>".data(using: .windowsCP1252))
        #expect(BookAnalysisDocumentText(data: latin).blocks.map(\.text) == ["café “quoted”"])

        let cdata = Data("<body><p><![CDATA[x < y & z]]> end</p></body>".utf8)
        #expect(BookAnalysisDocumentText(data: cdata).blocks.map(\.text) == ["x < y & z end"])
    }

    @Test func removesInvisibleCharactersThatSplitWords() {
        #expect(BookAnalysisDocumentText.normalized("ex\u{AD}tra\u{200B}ordinary \n\t word\u{FEFF}") == "extraordinary word")
    }
}

@MainActor
struct BookAnalysisPackageTests {
    @Test func resolvesHrefsAgainstTheReferencingDocument() {
        #expect(BookAnalysisPackage.resolve(href: "../Text/a%20b.xhtml#x", relativeTo: "OEBPS/Nav/nav.xhtml") == "OEBPS/Text/a b.xhtml")
        #expect(BookAnalysisPackage.resolve(href: "./c.xhtml", relativeTo: "OEBPS/content.opf") == "OEBPS/c.xhtml")
        #expect(BookAnalysisPackage.resolve(href: "/root.xhtml", relativeTo: "OEBPS/content.opf") == "root.xhtml")
        #expect(BookAnalysisPackage.resolve(href: "https://example.com/a.xhtml", relativeTo: "OEBPS/content.opf") == nil)
        #expect(BookAnalysisPackage.resolve(href: "#note", relativeTo: "OEBPS/content.opf") == nil)
    }

    @Test func readsRootfileWithPrefixedElements() {
        let container = Data("""
            <c:container xmlns:c="urn:oasis:names:tc:opendocument:xmlns:container"><c:rootfiles>
            <c:rootfile full-path="Other/alt.xml" media-type="application/xml"/>
            <c:rootfile full-path="OPS/package.opf" media-type="application/oebps-package+xml"/>
            </c:rootfiles></c:container>
            """.utf8)
        #expect(BookAnalysisPackage.rootfilePath(containerData: container) == "OPS/package.opf")
    }

    @Test func buildsLinearContentSpineInReadingOrder() {
        let package = BookAnalysisPackage(opfData: Data(EPUBFixture.opf(
            language: "fi",
            manifest: """
                <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                <item id="cover" href="Text/cover.xhtml" media-type="application/xhtml+xml"/>
                <item id="c1" href="Text/ch%201.xhtml" media-type="application/xhtml+xml"/>
                <item id="c2" href="Text/ch2.html" media-type="text/html"/>
                <item id="art" href="Images/art.svg" media-type="image/svg+xml"/>
                """,
            spine: """
                <itemref idref="cover" linear="no"/><itemref idref="nav"/><itemref idref="c1"/>
                <itemref idref="art"/><itemref idref="c2"/><itemref idref="c1"/><itemref idref="missing"/>
                """
        ).utf8), opfPath: "OEBPS/content.opf")

        #expect(package.spine == ["OEBPS/Text/ch 1.xhtml", "OEBPS/Text/ch2.html"])
        #expect(package.language == "fi")
        #expect(package.navPath == "OEBPS/nav.xhtml")
        #expect(package.ncxPath == "OEBPS/toc.ncx")
    }

    @Test func prefersTheTOCNavigationOverOtherNavElements() {
        let nav = Data("""
            <html xmlns:epub="http://www.idpf.org/2007/ops"><body>
            <nav epub:type="landmarks"><ol><li><a href="Text/a.xhtml">Start of content</a></li></ol></nav>
            <nav epub:type="toc"><ol>
              <li><a href="Text/a.xhtml"><span>The</span> Beginning</a>
                <ol><li><a href="Text/a.xhtml#s2">Subsection</a></li></ol></li>
              <li><a href="Text/b.xhtml#top">The &amp; End</a></li>
            </ol></nav></body></html>
            """.utf8)
        #expect(BookAnalysisPackage.navigationTitles(navData: nav, navPath: "OEBPS/nav.xhtml") == [
            "OEBPS/Text/a.xhtml": "The Beginning",
            "OEBPS/Text/b.xhtml": "The & End",
        ])
    }

    @Test func readsNCXNavMapAndIgnoresPageList() {
        let ncx = Data("""
            <ncx><docTitle><text>Book</text></docTitle><navMap>
            <navPoint id="a"><navLabel><text>First</text></navLabel><content src="Text/a.xhtml"/>
              <navPoint id="a1"><navLabel><text>Nested</text></navLabel><content src="Text/a.xhtml#n"/></navPoint>
            </navPoint>
            </navMap><pageList><pageTarget><navLabel><text>12</text></navLabel><content src="Text/c.xhtml#p12"/></pageTarget></pageList></ncx>
            """.utf8)
        #expect(BookAnalysisPackage.ncxTitles(ncxData: ncx, ncxPath: "OEBPS/toc.ncx") == ["OEBPS/Text/a.xhtml": "First"])
    }

    @Test func treatsOnlyNonFontEncryptionAsProtectedContent() {
        let encryption = Data(EPUBFixture.encryption(protecting: "OEBPS/Text/ch1.xhtml").utf8)
        #expect(BookAnalysisPackage.encryptedPaths(encryptionData: encryption) == ["OEBPS/Text/ch1.xhtml"])
    }
}

@MainActor
struct BookAnalysisStatisticsTests {
    @Test func comparesBooksByAuthorAndPublicationDecade() async {
        func analyze(_ text: String) -> BookAnalysis {
            var stats = BookAnalysisStatistics(languageHint: "en", metadataLanguage: nil)
            stats.beginChapter(title: "First", href: "first.xhtml")
            stats.consume(.init(text: text, isHeading: false))
            return stats.finish(analyzedAt: .now)
        }
        let corpus = InsightCorpus()
        let first = Book(id: "first", title: "One", author: "Same", mediaType: .ebook, publishedYear: 1994)
        let second = Book(id: "second", title: "Two", author: "Same", mediaType: .ebook, publishedYear: 2001)
        await corpus.include(first, analyze("Stone stone light."))
        let report = await corpus.report(second, analyze("Stone sky."))
        #expect(report.authors.count == 1)
        #expect(report.authors.first?.words == 5)
        #expect(report.authors.first?.bookCount == 2)
        #expect(report.authors.first?.diversity == nil)
        #expect(report.decades.map(\.title) == ["1990s", "2000s"])
        #expect(report.words.first { $0.term == "stone" }?.elsewhere == 2)
        #expect(report.libraryWords.first?.count == 3)
        #expect(report.libraryWords.first?.term == "stone")
        #expect(report.libraryRanks.first?.id == 1)
    }

    @Test func countsWordsSentencesAndLemmasWithHeadingsExcludedFromSentences() {
        var statistics = BookAnalysisStatistics(languageHint: "en", metadataLanguage: nil)
        statistics.beginChapter(title: "One", href: "a.xhtml")
        statistics.consume(.init(text: "Chapter One", isHeading: true))
        statistics.consume(.init(text: "The cats ran home. A cat runs fast! Stop now.", isHeading: false))
        statistics.consume(.init(text: "1984 — 42", isHeading: false))
        let analysis = statistics.finish(analyzedAt: Date(timeIntervalSince1970: 0))

        #expect(analysis.languageCode == "en")
        #expect(analysis.totals.wordCount == 12)
        #expect(analysis.totals.sentenceCount == 3)
        #expect(analysis.totals.chapterCount == 1)
        #expect(analysis.chapters == [BookAnalysisChapter(index: 0, title: "One", href: "a.xhtml", wordCount: 12, sentenceCount: 3)])
        #expect(analysis.sentenceLengths.buckets[0].count == 3)
        #expect(analysis.sentenceLengths.medianWords == 4)
        #expect(analysis.sentenceLengths.maxWords == 4)
        #expect(analysis.mattr.value == nil)
        #expect(analysis.lemmas.map(\.count).reduce(0, +) == 12)
        let hasLemmas = NLTagger.availableTagSchemes(for: .word, language: .english).contains(.lemma)
        #expect(analysis.lemmatized == hasLemmas)
        if hasLemmas {
            let cat = analysis.lemmas.first { $0.lemma == "cat" }
            #expect(cat?.count == 2)
            #expect(Set(cat?.forms.map(\.form) ?? []) == ["cat", "cats"])
            let run = analysis.lemmas.first { $0.lemma == "run" }
            #expect(Set(run?.forms.map(\.form) ?? []) == ["ran", "runs"])
        } else {
            for word in ["cat", "cats", "ran", "runs"] {
                let entry = analysis.lemmas.first { $0.lemma == word }
                #expect(entry?.count == 1)
                #expect(entry?.forms.map(\.form) == [word])
            }
        }
    }

    @Test func detectionOverridesWrongMetadataAndDropsEmptyChapters() {
        var statistics = BookAnalysisStatistics(languageHint: nil, metadataLanguage: "de")
        statistics.beginChapter(title: nil, href: "cover.xhtml")
        statistics.beginChapter(title: nil, href: "text.xhtml")
        for _ in 0..<12 {
            statistics.consume(.init(
                text: "It was a bright cold day in April, and the clocks were striking the hour while the people walked home through the quiet streets of the town.",
                isHeading: false
            ))
        }
        let analysis = statistics.finish(analyzedAt: Date())

        #expect(analysis.languageCode == "en")
        #expect(analysis.chapters.map(\.title) == ["Section 1"])
        #expect(analysis.chapters.map(\.href) == ["text.xhtml"])
    }

    @Test(arguments: [
        ("en-US", "en"), ("pt_BR", "pt"), ("zh-TW", "zh-Hant"), ("zh-Hans-CN", "zh-Hans"), ("zh", "zh-Hans"),
    ])
    func mapsMetadataLanguageTags(identifier: String, expected: String) {
        #expect(BookAnalysisStatistics.naturalLanguage(identifier)?.rawValue == expected)
    }

    @Test(arguments: ["und", "mul", " "])
    func ignoresUndeterminedLanguageTags(identifier: String) {
        #expect(BookAnalysisStatistics.naturalLanguage(identifier) == nil)
    }

    @Test func movingTTRAveragesEveryFullWindow() {
        var ttr = BookAnalysisMovingTTR(windowSize: 4)
        [1, 2, 3, 4, 1, 1].forEach { ttr.append($0) }
        let result = ttr.result()
        #expect(result.windowSize == 4)
        #expect(abs((result.value ?? 0) - (1 + 1 + 0.75) / 3) < 1e-9)
        #expect(result.samples.count == 1)
    }

    @Test func movingTTRIsUndefinedBelowOneWindowAndDownsamplesLongBooks() {
        var short = BookAnalysisMovingTTR(windowSize: 500)
        (0..<499).forEach { short.append($0) }
        #expect(short.result().value == nil)
        #expect(short.result().samples.isEmpty)

        var long = BookAnalysisMovingTTR(windowSize: 1)
        (0..<20_000).forEach { long.append($0) }
        #expect(long.result().value == 1)
        #expect(long.result().samples.count == BookAnalysisMATTR.maxSampleCount)
    }

    @Test func sentenceHistogramUsesFixedComparableBuckets() {
        let histogram = BookAnalysisSentenceLengthHistogram(lengthCounts: [1: 2, 5: 1, 6: 1, 150: 1])
        #expect(histogram.buckets.count == 21)
        #expect(histogram.buckets[0] == .init(minWords: 1, maxWords: 5, count: 3))
        #expect(histogram.buckets[1] == .init(minWords: 6, maxWords: 10, count: 1))
        #expect(histogram.buckets[20] == .init(minWords: 101, maxWords: nil, count: 1))
        #expect(histogram.medianWords == 5)
        #expect(histogram.maxWords == 150)
        #expect(abs(histogram.meanWords - 32.6) < 1e-9)
    }
}

@MainActor
@Suite(.serialized)
struct BookAnalysisServiceTests {
    @Test func analyzesSpineInOrderMergingSplitChapterFiles() async throws {
        let fixture = try EPUBFixture()
        let epub = try await fixture.makeBook()
        let service = BookAnalysisService(storage: fixture.storage("analysis-a"))

        let analysis = try await service.analysis(bookKey: "book-1", epubURL: epub, languageHint: "en")

        #expect(analysis.chapters.map(\.title) == ["The Beginning", "The Middle"])
        #expect(analysis.chapters.map(\.href) == ["OEBPS/Text/ch1.xhtml", "OEBPS/Text/ch2a.xhtml"])
        #expect(analysis.chapters.map(\.wordCount) == [6, 5])
        #expect(analysis.chapters.map(\.sentenceCount) == [2, 2])
        #expect(analysis.totals.wordCount == 11)
        #expect(analysis.totals.sentenceCount == 4)
        #expect(!analysis.lemmas.contains { ["cover", "ignored", "contents", "styled"].contains($0.lemma) })
        #expect(!service.isAnalyzing(bookKey: "book-1"))
    }

    @Test func cachesPerProfileAndInvalidatesWhenTheFileChanges() async throws {
        let fixture = try EPUBFixture()
        let epub = try await fixture.makeBook()
        let owner = BookAnalysisService(storage: fixture.storage("analysis-a"))
        let child = BookAnalysisService(storage: fixture.storage("analysis-b"))

        #expect(await owner.cachedAnalysis(bookKey: "book-1", epubURL: epub) == nil)
        let first = try await owner.analysis(bookKey: "book-1", epubURL: epub)
        #expect(await owner.cachedAnalysis(bookKey: "book-1", epubURL: epub) == first)
        #expect(try await owner.analysis(bookKey: "book-1", epubURL: epub).analyzedAt == first.analyzedAt)
        #expect(await owner.cachedAnalysis(bookKey: "book-1", epubURL: epub, languageHint: "fr") == nil)
        #expect(await child.cachedAnalysis(bookKey: "book-1", epubURL: epub) == nil)

        try FileManager.default.setAttributes([.modificationDate: Date(timeIntervalSinceNow: -3_600)], ofItemAtPath: epub.path)
        #expect(await owner.cachedAnalysis(bookKey: "book-1", epubURL: epub) == nil)

        _ = try await owner.analysis(bookKey: "book-1", epubURL: epub)
        await owner.invalidate(bookKey: "book-1")
        #expect(await owner.cachedAnalysis(bookKey: "book-1", epubURL: epub) == nil)
    }

    @Test func retainsNoBookTextInCacheOrScratchSpace() async throws {
        let fixture = try EPUBFixture()
        let epub = try await fixture.makeBook()
        let storage = fixture.storage("analysis-a")
        _ = try await BookAnalysisService(storage: storage).analysis(bookKey: "book-1", epubURL: epub)

        let cacheFile = BookAnalysisCache(storage: storage).fileURL(bookKey: "book-1")
        let cached = try String(contentsOf: cacheFile, encoding: .utf8)
        #expect(!cached.contains("Alpha beta"))
        #expect(!cached.contains("Zeta eta"))

        let temporary = try FileManager.default.contentsOfDirectory(atPath: FileManager.default.temporaryDirectory.path)
        #expect(!temporary.contains { $0.hasPrefix("enve-book-analysis-") })
    }

    @Test func rejectsDRMProtectedContent() async throws {
        let fixture = try EPUBFixture()
        let epub = try await fixture.makeBook(extra: [
            "META-INF/encryption.xml": EPUBFixture.encryption(protecting: "OEBPS/Text/ch1.xhtml"),
        ])
        let service = BookAnalysisService(storage: fixture.storage("analysis-a"))
        await #expect(throws: BookAnalysisError.encrypted) {
            try await service.analysis(bookKey: "drm", epubURL: epub)
        }
    }

    @Test func enforcesPerDocumentSizeLimits() async throws {
        let fixture = try EPUBFixture()
        let epub = try await fixture.makeBook()
        var limits = BookAnalysisLimits.standard
        limits.maxContentDocumentBytes = 64
        let service = BookAnalysisService(storage: fixture.storage("analysis-a"), limits: limits)
        await #expect(throws: BookAnalysisError.resourceTooLarge(path: "OEBPS/Text/ch1.xhtml")) {
            try await service.analysis(bookKey: "big", epubURL: epub)
        }
    }

    @Test func reportsMissingPackagesAndImageOnlyBooks() async throws {
        let fixture = try EPUBFixture()
        let service = BookAnalysisService(storage: fixture.storage("analysis-a"))

        let notEPUB = try await fixture.makeArchive("plain.zip", entries: ["readme.txt": "hello"])
        await #expect(throws: BookAnalysisError.missingPackageDocument) {
            try await service.analysis(bookKey: "zip", epubURL: notEPUB)
        }

        let images = try await fixture.makeArchive("comic.epub", entries: [
            "META-INF/container.xml": EPUBFixture.container,
            "OEBPS/content.opf": EPUBFixture.opf(
                language: "en",
                manifest: #"<item id="p1" href="p1.xhtml" media-type="application/xhtml+xml"/>"#,
                spine: #"<itemref idref="p1"/>"#
            ),
            "OEBPS/p1.xhtml": #"<html><body><img src="p1.jpg" alt="Page one"/></body></html>"#,
        ])
        await #expect(throws: BookAnalysisError.noText) {
            try await service.analysis(bookKey: "comic", epubURL: images)
        }
    }

    @Test func honorsCancellationBeforeStarting() async throws {
        let fixture = try EPUBFixture()
        let epub = try await fixture.makeBook()
        let service = BookAnalysisService(storage: fixture.storage("analysis-a"))
        let task = Task { @MainActor in
            withUnsafeCurrentTask { $0?.cancel() }
            return try await service.analysis(bookKey: "cancelled", epubURL: epub)
        }
        await #expect(throws: CancellationError.self) {
            try await task.value
        }
        #expect(await service.cachedAnalysis(bookKey: "cancelled", epubURL: epub) == nil)
    }
}

@MainActor
private struct EPUBFixture {
    static let container = """
        <?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
        <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>
        """

    private let files = TestDirectory()
    var root: URL { files.url }

    init() throws {
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    }

    func storage(_ profileID: String) -> ProfileStorageLocations {
        ProfileStorageLocations(
            profileID: profileID,
            documentsDirectory: root.appendingPathComponent("Documents"),
            applicationSupportDirectory: root.appendingPathComponent("ApplicationSupport"),
            cachesDirectory: root.appendingPathComponent("Caches")
        )
    }

    func makeBook(extra: [String: String] = [:]) async throws -> URL {
        var entries: [String: String] = [
            "META-INF/container.xml": Self.container,
            "OEBPS/content.opf": Self.opf(
                language: "en",
                manifest: """
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                    <item id="cover" href="Text/cover.xhtml" media-type="application/xhtml+xml"/>
                    <item id="c1" href="Text/ch1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="c2a" href="Text/ch2a.xhtml" media-type="application/xhtml+xml"/>
                    <item id="c2b" href="Text/ch2b.xhtml" media-type="application/xhtml+xml"/>
                    <item id="css" href="Styles/book.css" media-type="text/css"/>
                    """,
                spine: """
                    <itemref idref="cover" linear="no"/><itemref idref="nav"/>
                    <itemref idref="c1"/><itemref idref="c2a"/><itemref idref="c2b"/>
                    """
            ),
            "OEBPS/nav.xhtml": """
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Contents</title></head>
                <body><nav epub:type="toc"><h1>Contents</h1><ol>
                <li><a href="Text/ch1.xhtml">The Beginning</a></li><li><a href="Text/ch2a.xhtml#start">The Middle</a></li>
                </ol></nav></body></html>
                """,
            "OEBPS/Text/cover.xhtml": "<html><body><p>Cover cover cover.</p></body></html>",
            "OEBPS/Text/ch1.xhtml": """
                <html xmlns="http://www.w3.org/1999/xhtml"><head><title>Book</title>
                <style>.styled { color: red; }</style></head>
                <body><h1>One</h1><p>Alpha beta gamma. Delta epsilon.</p></body></html>
                """,
            "OEBPS/Text/ch2a.xhtml": "<html><body><p id=\"start\">Zeta eta theta.</p></body></html>",
            "OEBPS/Text/ch2b.xhtml": "<html><body><p>Iota kappa.</p><script>ignored ignored words</script></body></html>",
            "OEBPS/Styles/book.css": "p { margin: 0; }",
        ]
        entries.merge(extra) { _, new in new }
        return try await makeArchive("book.epub", entries: entries)
    }

    func makeArchive(_ name: String, entries: [String: String]) async throws -> URL {
        let url = root.appendingPathComponent(name)
        let archive = try await Archive(url: url, accessMode: .create)
        let ordered = [("mimetype", "application/epub+zip")] + entries.sorted { $0.key < $1.key }.map { ($0.key, $0.value) }
        for (path, text) in ordered {
            let data = Data(text.utf8)
            try await archive.addEntry(
                with: path,
                type: .file,
                uncompressedSize: Int64(data.count),
                compressionMethod: path == "mimetype" ? .none : .deflate
            ) { position, count in
                data.subdata(in: Int(position)..<min(Int(position) + count, data.count))
            }
        }
        return url
    }

    static func opf(language: String, manifest: String, spine: String) -> String {
        """
        <?xml version="1.0" encoding="utf-8"?>
        <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
        <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="uid">urn:uuid:fixture</dc:identifier>
        <dc:title>Fixture</dc:title><dc:language>\(language)</dc:language></metadata>
        <manifest>\(manifest)</manifest><spine toc="ncx">\(spine)</spine></package>
        """
    }

    static func encryption(protecting path: String) -> String {
        """
        <encryption xmlns="urn:oasis:names:tc:opendocument:xmlns:container" xmlns:enc="http://www.w3.org/2001/04/xmlenc#">
        <enc:EncryptedData><enc:EncryptionMethod Algorithm="http://www.idpf.org/2008/embedding"/>
        <enc:CipherData><enc:CipherReference URI="OEBPS/Fonts/font.otf"/></enc:CipherData></enc:EncryptedData>
        <enc:EncryptedData><enc:EncryptionMethod Algorithm="http://www.w3.org/2001/04/xmlenc#aes128-cbc"/>
        <enc:CipherData><enc:CipherReference URI="\(path)"/></enc:CipherData></enc:EncryptedData>
        </encryption>
        """
    }
}
