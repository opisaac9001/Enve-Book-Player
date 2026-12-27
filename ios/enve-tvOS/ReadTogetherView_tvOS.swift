import AVFoundation
import SwiftUI

struct ReadTogetherView_tvOS: View {
    @Binding var showingCompanion: Bool
    @Environment(\.hearth) private var hearth
    @State private var receiver = CompanionReceiverService_tvOS.shared

    var body: some View {
        Group {
            if case .error(let error) = receiver.state {
                errorView(error)
            } else {
                HStack(spacing: 88) {
                    VStack(spacing: 28) {
                        Image(systemName: "iphone.and.arrow.forward")
                            .font(.system(size: 100))
                            .foregroundStyle(hearth.ember)
                        Text("Read Together")
                            .font(.hearthDisplay(50))
                            .foregroundStyle(hearth.text)
                        statusRow
                    }
                    .multilineTextAlignment(.center)
                    .frame(width: 570)
                    TVPairingSteps()
                        .padding(60)
                        .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: 30))
                        .frame(maxWidth: 850)
                }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .hearthCanvas()
        .task { await receiver.startDiscovering() }
    }

    @ViewBuilder
    private var statusRow: some View {
        switch receiver.state {
        case .connected:
            Button("Return to session") { showingCompanion = true }
                .buttonStyle(.borderedProminent)
        case .discovering:
            HStack(spacing: 12) {
                ProgressView().controlSize(.small)
                Text("Looking for your iPhone…")
                    .font(.body)
                    .foregroundStyle(hearth.textSecondary)
            }
            .padding(.top, 12)
        case .idle:
            HStack(spacing: 12) {
                Image(systemName: "wifi")
                    .foregroundStyle(hearth.textSecondary)
                Text("Make sure both devices are on the same Wi-Fi network.")
                    .font(.body)
                    .foregroundStyle(hearth.textSecondary)
            }
            .padding(.top, 12)
        default:
            EmptyView()
        }
    }

    private func errorView(_ error: Error) -> some View {
        VStack(spacing: 24) {
            Image(systemName: "exclamationmark.triangle.fill")
                .font(.system(size: 64))
                .foregroundStyle(hearth.ember)
            Text("Lost connection")
                .font(.title)
                .foregroundStyle(hearth.text)
            Text(error.localizedDescription)
                .font(.body)
                .foregroundStyle(hearth.textSecondary)
                .multilineTextAlignment(.center)
                .frame(maxWidth: 720)
            Button("Try again") {
                Task { await receiver.startDiscovering() }
            }
            .buttonStyle(.borderedProminent)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

struct CompanionSessionView_tvOS: View {
    @Environment(\.hearth) private var hearth

    @Environment(\.dismiss) private var dismiss

    private enum FocusTarget: Hashable {
        case page, play, previous, next, speed
    }

    @State private var receiver = CompanionReceiverService_tvOS.shared
    @FocusState private var focus: FocusTarget?
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var infoBarVisible = false
    @State private var infoBarHideToken = 0

    var body: some View {
        ZStack {
            hearth.bgSunken.ignoresSafeArea()

            if case .connected(let session) = receiver.state {
                sessionContent(session: session)
            } else {
                ProgressView()
                    .progressViewStyle(.circular)
                    .scaleEffect(2)
            }
        }
    }

    @ViewBuilder
    private func sessionContent(session: CompanionSession) -> some View {
        ZStack {
            pageImageLayer(session: session)

            if let highlight = session.activeHighlight, let pageImage = session.currentPageImage {
                GeometryReader { geo in
                    let imageRect = aspectFitRect(imageSize: pageImage.size, in: geo.size)
                    Rectangle()
                        .fill(Color.yellow.opacity(0.4))
                        .frame(
                            width: highlight.width * imageRect.width,
                            height: highlight.height * imageRect.height
                        )
                        .position(
                            x: imageRect.minX + (highlight.midX * imageRect.width),
                            y: imageRect.minY + (highlight.midY * imageRect.height)
                        )
                        .animation(reduceMotion ? nil : .easeInOut(duration: 0.2), value: highlight)
                }
                .allowsHitTesting(false)
            }

            VStack(spacing: 0) {
                Color.clear
                    .contentShape(Rectangle())
                    .focusable()
                    .focused($focus, equals: .page)
                    .onMoveCommand { direction in
                        switch direction {
                        case .left:
                            receiver.sendPageCommand(.previous)
                        case .right:
                            receiver.sendPageCommand(.next)
                        case .down:
                            revealInfoBar()
                            if session.hasMediaOverlay { focus = .play }
                        default:
                            revealInfoBar()
                        }
                    }
                    .onTapGesture {
                        revealInfoBar()
                        if session.hasMediaOverlay { focus = .play }
                    }

                bottomBar(session: session)
                    .padding(.horizontal, 60)
                    .padding(.bottom, 50)
                    .opacity(infoBarVisible ? 1 : 0)
                    .accessibilityHidden(!infoBarVisible)
                    .focusSection()
                    .onMoveCommand { direction in
                        if direction == .up { focus = .page }
                    }
            }
        }
        .defaultFocus($focus, .page)
        .onAppear { revealInfoBar() }
        .onChange(of: focus) { _, _ in
            revealInfoBar()
        }
        .onExitCommand {
            if focus == .page {
                dismiss()
            } else {
                focus = .page
            }
        }
        .onPlayPauseCommand {
            guard session.hasMediaOverlay else { return }
            receiver.sendReadAloudCommand(.togglePlay)
            revealInfoBar()
        }
    }

    @ViewBuilder
    private func pageImageLayer(session: CompanionSession) -> some View {
        if session.isVideoStreaming {
            CompanionVideoLayerView(displayLayer: receiver.videoDecoder.displayLayer)
                .ignoresSafeArea()
        } else if let pageImage = session.currentPageImage {
            Image(uiImage: pageImage)
                .resizable()
                .aspectRatio(contentMode: .fit)
                .ignoresSafeArea()
        } else {
            VStack(spacing: 16) {
                ProgressView()
                    .progressViewStyle(.circular)
                    .scaleEffect(2)
                Text("Waiting for the first page from \(session.deviceName)…")
                    .font(.body)
                    .foregroundStyle(hearth.textSecondary)
            }
        }
    }

    @ViewBuilder
    private func bottomBar(session: CompanionSession) -> some View {
        HStack(alignment: .center, spacing: 24) {
            VStack(alignment: .leading, spacing: 4) {
                Text(session.bookTitle)
                    .lineLimit(1)
                    .font(.title3.weight(.semibold))
                    .foregroundStyle(hearth.text)
                Text("Reading on \(session.deviceName)")
                    .font(.caption)
                    .foregroundStyle(hearth.textSecondary)
            }

            Spacer()

            if session.hasMediaOverlay {
                readAloudControls(session: session)
            }
        }
    }

    private func readAloudControls(session: CompanionSession) -> some View {
        HStack(spacing: 16) {
            readAloudButton(
                target: .play,
                systemName: session.isMediaOverlayPlaying ? "pause.fill" : "play.fill",
                label: session.isMediaOverlayPlaying ? "Pause" : "Play"
            ) {
                receiver.sendReadAloudCommand(.togglePlay)
            }
            readAloudButton(target: .previous, systemName: "backward.fill", label: "Previous") {
                receiver.sendReadAloudCommand(.previousClip)
            }
            readAloudButton(target: .next, systemName: "forward.fill", label: "Next") {
                receiver.sendReadAloudCommand(.nextClip)
            }
            readAloudButton(
                target: .speed,
                systemName: "speedometer",
                label: String(format: "%g×", session.mediaOverlaySpeed)
            ) {
                receiver.sendReadAloudCommand(.cycleSpeed)
            }
        }
        .padding(.vertical, 16)
        .padding(.horizontal, 24)
        .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: 24, style: .continuous))
    }

    private func readAloudButton(
        target: FocusTarget,
        systemName: String,
        label: String,
        action: @escaping () -> Void
    ) -> some View {
        Button {
            revealInfoBar()
            action()
        } label: {
            VStack(spacing: 6) {
                Image(systemName: systemName)
                    .font(.system(size: 26, weight: .semibold))
                Text(label)
                    .font(.caption2)
            }
            .frame(width: 96, height: 80)
        }
        .buttonStyle(.bordered)
        .focused($focus, equals: target)
    }

    private func revealInfoBar() {
        infoBarHideToken &+= 1
        let token = infoBarHideToken
        withAnimation(reduceMotion ? nil : .easeInOut(duration: 0.25)) { infoBarVisible = true }
        Task {
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            guard token == infoBarHideToken, focus == .page else { return }
            withAnimation(reduceMotion ? nil : .easeInOut(duration: 0.4)) { infoBarVisible = false }
        }
    }

    private func aspectFitRect(imageSize: CGSize, in containerSize: CGSize) -> CGRect {
        guard imageSize.width > 0 && imageSize.height > 0 else {
            return CGRect(origin: .zero, size: containerSize)
        }
        let scale = min(containerSize.width / imageSize.width, containerSize.height / imageSize.height)
        let width = imageSize.width * scale
        let height = imageSize.height * scale
        let x = (containerSize.width - width) / 2
        let y = (containerSize.height - height) / 2
        return CGRect(x: x, y: y, width: width, height: height)
    }
}

struct CompanionReadingPromptSheet_tvOS: View {
    @Environment(\.hearth) private var hearth
    let book: Book

