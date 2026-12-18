#if os(iOS)
import SwiftUI

struct ReaderScenePageTurnSampler: View {
    enum Style: String, CaseIterable, Identifiable {
        case slide, curl, scroll

        var id: String { rawValue }

        var label: String {
            switch self {
            case .slide: "Slide"
            case .curl: "Curl"
            case .scroll: "Scroll"
            }
        }

        init(_ appearance: ClassicReaderAppearance) {
            if appearance.scrollEnabled {
                self = .scroll
            } else {
                self = appearance.pageTurnAnimation == .curl ? .curl : .slide
            }
        }
    }

    let appearance: ClassicReaderAppearance
    var practiceOnly = false
    let onUse: (Style) -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.displayScale) private var displayScale
    @State private var style: Style?
    @State private var page = 0
    @State private var forward = true
    @State private var curl: SamplerCurl?
    @State private var demoRun = 0
    @State private var demoPlaying = false
    private let curlPreferences = ReaderCurlPreferenceStore.shared

    private struct SamplerCurl {
        let forward: Bool
        let layout: ReaderCurlLeafLayout
        let isTap: Bool
        var geometry: ReaderCurlGeometry
        var velocity: CGFloat?
    }

    private static let pages = [
        "The lamp threw a small circle on the desk, and the rest of the room went quiet around it.",
        "Outside, the street settled into evening. Somewhere a door closed, then nothing at all.",
        "She turned the page and found the sentence waiting, exactly where she had left it.",
    ]

    var body: some View {
        let selected = style ?? Style(appearance)
        VStack(alignment: .leading, spacing: 12) {
            Overline("Try a page turn")
            HStack(spacing: 8) {
                ForEach(Style.allCases) { option in
                    HearthChip(title: option.label, isSelected: selected == option) {
                        PlatformHaptics.selection()
                        curl = nil
                        style = option
                        page = 0
                        if option == .curl, !reduceMotion, !curlPreferences.hasSeenDemo {
                            curlPreferences.hasSeenDemo = true
                            playDemo()
                        }
                    }
                    .accessibilityIdentifier("reader-turn-sampler-\(option.rawValue)")
                }
            }

            samplePage(selected)
                .frame(height: 132)
                .clipShape(RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous))
                .overlay {
                    RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous)
                        .strokeBorder(hearth.hairline, lineWidth: 1)
                }

            HStack {
                Text(caption(for: selected))
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 12)
                if selected == .curl, !reduceMotion {
                    Button("Show me") {
                        PlatformHaptics.selection()
                        playDemo()
                    }
                    .font(.hearthUI(13, weight: .semibold))
                    .tint(hearth.ember)
                    .frame(minHeight: 44)
                    .accessibilityLabel("Replay curl demonstration")
                    .accessibilityIdentifier("reader-turn-sampler-curl-demo")
                }
                if !practiceOnly, selected != Style(appearance) {
                    Button("Use \(selected.label)") {
                        PlatformHaptics.selection()
                        onUse(selected)
                    }
                    .font(.hearthUI(13, weight: .semibold))
                    .tint(hearth.ember)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("reader-turn-sampler-use")
                }
            }
        }
    }

    @ViewBuilder
    private func samplePage(_ style: Style) -> some View {
        switch style {
        case .scroll:
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    ForEach(Self.pages, id: \.self) { pageText($0) }
                }
                .padding(16)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .scrollIndicators(.hidden)
            .background(pageBackground)
            .accessibilityLabel("Scrolling sample")
        case .curl where !reduceMotion:
            GeometryReader { proxy in
                ZStack {
                    pageFace(page)
                    if let curl {
                        SamplerLeaf(
                            curl: curl,
                            paper: appearance.shellBackgroundColor,
                            source: { sampleImage(page, size: proxy.size) },
                            destination: { sampleImage(page + (curl.forward ? 1 : -1), size: proxy.size) }
                        ) { committed in
                            if committed { page += curl.forward ? 1 : -1 }
                            self.curl = nil
                        }
                        .allowsHitTesting(false)
                    } else if demoPlaying {
                        ReaderCurlDemoView(
                            run: demoRun,
                            paper: appearance.shellBackgroundColor,
                            ink: appearance.shellTextColor,
                            tuning: curlPreferences.tuning
                        ) { demoPlaying = false }
                    }
                }
                .contentShape(Rectangle())
                .onTapGesture { location in
                    demoPlaying = false
                    beginCurl(forward: location.x > proxy.size.width / 2, at: location, size: proxy.size, tracking: false)
                }
                .gesture(curlDrag(size: proxy.size))
                .onChange(of: proxy.size) { curl = nil }
            }
            .onDisappear {
                curl = nil
                demoPlaying = false
            }
            .accessibilityElement(children: .combine)
            .accessibilityLabel("\(style.label) sample, page \(page + 1) of \(Self.pages.count)")
            .accessibilityAction(named: "Next page") { turn(forward: true) }
            .accessibilityAction(named: "Previous page") { turn(forward: false) }
        case .slide, .curl:
            GeometryReader { proxy in
                ZStack {
                    ForEach([page], id: \.self) { index in
                        pageFace(index)
                            .zIndex(Double(-index))
                            .transition(transition(for: style))
                    }
                }
                .contentShape(Rectangle())
                .onTapGesture { location in turn(forward: location.x > proxy.size.width / 2) }
            }
            .gesture(
                DragGesture(minimumDistance: 20).onEnded { value in
                    turn(forward: value.translation.width < 0)
                }
            )
            .accessibilityElement(children: .combine)
            .accessibilityLabel("\(style.label) sample, page \(page + 1) of \(Self.pages.count)")
            .accessibilityAction(named: "Next page") { turn(forward: true) }
            .accessibilityAction(named: "Previous page") { turn(forward: false) }
        }
    }

    private func pageFace(_ index: Int) -> some View {
        pageText(Self.pages[index])
            .padding(16)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .background(pageBackground)
            .overlay(alignment: .bottomTrailing) {
                Text("\(index + 1)")
                    .font(.hearthCaption.monospacedDigit())
                    .foregroundStyle(pageInk.opacity(0.5))
                    .padding(10)
            }
    }

    private func sampleImage(_ index: Int, size: CGSize) -> UIImage? {
        let renderer = ImageRenderer(content: pageFace(index).frame(width: size.width, height: size.height))
        renderer.scale = displayScale
        return renderer.uiImage
    }

    private func curlDrag(size: CGSize) -> some Gesture {
        DragGesture(minimumDistance: 8)
            .onChanged { value in
                demoPlaying = false
                if curl == nil {
                    beginCurl(forward: value.translation.width < 0, at: value.startLocation, size: size, tracking: true)
                }
                guard var tracked = curl, tracked.velocity == nil else { return }
                let delta = CGPoint(x: value.translation.width, y: value.translation.height)
                tracked.geometry = tracked.layout.tracking(translation: delta, corner: tracked.geometry.corner)
                curl = tracked
            }
            .onEnded { value in
                if curl?.velocity == nil { curl?.velocity = value.velocity.width }
            }
    }

    private func beginCurl(forward: Bool, at location: CGPoint, size: CGSize, tracking: Bool) {
        guard curl == nil, Self.pages.indices.contains(page + (forward ? 1 : -1)) else { return }
        let layout = ReaderCurlLeafLayout(
            size: size, isRightToLeft: false, forward: forward, tuning: curlPreferences.tuning
        )
        let corner = ReaderCurlGeometry.corner(forTouchAt: location, in: size)
        curl = SamplerCurl(
            forward: forward, layout: layout, isTap: !tracking, geometry: layout.initialGeometry(corner: corner),
            velocity: tracking ? nil : 0
        )
    }

    private struct SamplerLeaf: UIViewRepresentable {
        let curl: SamplerCurl
        let paper: UIColor
        let source: () -> UIImage?
        let destination: () -> UIImage?
        let finish: (Bool) -> Void

        func makeUIView(context: Context) -> ReaderCurlView {
            let view = ReaderCurlView(
                frame: CGRect(origin: .zero, size: curl.layout.size),
                layout: curl.layout, paper: paper, geometry: curl.geometry
            )
            let first = source()
            view.setSource(UIImageView(image: first)) { UIImageView(image: first) }
            view.setDestination { UIImageView(image: destination()) }
            return view
        }

        func updateUIView(_ view: ReaderCurlView, context: Context) {
            guard !view.isSettling else { return }
            view.apply(curl.geometry, touching: !curl.isTap && curl.velocity == nil)
            guard let velocity = curl.velocity else { return }
            let commit = curl.isTap || view.shouldCommit(velocityX: velocity)
            view.settle(committing: commit, velocityX: velocity) {
                Task { @MainActor in finish(commit) }
            }
        }

        static func dismantleUIView(_ view: ReaderCurlView, coordinator: ()) {
            view.invalidate()
        }
    }

    private func pageText(_ text: String) -> some View {
        Text(text)
            .font(.hearthDisplay(15, weight: .regular))
            .foregroundStyle(pageInk)
            .lineSpacing(3)
    }

    private var pageBackground: Color { Color(uiColor: appearance.shellBackgroundColor) }
    private var pageInk: Color { Color(uiColor: appearance.shellTextColor) }

    private func playDemo() {
        curl = nil
        demoRun += 1
        demoPlaying = true
    }

    private func turn(forward: Bool) {
        guard curl == nil else { return }
        let next = page + (forward ? 1 : -1)
        guard Self.pages.indices.contains(next) else { return }
        self.forward = forward
        withAnimation(reduceMotion ? .easeInOut(duration: 0.2) : .easeInOut(duration: 0.45)) {
            page = next
        }
    }

    private func transition(for style: Style) -> AnyTransition {
        if reduceMotion { return .opacity }
        switch style {
        case .curl:
            return .opacity
        case .slide, .scroll:
            return .asymmetric(
                insertion: .move(edge: forward ? .trailing : .leading),
                removal: .move(edge: forward ? .leading : .trailing)
            )
        }
    }

    private func caption(for style: Style) -> String {
        if reduceMotion && style != .scroll { return "Reduce Motion replaces page movement with a fade." }
        return switch style {
        case .slide: "Tap or swipe the sample to turn."
        case .curl: "Drag a corner to lift the page, or tap an edge."
        case .scroll: "Scroll through the chapter without pages."
        }
    }
}
#endif
