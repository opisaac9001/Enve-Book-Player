import CoreGraphics
import Foundation
import Testing

@testable import enve

struct PDFReflowLayoutTests {
    private func line(_ text: String, x: CGFloat = 0.1, y: CGFloat, width: CGFloat = 0.8, height: CGFloat = 0.015) -> PDFReflowLine {
        PDFReflowLine(text: text, frame: CGRect(x: x, y: y, width: width, height: height))
    }

    private func prose(_ analysis: PDFReflowAnalysis) -> [PDFReflowBlock] {
        analysis.blocks.filter { !$0.isRegion }
    }

    private func regions(_ analysis: PDFReflowAnalysis) -> [PDFReflowRegion] {
        analysis.blocks.compactMap {
            if case .region(let region) = $0 { return region }
            return nil
        }
    }

    @Test func wrappedLinesJoinIntoOneParagraphWithoutPageNumbers() {
        let analysis = PDFReflowLayoutAnalyzer.analyze([
            line("The quick brown fox jumps over the", y: 0.10),
            line("lazy dog and keeps run-", y: 0.12),
            line("ning through the field.", y: 0.14),
            line("12", x: 0.48, y: 0.95, width: 0.04),
        ], pageLabel: "12")

        #expect(prose(analysis) == [.paragraph("The quick brown fox jumps over the lazy dog and keeps running through the field.")])
    }

