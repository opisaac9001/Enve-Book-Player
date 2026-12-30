import SwiftUI

struct PlayerLiveCaptionsView: View {
    let book: Book
    let width: CGFloat
    let duration: TimeInterval
    let currentTime: TimeInterval
    let ambient: Color
    let onSeek: (TimeInterval) -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var model = PlayerLiveCaptionModel()

    private var height: CGFloat { width * book.hearthCoverRatio }

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: Hearth.radiusCover, style: .continuous)
                .fill(hearth.bgElevated)
            RoundedRectangle(cornerRadius: Hearth.radiusCover, style: .continuous)
                .fill(ambient.opacity(0.12))
            RoundedRectangle(cornerRadius: Hearth.radiusCover, style: .continuous)
                .strokeBorder(hearth.hairline.opacity(0.7), lineWidth: 1)
            content
        }
        .frame(width: width, height: height)
        .clipShape(RoundedRectangle(cornerRadius: Hearth.radiusCover, style: .continuous))
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Live captions")
        .accessibilityIdentifier("Player.LiveCaptions")
        .task(id: book.stableId) {
            model.updatePlayhead(currentTime)
            let book = book
            await model.run(duration: duration) { start, end in
                try await AudiobookTranscriptionService.shared.transcribeWindow(for: book, startTime: start, endTime: end)
            }
        }
        .onChange(of: currentTime) { _, time in model.updatePlayhead(time) }
    }

    @ViewBuilder
    private var content: some View {
        if model.segments.isEmpty {
            VStack(spacing: 10) {
                if model.phase == .preparing {
                    ProgressView().tint(hearth.textSecondary)
                } else {
                    Image(systemName: "captions.bubble")
                        .font(.hearthUI(20))
                        .foregroundStyle(hearth.textSecondary.opacity(0.6))
                }
                Text(statusText ?? "Listening for speech…")
                    .font(.hearthUI(12))
                    .foregroundStyle(hearth.textSecondary)
                    .multilineTextAlignment(.center)
            }
            .padding(.horizontal, 24)
        } else {
            VStack(spacing: 0) {
                captionList
                if let statusText {
                    Text(statusText)
                        .font(.hearthUI(11))
                        .foregroundStyle(hearth.textSecondary)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 16)
                        .padding(.bottom, 10)
                }
            }
        }
    }

    private var captionList: some View {
        let activeID = model.activeSegmentID(at: currentTime)
        return ScrollViewReader { proxy in
            ScrollView(showsIndicators: false) {
                LazyVStack(alignment: .leading, spacing: 2) {
                    Color.clear.frame(height: height * 0.42)
                    ForEach(model.segments) { segment in
                        row(segment, isActive: segment.id == activeID).id(segment.id)
                    }
                    Color.clear.frame(height: height * 0.34)
                }
                .padding(.horizontal, 20)
            }
            .onChange(of: activeID) { _, active in
                guard let active else { return }
                withAnimation(reduceMotion ? nil : .easeInOut(duration: 0.4)) {
                    proxy.scrollTo(active, anchor: .center)
                }
            }
            .onAppear {
                guard let activeID else { return }
                proxy.scrollTo(activeID, anchor: .center)
            }
        }
        .mask {
            LinearGradient(
                stops: [
                    .init(color: .clear, location: 0),
                    .init(color: .black.opacity(0.35), location: 0.10),
                    .init(color: .black, location: 0.30),
                    .init(color: .black, location: 0.70),
                    .init(color: .black.opacity(0.35), location: 0.90),
                    .init(color: .clear, location: 1),
                ],
                startPoint: .top,
                endPoint: .bottom
            )
        }
    }

    private func row(_ segment: TranscriptSegment, isActive: Bool) -> some View {
        Button {
            PlatformHaptics.selection()
            onSeek(segment.startTime)
        } label: {
            Text(segment.text)
                .font(.hearthDisplay(isActive ? 19 : 16, weight: isActive ? .semibold : .regular))
                .foregroundStyle(hearth.text.opacity(isActive ? 1 : 0.4))
                .lineSpacing(3)
                .multilineTextAlignment(.leading)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.vertical, 7)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.28), value: isActive)
        .accessibilityLabel(segment.text)
        .accessibilityHint("Plays from \(HearthFormat.clock(segment.startTime))")
        .accessibilityAddTraits(isActive ? .isSelected : [])
    }

    private var statusText: String? {
        switch model.phase {
        case .preparing: "Preparing on-device captions…"
        case .listening: nil
        case .paused(let pause): pause.message
        case .failed(let message): message
        }
    }
}
