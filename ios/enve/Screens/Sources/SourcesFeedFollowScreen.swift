#if !os(tvOS)
import Observation
import SwiftUI

struct SourcesFeedFollowScreen: View {
    let service: WebStoryFollowService

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var urlText = ""
    @State private var feed: (url: URL, feed: WebFeed)?
    @State private var isLoading = false
    @State private var errorMessage: String?
    @State private var task: Task<Void, Never>?
    @State private var pageReader: WebStoryImportService?

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 22) {
                    Text("Follow a feed")
                        .font(.hearthDisplay(26))
                        .foregroundStyle(hearth.text)
                        .accessibilityAddTraits(.isHeader)
                    Text("New posts wait in Updates. Add them to one book or save each as its own.")
                        .font(.hearthBody)
                        .foregroundStyle(hearth.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                    SourcesCard {
                        SourcesField(label: "Feed or site link", text: $urlText, placeholder: "https://", keyboard: .URL, disabled: isLoading)
                        EmberButton(title: isLoading ? "Checking…" : "Preview feed", systemImage: "dot.radiowaves.up.forward", tint: nil) {
                            load()
                        }
                        .disabled(isLoading || urlText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                        .accessibilityIdentifier("web-feed-preview")
                    }
                    if let feed {
                        SourcesCard {
                            Overline(feed.url.host ?? "Feed")
                            Text(feed.feed.title)
                                .font(.hearthDisplay(22))
                                .foregroundStyle(hearth.text)
                            Text("\(feed.feed.items.count) post\(feed.feed.items.count == 1 ? "" : "s") available")
                                .font(.hearthCaption)
                                .foregroundStyle(hearth.textSecondary)
                            ForEach(feed.feed.items.prefix(5)) { item in
                                Text(item.title)
                                    .font(.hearthCaption)
                                    .foregroundStyle(hearth.textTertiary)
                                    .lineLimit(1)
                            }
                            EmberButton(title: "Follow", systemImage: "bell", tint: nil) {
                                do {
                                    try service.follow(feed: feed.feed, url: feed.url)
                                    PlatformHaptics.notification(.success)
                                    dismiss()
                                } catch {
                                    errorMessage = error.localizedDescription
                                }
                            }
                            .accessibilityIdentifier("web-feed-follow")
                        }
                    }
                    if let errorMessage {
                        SourcesErrorText(message: errorMessage)
                    }
                }
                .padding(24)
            }
            .background(HearthBackground())
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                        .foregroundStyle(hearth.textSecondary)
                }
            }
        }
        .onDisappear {
            task?.cancel()
            pageReader?.cancel()
        }
    }

    private func load() {
        task?.cancel()
        errorMessage = nil
        feed = nil
        let url: URL
        do {
            url = try WebStoryImportService.validatedURL(from: urlText)
        } catch {
            errorMessage = error.localizedDescription
            return
        }
        isLoading = true
        task = Task {
            defer { isLoading = false }
            do {
                let session = WebStoryImportService.makeSession()
                do {
                    feed = (url, try await WebFeedParser.fetch(url, session: session))
                } catch WebFeedError.notAFeed {
                    let reader = pageReader ?? WebStoryImportService(session: session)
                    pageReader = reader
                    guard case .page(let page) = try await reader.load(url), let discovered = page.feedURL else { throw WebFeedError.notAFeed }
                    feed = (discovered, try await WebFeedParser.fetch(discovered, session: session))
                }
            } catch {
                if !SourcesWebImportModel.isCancellation(error) { errorMessage = error.localizedDescription }
            }
        }
    }
}

struct SourcesFeedReviewScreen: View {
    let service: WebStoryFollowService
    let followID: UUID

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var selection: Set<String> = []

    private var follow: WebStoryFollow? { service.follows.first { $0.id == followID } }
    private var isBusy: Bool { service.activity[followID] != nil }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    if let follow {
                        Text(follow.title)
                            .font(.hearthDisplay(24))
                            .foregroundStyle(hearth.text)
                            .accessibilityAddTraits(.isHeader)
                        Text(follow.book == nil
                            ? "Adding posts creates a book for this feed. New posts are added as chapters."
                            : "Selected posts are added to the end of the feed's book.")
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                            .fixedSize(horizontal: false, vertical: true)
                        if let message = service.statusMessages[followID] {
                            Text(message)
                                .font(.hearthCaption)
                                .foregroundStyle(hearth.textSecondary)
                        }
                        SourcesCard {
                            ForEach(follow.pending) { item in
                                itemRow(item)
                            }
                            if follow.pending.isEmpty {
                                Text("Nothing left to review.")
                                    .font(.hearthBody)
                                    .foregroundStyle(hearth.textSecondary)
                            }
                        }
                        if !follow.pending.isEmpty {
                            actions(follow)
                        }
                    }
                }
                .padding(24)
            }
            .background(HearthBackground())
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                        .foregroundStyle(hearth.ember)
                        .disabled(isBusy)
                }
            }
        }
        .interactiveDismissDisabled(isBusy)
    }

    private func itemRow(_ item: WebStoryFollowItem) -> some View {
        let isSelected = selection.contains(item.sourceID)
        return HStack(alignment: .top, spacing: 10) {
            Button {
                if isSelected { selection.remove(item.sourceID) } else { selection.insert(item.sourceID) }
            } label: {
                HStack(alignment: .top, spacing: 10) {
                    Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                        .foregroundStyle(isSelected ? hearth.ember : hearth.textTertiary)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(item.title)
                            .font(.hearthBody)
                            .foregroundStyle(hearth.text)
                            .multilineTextAlignment(.leading)
                        if let date = item.publishedAt {
                            Text(date.formatted(date: .abbreviated, time: .omitted))
                                .font(.hearthCaption)
                                .foregroundStyle(hearth.textTertiary)
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityAddTraits(isSelected ? .isSelected : [])
            Menu {
                Button("Save as its own book") { Task { await service.saveSeparately(item, from: followID) } }
                Button("Dismiss", role: .destructive) { service.dismissPending([item], from: followID) }
            } label: {
                Image(systemName: "ellipsis.circle")
                    .foregroundStyle(hearth.textSecondary)
                    .frame(width: 44, height: 44)
            }
            .disabled(isBusy)
            .accessibilityLabel("Options for \(item.title)")
        }
    }

    private func actions(_ follow: WebStoryFollow) -> some View {
        let chosen = follow.pending.filter { selection.contains($0.sourceID) }
        return VStack(alignment: .leading, spacing: 10) {
            if case let .updating(completed, total) = service.activity[followID] {
                ProgressView(value: Double(completed), total: Double(max(total, 1)))
                    .tint(hearth.ember)
            }
            EmberButton(title: chosen.isEmpty ? "Select posts to add" : "Add \(chosen.count) to book", systemImage: "text.badge.plus", tint: nil) {
                Task {
                    await service.appendPending(chosen, to: followID)
                    selection.subtract(chosen.map(\.sourceID))
                }
            }
            .disabled(chosen.isEmpty || isBusy)
            .accessibilityIdentifier("web-feed-append")
            QuietButton(title: chosen.isEmpty ? "Select all" : "Dismiss selected", systemImage: chosen.isEmpty ? "checklist" : "xmark") {
                if chosen.isEmpty {
                    selection = Set(follow.pending.map(\.sourceID))
                } else {
                    service.dismissPending(chosen, from: followID)
                    selection.subtract(chosen.map(\.sourceID))
                }
            }
            .disabled(isBusy)
        }
    }
}
#endif