    @Test func indentedLineStartsANewParagraph() {
        let analysis = PDFReflowLayoutAnalyzer.analyze([
            line("First paragraph runs across the whole", y: 0.10),
            line("measure of the column", y: 0.12),
            line("Second paragraph begins with an indent", x: 0.14, y: 0.14, width: 0.76),
        ], pageLabel: nil)

        #expect(prose(analysis) == [
            .paragraph("First paragraph runs across the whole measure of the column"),
            .paragraph("Second paragraph begins with an indent"),
        ])
    }

    @Test func twoColumnsReadLeftColumnBeforeRightUnderASpanningTitle() {
        var lines = [line("Rivers of the North", y: 0.10, height: 0.03)]
        for row in 0..<10 {
            let y = 0.2 + CGFloat(row) * 0.02
            lines.append(line("left \(row)", x: 0.08, y: y, width: 0.38))
            lines.append(line("right \(row)", x: 0.54, y: y, width: 0.38))
        }

        let analysis = PDFReflowLayoutAnalyzer.analyze(lines, pageLabel: nil)

        #expect(prose(analysis) == [
            .heading("Rivers of the North"),
            .paragraph((0..<10).map { "left \($0)" }.joined(separator: " ")),
            .paragraph((0..<10).map { "right \($0)" }.joined(separator: " ")),
        ])
        #expect(!analysis.flags.contains(.columnOrderUncertain))
    }

    @Test func threeColumnsKeepTheOriginalLayoutInsteadOfScramblingIt() {
        var lines: [PDFReflowLine] = []
        for column in 0..<3 {
            for row in 0..<8 {
                lines.append(line("c\(column) r\(row)", x: 0.05 + CGFloat(column) * 0.32, y: 0.2 + CGFloat(row) * 0.02, width: 0.26))
            }
        }

        let analysis = PDFReflowLayoutAnalyzer.analyze(lines, pageLabel: nil)

        #expect(analysis.flags.contains(.columnOrderUncertain))
        #expect(analysis.blocks.count == 1)
        #expect(regions(analysis).first?.kind == .columns)
        #expect(regions(analysis).first?.altText?.contains("c2 r7") == true)
    }

    @Test func tabularRowsBecomeATableRegionWithItsCaption() {
        var lines = [line("Table 1 Population by city", y: 0.27)]
        for (row, values) in [["City", "People", "Area"], ["Oslo", "700k", "454"], ["Bergen", "285k", "465"]].enumerated() {
            for (column, value) in values.enumerated() {
                lines.append(line(value, x: 0.1 + CGFloat(column) * 0.3, y: 0.3 + CGFloat(row) * 0.02, width: 0.15))
            }
        }
        lines.append(line("Numbers are from the most recent census", y: 0.37))

        let analysis = PDFReflowLayoutAnalyzer.analyze(lines, pageLabel: nil)
        let table = regions(analysis).first { $0.kind == .table }

        #expect(table?.caption == "Table 1 Population by city")
        #expect(table?.altText?.contains("Oslo, 700k, 454") == true)
        #expect(prose(analysis) == [.paragraph("Numbers are from the most recent census")])
    }

    @Test func equationsAreKeptAsCrops() {
        let analysis = PDFReflowLayoutAnalyzer.analyze([
            line("The theorem states that", y: 0.10),
            line("x² + y² = z²", x: 0.4, y: 0.13, width: 0.2),
            line("for every right triangle", y: 0.16),
        ], pageLabel: nil)

        #expect(regions(analysis).contains { $0.kind == .equation && $0.altText == "x² + y² = z²" })
        #expect(!prose(analysis).contains { $0.text?.contains("=") == true })
    }

    @Test func largeGapsBecomeFigureCandidatesWithCaptions() {
        let analysis = PDFReflowLayoutAnalyzer.analyze([
            line("The delta spreads across the plain", y: 0.10),
            line("Figure 2 The river delta", y: 0.60),
            line("Sediment builds up every spring", y: 0.635),
        ], pageLabel: nil)

        let figure = regions(analysis).first { $0.caption != nil }
        #expect(figure?.kind == .figure)
        #expect(figure?.caption == "Figure 2 The river delta")
        #expect((figure?.frame.minY ?? 0) > 0.11)
        #expect((figure?.frame.maxY ?? 1) < 0.6)
    }

    @Test func pageFurnitureIsOnlyDroppedNearTheEdges() {
        #expect(PDFReflowLayoutAnalyzer.isPageFurniture(line("12", y: 0.95, width: 0.04), label: nil))
        #expect(PDFReflowLayoutAnalyzer.isPageFurniture(line("47 The Sea", y: 0.02), label: "47"))
        #expect(!PDFReflowLayoutAnalyzer.isPageFurniture(line("Chapter 3", y: 0.02), label: "47"))
        #expect(!PDFReflowLayoutAnalyzer.isPageFurniture(line("12", y: 0.5, width: 0.04), label: nil))
    }

    @Test func rotationMapsFramesIntoDisplayedOrientation() {
        let rect = CGRect(x: 0.1, y: 0.2, width: 0.3, height: 0.1)
        #expect(approximately(PDFReflowLayoutAnalyzer.rotated(rect, by: 0), rect))
        #expect(approximately(PDFReflowLayoutAnalyzer.rotated(rect, by: 90), CGRect(x: 0.7, y: 0.1, width: 0.1, height: 0.3)))
        #expect(approximately(PDFReflowLayoutAnalyzer.rotated(rect, by: 180), CGRect(x: 0.6, y: 0.7, width: 0.3, height: 0.1)))
        #expect(approximately(PDFReflowLayoutAnalyzer.rotated(rect, by: -90), CGRect(x: 0.2, y: 0.6, width: 0.1, height: 0.3)))
    }

    @Test func skewIsTheMedianBaselineAngle() {
        let rise = 0.5 * tan(2 * Double.pi / 180)
        let baselines = (0..<5).map { index in
            let y = 0.2 + CGFloat(index) * 0.1
            return (start: CGPoint(x: 0.1, y: y), end: CGPoint(x: 0.6, y: y + CGFloat(rise)))
        }
        #expect(abs(PDFReflowLayoutAnalyzer.skewDegrees(baselines: baselines, aspectRatio: 1) - 2) < 0.01)
        #expect(PDFReflowLayoutAnalyzer.skewDegrees(baselines: Array(baselines.prefix(2)), aspectRatio: 1) == 0)
    }

    @Test func deskewingLevelsARisingBaseline() {
        let degrees = 3.0
        let rise = CGFloat(tan(degrees * .pi / 180)) * 0.2
        let left = PDFReflowLine(text: "a", frame: CGRect(x: 0.29, y: 0.49, width: 0.02, height: 0.02))
        let right = PDFReflowLine(text: "b", frame: CGRect(x: 0.49, y: 0.49 - rise, width: 0.02, height: 0.02))
        let leveledLeft = PDFReflowLayoutAnalyzer.deskewed(left, degrees: degrees, aspectRatio: 1)
        let leveledRight = PDFReflowLayoutAnalyzer.deskewed(right, degrees: degrees, aspectRatio: 1)
        #expect(abs(leveledLeft.frame.midY - leveledRight.frame.midY) < 0.001)
    }

    @Test func samplesPreferTypicalPagesAwayFromTheEnds() {
        #expect(PDFReflowLayoutAnalyzer.samplePageIndices(characterCounts: [0, 0, 500, 600, 0, 550, 700, 0, 0, 600], pageCount: 10) == [3, 6])
        #expect(PDFReflowLayoutAnalyzer.samplePageIndices(characterCounts: Array(repeating: 0, count: 10), pageCount: 10) == [3, 6])
        #expect(PDFReflowLayoutAnalyzer.samplePageIndices(characterCounts: [], pageCount: 2) == [0, 1])
        #expect(PDFReflowLayoutAnalyzer.samplePageIndices(characterCounts: [], pageCount: 0) == [])
    }

    @Test func pageCitationsAreDetected() {
        let labels = PDFReflowLayoutAnalyzer.citations(in: "See p. 45, pp. 12 and page 3 but not map 7.").map(\.label)
        #expect(labels == ["45", "12", "3"])
    }

    @Test func everyBlockKeepsItsSourceFrame() {
        var lines = [line("Rivers of the North", y: 0.10, height: 0.03)]
        for row in 0..<10 {
            let y = 0.2 + CGFloat(row) * 0.02
            lines.append(line("left \(row)", x: 0.08, y: y, width: 0.38))
            lines.append(line("right \(row)", x: 0.54, y: y, width: 0.38))
        }

        let analysis = PDFReflowLayoutAnalyzer.analyze(lines, pageLabel: nil)

        #expect(analysis.frames.count == analysis.blocks.count)
        #expect(abs(analysis.frames[0].minY - 0.10) < 1e-9)
        #expect(analysis.frames[1].maxX <= 0.5)
        #expect(analysis.frames[2].minX >= 0.5)
        #expect(abs(analysis.frames[1].maxY - 0.395) < 1e-9)
    }

    @Test func captionedFiguresCoverTheirCaptionForMapping() {
        let analysis = PDFReflowLayoutAnalyzer.analyze([
            line("The delta spreads across the plain", y: 0.10),
            line("Figure 2 The river delta", y: 0.60),
            line("Sediment builds up every spring", y: 0.635),
        ], pageLabel: nil)

        let index = analysis.blocks.firstIndex { block in
            guard case .region(let region) = block else { return false }
            return region.caption != nil
        }
        let frame = index.map { analysis.frames[$0] }
        #expect((frame?.maxY ?? 0) >= 0.615 - 1e-9)
        #expect((frame?.minY ?? 1) < 0.6)
    }

    @Test func visibleTopSelectsTheFirstBlockStillOnScreen() {
        let page = PDFReflowPage(
            index: 0,
            blocks: [.heading("A"), .paragraph("B"), .paragraph("C")],
            flags: [],
            frames: [
                CGRect(x: 0.1, y: 0.05, width: 0.8, height: 0.05),
                CGRect(x: 0.1, y: 0.12, width: 0.8, height: 0.30),
                CGRect(x: 0.1, y: 0.45, width: 0.8, height: 0.30),
            ]
        )

        #expect(page.block(atVisibleTop: 0) == 0)
        #expect(page.block(atVisibleTop: 0.2) == 1)
        #expect(page.block(atVisibleTop: 0.43) == 2)
        #expect(page.block(atVisibleTop: 0.95) == 2)
        #expect(page.frame(of: 1) == CGRect(x: 0.1, y: 0.12, width: 0.8, height: 0.30))
        #expect(page.frame(of: 3) == nil)
    }

    @Test func unreliablePagesDoNotOfferBlockMapping() {
        var page = PDFReflowPage(index: 0, blocks: [.paragraph("A")], flags: [.columnOrderUncertain], frames: [CGRect(x: 0, y: 0, width: 1, height: 1)])
        #expect(page.block(atVisibleTop: 0.5) == nil)
        #expect(page.frame(of: 0) == nil)

        page.flags = []
        page.frames = []
        #expect(page.block(atVisibleTop: 0.5) == nil)
    }

    @Test func pageCoordinatesRoundTripForEveryRotation() {
        let bounds = CGRect(x: 10, y: 20, width: 600, height: 800)
        let normalized = CGRect(x: 0.2, y: 0.3, width: 0.4, height: 0.1)
        for rotation in [0, 90, 180, 270] {
            let rect = PDFReflowLayoutAnalyzer.pageRect(normalized, bounds: bounds, rotation: rotation)
            let topLeft = PDFReflowLayoutAnalyzer.normalizedPoint(CGPoint(x: rect.minX, y: rect.maxY), bounds: bounds, rotation: 0)
            let unrotated = PDFReflowLayoutAnalyzer.rotated(normalized, by: -rotation)
            #expect(abs(topLeft.x - unrotated.minX) < 1e-9 && abs(topLeft.y - unrotated.minY) < 1e-9, "rotation \(rotation)")
        }

        let rect = PDFReflowLayoutAnalyzer.pageRect(normalized, bounds: bounds, rotation: 0)
        #expect(approximately(rect, CGRect(x: 130, y: 500, width: 240, height: 80)))
        let corner = PDFReflowLayoutAnalyzer.normalizedPoint(CGPoint(x: 130, y: 580), bounds: bounds, rotation: 90)
        #expect(abs(corner.x - 0.7) < 1e-9 && abs(corner.y - 0.2) < 1e-9)
    }

    @Test func formulaDetectionIgnoresOrdinaryProse() {
        #expect(PDFReflowLayoutAnalyzer.isFormula("∑ aᵢ ≤ ∞"))
        #expect(PDFReflowLayoutAnalyzer.isFormula("\u{E001}\u{E002}\u{E003}"))
        #expect(!PDFReflowLayoutAnalyzer.isFormula("Set x = 5 before the loop starts"))
        #expect(!PDFReflowLayoutAnalyzer.isFormula("Η Αθήνα είναι η πρωτεύουσα"))
    }

    private func approximately(_ lhs: CGRect, _ rhs: CGRect) -> Bool {
        abs(lhs.minX - rhs.minX) < 1e-9 && abs(lhs.minY - rhs.minY) < 1e-9
            && abs(lhs.width - rhs.width) < 1e-9 && abs(lhs.height - rhs.height) < 1e-9
    }
}

