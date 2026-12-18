#if os(iOS)
import SwiftUI

struct HardcoverReconciliationScreen: View {
    @Environment(\.hearth) private var hearth
    @Environment(\.mantelInset) private var mantelInset

    @State private var coordinator = HardcoverReconciliationCoordinator.shared
    @State private var filter = Filter.ready
    @State private var limit = Self.page
    @State private var pending: PendingApply?
    @State private var insightsShown = false

    private static let page = 40

    enum Filter: String, CaseIterable, Identifiable {
        case ready = "Ready", review = "Review", blocked = "Held back"
        var id: String { rawValue }
    }

    private struct VisibleRow: Identifiable {
        let row: HardcoverReconciliationRow
        let changes: [HardcoverReconciliationChange]
        var id: String { row.id }
    }

    struct PendingApply: Identifiable {
        let id = UUID()
        let targets: [(id: String, direction: HardcoverReconciliationDirection)]
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 28) {
                HardcoverScreenHeader(overline: "Hardcover", title: "Compare libraries", line: headerLine)
                switch coordinator.access {
                case .disconnected:
                    HardcoverEmpty(glyph: "arrow.left.arrow.right", title: "Nothing to compare yet",
                        line: "Connect Hardcover to see which shelves, ratings and progress differ from your Enve library. Nothing changes until you confirm.")
                    NavigationLink { HardcoverScreen() } label: { primaryLabel("Connect Hardcover", glyph: "link") }
                        .buttonStyle(PressableStyle())
                        .padding(.horizontal, 24)
                case .profile:
                    HardcoverEmpty(glyph: "person.crop.circle.badge.exclamationmark", title: "Hardcover belongs to the adult profile",
                        line: "Switch to the adult profile to compare its library with Hardcover.")
                case .ready:
                    content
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
        .confirmationDialog(confirmTitle, isPresented: Binding(get: { pending != nil }, set: { if !$0 { pending = nil } }),
                            titleVisibility: .visible, presenting: pending) { pending in
            Button("Apply") { Task { await coordinator.apply(pending.targets) } }
            Button("Cancel", role: .cancel) {}
        } message: { pending in
            Text(confirmMessage(pending))
        }
        .sheet(isPresented: $insightsShown) {
            NavigationStack {
                let scan = coordinator.scan
                HardcoverInsightsView(remote: scan?.remote ?? [], books: scan?.books ?? [], matches: scan?.candidates ?? [])
            }
            .enveEnvironment()
        }
    }

    private var headerLine: String? {
        guard let scan = coordinator.scan else { return "Preview differences before anything is written." }
        return "Scanned \(scan.date.formatted(.relative(presentation: .named)))"
    }

    @ViewBuilder
    private var content: some View {
        scanCard
        if let error = coordinator.error { warning(error) }
        if let scan = coordinator.scan {
            summary(scan)
            rooms(scan)
            changes(scan)
        } else {
            Button { insightsShown = true } label: {
                secondaryLabel("Reading history & discovery", glyph: "sparkles.rectangle.stack",
                               detail: "Saved books and import settings")
            }
            .buttonStyle(PressableStyle())
            .padding(.horizontal, 24)
        }
        settingsDoorways
    }

    private var scanCard: some View {
        HardcoverCard {
            Overline("Manual scan")
            Text("Reads both libraries and previews every difference. Nothing is written until you confirm.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
            switch coordinator.phase {
            case .scanning:
                HStack(spacing: 10) {
                    ProgressView().tint(hearth.ember)
                    Text("Reading both libraries…").font(.hearthCaption).foregroundStyle(hearth.textTertiary)
                }
            case .applying(let done, let total):
                VStack(alignment: .leading, spacing: 6) {
                    Ribbon(progress: total > 0 ? Double(done) / Double(total) : 0, tint: hearth.ember)
                    Text("Writing \(done) of \(total)").font(.hearthCaption).foregroundStyle(hearth.textTertiary)
                }
            case .idle:
                Button { Task { await coordinator.scanLibraries(); limit = Self.page } } label: {
                    primaryLabel(coordinator.scan == nil ? "Scan libraries" : "Scan again", glyph: "arrow.triangle.2.circlepath")
                }
                .buttonStyle(PressableStyle())
            }
        }
        .padding(.horizontal, 24)
    }

    private func summary(_ scan: HardcoverReconciliationScan) -> some View {
        let all = scan.rows.flatMap(\.changes)
        let matched = scan.rows.filter { $0.candidate.remoteId != nil }.count
        let tiles: [(String, Int, String)] = [
            ("Matched", matched, "link"),
            ("Need a match", scan.rows.count - matched, "questionmark.circle"),
            ("Only on Hardcover", scan.remoteOnly, "books.vertical"),
            ("Ready", all.filter { $0.blockReason == nil && !$0.needsReview }.count, "checkmark.circle"),
            ("Need review", all.filter(\.needsReview).count, "hand.raised"),
            ("Held back", all.filter { $0.blockReason != nil }.count, "lock"),
        ]
        return LazyVGrid(columns: [GridItem(.adaptive(minimum: 100), spacing: 10)], spacing: 10) {
            ForEach(tiles, id: \.0) { tile in
                VStack(alignment: .leading, spacing: 4) {
                    Image(systemName: tile.2).font(.hearthUI(13, weight: .medium)).foregroundStyle(hearth.ember)
                    Text(tile.1.formatted()).font(.hearthDisplay(24)).foregroundStyle(hearth.text)
                    Text(tile.0).font(.hearthUI(11)).foregroundStyle(hearth.textTertiary).lineLimit(1)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(12)
                .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous))
                .accessibilityElement(children: .combine)
            }
        }
        .padding(.horizontal, 24)
    }

    private func rooms(_ scan: HardcoverReconciliationScan) -> some View {
        VStack(spacing: 10) {
            NavigationLink { HardcoverReconciliationMatchScreen() } label: {
                secondaryLabel("Review matches", glyph: "link.badge.plus",
                    detail: coordinator.confidentPending > 0 ? "\(coordinator.confidentPending) confident links to approve" : nil)
            }
            Button { insightsShown = true } label: {
                secondaryLabel("Reading history & discovery", glyph: "sparkles.rectangle.stack",
                    detail: "\(scan.remote.count.formatted()) Hardcover books")
            }
        }
        .buttonStyle(PressableStyle())
        .padding(.horizontal, 24)
    }

    private func changes(_ scan: HardcoverReconciliationScan) -> some View {
        let rows = scan.rows.compactMap { row -> VisibleRow? in
            let visible = row.changes.filter(matchesFilter)
            return visible.isEmpty ? nil : VisibleRow(row: row, changes: visible)
        }
        let decided = coordinator.decidedChanges
        return VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .firstTextBaseline) {
                Overline("Differences")
                Spacer()
                if !decided.isEmpty, coordinator.phase == .idle {
                    Button("Apply \(decided.count)") { pending = PendingApply(targets: decided) }
                        .font(.hearthUI(13, weight: .semibold))
                        .foregroundStyle(hearth.ember)
                }
            }
            .padding(.horizontal, 24)

            Picker("Show", selection: $filter) {
                ForEach(Filter.allCases) { Text($0.rawValue).tag($0) }
            }
            .pickerStyle(.segmented)
            .padding(.horizontal, 24)
            .onChange(of: filter) { limit = Self.page }

            if rows.isEmpty {
                Text(filter == .ready ? "No differences are ready. Check Review for changes that need a choice." : "Nothing here.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .padding(.horizontal, 24)
            } else {
                ForEach(rows.prefix(limit)) { visible in
                    HardcoverReconciliationRowCard(row: visible.row, changes: visible.changes,
                                                   disabled: coordinator.phase != .idle) { change, direction in
                        pending = PendingApply(targets: [(change.id, direction)])
                    }
                    .padding(.horizontal, 24)
                }
                if rows.count > limit {
                    Button("Show \(min(Self.page, rows.count - limit)) more of \(rows.count - limit)") { limit += Self.page }
                        .font(.hearthUI(13, weight: .medium))
                        .foregroundStyle(hearth.ember)
                        .frame(maxWidth: .infinity)
                }
            }
        }
    }

