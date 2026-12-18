#if os(iOS)
import SwiftUI

/// A brief margin wash of rain, embers or waves. It plays only while the glimpse is fresh, so reopening a view never replays it.
struct ReaderSceneWeatherGlimpse: View {
    let glimpse: ReaderSceneGlimpse?

    @Environment(\.hearth) private var hearth
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var visible: ReaderSceneGlimpse?

    var body: some View {
        ZStack {
            if let visible {
                TimelineView(.animation) { context in
                    Canvas { canvas, size in
                        let progress = min(max(context.date.timeIntervalSince(visible.startedAt) / ReaderSceneGlimpse.duration, 0), 1)
                        draw(visible.weather, progress: progress, in: &canvas, size: size)
                    }
                }
                .transition(.opacity)
            }
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
        .task(id: glimpse?.id) {
            guard let glimpse, !reduceMotion, glimpse.isVisible(at: Date()) else { return }
            visible = glimpse
            let remaining = ReaderSceneGlimpse.duration - Date().timeIntervalSince(glimpse.startedAt)
            try? await Task.sleep(for: .seconds(max(remaining, 0)))
            if visible == glimpse { visible = nil }
        }
    }

    private func draw(_ weather: ReaderSceneWeather, progress: Double, in canvas: inout GraphicsContext, size: CGSize) {
        let envelope = sin(progress * .pi)
        let band = min(size.width * 0.12, 48)
        let bands = [CGRect(x: 0, y: 0, width: band, height: size.height),
                     CGRect(x: size.width - band, y: 0, width: band, height: size.height)]

        for (side, rect) in bands.enumerated() {
            switch weather {
            case .rain:
                for index in 0..<16 {
                    let seed = Double(index * 2 + side)
                    let x = rect.minX + fraction(seed * 0.618) * rect.width
                    let y = fraction(fraction(seed * 0.371) + progress * 1.4) * rect.height
                    var path = Path()
                    path.move(to: CGPoint(x: x, y: y))
                    path.addLine(to: CGPoint(x: x - 2, y: y + 11))
                    canvas.stroke(path, with: .color(hearth.textSecondary.opacity(0.45 * envelope)), lineWidth: 1.2)
                }
            case .fire:
                for index in 0..<12 {
                    let seed = Double(index * 2 + side)
                    let rise = fraction(fraction(seed * 0.293) + progress * 0.8)
                    let x = rect.midX + sin(seed + progress * 9) * rect.width * 0.35
                    let y = rect.maxY - rise * rect.height * 0.55
                    let radius = 1.2 + fraction(seed * 0.71) * 1.6
                    let flicker = 0.5 + 0.5 * sin(seed * 3 + progress * 30)
                    canvas.fill(
                        Path(ellipseIn: CGRect(x: x - radius, y: y - radius, width: radius * 2, height: radius * 2)),
                        with: .color(hearth.ember.opacity(envelope * (1 - rise) * (0.35 + 0.5 * flicker)))
                    )
                }
            case .sea:
                for line in 0..<3 {
                    let baseline = rect.maxY - 28 - Double(line) * 16
                    var path = Path()
                    path.move(to: CGPoint(x: rect.minX, y: baseline))
                    for step in stride(from: 0.0, through: 1.0, by: 0.05) {
                        let x = rect.minX + step * rect.width
                        let y = baseline + sin(step * .pi * 2 + progress * .pi * 3 + Double(line)) * 4
                        path.addLine(to: CGPoint(x: x, y: y))
                    }
                    canvas.stroke(path, with: .color(hearth.textSecondary.opacity(0.35 * envelope)), lineWidth: 1.4)
                }
            }
        }
    }

    private func fraction(_ value: Double) -> Double {
        value - value.rounded(.down)
    }
}
#endif
