#if os(iOS)
import SwiftUI

struct ReaderCoverOpening: ViewModifier {
    let open: Bool
    let reversed: Bool

    func body(content: Content) -> some View {
        content
            .rotation3DEffect(
                .degrees(open ? (reversed ? 92 : -92) : 0),
                axis: (x: 0, y: 1, z: 0),
                anchor: reversed ? .trailing : .leading,
                perspective: 0.38
            )
            .opacity(open ? 0 : 1)
    }
}

/// The window point of the swatch the reader last chose, so the next paper change can spread from it.
@MainActor
final class ReaderPaperRevealOrigin {
    static let shared = ReaderPaperRevealOrigin()

    private var point: CGPoint?
    private var markedAt = ContinuousClock.now

    func mark(_ point: CGPoint) {
        self.point = point
        markedAt = .now
    }

    func consume() -> CGPoint? {
        defer { point = nil }
        return markedAt.duration(to: .now) < .seconds(2) ? point : nil
    }
}

struct ReaderPaperTransition: View {
    let paper: UIColor
    let reflowing: Bool
    let quiet: Bool
    var instant = false

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var previous: UIColor?
    @State private var revealed = true
    @State private var origin: CGPoint?
    @State private var frame: CGRect = .zero

    private var fades: Bool { quiet || reduceMotion }

    var body: some View {
        GeometryReader { geo in
            if let previous {
                let center = origin ?? CGPoint(x: geo.size.width / 2, y: geo.size.height)
                let size = Self.coveringDiameter(from: center, in: geo.size)
                Color(previous)
                    .mask {
                        ZStack {
                            Color.white
                            if !fades {
                                Circle()
                                    .frame(width: size, height: size)
                                    .scaleEffect(revealed ? 1 : 0)
                                    .position(center)
                                    .blendMode(.destinationOut)
                            }
                        }
                        .compositingGroup()
                    }
                    .opacity(fades && revealed ? 0 : 1)
            }
        }
        .onChange(of: paper) { old, new in
            guard old != new else { return }
            origin = ReaderPaperRevealOrigin.shared.consume().map {
                CGPoint(x: $0.x - frame.minX, y: $0.y - frame.minY)
            }
            previous = old
            revealed = false
        }
        .task(id: Reveal(paper: paper, reflowing: reflowing)) {
            guard let previous, !reflowing else { return }
            if instant {
                revealed = true
                self.previous = nil
                return
            }
            try? await Task.sleep(for: .milliseconds(42))
            guard !Task.isCancelled, self.previous == previous else { return }
            withAnimation(.easeOut(duration: fades ? 0.15 : 0.34)) { revealed = true }
            try? await Task.sleep(for: .milliseconds(375))
            if !Task.isCancelled { self.previous = nil }
        }
        .ignoresSafeArea()
        .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { frame = $0 }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }

    private static func coveringDiameter(from center: CGPoint, in size: CGSize) -> CGFloat {
        let corners = [CGPoint.zero, CGPoint(x: size.width, y: 0), CGPoint(x: 0, y: size.height), CGPoint(x: size.width, y: size.height)]
        return 2 * (corners.map { hypot($0.x - center.x, $0.y - center.y) }.max() ?? 0) + 2
    }

    private struct Reveal: Equatable {
        let paper: UIColor
        let reflowing: Bool
    }
}
struct ReaderLanding: Identifiable {
    let id = UUID()
    let fromRight: Bool
    let forward: Bool
    let count: Int
    let scrolling: Bool

    init?(pages: Int, reversed: Bool, scrolling: Bool) {
        guard pages != 0 else { return nil }
        self.scrolling = scrolling
        forward = pages > 0
        fromRight = (pages > 0) != reversed
        count = scrolling ? 1 : min(5, 1 + Int(log2(Double(abs(pages)))))
    }
}

struct ReaderLandingLeaves: View {
    let landing: ReaderLanding
    let paper: UIColor
    @State private var finished = false

    var body: some View {
        GeometryReader { geo in
            let direction: CGFloat = landing.fromRight ? 1 : -1
            ZStack {
                if landing.scrolling {
                    LinearGradient(colors: [.clear, Color(uiColor: paper).opacity(0.65), .clear],
                                   startPoint: .top, endPoint: .bottom)
                        .offset(y: (landing.forward ? 1 : -1) * geo.size.height * (finished ? -1 : 1))
                        .animation(.easeOut(duration: 0.27), value: finished)
                } else {
                    ForEach(0..<landing.count, id: \.self) { leaf in
                        LinearGradient(colors: [.black.opacity(0.12), Color(uiColor: paper), .white.opacity(0.14)],
                                       startPoint: .leading, endPoint: .trailing)
                            .frame(width: min(84, geo.size.width * 0.15))
                            .rotation3DEffect(.degrees(finished ? -74 * direction : 60 * direction),
                                              axis: (0, 1, 0))
                            .offset(x: direction * geo.size.width * (finished ? -0.65 : 0.65))
                            .animation(.easeInOut(duration: 0.22).delay(Double(leaf) * 0.043), value: finished)
                    }
                }
            }
            .frame(width: geo.size.width, height: geo.size.height)
        }
        .clipped()
        .allowsHitTesting(false)
        .accessibilityHidden(true)
        .onAppear { finished = true }
    }
}
#endif
