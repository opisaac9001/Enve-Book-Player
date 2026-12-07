import SwiftUI

struct LibraryHealthScreen: View {
    @Environment(\.hearth) private var hearth
    @Environment(\.profileSession) private var profileSession
    @State private var model: LibraryHealthModel
    @State private var destination: Destination?

    private enum Destination: Hashable {
        case source(UUID)
        case sync
    }

    init(profileSession: ProfileSession = .owner) {
        _model = State(initialValue: LibraryHealthModel(profileSession: profileSession))
    }

    private var session: ProfileSession { profileSession ?? .owner }

    var body: some View {
        SettingsScaffold(
            overline: "Downloads & storage",
            title: "Library Health",
            subtitle: "A quiet check on your sources, sync, downloads, and this phone."
        ) {
            if let snapshot = model.snapshot {
                overallCard(snapshot)
                sourcesCard(snapshot)
                activityCard(snapshot)
                systemHealthCard(snapshot)
            } else {
                loadingCard
            }
        }
        .accessibilityIdentifier("library-health-screen")
        .navigationDestination(item: $destination) { destination in
            switch destination {
            case .source(let id): SourceDetailScreen(connectionId: id)
            case .sync: SyncScreen()
            }
        }
        .task { await model.load() }
    }

    private var loadingCard: some View {
        SourcesCard {
            HStack(spacing: 12) {
                ProgressView()
                    .tint(hearth.ember)
                VStack(alignment: .leading, spacing: 3) {
                    Text("Checking the shelves…")
                        .font(.hearthBody.weight(.medium))
                        .foregroundStyle(hearth.text)
                    Text("Reading local status only. Nothing private leaves this phone.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                }
            }
        }
    }

    private func overallCard(_ snapshot: LibraryHealthSnapshot) -> some View {
        SourcesCard {
            HStack(alignment: .top, spacing: 14) {
                Image(systemName: statusSymbol(snapshot.level))
                    .font(.hearthUI(24, weight: .semibold))
                    .foregroundStyle(statusColor(snapshot.level))
                    .frame(width: 48, height: 48)
                    .background(Circle().fill(statusColor(snapshot.level).opacity(0.14)))

                VStack(alignment: .leading, spacing: 5) {
                    Overline("Library check", color: statusColor(snapshot.level))
                        .accessibilityHidden(true)
                    Text(statusTitle(snapshot.level))
                        .font(.hearthDisplay(24, weight: .semibold))
                        .foregroundStyle(hearth.text)
                        .accessibilityHidden(true)
                    Text(statusDetail(snapshot))
                        .font(.hearthBody.weight(.bold))
                        .foregroundStyle(hearth.text)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityHidden(true)
                }
                Spacer(minLength: 0)
            }
            .accessibilityElement(children: .ignore)
            .accessibilityIdentifier("library-health-overall-status")
            .accessibilityLabel(statusTitle(snapshot.level))
            .accessibilityValue(statusDetail(snapshot))

            Rectangle().fill(hearth.hairline).frame(height: 1)

            HStack(spacing: 20) {
                healthMetric(value: snapshot.totalBooks.formatted(), label: "cached books")
                healthMetric(value: relative(snapshot.checkedAt), label: "last checked")
            }

            EmberButton(
                title: model.isRunningCheck ? "Checking…" : "Check now",
                systemImage: model.isRunningCheck ? nil : "arrow.triangle.2.circlepath",
                tint: nil
            ) {
                Task { await model.runCheck() }
            }
            .disabled(model.isRunningCheck)
            .accessibilityIdentifier("library-health-check-now")
            .accessibilityLabel(model.isRunningCheck ? "Checking library health" : "Check library health now")
            .accessibilityHint("Refreshes connected sources and progress sync, then updates this screen.")
        }
    }

    private func sourcesCard(_ snapshot: LibraryHealthSnapshot) -> some View {
        SourcesCard {
            Overline("Sources")
            if snapshot.sources.isEmpty {
                Text("No sources are connected yet. Add one from Settings to light the first shelf.")
                    .font(.hearthBody)
                    .foregroundStyle(hearth.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            } else {
                ForEach(snapshot.sources) { source in
                    VStack(alignment: .leading, spacing: 10) {
                        NavigationLink {
                            SourceDetailScreen(connectionId: source.id)
                        } label: {
                            sourceRow(source)
                        }
                        .buttonStyle(PressableStyle())
                        catalogCheck(source)
                        progressCheck(source)
                    }
                    .accessibilityElement(children: .contain)
                    .accessibilityIdentifier("library-health-source-\(source.id.uuidString)")
                }
            }
        }
    }

    private func sourceRow(_ source: LibraryHealthSourceStatus) -> some View {
        HStack(spacing: 12) {
            SourcesProviderLogo(
                assetName: source.type.assetIconName,
                systemName: source.type.iconName,
                size: 38
            )
            VStack(alignment: .leading, spacing: 3) {
                Text(source.name)
                    .font(.hearthBody.weight(.medium))
                    .foregroundStyle(hearth.text)
                    .fixedSize(horizontal: false, vertical: true)
                Text(sourceDetail(source))
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.text)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 8)
            Image(systemName: "chevron.right")
                .font(.hearthUI(12, weight: .semibold))
                .foregroundStyle(hearth.textTertiary)
                .accessibilityHidden(true)
        }
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
        .accessibilityLabel(source.name)
        .accessibilityValue(sourceDetail(source))
        .accessibilityHint("Opens this source")
    }

    private func catalogCheck(_ source: LibraryHealthSourceStatus) -> some View {
        let retrying = model.retryingCatalogIds.contains(source.id)
        return LibraryHealthCheckRow(
            title: "Catalog",
            presentation: retrying ? .working("Checking…") : catalogPresentation(source.catalog)
        ) {
            switch source.catalog {
            case .failed:
                QuietButton(title: "Retry", systemImage: "arrow.clockwise") {
                    Task { await model.retryCatalog(sourceId: source.id) }
                }
                .disabled(retrying)
                .opacity(retrying ? 0.5 : 1)
                .accessibilityLabel("Retry catalog check for \(source.name)")
            case .needsSignIn:
                reconnectButton(source)
            case .notChecked, .checked:
                EmptyView()
            }
        }
        .accessibilityIdentifier("library-health-catalog-\(source.id.uuidString)")
    }

    private func progressCheck(_ source: LibraryHealthSourceStatus) -> some View {
        let retrying = model.retryingProgressIds.contains(source.id)
        return LibraryHealthCheckRow(
            title: "Reading progress",
            presentation: retrying ? .working("Sending…") : progressPresentation(source.progress)
        ) {
            switch source.progress {
            case .failed, .waiting:
                // Pending progress is managed from Sync, which only the owner can open.
                if session.isOwner {
                    QuietButton(title: "Retry", systemImage: "arrow.clockwise") {
                        Task { await model.retryProgress(sourceId: source.id) }
                    }
                    .disabled(retrying)
                    .opacity(retrying ? 0.5 : 1)
                    .accessibilityLabel("Retry sending reading progress to \(source.name)")
                }
            case .conflict:
                if session.isOwner {
                    QuietButton(title: "Review", systemImage: "arrow.left.arrow.right") { destination = .sync }
                        .accessibilityLabel("Review reading progress for \(source.name)")
                }
            case .needsSignIn:
                // The catalog row already offers Reconnect when the whole source is signed out.
                if source.catalog != .needsSignIn { reconnectButton(source) }
            case .notChecked, .notSynced, .syncOff, .checked:
                EmptyView()
            }
        }
        .accessibilityIdentifier("library-health-progress-\(source.id.uuidString)")
    }

    private func reconnectButton(_ source: LibraryHealthSourceStatus) -> some View {
        QuietButton(title: "Reconnect", systemImage: "person.crop.circle.badge.exclamationmark") {
            destination = .source(source.id)
        }
        .accessibilityLabel("Reconnect \(source.name)")
    }

    private func catalogPresentation(_ state: LibrarySourceCatalogState) -> LibraryHealthCheckPresentation {
        switch state {
        case .notChecked: .unknown("Not checked")
        case .checked(let date): .ok("Checked \(relative(date))")
        case .failed(let message): .attention(message)
        case .needsSignIn: .attention("Sign-in needed")
        }
    }

    private func progressPresentation(_ state: LibrarySourceProgressState) -> LibraryHealthCheckPresentation {
        switch state {
        case .notChecked: .unknown("Not checked")
        case .notSynced: .unknown("This source doesn't sync reading progress")
        case .syncOff: .unknown("Server sync is off for this profile")
        case .checked(let date): .ok("Checked \(relative(date))")
        case .waiting(let count): .working("\(updates(count)) waiting to send")
        case .failed(let message, let count): .attention(count > 1 ? "\(message) \(updates(count)) affected." : message)
        case .conflict(let count):
            .attention("\(updates(count)) \(count == 1 ? "needs" : "need") you to choose which position to keep")
        case .needsSignIn: .attention("Sign-in needed")
        }
    }

    private func updates(_ count: Int) -> String {
        count == 1 ? "1 update" : "\(count.formatted()) updates"
    }

    private func activityCard(_ snapshot: LibraryHealthSnapshot) -> some View {
        SourcesCard {
            Text("ACTIVITY & STORAGE")
                .font(.hearthUI(13, weight: .bold))
                .kerning(1.2)
                .foregroundStyle(hearth.text)
                .accessibilityAddTraits(.isHeader)
            if session.isOwner {
                NavigationLink {
                    SyncScreen()
                } label: {
                    SettingsLinkRow(
                        title: "Progress sync",
                        subtitle: syncSubtitle(snapshot),
                        detail: snapshot.pendingSyncCount > 0 ? "\(snapshot.pendingSyncCount) waiting" : nil,
                        systemImage: "icloud.and.arrow.up.fill"
                    )
                }
                .buttonStyle(PressableStyle())
            }

            NavigationLink {
                DownloadsScreen()
            } label: {
                SettingsLinkRow(
                    title: "Downloads",
                    subtitle: downloadsSubtitle(snapshot),
                    detail: snapshot.failedDownloadCount > 0 ? "Needs attention" : nil,
                    systemImage: "arrow.down.circle.fill"
                )
            }
            .buttonStyle(PressableStyle())

            NavigationLink {
                SettingsParentGate { StorageScreen(profileSession: session) }
            } label: {
                SettingsLinkRow(
                    title: "On this phone",
                    subtitle: "\(bytes(snapshot.downloadedBytes)) downloaded · \(bytes(snapshot.availableBytes)) free",
                    systemImage: "internaldrive.fill"
                )
            }
            .buttonStyle(PressableStyle())
        }
    }

    private func systemHealthCard(_ snapshot: LibraryHealthSnapshot) -> some View {
        SourcesCard {
            Overline("Private system health")
            HStack(alignment: .top, spacing: 12) {
                Image(systemName: snapshot.recentSystemIncidentCount == 0 ? "checkmark.shield.fill" : "waveform.path.ecg")
                    .font(.hearthUI(18, weight: .medium))
                    .foregroundStyle(snapshot.recentSystemIncidentCount == 0 ? hearth.statusOK : hearth.statusWarn)
                    .frame(width: 34, height: 34)
                    .background(Circle().fill(hearth.hairline))
                VStack(alignment: .leading, spacing: 4) {
                    Text(systemHealthTitle(snapshot))
                        .font(.hearthBody.weight(.medium))
                        .foregroundStyle(hearth.text)
                    Text(systemHealthDetail(snapshot))
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.text)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .accessibilityElement(children: .combine)

            Text("Enve keeps only incident counts and dates. Call stacks, library details, server addresses, and account data are never shown or stored here.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.text)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private func healthMetric(value: String, label: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(value)
                .font(.hearthDisplay(20, weight: .semibold))
                .foregroundStyle(hearth.text)
                .fixedSize(horizontal: false, vertical: true)
            Text(label)
                .font(.hearthCaption)
                .foregroundStyle(hearth.text)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func statusTitle(_ level: LibraryHealthLevel) -> String {
        switch level {
        case .ready: "Your library is healthy"
        case .notice: "Ready, with a small note"
        case .attention: "A few things need attention"
        }
    }

    private func statusDetail(_ snapshot: LibraryHealthSnapshot) -> String {
        switch snapshot.level {
        case .ready:
            "Sources, progress, downloads, and local storage look ready."
        case .notice:
            snapshot.sources.isEmpty
                ? "Connect a source to begin filling the shelves."
                : "Your books remain available while Enve finishes a little background work."
        case .attention:
            "Your books stay in place. Open the marked section below to put things right."
        }
    }

    private func statusSymbol(_ level: LibraryHealthLevel) -> String {
        switch level {
        case .ready: "checkmark.seal.fill"
        case .notice: "info.circle.fill"
        case .attention: "exclamationmark.triangle.fill"
        }
    }

    private func statusColor(_ level: LibraryHealthLevel) -> Color {
        switch level {
        case .ready: hearth.statusOK
        case .notice: hearth.ember
        case .attention: hearth.statusWarn
        }
    }

    private func sourceDetail(_ source: LibraryHealthSourceStatus) -> String {
        let cached = "\(source.bookCount.formatted()) cached"
        return source.health == .disconnected ? "\(cached) · not connected" : cached
    }

    private func syncSubtitle(_ snapshot: LibraryHealthSnapshot) -> String {
        guard snapshot.syncEnabled else { return "Sync across devices is off" }
        if snapshot.pendingSyncCount > 0 {
            return "\(snapshot.pendingSyncCount) progress update\(snapshot.pendingSyncCount == 1 ? "" : "s") waiting to send"
        }
        guard let date = snapshot.lastSyncDate else { return "Ready for the first sync" }
        return "Last synced \(relative(date))"
    }

    private func downloadsSubtitle(_ snapshot: LibraryHealthSnapshot) -> String {
        var details: [String] = []
        if snapshot.activeDownloadCount > 0 { details.append("\(snapshot.activeDownloadCount) active") }
        if snapshot.failedDownloadCount > 0 { details.append("\(snapshot.failedDownloadCount) failed") }
        if snapshot.orphanDownloadCount > 0 { details.append("\(snapshot.orphanDownloadCount) needs a library match") }
        return details.isEmpty ? "Downloaded books and the transfer queue look ready" : details.joined(separator: " · ")
    }

    private func systemHealthTitle(_ snapshot: LibraryHealthSnapshot) -> String {
        snapshot.recentSystemIncidentCount == 0
            ? "No recent system incidents"
            : "\(snapshot.recentSystemIncidentCount) recent system incident\(snapshot.recentSystemIncidentCount == 1 ? "" : "s")"
    }

    private func systemHealthDetail(_ snapshot: LibraryHealthSnapshot) -> String {
        var details: [String] = []
        if let date = snapshot.lastSystemIncidentAt { details.append("Last incident \(relative(date))") }
        if let date = snapshot.lastMetricReportAt { details.append("Performance report \(relative(date))") }
        if details.isEmpty { return "On-device performance reporting is active. Reports arrive when iOS has something to share." }
        return details.joined(separator: " · ")
    }

    private func relative(_ date: Date) -> String {
        date.formatted(.relative(presentation: .named, unitsStyle: .wide))
    }

    private func bytes(_ value: Int64) -> String {
        ByteCountFormatter.string(fromByteCount: value, countStyle: .file)
    }
}

private enum LibraryHealthCheckPresentation {
    case ok(String)
    case unknown(String)
    case working(String)
    case attention(String)

    var detail: String {
        switch self {
        case .ok(let detail), .unknown(let detail), .working(let detail), .attention(let detail): detail
        }
    }

    var symbol: String {
        switch self {
        case .ok: "checkmark.circle.fill"
        case .unknown: "questionmark.circle"
        case .working: "clock"
        case .attention: "exclamationmark.triangle.fill"
        }
    }
}

private struct LibraryHealthCheckRow<Action: View>: View {
    let title: String
    let presentation: LibraryHealthCheckPresentation
    @ViewBuilder var action: Action

    @Environment(\.hearth) private var hearth

    private var tint: Color {
        switch presentation {
        case .ok: hearth.statusOK
        case .unknown: hearth.textTertiary
        case .working: hearth.ember
        case .attention: hearth.statusWarn
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .firstTextBaseline, spacing: 10) {
                Image(systemName: presentation.symbol)
                    .font(.hearthUI(14, weight: .medium))
                    .foregroundStyle(tint)
                    .frame(width: 22)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.hearthCaption.weight(.semibold))
                        .foregroundStyle(hearth.textSecondary)
                    Text(presentation.detail)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.text)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(title)
            .accessibilityValue(presentation.detail)
            action
                .padding(.leading, 32)
        }
        .padding(.leading, 50)
        .accessibilityElement(children: .contain)
    }
}