    @Environment(\.dismiss) private var dismiss

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 30) {
                Text(book.title)
                    .font(.hearthDisplay(36))
                    .foregroundStyle(hearth.text)
                    .lineLimit(2)
                TVPairingSteps()
                Button("Done") { dismiss() }
            }
            .padding(40)
        }
        .hearthCanvas()
        .task { await CompanionReceiverService_tvOS.shared.startDiscovering() }
    }
}

private struct TVPairingSteps: View {
    @Environment(\.hearth) private var hearth

    var body: some View {
        VStack(alignment: .leading, spacing: 28) {
            stepRow(number: 1, text: "Connect your iPhone to the same Wi-Fi as this Apple TV.")
            stepRow(number: 2, text: "Open your book in Enve on iPhone. Tap ••• and choose “Read together on Apple TV”.")
            stepRow(number: 3, text: "Keep Enve open on your iPhone. Swipe left or right on the remote to turn pages.")
        }
    }

    private func stepRow(number: Int, text: String) -> some View {
        HStack(alignment: .top, spacing: 16) {
            ZStack {
                Circle()
                    .fill(hearth.ember.opacity(0.2))
                    .frame(width: 36, height: 36)
                Text("\(number)")
                    .font(.body.weight(.bold))
                    .foregroundStyle(.tint)
            }
            Text(text)
                .font(.body)
                .foregroundStyle(hearth.text)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

private struct CompanionVideoLayerView: UIViewRepresentable {
    let displayLayer: AVSampleBufferDisplayLayer

    func makeUIView(context: Context) -> VideoLayerHostView {
        let view = VideoLayerHostView()
        view.backgroundColor = .black
        view.layer.addSublayer(displayLayer)
        return view
    }

    func updateUIView(_ uiView: VideoLayerHostView, context: Context) {}

    final class VideoLayerHostView: UIView {
        override func layoutSubviews() {
            super.layoutSubviews()
            layer.sublayers?.forEach { $0.frame = bounds }
        }
    }
}
