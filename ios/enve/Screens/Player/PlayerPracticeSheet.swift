#if os(iOS)
import SwiftUI

struct PlayerPracticeSheet: View {
    let tint: Color
    let chapters: [Chapter]

    @Environment(PlayerViewModel.self) private var playerVM
    @Environment(\.hearth) private var hearth
    @Environment(\.profileSession) private var session
    @State private var choices: [PlayerResumeChoice] = []
    @State private var sleep: PlayerSleepRecovery?
    @State private var narration: PlayerNarrationMap?
    @State private var selectedStep: PlayerSkipStep?

    private static let practiceRates: [Double] = [0.5, 0.75, 1, 1.25]

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 28) {
                skipSection
                resumeSection
                practiceSection
            }
            .padding(24)
        }
        .scrollIndicators(.hidden)
        .onAppear(perform: reload)
        .task(id: narrationAnchor) {
            guard let book = playerVM.currentBook else { return }
            let loaded = await PlayerNarrationMap.load(book: book, session: session, around: playerVM.progress)
            guard !Task.isCancelled else { return }
            narration = loaded
            reload()
        }
        .onDisappear {
            playerVM.endPreview(restoring: true)
            playerVM.endPractice()
        }
    }

    private var narrationAnchor: String? {
        playerVM.currentBook.flatMap { PlayerNarrationMap.anchor(book: $0, session: session, at: playerVM.progress) }
    }

    private var availableSteps: [PlayerSkipStep] {
        PlayerSkipStep.available(narration: narration, chapters: chapters, fallback: playerVM.preferences.skipBackwardAmount)
    }

    private var skipStep: PlayerSkipStep {
        selectedStep.flatMap { availableSteps.contains($0) ? $0 : nil } ?? availableSteps[0]
    }

    private var skipSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            Overline("Step through narration", color: hearth.text)
            if availableSteps.count > 1 {
                Picker("Step by", selection: Binding(get: { skipStep }, set: { selectedStep = $0 })) {
                    ForEach(availableSteps, id: \.self) { step in
                        Text(step.title).tag(step)
                    }
                }
                .pickerStyle(.segmented)
            }
            HStack(spacing: 12) {
                stepButton(forward: false)
                stepButton(forward: true)
            }
        }
    }

    private func stepButton(forward: Bool) -> some View {
        let label: String = switch skipStep {
        case .seconds(let amount): forward ? "Forward \(Int(amount)) s" : "Back \(Int(amount)) s"
        default: forward ? "Next \(skipStep.title.lowercased())" : "Previous \(skipStep.title.lowercased())"
        }
        return Button {
            PlatformHaptics.impact(.light)
            playerVM.practiceSkip(forward: forward, step: skipStep, narration: narration)
        } label: {
            Label(label, systemImage: forward ? "forward.end" : "backward.end")
                .font(.hearthUI(14, weight: .semibold))
                .frame(maxWidth: .infinity, minHeight: 44)
        }
        .buttonStyle(.bordered)
        .tint(tint)
        .disabled(!playerVM.isPlaybackLoaded || playerVM.previewOrigin != nil)
    }

    @ViewBuilder
    private var resumeSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            Overline("Pick up the thread", color: hearth.text)
            if let sleep {
                sleepSummary(sleep)
            }
            ForEach(choices) { choice in
                resumeRow(choice)
            }
        }
    }

    private func sleepSummary(_ sleep: PlayerSleepRecovery) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            if let started = sleep.startedAt {
                if let position = sleep.startedPosition {
                    Text("Sleep timer started at \(started.formatted(date: .omitted, time: .shortened)), at \(HearthFormat.clock(position))")
                } else {
                    Text("Sleep timer started at \(started.formatted(date: .omitted, time: .shortened))")
                }
            } else if let position = sleep.startedPosition {
                Text("Sleep timer started at \(HearthFormat.clock(position))")
            }
            Text("Playback stopped at \(HearthFormat.clock(sleep.stoppedPosition))")
            if let mark = sleep.bookmarkPosition {
                Text("Nearest earlier bookmark at \(HearthFormat.clock(mark))")
            }
        }
        .font(.hearthUI(13))
        .foregroundStyle(hearth.textSecondary)
        .accessibilityElement(children: .combine)
    }

    private func resumeRow(_ choice: PlayerResumeChoice) -> some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(choice.title)
                    .font(.hearthUI(15, weight: .semibold))
                    .foregroundStyle(hearth.text)
                Text(HearthFormat.clock(choice.position))
                    .font(.hearthUI(13).monospacedDigit())
                    .foregroundStyle(hearth.textSecondary)
                if let excerpt = choice.excerpt {
                    Text(excerpt)
                        .font(.hearthDisplay(14))
                        .foregroundStyle(hearth.text)
                        .lineLimit(3)
                }
            }
            .accessibilityElement(children: .combine)
            Spacer(minLength: 8)
            Button("Preview") { playerVM.previewResume(at: choice.position) }
                .accessibilityLabel("Preview \(choice.title)")
            Button("Resume") {
                PlatformHaptics.impact(.medium)
                playerVM.resume(from: choice.position)
                reload()
            }
            .accessibilityLabel("Resume from \(choice.title)")
        }
        .buttonStyle(.bordered)
        .tint(tint)
        .font(.hearthUI(14, weight: .semibold))
        .disabled(!playerVM.isPlaybackLoaded || playerVM.practice != nil)
    }

    private var practiceSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            Overline("Practice a passage", color: hearth.text)
            if let practice = playerVM.practice {
                HStack(spacing: 12) {
                    markButton("Start", value: practice.loopStart) { playerVM.markPracticeStart(narration: narration) }
                    markButton("End", value: practice.loopEnd) { playerVM.markPracticeEnd(narration: narration) }
                        .disabled(practice.loopStart == nil)
                }
                if let narration {
                    textLoopButtons(narration)
                }
                Picker("Practice speed", selection: Binding(get: { practice.rate }, set: { playerVM.setPracticeRate($0) })) {
                    ForEach(Self.practiceRates, id: \.self) { rate in
                        Text(String(format: "%g×", rate)).tag(rate)
                    }
                    if !Self.practiceRates.contains(practice.rate) {
                        Text(String(format: "%g×", practice.rate)).tag(practice.rate)
                    }
                }
                .pickerStyle(.segmented)
                HStack(spacing: 12) {
                    Button("Replay span", systemImage: "repeat") { playerVM.playPracticeLoop() }
                        .buttonStyle(.borderedProminent)
                        .disabled(practice.loop == nil)
                    Button("Back to \(HearthFormat.clock(practice.entryPosition))", systemImage: "arrow.uturn.backward") {
                        playerVM.endPractice()
                        reload()
                    }
                    .buttonStyle(.bordered)
                }
                .font(.hearthUI(14, weight: .semibold))
                .tint(tint)
            } else {
                Button("Start practice here", systemImage: "repeat") { playerVM.beginPractice() }
                    .buttonStyle(.bordered)
                    .tint(tint)
                    .font(.hearthUI(14, weight: .semibold))
                    .disabled(!playerVM.isPlaybackLoaded)
                Text(narration == nil
                    ? "Mark a start and end while listening or browsing the timeline, replay that span at a slower speed, then return to where you were."
                    : "Marks snap to the narrated sentence. Loop a whole sentence or paragraph, replay it at a slower speed, then return to where you were.")
                    .font(.hearthUI(13))
                    .foregroundStyle(hearth.textSecondary)
            }
        }
    }

    private func textLoopButtons(_ narration: PlayerNarrationMap) -> some View {
        let sentence = narration.sentence(at: playerVM.progress)
        let paragraph = narration.paragraph(at: playerVM.progress)
        return HStack(spacing: 12) {
            Button("Loop sentence", systemImage: "text.quote") {
                guard let sentence else { return }
                PlatformHaptics.selection()
                playerVM.setPracticeLoop(sentence.start...sentence.end)
            }
            .disabled(sentence == nil)
            if narration.hasParagraphs {
                Button("Loop paragraph", systemImage: "text.alignleft") {
                    guard let paragraph else { return }
                    PlatformHaptics.selection()
                    playerVM.setPracticeLoop(paragraph.start...paragraph.end)
                }
                .disabled(paragraph == nil)
            }
        }
        .buttonStyle(.bordered)
        .tint(tint)
        .font(.hearthUI(14, weight: .semibold))
    }

    private func markButton(_ title: String, value: TimeInterval?, action: @escaping () -> Void) -> some View {
        Button {
            PlatformHaptics.selection()
            action()
        } label: {
            VStack(spacing: 2) {
                Text("Set \(title.lowercased())")
                    .font(.hearthUI(14, weight: .semibold))
                Text(value.map { HearthFormat.clock($0) } ?? "—")
                    .font(.hearthUI(12).monospacedDigit())
            }
            .frame(maxWidth: .infinity, minHeight: 44)
        }
        .buttonStyle(.bordered)
        .tint(tint)
        .accessibilityLabel("Set \(title.lowercased()) at current position")
        .accessibilityValue(value.map { HearthFormat.clock($0) } ?? "Not set")
    }

    private func reload() {
        let options = playerVM.resumeOptions(narration: narration)
        choices = options.choices
        sleep = options.sleep
    }
}
#endif
