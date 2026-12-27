import SwiftUI
import UIKit

struct TVPlaybackTimeline: View {
    @Environment(PlayerViewModel.self) private var player
    @Environment(\.hearth) private var hearth
    @AppStorage("enveTV.chapterTimeline") private var chapterMode = false
    @State private var focused = false
    @State private var preview: Double?
    @State private var heldRange: ClosedRange<Double>?

    private var chapterRange: ClosedRange<Double>? {
        guard let chapter = player.currentChapter, chapter.start >= 0,
              chapter.start <= player.progress, player.progress < chapter.end else { return nil }
        let end = min(chapter.end, player.duration)
        return end > chapter.start ? chapter.start...end : nil
    }

    private var bounds: ClosedRange<Double> {
        if let heldRange { return heldRange }
        if chapterMode, let chapterRange { return chapterRange }
        return 0...max(0, player.duration)
    }

    var body: some View {
        let range = bounds
        let seconds = min(range.upperBound, max(range.lowerBound, preview ?? player.progress))
        let span = range.upperBound - range.lowerBound
        let fraction = span > 0 ? (seconds - range.lowerBound) / span : 0
        let chapter = player.chapters.first { $0.start <= seconds && seconds < $0.end }
        let scope = chapterMode && chapterRange != nil ? "Chapter" : "Full Book"
        let ready = player.isPlaybackLoaded && span > 0
        VStack(spacing: 12) {
            HStack(spacing: 18) {
                Text(chapter?.title ?? player.currentChapter?.title ?? "Playback position")
                    .font(.body.weight(.medium)).lineLimit(1)
                Spacer()
                if chapterRange != nil {
                    Button {
                        chapterMode.toggle()
                    } label: {
                        Label(scope, systemImage: "arrow.left.arrow.right").font(.caption.weight(.medium))
                    }
                    .buttonBorderShape(.capsule)
                    .accessibilityHint("Switch between chapter and full book duration")
                }
            }
            VStack(spacing: 8) {
                GeometryReader { proxy in
                    let diameter = focused ? 34.0 : 19.0
                    let width = max(0, proxy.size.width - diameter)
                    ZStack(alignment: .leading) {
                        Capsule().fill(hearth.text.opacity(0.26))
                        Capsule().fill(hearth.ember).frame(width: width * fraction + diameter / 2)
                        Circle().fill(focused ? hearth.text : hearth.ember)
                            .frame(width: diameter, height: diameter)
                            .shadow(color: hearth.bgSunken, radius: 5)
                            .offset(x: width * fraction)
                    }
                    .frame(height: focused ? 13 : 8)
                    .frame(maxHeight: .infinity)
                }
                .frame(height: 40)
                HStack {
                    Text(PlaybackTime.clock(seconds - range.lowerBound))
                    Spacer()
                    if preview != nil {
                        Text("Select to seek   ·   Back to cancel")
                    } else if focused {
                        Text("Swipe left or right to seek")
                    } else {
                        Text(PlaybackTime.clock(span))
                    }
                    Spacer()
                    Text("−" + PlaybackTime.clock(range.upperBound - seconds))
                }
                .font(.caption.monospacedDigit())
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 12)
            .background(hearth.text.opacity(focused ? 0.14 : 0.05), in: RoundedRectangle(cornerRadius: 22))
            .overlay {
                TimelineInput(
                    enabled: ready,
                    value: scope + ", " + PlaybackTime.clock(seconds - range.lowerBound) + " of " + PlaybackTime.clock(span),
                    focus: { active in
                        focused = active
                        if !active { cancel() }
                    },
                    move: { delta in
                        heldRange = range
                        let change = delta * span
                        preview = min(range.upperBound, max(range.lowerBound, (preview ?? player.progress) + change))
                    },
                    select: {
                        if let preview {
                            player.seek(to: preview)
                            cancel()
                        } else if chapterRange != nil {
                            chapterMode.toggle()
                        }
                    }
                )
            }
        }
        .foregroundStyle(hearth.text)
        .onExitCommand(perform: exitAction)
        .onChange(of: ready) { if !ready { cancel() } }
    }

