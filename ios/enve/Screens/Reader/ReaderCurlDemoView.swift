#if os(iOS)
import SwiftUI

// Plays `ReaderCurlDemo` each time `run` increases past zero, with the tuning current at that moment.
// Decorative: callers describe the gesture in text.
struct ReaderCurlDemoView: View {
    let run: Int
    let paper: UIColor
    let ink: UIColor
    let tuning: ReaderCurlTuning
    var onFinish: () -> Void = {}

    @Environment(\.hearth) private var hearth
    @Environment(\.displayScale) private var displayScale
    @State private var start = Date()
    @State private var playing = false
    @State private var played = ReaderCurlTuning.standard

    var body: some View {
        GeometryReader { proxy in
            let layout = ReaderCurlLeafLayout(size: proxy.size, isRightToLeft: false, tuning: played)
            let demo = ReaderCurlDemo(layout: layout)
            TimelineView(.animation(paused: !playing)) { context in
                let elapsed = playing ? context.date.timeIntervalSince(start) : ReaderCurlDemo.duration
                let geometry = demo.geometry(at: elapsed)
                let touching = playing && demo.isTouching(at: elapsed)
                ZStack(alignment: .topLeading) {
                    DemoLeaf(
                        layout: layout, paper: paper, geometry: geometry, touching: touching,
                        front: { face("The corner lifts as your thumb draws it across.", number: 1, size: proxy.size) },
                        back: { face("Let go early and the page settles back.", number: 2, size: proxy.size) }
                    )
                    .id("\(proxy.size.width)x\(proxy.size.height)-\(run)")
                    if touching {
                        let tip = layout.display(geometry.tip)
                        Circle()
                            .fill(hearth.ember.opacity(0.32))
                            .overlay { Circle().strokeBorder(hearth.ember.opacity(0.7), lineWidth: 1.5) }
                            .frame(width: 34, height: 34)
                            .position(
                                x: min(max(tip.x, 17), proxy.size.width - 17),
                                y: min(max(tip.y, 17), proxy.size.height - 17)
                            )
                    }
                }
            }
        }
        .accessibilityHidden(true)
        .allowsHitTesting(false)
        .task(id: run) {
            guard run > 0 else { return }
            played = tuning
            start = .now
            playing = true
            try? await Task.sleep(for: .seconds(ReaderCurlDemo.duration))
            guard !Task.isCancelled else { return }
            playing = false
            onFinish()
        }
    }

    private func face(_ text: String, number: Int, size: CGSize) -> UIImage? {
        let content = Text(text)
            .font(.hearthDisplay(15, weight: .regular))
            .foregroundStyle(Color(uiColor: ink))
            .lineSpacing(3)
            .padding(16)
            .frame(width: size.width, height: size.height, alignment: .topLeading)
            .background(Color(uiColor: paper))
            .overlay(alignment: .bottomTrailing) {
                Text("\(number)")
                    .font(.hearthCaption.monospacedDigit())
                    .foregroundStyle(Color(uiColor: ink).opacity(0.5))
                    .padding(10)
            }
        let renderer = ImageRenderer(content: content)
        renderer.scale = displayScale
        return renderer.uiImage
    }

    private struct DemoLeaf: UIViewRepresentable {
        let layout: ReaderCurlLeafLayout
        let paper: UIColor
        let geometry: ReaderCurlGeometry
        let touching: Bool
        let front: () -> UIImage?
        let back: () -> UIImage?

        func makeUIView(context: Context) -> ReaderCurlView {
            let view = ReaderCurlView(
                frame: CGRect(origin: .zero, size: layout.size), layout: layout, paper: paper, geometry: geometry
            )
            let first = front()
            view.setSource(UIImageView(image: first)) { UIImageView(image: first) }
            let second = back()
            view.setDestination { UIImageView(image: second) }
            return view
        }

        func updateUIView(_ view: ReaderCurlView, context: Context) {
            view.apply(geometry, touching: touching)
        }

        static func dismantleUIView(_ view: ReaderCurlView, coordinator: ()) {
            view.invalidate()
        }
    }
}
#endif
