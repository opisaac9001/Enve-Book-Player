#if !os(tvOS)
import SwiftUI

struct SourcesWebUpdatesSection: View {
    let service: WebStoryFollowService
    var openBook: ((WebStoryFollow, String?) -> Void)? = nil

    @Environment(\.hearth) private var hearth
    @State private var reviewingID: UUID?
    @State private var unreadOnly = false
    @State private var filterID: UUID?
    @State private var titleFilter = ""
    @State private var restoreID: UUID?
    @State private var deepID: UUID?
    @State private var revisionPreview: WebStoryRevisionPreview?
    @State private var historyFollow: WebStoryFollow?

    private var visibleStories: [WebStoryFollow] {
        service.follows.recentStories.filter { !unreadOnly || $0.badgeCount > 0 }
    }

    var body: some View {
        if !service.follows.isEmpty {
            SourcesCard {
                HStack(spacing: 8) {
                    Overline("Updates")
                    Spacer(minLength: 8)
                    if service.isCheckingDueFollows {
                        ProgressView()
                            .tint(hearth.ember)
                            .accessibilityLabel("Checking for updates")
                    }
                }
                backgroundControls
                HearthChip(title: "Unread only", isSelected: unreadOnly) { unreadOnly.toggle() }
                if visibleStories.isEmpty {
                    Text("You're caught up.").font(.hearthBody).foregroundStyle(hearth.textSecondary)
                }
                ForEach(visibleStories) { follow in
                    row(follow)
                    if follow.id != visibleStories.last?.id {
                        Rectangle().fill(hearth.hairline).frame(height: 1)
                    }
                }
            }
            .accessibilityIdentifier("web-import-updates")
            .alert("Filter post titles", isPresented: selection($filterID), presenting: filterID) { id in
                TextField("Words in the title", text: $titleFilter)
                Button("Save") { service.setTitleFilter(titleFilter, for: id) }
                Button("Cancel", role: .cancel) {}
            } message: { _ in
                Text("Only matching posts will be kept, including pending posts. Leave blank to accept all new posts.")
            }
            .confirmationDialog("Restore previous copy?", isPresented: selection($restoreID), titleVisibility: .visible, presenting: restoreID) { id in
                Button("Restore previous copy", role: .destructive) { Task { await service.restoreBackup(id) } }
            } message: { _ in
                Text("This replaces the current chapters with the last saved backup.")
            }
            .confirmationDialog("Check every chapter?", isPresented: selection($deepID), titleVisibility: .visible, presenting: deepID) { id in
                Button("Check for edits") { Task { revisionPreview = await service.previewRevision(id) } }
            } message: { _ in
                Text("This downloads every chapter and can take a while. You can review the changes before anything is replaced.")
            }
            .sheet(item: reviewBinding) { follow in
                SourcesFeedReviewScreen(service: service, followID: follow.id)
                    .enveEnvironment()
            }
            .sheet(item: $revisionPreview) { preview in
                WebStoryRevisionPreviewSheet(preview: preview) {
                    Task { await service.applyRevision(preview) }
                }
                .enveEnvironment()
            }
            .sheet(item: $historyFollow) { follow in
                WebStoryChapterHistorySheet(service: service, follow: follow)
                    .enveEnvironment()
            }
        }
    }

