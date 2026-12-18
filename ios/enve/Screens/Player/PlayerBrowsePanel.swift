#if os(iOS)
import SwiftUI

struct PlayerBrowsePanel: View {
    let browse: PlayerBrowseState
    let chapters: [Chapter]
    let tint: Color
    var previewBook: Book? = nil
    let onPracticeSpan: () -> Void

    @Environment(PlayerViewModel.self) private var playerVM
    @Environment(\.hearth) private var hearth

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            header
            if let previewBook {
                PlayerPassagePreview(book: previewBook, time: browse.position)
                    .foregroundStyle(hearth.text)
                    .frame(maxWidth: .infinity)
            }
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) { actions }
                VStack(alignment: .leading, spacing: 8) { actions }
            }
            ForEach(destinations) { destination in
                destinationButton(destination)
            }
        }
        .font(.hearthUI(14, weight: .semibold))
        .tint(tint)
        .padding(14)
        .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: 18))
        .overlay(RoundedRectangle(cornerRadius: 18).stroke(hearth.hairline))
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Browsing while listening")
    }

    private var header: some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            VStack(alignment: .leading, spacing: 2) {
                Overline("Browsing", color: hearth.text)
                Text(place(browse.position))
                    .font(.hearthUI(14, weight: .semibold))
                    .foregroundStyle(hearth.text)
                    .lineLimit(2)
            }
            .accessibilityElement(children: .combine)
            Spacer(minLength: 8)
            Label {
                Text(HearthFormat.clock(playerVM.progress)).monospacedDigit()
            } icon: {
                Circle().fill(tint).frame(width: 9, height: 9).overlay(Circle().stroke(hearth.text, lineWidth: 2))
            }
            .font(.hearthUI(12, weight: .medium))
            .foregroundStyle(hearth.textSecondary)
            .accessibilityLabel("Narration at \(HearthFormat.clock(playerVM.progress))")
        }
    }

    @ViewBuilder
    private var actions: some View {
        Button("Play from here", systemImage: "play.fill") {
            PlatformHaptics.impact(.medium)
            playerVM.playFromBrowse()
        }
        .buttonStyle(.borderedProminent)
        if let span = browse.practiceSpan {
            Button("Practice \(HearthFormat.clock(span.lowerBound))–\(HearthFormat.clock(span.upperBound))", systemImage: "repeat") {
                PlatformHaptics.impact(.light)
                if playerVM.practiceBrowsedSpan() { onPracticeSpan() }
            }
            .buttonStyle(.bordered)
        } else if browse.practiceStart != nil {
            Button("Move span start here", systemImage: "arrow.left.to.line") { playerVM.markBrowsePracticeStart() }
                .buttonStyle(.bordered)
        } else {
            Button("Start practice span here", systemImage: "arrow.left.to.line") {
                PlatformHaptics.selection()
                playerVM.markBrowsePracticeStart()
            }
            .buttonStyle(.bordered)
        }
        if destinations.isEmpty {
            Button("Follow audio", systemImage: "waveform") {
                PlatformHaptics.selection()
                playerVM.followAudio()
            }
            .buttonStyle(.bordered)
        }
    }

    // Both returns appear together once the narrator has moved past the held place; otherwise Follow audio suffices.
    private var destinations: [PlayerReturnDestination] {
        let all = PlayerReturnPlanner.destinations(held: playerVM.heldPosition, live: playerVM.progress, browsing: true)
        return all.contains { $0.kind == .held } ? all : []
    }

    private func destinationButton(_ destination: PlayerReturnDestination) -> some View {
        Button {
            PlatformHaptics.impact(.light)
            switch destination.kind {
            case .held: playerVM.returnToHeld()
            case .live: playerVM.catchUpToAudio()
            }
        } label: {
            HStack(spacing: 10) {
                Image(systemName: destination.kind == .held ? "arrow.uturn.backward" : "waveform")
                    .frame(width: 20)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 1) {
                    Text(destination.title)
                        .font(.hearthUI(14, weight: .semibold))
                    Text(place(destination.position))
                        .font(.hearthUI(12).monospacedDigit())
                        .foregroundStyle(hearth.textSecondary)
                        .lineLimit(1)
                }
                Spacer(minLength: 0)
            }
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.bordered)
        .accessibilityLabel(destination.title)
        .accessibilityValue(place(destination.position))
    }

    private func place(_ time: TimeInterval) -> String {
        let clock = HearthFormat.clock(time)
        guard let chapter = chapters.last(where: { $0.start <= time }) else { return clock }
        let title = chapter.title.trimmingCharacters(in: .whitespaces)
        return title.isEmpty ? clock : "\(title) · \(clock)"
    }
}
#endif
