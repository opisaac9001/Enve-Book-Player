#if !os(tvOS)
import SwiftUI

struct ReaderJourneyView: View {
    @ObservedObject var model: ClassicReaderModel
    let journey: ReaderJourneyStore

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var released: (entry: ReaderJourneyStore.Held, index: Int)?
    @State private var recapChapter: String?

    private var currentProgress: Double { model.currentProgress ?? 0 }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 22) {
                if let recovery = journey.scrubRecovery {
                    recoveryBanner(recovery)
                }
                navigationRow
                heldSection
                ReaderJourneyTimeline(journey: journey, currentProgress: currentProgress)
                stopsSection
                if model.activeReaderEngineAdapter != nil, !model.isFixedLayoutBook {
                    Toggle("Chapter recaps", isOn: Binding(
                        get: { journey.collectsExcerpts },
                        set: {
                            journey.collectsExcerpts = $0
                            model.scheduleJourneyExcerpt()
                        }
                    ))
                    .tint(hearth.ember)
                    Text("Save excerpts from pages you pause on. Turning this off clears this book’s excerpts from this device.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                    if journey.collectsExcerpts { recapSection }
                }
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 22)
        }
        .background(hearth.bg)
        .animation(reduceMotion ? nil : .easeOut(duration: 0.2), value: journey.held)
    }

    private func recoveryBanner(_ stop: ReaderJourneyStore.Stop) -> some View {
        HStack(spacing: 12) {
            Image(systemName: "arrow.uturn.backward.circle.fill")
                .foregroundStyle(hearth.ember)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text("Return to where you were")
                    .font(.hearthUI(15, weight: .semibold))
                    .foregroundStyle(hearth.text)
                Text(describe(stop))
                    .font(.hearthUI(13))
                    .foregroundStyle(hearth.textSecondary)
            }
            Spacer(minLength: 8)
            GlyphButton(systemImage: "xmark", label: "Dismiss") { journey.dismissScrubRecovery() }
        }
        .padding(14)
        .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        .contentShape(Rectangle())
        .onTapGesture { go(to: stop) { _ in journey.dismissScrubRecovery() } }
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
        .accessibilityAction { go(to: stop) { _ in journey.dismissScrubRecovery() } }
        .accessibilityAction(named: "Dismiss") { journey.dismissScrubRecovery() }
    }

    private var navigationRow: some View {
        HStack(spacing: 12) {
            QuietButton(title: "Back", systemImage: "chevron.backward") {
                step(backward: true)
            }
            .disabled(journey.back.isEmpty)
            .accessibilityHint(journey.back.last.map(describe) ?? "")
            QuietButton(title: "Forward", systemImage: "chevron.forward") {
                step(backward: false)
            }
            .disabled(journey.forward.isEmpty)
            .accessibilityHint(journey.forward.last.map(describe) ?? "")
            Spacer()
        }
    }

    private var heldSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                header("Held places")
                Spacer()
                QuietButton(title: "Hold this page", systemImage: "hand.raised") {
                    guard let place = model.stripPlace else { return }
                    journey.hold(place, chapter: model.currentSectionTitle)
                    released = nil
                    PlatformHaptics.selection()
                }
                .disabled(model.stripPlace == nil)
            }
            if let released {
                HStack {
                    Text("Released \(released.entry.chapter ?? model.book.title)")
                        .font(.hearthUI(13))
                        .foregroundStyle(hearth.textSecondary)
                    Spacer()
                    QuietButton(title: "Undo") {
                        journey.undoRelease(released.entry, at: released.index)
                        self.released = nil
                    }
                }
            }
            if journey.held.isEmpty {
                Text("Hold a page to keep your place while you look elsewhere.")
                    .font(.hearthUI(13))
                    .foregroundStyle(hearth.textTertiary)
            }
            ForEach(journey.held) { entry in
                HStack(spacing: 10) {
                    Button {
                        go(to: .init(locator: entry.locator, progress: entry.progress, chapter: entry.chapter))
                    } label: {
                        row(title: entry.chapter ?? model.book.title, progress: entry.progress, date: entry.created, systemImage: "hand.raised.fill")
                    }
                    .buttonStyle(.plain)
                    GlyphButton(systemImage: "minus.circle", label: "Release held place") {
                        released = journey.release(entry.id)
                    }
                }
            }
        }
    }

    private var stopsSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            header("Recent jumps")
            if journey.timeline.isEmpty {
                Text("Places you jump from appear here.")
                    .font(.hearthUI(13))
                    .foregroundStyle(hearth.textTertiary)
            }
            ForEach(journey.timeline.suffix(12).reversed()) { stop in
                Button { go(to: stop) } label: {
                    row(title: stop.chapter ?? model.book.title, progress: stop.progress, date: stop.at, systemImage: icon(for: stop.kind))
                }
                .buttonStyle(.plain)
            }
        }
    }

    @ViewBuilder
    private var recapSection: some View {
        let chapters = journey.recappableChapters.filter { !journey.recap(chapter: $0, upTo: currentProgress, limit: 1).isEmpty }
        if let latest = chapters.last {
            let chapter = recapChapter.flatMap { chapters.contains($0) ? $0 : nil } ?? latest
            let lines = journey.recap(chapter: chapter, upTo: currentProgress)
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    header("Recap")
                    Spacer()
                    Menu {
                        Picker("Chapter", selection: Binding(get: { chapter }, set: { recapChapter = $0 })) {
                            ForEach(chapters, id: \.self) { Text($0).tag($0) }
                        }
                    } label: {
                        Label(chapter, systemImage: "chevron.up.chevron.down")
                            .font(.hearthUI(13, weight: .medium))
                            .foregroundStyle(hearth.ember)
                            .lineLimit(1)
                            .frame(minHeight: 44)
                    }
                    .accessibilityLabel("Recap chapter, \(chapter)")
                }
                ForEach(lines, id: \.self) { line in
                    Text(line)
                        .font(.hearthDisplay(16, weight: .regular))
                        .foregroundStyle(hearth.text)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Text("Drawn only from pages you have read up to here, on this device.")
                    .font(.hearthUI(12))
                    .foregroundStyle(hearth.textTertiary)
            }
        }
    }

    private func header(_ title: String) -> some View {
        Text(title)
            .font(.hearthDisplay(19))
            .foregroundStyle(hearth.text)
            .accessibilityAddTraits(.isHeader)
    }

    private func row(title: String, progress: Double, date: Date, systemImage: String) -> some View {
        HStack(spacing: 12) {
            Image(systemName: systemImage)
                .foregroundStyle(hearth.ember)
                .frame(width: 22)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(.hearthUI(15, weight: .medium))
                    .foregroundStyle(hearth.text)
                    .lineLimit(2)
                HStack(spacing: 6) {
                    Text(progress, format: .percent.precision(.fractionLength(1)))
                    Text(date, style: .relative)
                }
                .font(.hearthUI(12))
                .foregroundStyle(hearth.textSecondary)
            }
            Spacer(minLength: 0)
        }
        .frame(minHeight: 44)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
    }

    private func icon(for kind: ReaderJourneyStore.Stop.Kind) -> String {
        switch kind {
        case .jump: "arrow.turn.up.right"
        case .link: "link"
        case .scrub: "slider.horizontal.below.rectangle"
        case .held: "hand.raised"
        case .back: "chevron.backward"
        case .forward: "chevron.forward"
        }
    }

    private func describe(_ stop: ReaderJourneyStore.Stop) -> String {
        let percent = stop.progress.formatted(.percent.precision(.fractionLength(1)))
        return [stop.chapter, percent].compactMap { $0 }.joined(separator: ", ")
    }

    private var currentStop: ReaderJourneyStore.Stop? {
        model.stripPlace.map { .init(locator: $0.locator, progress: $0.progress, chapter: model.currentSectionTitle) }
    }

    private func step(backward: Bool) {
        guard let current = currentStop, let target = backward ? journey.back.last : journey.forward.last else { return }
        go(to: target, recordsDeparture: false) { moved in
            guard moved else { return }
            if backward { _ = journey.goBack(from: current) }
            else { _ = journey.goForward(from: current) }
        }
    }

    private func go(to stop: ReaderJourneyStore.Stop, recordsDeparture: Bool = true, then: ((Bool) -> Void)? = nil) {
        let origin = recordsDeparture ? currentStop : nil
        Task {
            let moved = await model.restoreStripPlace(.init(locator: stop.locator, progress: stop.progress))
            if moved, let origin, origin.locator != stop.locator { journey.recordDeparture(from: origin) }
            then?(moved)
            if moved { dismiss() }
        }
    }
}

