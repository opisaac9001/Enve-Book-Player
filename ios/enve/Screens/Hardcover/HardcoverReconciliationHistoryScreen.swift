#if os(iOS)
import SwiftUI

struct HardcoverReconciliationHistoryScreen: View {
    @Environment(\.hearth) private var hearth
    @Environment(\.mantelInset) private var mantelInset

    @State private var coordinator = HardcoverReconciliationCoordinator.shared
    @State private var undoTarget: HardcoverReconciliationEntry?
    @State private var clearShown = false
    @State private var limit = Self.page

    private static let page = 50

    var body: some View {
        let history = coordinator.state.history
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 14) {
                HardcoverScreenHeader(overline: "Compare libraries", title: "Sync history",
                    line: "Kept for this profile and Hardcover account.")
                if let error = coordinator.error {
                    Label(error, systemImage: "exclamationmark.triangle")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.statusWarn)
                        .padding(.horizontal, 24)
                }
                if history.isEmpty {
                    HardcoverEmpty(glyph: "clock", title: "No changes yet", line: "Applied, failed and undone changes appear here.")
                } else {
                    ForEach(history.prefix(limit)) { entry in
                        entryRow(entry).padding(.horizontal, 24)
                    }
                    if history.count > limit {
                        Button("Show more (\(history.count - limit) left)") { limit += Self.page }
                            .font(.hearthUI(13, weight: .medium))
                            .foregroundStyle(hearth.ember)
                            .frame(maxWidth: .infinity)
                    }
                    Button("Clear history", role: .destructive) { clearShown = true }
                        .font(.hearthUI(13, weight: .medium))
                        .frame(maxWidth: .infinity)
                        .disabled(coordinator.phase != .idle)
                }
            }
            .padding(.top, 8)
            .padding(.bottom, mantelInset + 16)
        }
        .scrollIndicators(.hidden)
        .background(HearthBackground())
        .toolbar(.hidden, for: .navigationBar)
        .hearthInteractiveBack()
        .onAppear { coordinator.activate() }
        .confirmationDialog("Undo this change?", isPresented: Binding(get: { undoTarget != nil }, set: { if !$0 { undoTarget = nil } }),
                            titleVisibility: .visible, presenting: undoTarget) { entry in
            Button("Undo") { Task { await coordinator.undo(entry) } }
            Button("Cancel", role: .cancel) {}
        } message: { entry in
            Text("Restores \(entry.field.format(entry.before)) \(entry.direction == .toEnve ? "in Enve" : "on Hardcover") only if the value is still \(entry.field.format(entry.after)).")
        }
        .confirmationDialog("Clear sync history?", isPresented: $clearShown, titleVisibility: .visible) {
            Button("Clear", role: .destructive) { coordinator.clearHistory() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Undo will no longer be available for these changes.")
        }
    }

    private func entryRow(_ entry: HardcoverReconciliationEntry) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .firstTextBaseline) {
                Text(entry.title)
                    .font(.hearthUI(14, weight: .medium))
                    .foregroundStyle(hearth.text)
                    .lineLimit(1)
                Spacer()
                Text(entry.date.formatted(.relative(presentation: .named)))
                    .font(.hearthUI(11))
                    .foregroundStyle(hearth.textTertiary)
            }
            Label("\(entry.field.title) \(entry.direction.title.lowercased()): \(entry.field.format(entry.before)) → \(entry.field.format(entry.after))",
                  systemImage: entry.direction.glyph)
                .font(.hearthUI(12))
                .foregroundStyle(hearth.textSecondary)
            HStack(spacing: 12) {
                Text(outcome(entry))
                    .font(.hearthUI(11, weight: .medium))
                    .foregroundStyle(entry.outcome == .failed ? hearth.statusWarn : hearth.textTertiary)
                Spacer()
                if entry.outcome == .failed {
                    Button("Retry") { Task { await coordinator.retry(entry) } }
                        .font(.hearthUI(12, weight: .semibold))
                        .foregroundStyle(hearth.ember)
                } else if entry.canUndo {
                    Button("Undo") { undoTarget = entry }
                        .font(.hearthUI(12, weight: .semibold))
                        .foregroundStyle(hearth.ember)
                }
            }
            .disabled(coordinator.phase != .idle)
            if let message = entry.message {
                Text(message).font(.hearthUI(11)).foregroundStyle(hearth.textTertiary)
            }
            Rectangle().fill(hearth.hairline).frame(height: 1)
        }
    }

    private func outcome(_ entry: HardcoverReconciliationEntry) -> String {
        let mode = entry.automatic ? " automatically" : ""
        switch entry.outcome {
        case .applied: return "Applied\(mode)"
        case .failed: return "Failed\(mode)"
        case .undone: return "Undone"
        case .retried: return "Retried with fresh values"
        }
    }
}
#endif
