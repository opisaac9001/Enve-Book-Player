import CoreGraphics

// A reader's zoom on one page, carried to the next page in flat reference mode when the pages share a shape.
nonisolated struct ReaderReferenceZoom: Equatable, Sendable {
    static let aspectTolerance: CGFloat = 0.03
    static let sizeTolerance: CGFloat = 0.1

    // Relative to the scale that fits the page; 1 is unzoomed.
    let scale: CGFloat
    // The visible centre as a fraction of the zoomed content.
    let anchor: CGPoint
    let pageSize: CGSize

    func carried(to nextPageSize: CGSize) -> ReaderReferenceZoom? {
        guard scale > 1.01, pageSize.width > 0, pageSize.height > 0,
            nextPageSize.width > 0, nextPageSize.height > 0
        else { return nil }
        let aspect = (nextPageSize.width / nextPageSize.height) / (pageSize.width / pageSize.height)
        let width = nextPageSize.width / pageSize.width
        guard abs(aspect - 1) <= Self.aspectTolerance, abs(width - 1) <= Self.sizeTolerance else { return nil }
        return ReaderReferenceZoom(scale: scale, anchor: anchor, pageSize: nextPageSize)
    }

    static func anchor(contentOffset: CGPoint, viewport: CGSize, contentSize: CGSize) -> CGPoint {
        CGPoint(
            x: contentSize.width > 0 ? (contentOffset.x + viewport.width / 2) / contentSize.width : 0.5,
            y: contentSize.height > 0 ? (contentOffset.y + viewport.height / 2) / contentSize.height : 0.5
        )
    }

    // Leading and trailing insets let a scroll view rest past its content edge, as UIKit allows.
    func contentOffset(
        contentSize: CGSize,
        viewport: CGSize,
        leading: CGPoint = .zero,
        trailing: CGPoint = .zero
    ) -> CGPoint {
        func clamp(_ value: CGFloat, low: CGFloat, high: CGFloat) -> CGFloat { min(max(value, low), max(high, low)) }
        return CGPoint(
            x: clamp(anchor.x * contentSize.width - viewport.width / 2,
                low: -leading.x, high: contentSize.width + trailing.x - viewport.width),
            y: clamp(anchor.y * contentSize.height - viewport.height / 2,
                low: -leading.y, high: contentSize.height + trailing.y - viewport.height)
        )
    }
}