private struct ReaderJourneyTimeline: View {
    let journey: ReaderJourneyStore
    let currentProgress: Double

    @Environment(\.hearth) private var hearth

    var body: some View {
        GeometryReader { proxy in
            let width = proxy.size.width
            ZStack(alignment: .leading) {
                Capsule()
                    .fill(hearth.bgSunken)
                    .frame(height: 6)
                ForEach(journey.timeline.suffix(30)) { stop in
                    Capsule()
                        .fill(hearth.textTertiary)
                        .frame(width: 2, height: 14)
                        .offset(x: x(stop.progress, width) - 1)
                }
                ForEach(journey.held) { entry in
                    Image(systemName: "hand.raised.fill")
                        .font(.system(size: 11))
                        .foregroundStyle(hearth.ember)
                        .offset(x: x(entry.progress, width) - 6, y: -16)
                }
                Circle()
                    .fill(hearth.ember)
                    .frame(width: 12, height: 12)
                    .offset(x: x(currentProgress, width) - 6)
            }
            .frame(maxHeight: .infinity)
        }
        .frame(height: 44)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Reading journey")
        .accessibilityValue(summary)
    }

    private func x(_ progress: Double, _ width: CGFloat) -> CGFloat {
        CGFloat(min(max(progress, 0), 1)) * width
    }

    private var summary: String {
        let here = currentProgress.formatted(.percent.precision(.fractionLength(0)))
        return "At \(here), \(journey.held.count) held, \(journey.timeline.count) recent stops"
    }
}
#endif