    private func matchesFilter(_ change: HardcoverReconciliationChange) -> Bool {
        switch filter {
        case .ready: change.blockReason == nil && !change.needsReview
        case .review: change.needsReview
        case .blocked: change.blockReason != nil
        }
    }

    private var settingsDoorways: some View {
        VStack(spacing: 10) {
            NavigationLink { HardcoverReconciliationSettingsScreen() } label: {
                secondaryLabel("Sync rules", glyph: "slider.horizontal.3",
                    detail: coordinator.state.settings.automatic ? "Automatic fill is on" : "Preview only")
            }
            NavigationLink { HardcoverReconciliationHistoryScreen() } label: {
                secondaryLabel("Sync history", glyph: "clock.arrow.circlepath", detail: historyDetail)
            }
        }
        .buttonStyle(PressableStyle())
        .padding(.horizontal, 24)
    }

    private var historyDetail: String? {
        let failed = coordinator.state.history.filter { $0.outcome == .failed }.count
        if failed > 0 { return failed == 1 ? "1 change failed" : "\(failed) changes failed" }
        return coordinator.state.history.isEmpty ? nil : "\(coordinator.state.history.count) recorded"
    }

    private var confirmTitle: String {
        let count = pending?.targets.count ?? 0
        return count == 1 ? "Apply this change?" : "Apply \(count) changes?"
    }

    private func confirmMessage(_ pending: PendingApply) -> String {
        let toEnve = pending.targets.filter { $0.direction == .toEnve }.count
        let toHardcover = pending.targets.count - toEnve
        var parts: [String] = []
        if toEnve > 0 { parts.append("\(toEnve) into Enve") }
        if toHardcover > 0 { parts.append("\(toHardcover) to your Hardcover account") }
        return parts.joined(separator: " and ").capitalizedFirst
            + ". Each value is re-read first; anything that changed since the scan is skipped."
    }

    private func warning(_ message: String) -> some View {
        Label(message, systemImage: "exclamationmark.triangle")
            .font(.hearthCaption)
            .foregroundStyle(hearth.statusWarn)
            .padding(.horizontal, 24)
    }

    private func primaryLabel(_ title: String, glyph: String) -> some View {
        Label(title, systemImage: glyph)
            .font(.hearthUI(15, weight: .semibold))
            .foregroundStyle(hearth.onEmber)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 13)
            .background(hearth.ember, in: Capsule())
    }

    private func secondaryLabel(_ title: String, glyph: String, detail: String?) -> some View {
        HStack(spacing: 14) {
            Image(systemName: glyph)
                .font(.hearthUI(16, weight: .medium))
                .foregroundStyle(hearth.ember)
                .frame(width: 26)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.hearthUI(15, weight: .medium)).foregroundStyle(hearth.text)
                if let detail { Text(detail).font(.hearthCaption).foregroundStyle(hearth.textTertiary) }
            }
            Spacer()
            Image(systemName: "chevron.right")
                .font(.hearthUI(11, weight: .semibold))
                .foregroundStyle(hearth.textTertiary)
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 13)
        .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous))
        .contentShape(Rectangle())
    }
}

private extension String {
    var capitalizedFirst: String { prefix(1).uppercased() + dropFirst() }
}
#endif
