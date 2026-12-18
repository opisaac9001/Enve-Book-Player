import CoreGraphics

// A scripted corner drag that lifts the page partway and lets it fall back, so the demo never changes page.
nonisolated struct ReaderCurlDemo: Sendable {
    static let duration: Double = 2.6
    static let peak: CGFloat = 0.4

    let layout: ReaderCurlLeafLayout

    func progress(at time: Double) -> CGFloat {
        switch time {
        case ..<0.3: 0
        case ..<1.3: Self.peak * Self.ease(CGFloat((time - 0.3) / 1.0))
        case ..<1.7: Self.peak
        case ..<2.3: Self.peak * (1 - Self.ease(CGFloat((time - 1.7) / 0.6)))
        default: 0
        }
    }

    // The finger rests on the page before the drag and lifts off as the leaf falls back.
    func isTouching(at time: Double) -> Bool { time >= 0.15 && time < 1.7 }

    func isFinished(at time: Double) -> Bool { time >= Self.duration }

    func geometry(at time: Double) -> ReaderCurlGeometry {
        .lifted(size: layout.leafSize, corner: .bottom, progress: progress(at: time), lift: layout.naturalLift * 1.3)
    }

    private static func ease(_ t: CGFloat) -> CGFloat {
        let x = min(max(t, 0), 1)
        return x * x * (3 - 2 * x)
    }
}