    private var backgroundControls: some View {
        VStack(alignment: .leading, spacing: 4) {
            Toggle(isOn: Binding(
                get: { service.backgroundPreferences.periodicChecks },
                set: { enabled in
                    service.setPeriodicChecks(enabled)
                    #if os(iOS)
                    WebStoryBackgroundRefresh.schedule(for: service)
                    #endif
                }
            )) {
                Text("Check in the background").font(.hearthBody).foregroundStyle(hearth.text)
            }
            .tint(hearth.ember)
            .accessibilityIdentifier("web-updates-background")
            Toggle(isOn: Binding(
                get: { service.backgroundPreferences.notifications },
                set: { enabled in Task { await service.setNotifications(enabled) } }
            )) {
                Text("Notify me about new chapters").font(.hearthBody).foregroundStyle(hearth.text)
            }
            .tint(hearth.ember)
            .disabled(!service.backgroundPreferences.periodicChecks)
            .accessibilityIdentifier("web-updates-notifications")
            if let message = service.notificationMessage {
                Text(message)
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.statusWarn)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    private func selection(_ id: Binding<UUID?>) -> Binding<Bool> {
        Binding(get: { id.wrappedValue != nil }, set: { if !$0 { id.wrappedValue = nil } })
    }

    private var reviewBinding: Binding<WebStoryFollow?> {
        Binding(
            get: { reviewingID.flatMap { id in service.follows.first { $0.id == id } } },
            set: { reviewingID = $0?.id }
        )
    }

    private func row(_ follow: WebStoryFollow) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .firstTextBaseline, spacing: 10) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(follow.title)
                        .font(.hearthBody)
                        .foregroundStyle(hearth.text)
                        .lineLimit(2)
                    Text(follow.siteName)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textTertiary)
                }
                Spacer(minLength: 8)
                if follow.badgeCount > 0 {
                    Text(follow.badgeCount > 99 ? "99+" : "\(follow.badgeCount)")
                        .font(.hearthCaption.weight(.semibold))
                        .foregroundStyle(hearth.readableOnEmber)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 2)
                        .background(Capsule().fill(hearth.ember))
                        .accessibilityLabel(badgeLabel(follow))
                }
            }
            .accessibilityElement(children: .combine)
            Text(status(for: follow))
                .font(.hearthCaption)
                .foregroundStyle(follow.lastFailure == nil ? hearth.textSecondary : hearth.statusWarn)
                .fixedSize(horizontal: false, vertical: true)
            details(follow)
            if let openBook, let chapter = follow.firstUnread, let locator = follow.firstUnreadLocator {
                Button { openBook(follow, locator) } label: {
                    Label("First unread · \(chapter.title)", systemImage: "book.pages")
                        .font(.hearthBody)
                        .foregroundStyle(hearth.ember)
                        .multilineTextAlignment(.leading)
                }
                .disabled(service.activity[follow.id] != nil)
            }
            HStack(spacing: 8) {
                if let openBook, follow.book != nil {
                    GlyphButton(systemImage: "book", label: "Open \(follow.title)") { openBook(follow, nil) }
                        .disabled(service.activity[follow.id] != nil)
                }
                if follow.source.isFeed, !follow.pending.isEmpty {
                    QuietButton(title: "Review \(follow.pending.count)", systemImage: "tray.full") {
                        reviewingID = follow.id
                    }
                    .accessibilityIdentifier("web-import-review-\(follow.id.uuidString)")
                } else if follow.newChapterCount > 0 {
                    QuietButton(title: "Mark as seen", systemImage: "checkmark") {
                        service.markSeen(follow.id)
                    }
                }
                Spacer(minLength: 0)
                GlyphButton(systemImage: "arrow.clockwise", label: "Check \(follow.title) now") {
                    Task { await service.checkNow(follow.id) }
                }
                .disabled(service.activity[follow.id] != nil)
                Menu {
                    Toggle("Check automatically", isOn: Binding(
                        get: { follow.autoUpdate },
                        set: { service.setAutoUpdate($0, for: follow.id) }
                    ))
                    if follow.source.isFeed {
                        Button("Filter post titles") {
                            titleFilter = follow.titleFilter ?? ""
                            filterID = follow.id
                        }
                    } else {
                        Button("Check for edits") { deepID = follow.id }
                    }
                    if !follow.source.isFeed, !service.chapterRevisions(for: follow.id).isEmpty {
                        Button("Earlier chapter versions") { historyFollow = follow }
                    }
                    if service.hasBackup(follow.id) {
                        Button("Restore previous copy") { restoreID = follow.id }
                    }
                    Button("Stop following", role: .destructive) { service.unfollow(follow.id) }
                } label: {
                    Image(systemName: "ellipsis.circle")
                        .font(.system(size: 17))
                        .foregroundStyle(hearth.textSecondary)
                        .frame(width: 44, height: 44)
                }
                .disabled(service.activity[follow.id] != nil)
                .accessibilityLabel("Options for \(follow.title)")
            }
        }
    }

    private func details(_ follow: WebStoryFollow) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            if let summary = follow.revisionSummary, service.statusMessages[follow.id] != summary {
                Text(summary)
            }
            if let latest = follow.lastPublishedAt {
                Text("Last published \(latest.formatted(.relative(presentation: .named)))")
            }
            if let gap = follow.publicationGap {
                Text("Typical gap · \(Duration.seconds(gap).formatted(.units(allowed: [.days, .hours, .minutes], width: .abbreviated, maximumUnitCount: 1)))")
            }
            if follow.autoUpdate {
                Text(follow.nextCheckAt <= Date() ? "Due on next open" : "Next check \(follow.nextCheckAt.formatted(.relative(presentation: .named)))")
            }
            if let filter = follow.titleFilter, !filter.isEmpty { Text("Titles containing “\(filter)”") }
        }
        .font(.hearthCaption)
        .foregroundStyle(hearth.textSecondary)
    }

    private func status(for follow: WebStoryFollow) -> String {
        switch service.activity[follow.id] {
        case .checking: return "Checking for new chapters…"
        case let .updating(completed, total): return "Adding \(completed + 1) of \(total)…"
        case nil: break
        }
        if let message = service.statusMessages[follow.id] { return message }
        if let failure = follow.lastFailure { return failure }
        guard let checked = follow.lastCheckedAt else {
            return follow.autoUpdate ? "Checks automatically when you open Enve." : "Automatic checks are off."
        }
        return "Checked \(checked.formatted(.relative(presentation: .named)))"
    }

    private func badgeLabel(_ follow: WebStoryFollow) -> String {
        if follow.source.isFeed, !follow.pending.isEmpty {
            return "\(follow.pending.count) post\(follow.pending.count == 1 ? "" : "s") to review"
        }
        return "\(follow.badgeCount) new chapter\(follow.badgeCount == 1 ? "" : "s")"
    }
}

