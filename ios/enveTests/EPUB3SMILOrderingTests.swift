import Foundation
import Testing

@testable import enve

@Suite @MainActor
struct EPUB3SMILOrderingTests {
    @Test func nestedWordSequencesKeepSentenceAndParagraphTargets() throws {
        func clip(_ id: String, _ index: Int) -> String {
            """
            <par><text src="../Text/ch.xhtml#\(id)"/>
            <audio src="../audio.m4a" clipBegin="\(index * 250)ms" clipEnd="\((index + 1) * 250)ms"/></par>
            """
        }
        let xml = """
        <smil xmlns="http://www.w3.org/ns/SMIL" xmlns:epub="http://www.idpf.org/2007/ops"><body>
        <seq epub:type="chapter">
          <seq epub:type="text-range-small storyteller:matched" epub:textref="../Text/ch.xhtml#first">
            \(clip("one", 0))
            \(String(repeating: "<seq>", count: 32))\(clip("two", 1))\(String(repeating: "</seq>", count: 32))
          </seq>
          <seq epub:type="text-range-large" epub:textref="../Text/ch.xhtml#block">
            <seq epub:type="text-range-small" epub:textref="../Text/ch.xhtml#second">\(clip("three", 2))</seq>
            <seq epub:type="footnote text-range-small" epub:textref="../Text/ch.xhtml#:~:text=Last,word">
              \(clip(":~:text=word", 3))
            </seq>
          </seq>
          \(clip("legacy", 4))
        </seq></body></smil>
        """
        let clips = SmilXMLParser(data: Data(xml.utf8), baseHref: "OPS/SMIL/ch.smil").parseAndReturn()
        #expect(clips.map(\.fragmentId) == ["one", "two", "three", ":~:text=word", "legacy"])
        #expect(clips.map(\.parentGroupIndex) == [1, 1, 2, 3, nil])
        #expect(clips.map(\.clipBegin) == [0, 0.25, 0.5, 0.75, 1])
        #expect(clips.map(\.paragraphFragment) == [nil, nil, "block", "block", nil])
        #expect(clips.map(\.sentenceFragment) == ["first", "first", "second", ":~:text=Last,word", nil])
        #expect(clips.map(\.skippableRole) == [nil, nil, nil, "footnote", nil])
        let timeline = try #require(MediaOverlayTimeline(clips: clips))
        let json = try #require(timeline.textLocatorJSONString(clipIndex: 1, audioTime: 0.35))
        #expect(timeline.resolveEPUB3Locator(locatorJSON: json)?.clipIndex == 1)
    }

    private typealias Document = EPUB3SMILParser.SMILDocument
    private typealias Entry = EPUB3SMILParser.ReadingOrderEntry

    private static func clip(_ id: String, _ textHref: String, _ audio: String) -> AudioOverlayClip {
        AudioOverlayClip(fragmentId: id, textHref: textHref, audioSrc: audio, clipBegin: 0, clipEnd: 1)
    }

    private static let readingOrder = [
        Entry(href: "OEBPS/Text/ch10.xhtml", overlayHrefs: ["OEBPS/Smil/ch10.smil"]),
        Entry(href: "OEBPS/Text/Chapter%2011.xhtml", overlayHrefs: ["OEBPS/Smil/Chapter%2011.smil"]),
        Entry(href: "OEBPS/Text/ch12.xhtml", overlayHrefs: ["OEBPS/Smil/ch12.smil"]),
    ]

    private static let documents = [
        Document(href: "OEBPS/Smil/ch12.smil", clips: [Self.clip("c12", "OEBPS/Smil/../Text/ch12.xhtml", "12.mp3")]),
        Document(href: "OEBPS/Smil/ch10.smil", clips: [
            Self.clip("c10a", "OEBPS/Text/ch10.xhtml", "10.mp3"),
            Self.clip("c10b", "OEBPS/Text/ch10.xhtml", "10.mp3"),
        ]),
        Document(href: "OEBPS/Smil/Chapter 11.smil", clips: [Self.clip("c11", "OEBPS/Text/Chapter 11.xhtml", "11.mp3")]),
    ]

    @Test func percentEncodedAndRelativeHrefsSortBySpine() {
        let ordered = EPUB3SMILParser.orderClips(documents: Self.documents, readingOrder: Self.readingOrder)

        #expect(ordered.map(\.fragmentId) == ["c10a", "c10b", "c11", "c12"])
        #expect(ordered.map(\.textHref) == [
            "OEBPS/Text/ch10.xhtml", "OEBPS/Text/ch10.xhtml",
            "OEBPS/Text/Chapter%2011.xhtml", "OEBPS/Text/ch12.xhtml",
        ])
    }

    @Test func unmatchedClipsStayWithTheirSMILDocument() {
        let documents = [
            Document(href: "OEBPS/Smil/ch12.smil", clips: [Self.clip("c12", "OEBPS/Text/ch12.xhtml", "12.mp3")]),
            Document(href: "OEBPS/Smil/Chapter%2011.smil", clips: [Self.clip("c11", "Elsewhere/unknown.xhtml", "11.mp3")]),
            Document(href: "OEBPS/Smil/ch10.smil", clips: [Self.clip("c10", "OEBPS/Text/ch10.xhtml", "10.mp3")]),
        ]

        let ordered = EPUB3SMILParser.orderClips(documents: documents, readingOrder: Self.readingOrder)

        #expect(ordered.map(\.fragmentId) == ["c10", "c11", "c12"])
        #expect(ordered[1].textHref == "Elsewhere/unknown.xhtml")
    }

    @Test func orderingIsIndependentOfDocumentDiscoveryOrder() {
        let expected = EPUB3SMILParser.orderClips(documents: Self.documents, readingOrder: Self.readingOrder)
            .map(\.fragmentId)
        for permutation in [[0, 1, 2], [0, 2, 1], [1, 0, 2], [1, 2, 0], [2, 0, 1], [2, 1, 0]] {
            let documents = permutation.map { Self.documents[$0] }
            for _ in 0..<5 {
                let ordered = EPUB3SMILParser.orderClips(documents: documents, readingOrder: Self.readingOrder)
                #expect(ordered.map(\.fragmentId) == expected)
            }
        }
    }

    @Test func suffixMatchingRespectsPathComponents() {
        let readingOrder = [
            Entry(href: "Text/11.xhtml", overlayHrefs: []),
            Entry(href: "Text/1.xhtml", overlayHrefs: []),
        ]
        let documents = [Document(href: "1.smil", clips: [Self.clip("one", "1.xhtml", "1.mp3")])]

        let ordered = EPUB3SMILParser.orderClips(documents: documents, readingOrder: readingOrder)

        #expect(ordered.first?.textHref == "Text/1.xhtml")
    }

    @Test func normalizedResourcePathDecodesAndResolvesDots() {
        #expect(EPUB3SMILParser.normalizedResourcePath("/OEBPS/Smil/../Text/Chapter%2011.xhtml#p1") == "OEBPS/Text/Chapter 11.xhtml")
        #expect(EPUB3SMILParser.normalizedResourcePath("./Text/ch1.xhtml") == "Text/ch1.xhtml")
    }
}
