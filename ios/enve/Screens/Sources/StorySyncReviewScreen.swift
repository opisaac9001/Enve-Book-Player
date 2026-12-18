#if os(iOS)
import SwiftUI

struct StorySyncReviewScreen: View {
    let session: ProfileSession

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var folder: StorySyncFolder?
    @State private var state = StorySyncState()
    @State private var isWorking = false
    @State private var errorMessage: String?

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 22) {
                    Text("Sync review")
                        .font(.hearthDisplay(26))
                        .foregroundStyle(hearth.text)
                        .accessibilityAddTraits(.isHeader)
                    if let folder { status(folder) }
                    section("Needs review", empty: "No conflicts.") {
                        ForEach(state.conflicts) { conflict in
                            row(title: conflict.title, detail: conflict.detail, action: "Dismiss") {
                                perform { try await StoryTransfer(session: session).dismissConflict(conflict.id) }
                            }
                        }
                    }
                    section("Removed by other devices", empty: "Nothing was removed.") {
                        ForEach(state.removed) { item in
                            row(title: item.title.isEmpty ? item.mark.title : item.title, detail: summary(of: item.mark), action: "Restore") {
                                perform { try await StoryTransfer(session: session).restoreRemoved(item.id) }
                            }
                        }
                    }
                    if let errorMessage {
                        SourcesErrorText(message: errorMessage)
                    }
                }
                .padding(24)
            }
            .scrollIndicators(.hidden)
            .accessibilityIdentifier("story-sync-review-screen")
            .background(HearthBackground())
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Done") { dismiss() }
                        .foregroundStyle(hearth.ember)
                }
            }
        }
        .disabled(isWorking || folder?.isSyncing == true)
        .onChange(of: errorMessage) { _, text in
            if let text { AccessibilityNotification.Announcement(text).post() }
        }
        .onAppear {
            if folder == nil { folder = StorySyncFolder(session: session) }
            reload()
        }
    }

    private func status(_ folder: StorySyncFolder) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            if let lastStatus = folder.lastStatus {
                Text(lastStatus)
                    .font(.hearthBody)
                    .foregroundStyle(hearth.text)
                    .fixedSize(horizontal: false, vertical: true)
            }
            if let lastDate = folder.lastDate {
                Text(lastDate, format: .relative(presentation: .named))
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            }
            if folder.summary.isRetrying {
                Text("Retrying (attempt \(folder.summary.attempt) of \(StorySyncFolder.maxAttempts))…")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            }
            if folder.summary.pendingDeletions > 0 {
                Text("\(folder.summary.pendingDeletions) removed \(folder.summary.pendingDeletions == 1 ? "mark is" : "marks are") shared with other devices.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            }
            if folder.isConnected {
                Button(folder.summary.needsRetry ? "Retry sync" : "Sync now") {
                    Task {
                        await folder.syncNow()
                        reload()
                    }
                }
                .font(.hearthBody.weight(.semibold))
                .foregroundStyle(hearth.ember)
                .frame(minHeight: 44)
                .contentShape(Rectangle())
                .accessibilityIdentifier("story-sync-review-retry")
            }
        }
    }

    private func section<Content: View>(_ title: String, empty: String, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(title)
                .font(.hearthBody.weight(.semibold))
                .foregroundStyle(hearth.text)
                .accessibilityAddTraits(.isHeader)
            content()
            if title == "Needs review" ? state.conflicts.isEmpty : state.removed.isEmpty {
                Text(empty)
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            }
        }
    }

    private func row(title: String, detail: String, action: String, perform: @escaping () -> Void) -> some View {
        let layout = dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
            : AnyLayout(HStackLayout(alignment: .firstTextBaseline, spacing: 12))
        return layout {
            VStack(alignment: .leading, spacing: 4) {
                Text(title)
                    .font(.hearthBody)
                    .foregroundStyle(hearth.text)
                    .fixedSize(horizontal: false, vertical: true)
                Text(detail)
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .accessibilityElement(children: .combine)
            Spacer(minLength: 0)
            Button(action, action: perform)
                .font(.hearthBody.weight(.semibold))
                .foregroundStyle(hearth.ember)
                .frame(minWidth: 44, minHeight: 44)
                .contentShape(Rectangle())
                .accessibilityLabel("\(action) \(title)")
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(hearth.bgElevated, in: .rect(cornerRadius: 14))
    }

    private func summary(of mark: StoryMark) -> String {
        let text = [mark.note, mark.quote, mark.title].first { !$0.isEmpty } ?? mark.kind.capitalized
        return String(text.prefix(140))
    }

    private func reload() {
        state = StorySyncStateStore(storage: session.storage).load()
        folder?.refreshSummary()
    }

    private func perform(_ action: @escaping () async throws -> Void) {
        isWorking = true
        errorMessage = nil
        Task {
            defer {
                isWorking = false
                reload()
            }
            do { try await action() } catch is CancellationError {} catch { errorMessage = error.localizedDescription }
        }
    }
}
#endif
