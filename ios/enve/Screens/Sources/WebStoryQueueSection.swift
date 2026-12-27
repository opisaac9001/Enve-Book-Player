#if !os(tvOS)
import SwiftUI

struct WebStoryQueueSection: View {
    @Bindable var model: SourcesWebImportModel

    @Environment(EnveEngine.self) private var engine
    @Environment(\.hearth) private var hearth

    private var runner: WebStoryQueueRunner { model.queue }

    var body: some View {
        SourcesCard {
            Overline("Import list")
            Text("Paste several links to import them one at a time.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
            HStack(alignment: .top, spacing: 8) {
                TextField("One link per line", text: $model.queueText, axis: .vertical)
                    .lineLimit(1...5)
                    .font(.hearthBody)
                    .foregroundStyle(hearth.text)
                    .keyboardType(.URL)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .accessibilityLabel("Links to import")
                    .accessibilityIdentifier("web-queue-text")
                    .padding(.horizontal, 14)
                    .padding(.vertical, 11)
                    .background {
                        HearthChromeBackground(shape: .rounded(12), fill: hearth.bg, stroke: hearth.hairline, tint: hearth.bgElevated)
                    }
                GlyphButton(systemImage: "plus", label: "Add to import list") {
                    model.addToQueue(model.queueText)
                }
                .disabled(model.queueText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                .accessibilityIdentifier("web-queue-add")
            }
            if let added = runner.lastAdd, let summary = summary(added) {
                Text(summary)
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .accessibilityIdentifier("web-queue-summary")
            }
            if !runner.queue.items.isEmpty {
                VStack(alignment: .leading, spacing: 10) {
                    ForEach(runner.queue.items) { item in
                        row(item)
                    }
                }
                SourcesToggleRow(
                    title: "Save images offline",
                    subtitle: "Download up to 24 public images per book from their original sites.",
                    isOn: Binding(get: { runner.saveImages }, set: { runner.saveImages = $0 })
                )
                .disabled(runner.isRunning)
                .accessibilityIdentifier("web-queue-images")
                controls
            }
            if !runner.isOnline {
                Text("You’re offline. Imports resume when you choose Resume.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            }
            if let error = runner.errorMessage {
                SourcesErrorText(message: error)
            }
        }
        .accessibilityIdentifier("web-queue")
    }

    private func row(_ item: WebStoryQueueItem) -> some View {
        HStack(alignment: .top, spacing: 10) {
            HStack(alignment: .top, spacing: 10) {
                icon(item.state)
                    .frame(width: 22)
                VStack(alignment: .leading, spacing: 2) {
                    Text(item.title ?? item.url.host() ?? item.url.absoluteString)
                        .font(.hearthBody)
                        .foregroundStyle(hearth.text)
                        .lineLimit(1)
                    Text((item.state == .importing ? runner.retryMessage : nil) ?? item.lastError ?? item.url.absoluteString)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textTertiary)
                        .lineLimit(2)
                }
            }
            .accessibilityElement(children: .combine)
            .accessibilityValue(stateLabel(item.state))
            Spacer(minLength: 0)
            if item.state != .importing {
                Button {
                    runner.remove(item.id)
                } label: {
                    Image(systemName: "xmark.circle.fill")
                        .foregroundStyle(hearth.textTertiary)
                        .frame(width: 44, height: 44)
                }
                .accessibilityLabel("Remove from list")
            }
        }
    }

    @ViewBuilder
    private func icon(_ state: WebStoryQueueItem.State) -> some View {
        switch state {
        case .pending:
            Image(systemName: "circle").foregroundStyle(hearth.textTertiary)
        case .importing:
            ProgressView().tint(hearth.ember)
        case .finished:
            Image(systemName: "checkmark.circle.fill").foregroundStyle(hearth.statusOK)
        case .failed:
            Image(systemName: "exclamationmark.circle.fill").foregroundStyle(hearth.ember)
        }
    }

    private var controls: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 10) { controlButtons }
            VStack(alignment: .leading, spacing: 10) { controlButtons }
        }
    }

    @ViewBuilder
    private var controlButtons: some View {
        if runner.isRunning {
            QuietButton(title: "Pause", systemImage: "pause") { runner.pause() }
                .accessibilityIdentifier("web-queue-pause")
        } else if runner.canStart {
            EmberButton(title: runner.queue.hasFinished ? "Resume" : "Start", systemImage: "play", tint: nil) {
                runner.start(using: engine)
            }
            .disabled(model.isImporting)
            .accessibilityIdentifier("web-queue-start")
        }
        if runner.queue.hasFailures, !runner.isRunning {
            QuietButton(title: "Retry failed", systemImage: "arrow.clockwise") { runner.retryFailed() }
                .accessibilityIdentifier("web-queue-retry")
        }
        if runner.queue.hasFinished {
            QuietButton(title: "Clear finished", systemImage: "checkmark") { runner.clearFinished() }
        }
    }

    private func summary(_ result: WebStoryQueue.AddResult) -> String? {
        var parts: [String] = []
        if result.added > 0 { parts.append("\(result.added) added") }
        if result.duplicates > 0 { parts.append("\(result.duplicates) already saved or listed") }
        if result.invalid > 0 { parts.append("\(result.invalid) not a link") }
        if result.overflow > 0 { parts.append("\(result.overflow) over the \(WebStoryQueue.maxItems)-link limit") }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    private func stateLabel(_ state: WebStoryQueueItem.State) -> String {
        switch state {
        case .pending: "Waiting"
        case .importing: "Importing"
        case .finished: "Added"
        case .failed: "Failed"
        }
    }
}
#endif
