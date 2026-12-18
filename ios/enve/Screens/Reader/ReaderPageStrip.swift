import SwiftUI

struct ReaderStripDrag {
    private(set) var fraction: Double
    private(set) var speed: Double = 1
    private var previousX: CGFloat
    private(set) var momentum: CGFloat = 0

    mutating func sampleVelocity(_ pointsPerSecond: CGFloat) {
        momentum = min(1, abs(pointsPerSecond) / 1100) * 0.55 + momentum * 0.45
    }

    init(x: CGFloat, width: CGFloat, reversed: Bool) {
        let position = ReaderScrubGeometry.progress(at: x, width: width)
        fraction = reversed ? 1 - position : position
        previousX = x
    }

    mutating func move(to x: CGFloat, rise: CGFloat, width: CGFloat, reversed: Bool) {
        guard width > 0 else { return }
        speed = switch rise {
        case 156...: 0.1
        case 104...: 0.25
        case 52...: 0.5
        default: 1
        }
        let delta = Double((x - previousX) / width) * speed
        fraction = min(1, max(0, fraction + (reversed ? -delta : delta)))
        previousX = x
    }
}

struct ReaderPageStrip: View {
    let progress: Double
    let tint: Color
    let ticks: [Double]
    let flags: [Bookmark]
    let held: Double?
    let reversed: Bool
    let summary: String
    let destination: String?
    let onScrub: (Double?) -> Void
    let onCommit: (Double) -> Void
    let onFlag: (Bookmark) -> Void
    let onStep: (Bool) -> Void
    var clubStop: Double? = nil
    var isComic = false
    var quiet = false
    var live: Double? = nil

    @Environment(\.hearth) private var hearth
    @Environment(\.accessibilityReduceMotion) private var systemReduceMotion
    private var reduceMotion: Bool { quiet || systemReduceMotion }
    @State private var drag: ReaderStripDrag?
    @GestureState private var touching = false
    @State private var nearby: [Bookmark] = []
    @State private var lastPulse = ContinuousClock.now

