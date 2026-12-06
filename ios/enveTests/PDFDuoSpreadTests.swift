import CoreGraphics
import Foundation
import Testing

@testable import enve

@MainActor
final class PDFDuoSpreadTests {
    private let fixture: OfflineAvailabilityFixture
    private let hinge = FoldLine(axis: .vertical, center: 475.5, clearance: 40.5, isActive: false)

    init() throws { fixture = try OfflineAvailabilityFixture() }
    deinit {
        let captured = fixture
        Task { @MainActor in await captured.close() }
    }

    @Test func openDuoSidewaysIsASpread() {
        #expect(ReaderSpreadPolicy.showsPDFSpread(canvas: CGSize(width: 951, height: 669), fold: hinge, scrollEnabled: false))
        // Book pose: the fold is active, still vertical.
        var folded = hinge
        folded.isActive = true
        #expect(ReaderSpreadPolicy.showsPDFSpread(canvas: CGSize(width: 951, height: 669), fold: folded, scrollEnabled: false))
    }

    @Test func closedUprightTabletopScrolledAndHingelessKeepOnePage() {
        // Open upright and tabletop: the fold runs across the canvas.
        let across = FoldLine(axis: .horizontal, center: 475.5, clearance: 40.5, isActive: true)
        #expect(!ReaderSpreadPolicy.showsPDFSpread(canvas: CGSize(width: 669, height: 951), fold: across, scrollEnabled: false))
        // Closed outer display in either orientation: no fold.
        #expect(!ReaderSpreadPolicy.showsPDFSpread(canvas: CGSize(width: 466, height: 678), fold: nil, scrollEnabled: false))
        #expect(!ReaderSpreadPolicy.showsPDFSpread(canvas: CGSize(width: 678, height: 466), fold: nil, scrollEnabled: false))
        // An iPad in landscape keeps the book's own two-page setting.
        #expect(!ReaderSpreadPolicy.showsPDFSpread(canvas: CGSize(width: 1180, height: 820), fold: nil, scrollEnabled: false))
        #expect(!ReaderSpreadPolicy.showsPDFSpread(canvas: CGSize(width: 951, height: 669), fold: hinge, scrollEnabled: true))
        // A Split View window beside the hinge is below the spread size.
        #expect(!ReaderSpreadPolicy.showsPDFSpread(canvas: CGSize(width: 700, height: 669), fold: hinge, scrollEnabled: false))
    }

    @Test func accessibilitySizesKeepTheStoredChoice() {
        let automatic = ReaderSpreadPolicy.showsPDFSpread(
            canvas: CGSize(width: 867, height: 669), fold: hinge, scrollEnabled: false, usesAccessibilityType: true
        )
        #expect(!automatic)
        let reader = makeReader()
        reader.setPDFSpread(true)
        reader.setPDFSpread(automatic)
        #expect(!reader.pdfLayout.twoPageEnabled)
        var manual = reader.pdfLayout
        manual.twoPageEnabled = true
        reader.setPDFLayout(manual)
        #expect(reader.pdfLayout.twoPageEnabled)
    }

    @Test func fullBleedPDFViewportUsesTheHingeInReaderCoordinates() {
        let full = CGRect(x: 0, y: 0, width: 951, height: 669)
        #expect(ReaderSpreadPolicy.pdfViewport(in: full, centeredOn: hinge) == full)
        var offsetFold = hinge
        offsetFold.center -= 84
        let leadingStatusColumn = full.offsetBy(dx: -84, dy: 0)
        #expect(ReaderSpreadPolicy.pdfViewport(in: leadingStatusColumn, centeredOn: offsetFold) == leadingStatusColumn)
        let narrow = CGRect(x: 100, y: 0, width: 771, height: 669)
        let spread = ReaderSpreadPolicy.pdfViewport(in: narrow, centeredOn: hinge)
        #expect(spread.midX == hinge.center)
        #expect(narrow.contains(spread))
        #expect(ReaderSpreadPolicy.pdfViewport(in: narrow, centeredOn: nil) == narrow)
    }

