#if os(iOS)
import SwiftUI

struct PlayerPositionHistorySheet: View {
    let book: Book

    @Environment(EnveEngine.self) private var engine
    @Environment(\.profileSession) private var capturedSession
    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss

    @State private var serverSessions: [ServerListeningSession] = []
    @State private var serverState = ServerState.idle

    private enum ServerState {
        case idle, loading, loaded, unavailable
    }

    private var session: ProfileSession { capturedSession ?? .owner }
    private var key: PositionHistoryKey { PositionHistoryKey(book: book) }

    private var rows: [PositionHistoryRow] {
        PositionHistoryRow.merged(
            local: session.playback.manager.positionHistory.marks(for: key),
            server: serverSessions
        )
    }

    private var isCurrentBook: Bool {
        engine.playback.currentBook.map { PositionHistoryKey(book: $0) == key } ?? false
    }

    var body: some View {
        NavigationStack {
            Group {
                if rows.isEmpty, serverState != .loading {
                    emptyState
                } else {
                    historyList
                }
            }
            .navigationTitle("Session history")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
        .task(id: key) { await loadServerSessions() }
    }

    private var historyList: some View {
        List {
            Section {
                ForEach(rows) { row in
                    switch row {
                    case .local(let mark): localRow(mark)
                    case .server(let session): serverRow(session)
                    }
                }
            } footer: {
                serverFooter
            }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
        .background(hearth.bgSunken)
    }

    private func localRow(_ mark: PositionHistoryMark) -> some View {
        Button {
            jump(to: mark.position)
        } label: {
            HStack(spacing: 13) {
                Image(systemName: icon(for: mark.reason))
                    .font(.hearthUI(15, weight: .semibold))
                    .foregroundStyle(hearth.ember)
                    .frame(width: 22)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 3) {
                    Text(title(for: mark.reason))
                        .font(.hearthUI(15, weight: .semibold))
                        .foregroundStyle(hearth.text)
                    Text(mark.recordedAt.formatted(.relative(presentation: .named)))
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                }
                Spacer(minLength: 8)
                Text(Self.clock(mark.position))
                    .font(.hearthUI(15, weight: .semibold).monospacedDigit())
                    .foregroundStyle(isCurrentBook ? hearth.text : hearth.textTertiary)
            }
            .padding(.vertical, 3)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(!isCurrentBook)
        .accessibilityElement(children: .combine)
        .accessibilityHint("Jumps to this position")
    }

    private func serverRow(_ listening: ServerListeningSession) -> some View {
        HStack(spacing: 13) {
            Image(systemName: "server.rack")
                .font(.hearthUI(15, weight: .semibold))
                .foregroundStyle(hearth.textSecondary)
                .frame(width: 22)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 3) {
                Text(listening.deviceName.map { "Listened on \($0)" } ?? "Listened elsewhere")
                    .font(.hearthUI(15, weight: .semibold))
                    .foregroundStyle(hearth.text)
                    .lineLimit(1)
                Text(listening.updatedAt.formatted(.relative(presentation: .named)))
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            }
            Spacer(minLength: 8)
            if abs(listening.endPosition - listening.startPosition) >= PositionHistoryStore.minimumSeparation {
                timestampButton(listening.startPosition, label: "Started at")
                Image(systemName: "arrow.right")
                    .font(.hearthUI(11, weight: .semibold))
                    .foregroundStyle(hearth.textTertiary)
                    .accessibilityHidden(true)
            }
            timestampButton(listening.endPosition, label: "Stopped at")
        }
        .padding(.vertical, 3)
    }

    private func timestampButton(_ position: TimeInterval, label: String) -> some View {
        Button(Self.clock(position)) { jump(to: position) }
            .font(.hearthUI(15, weight: .semibold).monospacedDigit())
            .foregroundStyle(isCurrentBook ? hearth.text : hearth.textTertiary)
            .buttonStyle(.borderless)
            .disabled(!isCurrentBook)
            .accessibilityLabel("\(label) \(Self.clock(position))")
            .accessibilityHint("Jumps to this position")
    }

    @ViewBuilder
    private var serverFooter: some View {
        switch serverState {
        case .idle, .loaded:
            if !isCurrentBook {
                Text("Start this book to jump to a saved position.")
            }
        case .loading:
            HStack(spacing: 8) {
                ProgressView()
                Text("Checking the server for other devices…")
            }
        case .unavailable:
            Text("Sessions from other devices aren't available right now. Positions saved here still work.")
        }
    }

    private var emptyState: some View {
        ContentUnavailableView {
            Label("No positions yet", systemImage: "clock.arrow.circlepath")
        } description: {
            Text("Enve saves where you were before you skip, seek or pause, so you can jump back.")
        }
        .foregroundStyle(hearth.textSecondary)
    }

    private func jump(to position: TimeInterval) {
        let controller = session.playback.composition.controller
        guard let current = controller.snapshot.currentBook, PositionHistoryKey(book: current) == key else { return }
        let duration = controller.snapshot.duration
        PlatformHaptics.impact(.light)
        controller.seek(to: duration > 0 ? min(position, duration) : position)
        dismiss()
    }

    private func loadServerSessions() async {
        guard session.serverSyncEnabled, book.source == .audiobookshelf,
            let provider = session.providerConnections.provider(for: book.providerId) as? AudiobookshelfProvider
        else { return }
        serverState = .loading
        do {
            let sessions = try await provider.fetchItemListeningSessions(for: book)
            guard !Task.isCancelled else { return }
            serverSessions = sessions
            serverState = .loaded
        } catch {
            guard !Task.isCancelled else { return }
            serverState = .unavailable
        }
    }

    private func title(for reason: PositionHistoryReason) -> String {
        switch reason {
        case .seek: "Before seeking"
        case .skip: "Before skipping"
        case .pause: "Paused"
        }
    }

    private func icon(for reason: PositionHistoryReason) -> String {
        switch reason {
        case .seek: "arrow.left.and.right"
        case .skip: "gobackward"
        case .pause: "pause.circle"
        }
    }

    private static func clock(_ seconds: TimeInterval) -> String {
        let duration = Duration.seconds(max(0, seconds.rounded()))
        return seconds >= 3600
            ? duration.formatted(.time(pattern: .hourMinuteSecond))
            : duration.formatted(.time(pattern: .minuteSecond))
    }
}
#endif
