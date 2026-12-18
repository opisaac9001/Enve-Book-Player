#if os(iOS)
import SwiftUI

struct HardcoverReconciliationRowCard: View {
    let row: HardcoverReconciliationRow
    let changes: [HardcoverReconciliationChange]
    let disabled: Bool
    let onApply: (HardcoverReconciliationChange, HardcoverReconciliationDirection) -> Void

    @Environment(\.hearth) private var hearth
    @State private var coordinator = HardcoverReconciliationCoordinator.shared

    var body: some View {
        HardcoverCard {
            HStack(alignment: .top, spacing: 12) {
                HardcoverCoverThumb(urlString: row.remote?.cover, width: 38)
                VStack(alignment: .leading, spacing: 3) {
                    Text(row.book.title)
                        .font(.hearthDisplay(16, weight: .semibold))
                        .foregroundStyle(hearth.text)
                        .lineLimit(2)
                    Text(subtitle)
                        .font(.hearthUI(11))
                        .foregroundStyle(hearth.textTertiary)
                        .lineLimit(1)
                }
            }
            ForEach(changes) { change in
                Rectangle().fill(hearth.hairline).frame(height: 1)
                changeView(change)
            }
        }
    }

    private var subtitle: String {
        var parts = [row.book.mediaType == .ebook ? "Ebook" : "Audiobook"]
        if row.siblings > 0 { parts.append(row.siblings == 1 ? "1 other format" : "\(row.siblings) other formats") }
        if !row.candidate.confident { parts.append(row.candidate.reason) }
        return parts.joined(separator: " · ")
    }

    private func changeView(_ change: HardcoverReconciliationChange) -> some View {
        let selected = coordinator.direction(for: change)
        return VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .firstTextBaseline) {
                Text(change.field.title)
                    .font(.hearthUI(13, weight: .semibold))
                    .foregroundStyle(hearth.text)
                Spacer()
                if !change.directions.isEmpty { directionMenu(change, selected: selected) }
            }
            HStack(spacing: 16) {
                value("Enve", change.field.format(change.change.local))
                value("Hardcover", change.field.format(change.change.remote))
            }
            ForEach(change.warnings, id: \.self) { note($0, glyph: "exclamationmark.triangle", tint: hearth.statusWarn) }
            ForEach(change.notes, id: \.self) { note($0, glyph: "info.circle", tint: hearth.textTertiary) }
            if let reason = change.blockReason {
                note(reason, glyph: "lock", tint: hearth.textTertiary)
            } else if let selected, !disabled {
                Button { onApply(change, selected) } label: {
                    Label("Apply \(selected.title.lowercased())", systemImage: selected.glyph)
                        .font(.hearthUI(12, weight: .semibold))
                        .foregroundStyle(hearth.ember)
                }
                .buttonStyle(PressableStyle())
            }
        }
        .accessibilityElement(children: .contain)
    }

    private func directionMenu(_ change: HardcoverReconciliationChange, selected: HardcoverReconciliationDirection?) -> some View {
        Menu {
            ForEach(change.directions, id: \.self) { direction in
                Button {
                    coordinator.decide(direction, for: change)
                } label: {
                    Label(direction == change.suggested ? "\(direction.title) (suggested)" : direction.title,
                          systemImage: direction.glyph)
                }
            }
            Button("Skip", systemImage: "nosign") { coordinator.decide(nil, for: change) }
        } label: {
            HStack(spacing: 4) {
                Image(systemName: selected?.glyph ?? "questionmark")
                Text(selected?.title ?? "Choose")
            }
            .font(.hearthUI(12, weight: .medium))
            .foregroundStyle(selected == nil ? hearth.textSecondary : hearth.ember)
            .padding(.horizontal, 10)
            .padding(.vertical, 5)
            .background(Capsule().strokeBorder(hearth.hairline, lineWidth: 1))
        }
        .disabled(disabled)
        .accessibilityLabel("\(change.field.title) direction")
        .accessibilityValue(selected?.title ?? "Skipped")
    }

    private func value(_ label: String, _ text: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(label).font(.hearthUI(10, weight: .medium)).foregroundStyle(hearth.textTertiary)
            Text(text).font(.hearthUI(13)).foregroundStyle(hearth.textSecondary)
        }
        .accessibilityElement(children: .combine)
    }

    private func note(_ text: String, glyph: String, tint: Color) -> some View {
        Label(text, systemImage: glyph)
            .font(.hearthUI(11))
            .foregroundStyle(tint)
    }
}
#endif