struct PDFReflowMarkMatcherTests {
    private let pages: [Int: PDFReflowPage] = [
        4: PDFReflowPage(index: 4, blocks: [
            .heading("The Harbour"),
            .paragraph("Boats leave at dawn. Boats return at dusk."),
            .paragraph("The lighthouse keeper keeps watch."),
        ], flags: []),
        5: PDFReflowPage(index: 5, blocks: [
            .paragraph("A storm crossed the bay overnight."),
        ], flags: []),
    ]

    private func mark(_ text: String, page: Int) -> PDFReflowMark {
        PDFReflowMark(id: UUID().uuidString, pageIndex: page, text: text, colorHex: "#FFF59D")
    }

    @Test func aSingleOccurrenceOnTheAnchorPageMatches() {
        #expect(PDFReflowMarkMatcher.status(of: mark("lighthouse  keeper", page: 4), in: pages) == .matched(PDFReflowAnchor(page: 4, block: 2)))
    }

    @Test func repeatedTextIsAmbiguous() {
        #expect(PDFReflowMarkMatcher.status(of: mark("Boats", page: 4), in: pages) == .ambiguous([
            PDFReflowAnchor(page: 4, block: 1), PDFReflowAnchor(page: 4, block: 1),
        ]))
    }

    @Test func neighbouringPagesAreSearchedWhenTheAnchorPageMisses() {
        #expect(PDFReflowMarkMatcher.status(of: mark("A storm crossed", page: 4), in: pages) == .matched(PDFReflowAnchor(page: 5, block: 0)))
    }

    @Test func hyphenatedSelectionsMatchJoinedText() {
        let page = PDFReflowPage(index: 0, blocks: [.paragraph("keeps running through the field")], flags: [])
        #expect(PDFReflowMarkMatcher.status(of: mark("run- ning through", page: 0), in: [0: page]) == .matched(PDFReflowAnchor(page: 0, block: 0)))
    }

    @Test func missingTextAndUnconvertedPagesAreReported() {
        #expect(PDFReflowMarkMatcher.status(of: mark("submarine", page: 4), in: pages) == .unmatched)
        #expect(PDFReflowMarkMatcher.status(of: mark("anything", page: 9), in: pages) == .pending)
    }

    @Test func aReviewedLocationResolvesAnAmbiguousMark() {
        let pages: [Int: PDFReflowPage] = [
            2: PDFReflowPage(index: 2, blocks: [.paragraph("The tide turns."), .paragraph("Then the tide turns again.")], flags: []),
        ]
        let repeated = mark("tide turns", page: 2)

        #expect(PDFReflowMarkMatcher.status(of: repeated, in: pages, resolved: PDFReflowAnchor(page: 2, block: 1)) == .matched(PDFReflowAnchor(page: 2, block: 1)))
        #expect(PDFReflowMarkMatcher.status(of: repeated, in: pages, resolved: PDFReflowAnchor(page: 2, block: 7)) == .ambiguous([
            PDFReflowAnchor(page: 2, block: 0), PDFReflowAnchor(page: 2, block: 1),
        ]))
    }

    @Test func ambiguousCandidatesAreListedOnce() {
        let status = PDFReflowMarkMatcher.status(of: mark("Boats", page: 4), in: pages)
        #expect(PDFReflowMarkMatcher.candidates(in: status) == [PDFReflowAnchor(page: 4, block: 1)])
        #expect(PDFReflowMarkMatcher.candidates(in: .unmatched).isEmpty)
    }

    @Test func reflowedTextIsFoundAcrossOriginalLineBreaks() {
        let pageText = "The lighthouse\nkeeper keeps   watch over\r\nthe bay."
        let range = PDFReflowMarkMatcher.range(of: "keeper keeps watch over the", inPageText: pageText)
        #expect(range.map { (pageText as NSString).substring(with: $0) } == "keeper keeps   watch over\r\nthe")
        #expect(PDFReflowMarkMatcher.range(of: "LIGHTHOUSE", inPageText: pageText) == NSRange(location: 4, length: 10))
        #expect(PDFReflowMarkMatcher.range(of: "submarine", inPageText: pageText) == nil)
        #expect(PDFReflowMarkMatcher.range(of: "", inPageText: pageText) == nil)
    }
}

