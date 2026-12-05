import CoreGraphics

enum ReaderSpreadPolicy {
    static let minimumSpreadWidth: CGFloat = 800
    static let minimumSpreadHeight: CGFloat = 500

    static func showsSpine(
        canvas: CGSize,
        columnMode: ReaderColumnOption,
        scrollEnabled: Bool,
        isFixedLayout: Bool,
        usesAccessibilityType: Bool = false
    ) -> Bool {
        guard !scrollEnabled, !isFixedLayout, !usesAccessibilityType, columnMode != .one else { return false }
        return canvas.width > canvas.height
            && canvas.width >= minimumSpreadWidth
            && canvas.height >= minimumSpreadHeight
    }

    static func lecternHalves(canvas: CGSize, pose: HingePose, fold: FoldLine?) -> FoldLine.Halves? {
        guard pose == .tabletop else { return nil }
        return fold?.halves(canvasHeight: canvas.height)
    }

    /// An open Duo held sideways shows a PDF as two facing pages at the hinge, as it does for reflowable EPUBs.
    /// Canvases without a vertical fold keep the book's own two-page setting.
    static func showsPDFSpread(canvas: CGSize, fold: FoldLine?, scrollEnabled: Bool) -> Bool {
        guard !scrollEnabled, fold?.axis == .vertical else { return false }
        return canvas.width > canvas.height
            && canvas.width >= minimumSpreadWidth
            && canvas.height >= minimumSpreadHeight
    }

    /// The layout the PDF view shows: the reader's own two-page choice when there is one, else the spread.
    static func pdfLayout(_ stored: PDFReadingLayout, twoPageChoice: Bool?, spread: Bool) -> PDFReadingLayout {
        var layout = stored
        layout.twoPageEnabled = twoPageChoice ?? spread
        return layout
    }
}