    @Test func theSpreadTurnsTwoPagesOnAndOffWithTheCanvas() {
        let reader = makeReader()
        #expect(!reader.pdfLayout.twoPageEnabled)
        reader.setPDFSpread(true)
        #expect(reader.pdfLayout.twoPageEnabled)
        // Turning advances by a spread.
        #expect(ReaderPagedPagePolicy.adjacentPDFPageIndex(from: 0, by: 1, pageCount: 6, layout: reader.pdfLayout) == 2)
        reader.setPDFSpread(false)
        #expect(!reader.pdfLayout.twoPageEnabled)
        #expect(ReaderPagedPagePolicy.adjacentPDFPageIndex(from: 0, by: 1, pageCount: 6, layout: reader.pdfLayout) == 1)
    }

    @Test func aSpreadIsNotStoredAsTheReadersChoice() {
        let bookID = "spread-\(UUID().uuidString)"
        let reader = makeReader(bookID: bookID)
        reader.setPDFSpread(true)
        var adjusted = reader.pdfLayout
        adjusted.pageAdjust = .fillWidth
        reader.setPDFLayout(adjusted)
        #expect(reader.pdfLayout.twoPageEnabled)
        // Closed again (a fresh reader without the spread) the book reads one page at a time.
        #expect(!makeReader(bookID: bookID).pdfLayout.twoPageEnabled)
    }

    @Test func turningTwoPagesOffOnTheSpreadSticksForTheBook() {
        let bookID = "choice-\(UUID().uuidString)"
        let reader = makeReader(bookID: bookID)
        reader.setPDFSpread(true)
        var single = reader.pdfLayout
        single.twoPageEnabled = false
        reader.setPDFLayout(single)
        #expect(!reader.pdfLayout.twoPageEnabled)

        let reopened = makeReader(bookID: bookID)
        reopened.setPDFSpread(true)
        #expect(!reopened.pdfLayout.twoPageEnabled)

        // Back on while the spread holds: the choice is cleared, so closed the book reads one page again.
        var both = reopened.pdfLayout
        both.twoPageEnabled = true
        reopened.setPDFLayout(both)
        #expect(reopened.pdfLayout.twoPageEnabled)
        reopened.setPDFSpread(false)
        #expect(!reopened.pdfLayout.twoPageEnabled)
        let closed = makeReader(bookID: bookID)
        closed.setPDFSpread(true)
        #expect(closed.pdfLayout.twoPageEnabled)
    }

    @Test func turningTwoPagesOnWithoutTheSpreadSticksEverywhere() {
        let bookID = "choice-\(UUID().uuidString)"
        let reader = makeReader(bookID: bookID)
        var both = reader.pdfLayout
        both.twoPageEnabled = true
        reader.setPDFLayout(both)
        reader.setPDFSpread(true)
        reader.setPDFSpread(false)
        #expect(reader.pdfLayout.twoPageEnabled)
        #expect(makeReader(bookID: bookID).pdfLayout.twoPageEnabled)
    }

    private func makeReader(bookID: String = "spread-\(UUID().uuidString)") -> ReaderPagedContentController {
        ReaderPagedContentController(
            book: Book(id: bookID, title: "Atlas", source: .local, mediaType: .ebook, ebookFormat: "pdf", libraryId: "debug"),
            providerResolver: NoProviders(),
            libraryCache: LibraryBookCache(),
            appearanceController: ReaderAppearanceController(appearance: ClassicReaderAppearance(), persist: { _ in }),
            profileSession: fixture.session
        )
    }

    private final class NoProviders: LibraryProviderResolving {
        func provider(for providerId: UUID) -> LibraryProvider? { nil }
        func provider(for book: Book) -> LibraryProvider? { nil }
    }
}