@MainActor
struct PDFReflowStoreTests {
    private let defaults: UserDefaults
    private let store: PDFReflowStore

    init() throws {
        defaults = try #require(UserDefaults(suiteName: "PDFReflowStoreTests.\(UUID().uuidString)"))
        store = PDFReflowStore(defaults: defaults)
    }

    @Test func locationsAndModesAreKeptPerBook() {
        store.setLocation(PDFReflowAnchor(page: 7, block: 3), forBookID: "a")
        store.setViewMode(.sideBySide, forBookID: "a")
        store.setOriginalPage(9, forBookID: "a")

        #expect(store.location(forBookID: "a") == PDFReflowAnchor(page: 7, block: 3))
        #expect(store.location(forBookID: "b") == nil)
        #expect(store.viewMode(forBookID: "a") == .sideBySide)
        #expect(store.viewMode(forBookID: "b") == .reflow)
        #expect(store.originalPage(forBookID: "a") == 9)
        #expect(store.originalPage(forBookID: "b") == nil)
    }

    @Test func fontScaleIsClamped() {
        #expect(store.fontScale == 1)
        store.fontScale = 9
        #expect(store.fontScale == PDFReflowStore.fontScaleRange.upperBound)
        store.fontScale = 0.1
        #expect(store.fontScale == PDFReflowStore.fontScaleRange.lowerBound)
    }

