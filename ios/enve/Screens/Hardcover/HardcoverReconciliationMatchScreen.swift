#if os(iOS)
import SwiftUI

struct HardcoverReconciliationMatchScreen: View {
    @Environment(\.hearth) private var hearth
    @Environment(\.mantelInset) private var mantelInset

    @State private var coordinator = HardcoverReconciliationCoordinator.shared
    @State private var section = Section.unmatched
    @State private var limit = Self.page
    @State private var approveShown = false

    private static let page = 40

    enum Section: String, CaseIterable, Identifiable {
        case unmatched = "Unmatched", suggested = "Suggested", linked = "Linked", rejected = "Rejected"
        var id: String { rawValue }
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 18) {
                HardcoverScreenHeader(overline: "Compare libraries", title: "Matches",
                    line: "Links are saved for every Hardcover feature in Enve.")
                if coordinator.confidentPending > 0 {
                    Button { approveShown = true } label: {
                        Label("Approve \(coordinator.confidentPending) confident links", systemImage: "checkmark.seal")
                            .font(.hearthUI(15, weight: .semibold))
                            .foregroundStyle(hearth.onEmber)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 13)
                            .background(hearth.ember, in: Capsule())
                    }
                    .buttonStyle(PressableStyle())
                    .disabled(coordinator.phase != .idle)
                    .padding(.horizontal, 24)
                }
                Picker("Show", selection: $section) {
                    ForEach(Section.allCases) { Text($0.rawValue).tag($0) }
                }
                .pickerStyle(.segmented)
                .padding(.horizontal, 24)
                .onChange(of: section) { limit = Self.page }

                if section == .rejected { rejected } else { rows }
            }
            .padding(.top, 8)
            .padding(.bottom, mantelInset + 16)
        }
        .scrollIndicators(.hidden)
        .background(HearthBackground())
        .toolbar(.hidden, for: .navigationBar)
        .hearthInteractiveBack()
        .confirmationDialog("Approve \(coordinator.confidentPending) links?", isPresented: $approveShown, titleVisibility: .visible) {
            Button("Approve") { coordinator.approveConfident() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Each confident match is saved as a link. Nothing is written to Hardcover.")
        }
    }

    private func filtered(_ links: [String: Int]) -> [HardcoverReconciliationRow] {
        guard let scan = coordinator.scan else { return [] }
        return scan.rows.filter { row in
            let saved = links[row.id]
            switch section {
            case .unmatched: return row.candidate.remoteId == nil
            case .suggested: return row.candidate.remoteId != nil && saved != row.candidate.remoteId
            case .linked: return row.candidate.remoteId != nil && saved == row.candidate.remoteId
            case .rejected: return false
            }
        }
    }

    @ViewBuilder
    private var rows: some View {
        let links = coordinator.savedLinks()
        let rows = filtered(links)
        if coordinator.scan == nil {
            HardcoverEmpty(glyph: "magnifyingglass", title: "Scan first", line: "Matches appear after a scan.")
        } else if rows.isEmpty {
            HardcoverEmpty(glyph: "checkmark.circle", title: "Nothing here")
        } else {
            ForEach(rows.prefix(limit)) { row in
                matchCard(row, saved: links[row.id]).padding(.horizontal, 24)
            }
            if rows.count > limit {
                Button("Show more (\(rows.count - limit) left)") { limit += Self.page }
                    .font(.hearthUI(13, weight: .medium))
                    .foregroundStyle(hearth.ember)
                    .frame(maxWidth: .infinity)
            }
        }
    }

    private func matchCard(_ row: HardcoverReconciliationRow, saved: Int?) -> some View {
        HardcoverCard {
            Text(row.book.title)
                .font(.hearthDisplay(16, weight: .semibold))
                .foregroundStyle(hearth.text)
            Label(row.candidate.reason, systemImage: row.candidate.confident ? "checkmark.seal" : "questionmark.circle")
                .font(.hearthUI(11))
                .foregroundStyle(row.candidate.confident ? hearth.statusOK : hearth.statusWarn)
            if let remoteId = row.candidate.remoteId {
                option(remoteId, key: row.id, linked: saved == remoteId)
            }
            ForEach(row.candidate.alternatives.filter { $0 != row.candidate.remoteId }.prefix(5), id: \.self) { id in
                option(id, key: row.id, linked: false)
            }
            Button("Never link this book", systemImage: "nosign", role: .destructive) {
                coordinator.reject(row.id, remoteId: nil)
            }
            .font(.hearthUI(12, weight: .medium))
            .disabled(coordinator.phase != .idle)
        }
    }

    private func option(_ remoteId: Int, key: String, linked: Bool) -> some View {
        let remote = coordinator.remoteBook(remoteId)
        return HStack(spacing: 10) {
            HardcoverCoverThumb(urlString: remote?.cover, width: 30)
            VStack(alignment: .leading, spacing: 2) {
                Text(remote?.title ?? "Hardcover book \(remoteId)")
                    .font(.hearthUI(13, weight: .medium))
                    .foregroundStyle(hearth.text)
                    .lineLimit(1)
                if let author = remote?.author {
                    Text(author).font(.hearthUI(11)).foregroundStyle(hearth.textTertiary).lineLimit(1)
                }
            }
            Spacer()
            if linked {
                Button("Unlink") { coordinator.reject(key, remoteId: remoteId) }
                    .font(.hearthUI(12, weight: .medium))
                    .foregroundStyle(hearth.textSecondary)
            } else {
                Button("Not this") { coordinator.reject(key, remoteId: remoteId) }
                    .font(.hearthUI(12, weight: .medium))
                    .foregroundStyle(hearth.textSecondary)
                Button("Link") { coordinator.link(key, to: remoteId) }
                    .font(.hearthUI(12, weight: .semibold))
                    .foregroundStyle(hearth.ember)
            }
        }
        .buttonStyle(.borderless)
        .disabled(coordinator.phase != .idle)
    }

    @ViewBuilder
    private var rejected: some View {
        let rejections = coordinator.state.rejected.sorted()
        if rejections.isEmpty {
            HardcoverEmpty(glyph: "arrow.uturn.backward.circle", title: "No rejected matches")
        } else {
            ForEach(rejections.prefix(limit), id: \.self) { rejection in
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(title(for: rejection))
                            .font(.hearthUI(14, weight: .medium))
                            .foregroundStyle(hearth.text)
                            .lineLimit(1)
                        Text(rejection.hasSuffix(":*") ? "Never linked" : "Rejected one match")
                            .font(.hearthUI(11))
                            .foregroundStyle(hearth.textTertiary)
                    }
                    Spacer()
                    Button("Undo") { coordinator.restore(rejection) }
                        .font(.hearthUI(12, weight: .semibold))
                        .foregroundStyle(hearth.ember)
                        .disabled(coordinator.phase != .idle)
                }
                .padding(.horizontal, 24)
            }
            if rejections.count > limit {
                Button("Show more (\(rejections.count - limit) left)") { limit += Self.page }
                    .font(.hearthUI(13, weight: .medium))
                    .foregroundStyle(hearth.ember)
                    .frame(maxWidth: .infinity)
            }
        }
    }

    private func title(for rejection: String) -> String {
        guard let colon = rejection.lastIndex(of: ":") else { return rejection }
        let key = String(rejection[..<colon])
        let book = coordinator.scan?.rows.first { $0.id == key }?.book.title ?? "Book no longer in Enve"
        guard let remoteId = Int(rejection[rejection.index(after: colon)...]) else { return book }
        return "\(book) ≠ \(coordinator.remoteBook(remoteId)?.title ?? "Hardcover book \(remoteId)")"
    }
}
#endif