    var body: some View {
        HStack(spacing: 0) {
            stepButton(forward: reversed)
            GeometryReader { geo in
                let width = geo.size.width
                Canvas { context, size in
                    draw(&context, size: size)
                }
                .accessibilityElement()
                .accessibilityLabel(isComic ? "Page scrubber" : "Reading progress")
                .accessibilityValue(clubStop.map { "\(summary), club stopping point at \(Int(($0 * 100).rounded())) percent" } ?? summary)
                .accessibilityAdjustableAction { direction in
                    onStep(direction == .increment)
                }
                .accessibilityActions {
                    if !flags.isEmpty {
                        Button("Saved places") { nearby = flags.sorted { $0.position < $1.position } }
                    }
                    if let prior = ticks.last(where: { $0 < progress - 0.001 }) {
                        Button("Previous chapter") { onCommit(prior) }
                    }
                    if let next = ticks.first(where: { $0 > progress + 0.001 }) {
                        Button("Next chapter") { onCommit(next) }
                    }
                }
                .accessibilityIdentifier("reader-progress-slider")
                .contentShape(Rectangle())
                .gesture(scrubber(width: width))
                .onChange(of: touching) { _, active in
                    if !active, drag != nil { cancel() }
                }
                .overlay(alignment: .bottom) {
                    if let drag {
                        VStack(spacing: 3) {
                            if let destination {
                                Text(destination).font(.hearthDisplay(17, weight: .semibold)).lineLimit(2)
                            }
                            Text(summary).font(.hearthUI(13, weight: .medium).monospacedDigit())
                            if drag.speed < 1 {
                                Text("\(drag.speed.formatted())× precision").font(.hearthUI(12))
                            }
                        }
                        .foregroundStyle(hearth.text)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 14)
                        .padding(.vertical, 10)
                        .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: 16))
                        .overlay(RoundedRectangle(cornerRadius: 16).stroke(hearth.hairline))
                        .fixedSize(horizontal: false, vertical: true)
                        .padding(.bottom, 48)
                        .allowsHitTesting(false)
                        .transition(reduceMotion ? .identity : .opacity.combined(with: .offset(y: 5)))
                    }
                }
            }
            .frame(height: 48)
            .layoutDirectionBehavior(.fixed)
            .onDisappear { cancel() }
            stepButton(forward: !reversed)
        }
        .environment(\.layoutDirection, .leftToRight)
        .confirmationDialog("Saved places", isPresented: Binding(
            get: { !nearby.isEmpty }, set: { if !$0 { nearby = [] } }
        )) {
            ForEach(nearby) { mark in
                Button("Go to \(mark.note?.isEmpty == false ? mark.note ?? mark.title : mark.title)") { onFlag(mark) }
            }
        }
    }

    private func stepButton(forward: Bool) -> some View {
        Button { onStep(forward) } label: {
            Image(systemName: forward == reversed ? "chevron.left" : "chevron.right")
                .font(.hearthUI(14, weight: .semibold))
                .foregroundStyle(hearth.text)
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(forward ? "Next page" : "Previous page")
    }

    private func cancel() {
        drag = nil
        onScrub(nil)
    }

    private struct FlagGroup {
        let center: Double
        var marks: [Bookmark]
    }

    private func flagGroups(width: CGFloat) -> [FlagGroup] {
        var groups: [FlagGroup] = []
        for mark in flags.sorted(by: { $0.position < $1.position }) {
            if let last = groups.last, (mark.position - last.center) * width < 21 {
                groups[groups.count - 1].marks.append(mark)
            } else {
                groups.append(FlagGroup(center: mark.position, marks: [mark]))
            }
        }
        return groups
    }

    private func scrubber(width: CGFloat) -> some Gesture {
        DragGesture(minimumDistance: 0)
            .updating($touching) { _, active, _ in active = true }
            .onChanged { value in
                var next = drag ?? ReaderStripDrag(x: value.startLocation.x, width: width, reversed: reversed)
                let previous = next
                next.sampleVelocity(value.velocity.width)
                next.move(to: value.location.x, rise: -value.translation.height, width: width, reversed: reversed)
                let interval = min(previous.fraction, next.fraction)...max(previous.fraction, next.fraction)
                if lastPulse.duration(to: .now) >= .milliseconds(90) {
                    let style: PlatformHaptics.ImpactStyle? = if flags.contains(where: { interval.contains($0.position) && $0.position != previous.fraction }) {
                        .rigid
                    } else if ticks.contains(where: { interval.contains($0) && $0 != previous.fraction }) {
                        .medium
                    } else if previous.speed != next.speed {
                        .light
                    } else {
                        nil
                    }
                    if let style {
                        PlatformHaptics.impact(style)
                        lastPulse = .now
                    }
                }
                if !quiet { ReaderPaperSoundPlayer.shared.riffle(travel: abs(next.fraction - previous.fraction)) }
                drag = next
                onScrub(next.fraction)
            }
            .onEnded { value in
                let tap = abs(value.translation.width) < 6 && abs(value.translation.height) < 6
                let current = drag ?? ReaderStripDrag(x: value.startLocation.x, width: width, reversed: reversed)
                let shouldCommit = tap || drag != nil
                cancel()
                guard shouldCommit, width > 0, value.location.y <= 92 else { return }
                if tap, value.startLocation.y <= 19 {
                    let group = flagGroups(width: width).min {
                        abs($0.center - current.fraction) < abs($1.center - current.fraction)
                    }
                    if let group, abs(group.center - current.fraction) * width <= 12 {
                        nearby = group.marks
                        return
                    }
                }
                onCommit(current.fraction)
            }
    }

    private func draw(_ context: inout GraphicsContext, size: CGSize) {
        let w = size.width
        guard w > 0 else { return }
        func x(_ value: Double) -> CGFloat { CGFloat(reversed ? 1 - value : value) * w }
        let head = x(max(0, min(progress, 1)))
        let height: CGFloat = drag == nil ? 7 : 23
        let top = (size.height - height) / 2
        let paper = CGRect(x: 0, y: top, width: w, height: height)
        context.fill(Path(roundedRect: paper, cornerRadius: 3), with: .color(hearth.text.opacity(0.19)))
        var fill = paper
        fill.origin.x = min(head, x(0))
        fill.size.width = abs(head - x(0))
        context.fill(Path(roundedRect: fill, cornerRadius: 3), with: .color(tint.opacity(0.82)))
        if drag != nil {
            var edges = Path()
            let motion = reduceMotion ? 0 : drag?.momentum ?? 0
            let spacing = max(2.5, w / 175) + motion * 1.7
            for start in stride(from: CGFloat(1), to: w, by: spacing) {
                let distance = start - head
                let bend = reduceMotion ? 0 : distance * (0.46 + motion * 0.45) * exp(-abs(distance) / (15 + 14 * motion))
                edges.move(to: CGPoint(x: start, y: top + height))
                edges.addLine(to: CGPoint(x: min(w, max(0, start + bend)), y: top))
            }
            context.stroke(edges, with: .color(hearth.bg.opacity(0.5)), lineWidth: 0.8)
        }
        for tick in ticks where tick > 0 && tick < 1 {
            context.fill(Path(CGRect(x: x(tick) - 0.75, y: top, width: 1.5, height: height)), with: .color(hearth.bg))
        }

        if let clubStop {
            context.fill(Path(roundedRect: CGRect(x: x(clubStop) - 1, y: 3, width: 2, height: 42), cornerRadius: 1), with: .color(hearth.ember))
        }
        if let live, live.isFinite, (0...1).contains(live) {
            let line = CGRect(x: x(live) - 1.5, y: 16, width: 3, height: 23)
            context.fill(Path(roundedRect: line, cornerRadius: 1.5), with: .color(hearth.text))
            context.draw(Image(systemName: "headphones"), at: CGPoint(x: x(live), y: 40))
        }
        if let held {
            context.stroke(Path(ellipseIn: CGRect(x: x(held) - 5, y: 19, width: 10, height: 10)), with: .color(hearth.text), lineWidth: 2)
        }
        let h: CGFloat = drag == nil ? 23 : 35
        let ribbon = ReaderSilkRibbon().path(in: CGRect(x: head - 5, y: (48 - h) / 2, width: 10, height: h))
        context.stroke(ribbon, with: .color(hearth.bgElevated), lineWidth: 2)
        context.fill(ribbon, with: .color(tint))
        for group in flagGroups(width: w) {
            let center = x(group.center)
            let count = group.marks.count
            if count == 1 {
                let ink = group.marks.first?.note?.isEmpty == false ? hearth.ember : tint
                let path = ReaderSilkRibbon().path(in: CGRect(x: center - 4, y: 2, width: 8, height: 16))
                context.stroke(path, with: .color(hearth.bgElevated), lineWidth: 2)
                context.fill(path, with: .color(ink))
            } else {
                let dot = Path(ellipseIn: CGRect(x: center - 9, y: 0, width: 18, height: 18))
                context.fill(dot, with: .color(hearth.ember))
                let label = Text(count > 99 ? "99+" : String(count)).font(.hearthUI(10, weight: .bold)).foregroundColor(hearth.readableOnEmber)
                context.draw(label, at: CGPoint(x: center, y: 9))
            }
        }
    }
}

nonisolated struct ReaderSilkRibbon: Shape {
    func path(in rect: CGRect) -> Path {
        Path { p in
            p.move(to: CGPoint(x: rect.minX, y: rect.minY))
            p.addLine(to: CGPoint(x: rect.maxX, y: rect.minY))
            p.addLine(to: CGPoint(x: rect.maxX, y: rect.maxY))
            p.addLine(to: CGPoint(x: rect.midX, y: rect.maxY - rect.height * 0.2))
            p.addLine(to: CGPoint(x: rect.minX, y: rect.maxY))
            p.closeSubpath()
        }
    }
}