    private var exitAction: (() -> Void)? {
        guard preview != nil else { return nil }
        return { cancel() }
    }

    private func cancel() {
        preview = nil
        heldRange = nil
    }
}

private struct TimelineInput: UIViewRepresentable {
    let enabled: Bool
    let value: String
    let focus: (Bool) -> Void
    let move: (Double) -> Void
    let select: () -> Void

    func makeUIView(context: Context) -> Surface { Surface() }

    func updateUIView(_ view: Surface, context: Context) {
        view.input = self
        view.accessibilityValue = value
    }

    final class Surface: UIView {
        var input: TimelineInput?
        private var repeating: Task<Void, Never>?
        private var consumed = Set<UIPress.PressType>()

        override var canBecomeFocused: Bool { input?.enabled == true }

        init() {
            super.init(frame: .zero)
            isAccessibilityElement = true
            accessibilityLabel = "Playback timeline"
            accessibilityTraits = .adjustable
            let pan = UIPanGestureRecognizer(target: self, action: #selector(scrub))
            pan.allowedTouchTypes = [NSNumber(value: UITouch.TouchType.indirect.rawValue)]
            addGestureRecognizer(pan)
        }

        required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

        override func didUpdateFocus(in context: UIFocusUpdateContext, with coordinator: UIFocusAnimationCoordinator) {
            super.didUpdateFocus(in: context, with: coordinator)
            if context.previouslyFocusedView === self {
                repeating?.cancel()
                consumed.removeAll()
                input?.focus(false)
            } else if context.nextFocusedView === self {
                input?.focus(true)
            }
        }

        override func gestureRecognizerShouldBegin(_ recognizer: UIGestureRecognizer) -> Bool {
            guard let pan = recognizer as? UIPanGestureRecognizer else { return super.gestureRecognizerShouldBegin(recognizer) }
            let velocity = pan.velocity(in: self)
            return isFocused && abs(velocity.x) > abs(velocity.y)
        }

        @objc private func scrub(_ pan: UIPanGestureRecognizer) {
            guard isFocused, bounds.width > 0, pan.state == .changed || pan.state == .began else { return }
            input?.move(pan.translation(in: self).x / bounds.width)
            pan.setTranslation(.zero, in: self)
        }

        override func pressesBegan(_ presses: Set<UIPress>, with event: UIPressesEvent?) {
            guard isFocused, let type = presses.first?.type, let input else {
                super.pressesBegan(presses, with: event)
                return
            }
            switch type {
            case .leftArrow, .rightArrow:
                let direction = type == .rightArrow ? 1.0 : -1.0
                input.move(direction / 100)
                repeating?.cancel()
                repeating = Task { [weak self] in
                    try? await Task.sleep(for: .milliseconds(350))
                    while !Task.isCancelled, self?.isFocused == true {
                        self?.input?.move(direction / 240)
                        try? await Task.sleep(for: .milliseconds(16))
                    }
                }
            case .select: input.select()
            default:
                super.pressesBegan(presses, with: event)
                return
            }
            consumed.insert(type)
        }

        override func pressesEnded(_ presses: Set<UIPress>, with event: UIPressesEvent?) {
            if let type = presses.first?.type, consumed.remove(type) != nil {
                repeating?.cancel()
            } else {
                super.pressesEnded(presses, with: event)
            }
        }

        override func pressesCancelled(_ presses: Set<UIPress>, with event: UIPressesEvent?) {
            repeating?.cancel()
            consumed.removeAll()
            super.pressesCancelled(presses, with: event)
        }

        override func accessibilityIncrement() { input?.move(0.01) }
        override func accessibilityDecrement() { input?.move(-0.01) }
        override func accessibilityActivate() -> Bool {
            input?.select()
            return true
        }
    }
}