    @Test func cleanupRangesAndReviewsRoundTrip() {
        let ranges = [PDFReflowCleanupRange(pages: 2...5, cleanup: PDFReflowCleanup(deskew: true, trimMargins: false, recognizeText: true))]
        store.setCleanupRanges(ranges, forBookID: "a")
        store.setReviewedMarkIDs(["m1", "m2"], forBookID: "a")
        store.setSampleReviewed(forBookID: "a")

        #expect(store.cleanupRanges(forBookID: "a") == ranges)
        #expect(store.reviewedMarkIDs(forBookID: "a") == ["m1", "m2"])
        #expect(store.hasReviewedSample(forBookID: "a"))
        #expect(!store.hasReviewedSample(forBookID: "b"))

        store.setCleanupRanges([], forBookID: "a")
        #expect(store.cleanupRanges(forBookID: "a").isEmpty)
    }

    @Test func resolvedMarkLocationsAreKeptPerBook() {
        store.setResolvedMarkAnchors(["m1": PDFReflowAnchor(page: 3, block: 2)], forBookID: "a")

        #expect(store.resolvedMarkAnchors(forBookID: "a") == ["m1": PDFReflowAnchor(page: 3, block: 2)])
        #expect(store.resolvedMarkAnchors(forBookID: "b").isEmpty)

        store.setResolvedMarkAnchors([:], forBookID: "a")
        #expect(store.resolvedMarkAnchors(forBookID: "a").isEmpty)
    }
}

@MainActor
struct PDFReflowSessionMarkTests {
    @Test func resolvingAndForgettingMarksPersistsPerBook() throws {
        let defaults = try #require(UserDefaults(suiteName: "PDFReflowSessionMarkTests.\(UUID().uuidString)"))
        let store = PDFReflowStore(defaults: defaults)
        let session = PDFReflowSession(bookID: "book", pageCount: 4, originPage: 0, store: store)

        session.resolveMark("m1", at: PDFReflowAnchor(page: 1, block: 0))
        #expect(session.reviewedMarkIDs == ["m1"])
        #expect(PDFReflowSession(bookID: "book", pageCount: 4, originPage: 0, store: store).resolvedMarkAnchors == ["m1": PDFReflowAnchor(page: 1, block: 0)])

        session.forgetMark("m1")
        #expect(session.reviewedMarkIDs.isEmpty)
        #expect(store.resolvedMarkAnchors(forBookID: "book").isEmpty)
        #expect(store.reviewedMarkIDs(forBookID: "book").isEmpty)
    }
}