private struct WebStoryRevisionPreviewSheet: View {
    let preview: WebStoryRevisionPreview
    let apply: () -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss

    private var visibleChanges: [WebStoryRevisionPreview.Change] {
        preview.changes.filter { $0.kind != .unchanged }
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    Text("Review edits")
                        .font(.hearthDisplay(26))
                        .foregroundStyle(hearth.text)
                        .accessibilityAddTraits(.isHeader)
                    Text(preview.summary)
                        .font(.hearthBody)
                        .foregroundStyle(hearth.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                    ForEach(visibleChanges) { change in
                        SourcesCard { changeRow(change) }
                    }
                    if preview.plan.reordered {
                        SourcesCard {
                            Overline("New order")
                            ForEach(preview.changes) { change in
                                Text("\(change.position). \(change.title)")
                                    .font(.hearthCaption)
                                    .foregroundStyle(change.kind == .unchanged ? hearth.textSecondary : hearth.text)
                            }
                        }
                    }
                    Text("Your progress, notes, bookmarks and highlights are kept. Enve saves a copy you can restore, and earlier chapter text stays readable in Updates.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(24)
            }
            .background(HearthBackground())
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                        .foregroundStyle(hearth.textSecondary)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Apply") {
                        apply()
                        dismiss()
                    }
                    .foregroundStyle(hearth.ember)
                    .accessibilityIdentifier("web-revision-apply")
                }
            }
        }
    }

    private func changeRow(_ change: WebStoryRevisionPreview.Change) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Overline(label(for: change))
            Text(change.title)
                .font(.hearthBody)
                .foregroundStyle(hearth.text)
            if let before = change.before {
                Text("Before").font(.hearthCaption.weight(.semibold)).foregroundStyle(hearth.textTertiary)
                Text(before).font(.hearthCaption).foregroundStyle(hearth.textSecondary)
            }
            if let after = change.after {
                Text(change.before == nil ? "Preview" : "After").font(.hearthCaption.weight(.semibold)).foregroundStyle(hearth.textTertiary)
                Text(after).font(.hearthCaption).foregroundStyle(hearth.text)
            }
        }
        .fixedSize(horizontal: false, vertical: true)
    }

    private func label(for change: WebStoryRevisionPreview.Change) -> String {
        switch change.kind {
        case .edited: return "Edited · chapter \(change.position)"
        case .protected: return preview.plan.truncated.contains(change.sourceID) ? "Kept · incomplete download" : "Kept · saved passage"
        case .added: return "New · chapter \(change.position)"
        case .moved: return "Moved · \(change.previousPosition.map { "\($0) → " } ?? "")\(change.position)"
        case .unchanged: return "Unchanged"
        }
    }
}

private struct WebStoryChapterHistorySheet: View {
    let service: WebStoryFollowService
    let follow: WebStoryFollow

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List(service.chapterRevisions(for: follow.id)) { revision in
                NavigationLink {
                    ScrollView {
                        Text((try? service.text(of: revision, followID: follow.id)) ?? "This version is no longer available.")
                            .font(.hearthBody)
                            .foregroundStyle(hearth.text)
                            .textSelection(.enabled)
                            .padding(24)
                    }
                    .background(HearthBackground())
                    .navigationTitle(revision.title)
                    .navigationBarTitleDisplayMode(.inline)
                } label: {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(revision.title).font(.hearthBody).foregroundStyle(hearth.text)
                        Text("Replaced \(revision.savedAt.formatted(date: .abbreviated, time: .shortened))")
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                    }
                }
            }
            .scrollContentBackground(.hidden)
            .background(HearthBackground())
            .navigationTitle("Earlier versions")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                        .foregroundStyle(hearth.ember)
                }
            }
        }
    }
}
#endif
