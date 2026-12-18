#if os(iOS)
import SwiftUI

struct ReaderAppearanceOverridesInspector: View {
    @ObservedObject var model: ClassicReaderModel

    @Environment(\.hearth) private var hearth
    @State private var showsAll = false

    private var store: ReaderAppearanceOverrideStore { model.appearanceOverrides }
    private var bookID: String { model.book.stableId }

    var body: some View {
        let hasOverride = store.hasOverride(forBook: bookID)
        let differences = hasOverride
            ? ReaderAppearanceDiff.differences(book: model.appearance, profile: store.profileDefault ?? ClassicReaderAppearance())
            : []
        VStack(alignment: .leading, spacing: 10) {
            Overline("This book and your default")
            Text(status(differences: differences, hasOverride: hasOverride))
                .font(.hearthUI(15, weight: .medium))
                .foregroundStyle(hearth.text)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("reader-overrides-status")

            if !differences.isEmpty {
                VStack(spacing: 0) {
                    ForEach(Array(differences.prefix(showsAll ? differences.count : 4).enumerated()), id: \.element.id) { index, difference in
                        if index > 0 {
                            Rectangle().fill(hearth.hairline).frame(height: 1).padding(.leading, 14)
                        }
                        row(difference)
                    }
                    if differences.count > 4 {
                        Button(showsAll ? "Show fewer" : "Show all \(differences.count) changes") {
                            PlatformHaptics.selection()
                            showsAll.toggle()
                        }
                        .font(.hearthUI(13, weight: .semibold))
                        .tint(hearth.ember)
                        .frame(maxWidth: .infinity, minHeight: 44)
                    }
                }
                .background {
                    RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous)
                        .fill(hearth.bgElevated)
                        .overlay {
                            RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous)
                                .strokeBorder(hearth.hairline, lineWidth: 1)
                        }
                }
            }

            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) { actions(hasOverride: hasOverride) }
                VStack(alignment: .leading, spacing: 4) { actions(hasOverride: hasOverride) }
            }
        }
        .onAppear {
            if !hasOverride { store.seedDefaultIfNeeded(model.appearance) }
        }
    }

    @ViewBuilder
    private func actions(hasOverride: Bool) -> some View {
        actionButton("Use for this book", identifier: "reader-overrides-use", enabled: !hasOverride) {
            store.useForBook(model.appearance, bookID: bookID)
        }
        actionButton("Make default", identifier: "reader-overrides-default", enabled: hasOverride) {
            store.makeDefault(model.appearance, bookID: bookID)
        }
        actionButton("Reset this book", identifier: "reader-overrides-reset", enabled: hasOverride) {
            model.appearance = store.resetBook(bookID, fallback: model.appearance)
        }
    }

    private func status(differences: [ReaderAppearanceDifference], hasOverride: Bool) -> String {
        guard hasOverride else {
            return "Changes save to your profile. To customize only this book, tap “Use for this book” before editing."
        }
        if differences.isEmpty {
            return "This book keeps its own look, currently the same as your default."
        }
        return "This book keeps its own look. \(differences.count) \(differences.count == 1 ? "setting differs" : "settings differ") from your default."
    }

    private func row(_ difference: ReaderAppearanceDifference) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(difference.label)
                .font(.hearthUI(14, weight: .medium))
                .foregroundStyle(hearth.text)
            Text("This book: \(difference.bookValue) · Default: \(difference.defaultValue)")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .accessibilityElement(children: .combine)
    }

    private func actionButton(_ title: String, identifier: String, enabled: Bool, action: @escaping () -> Void) -> some View {
        Button {
            PlatformHaptics.selection()
            action()
        } label: {
            Text(title)
                .font(.hearthUI(13, weight: .semibold))
                .foregroundStyle(enabled ? hearth.ember : hearth.textTertiary)
                .lineLimit(1)
                .padding(.horizontal, 12)
                .frame(minHeight: 44)
                .background(hearth.bgElevated, in: Capsule())
                .overlay { Capsule().strokeBorder(hearth.hairline, lineWidth: 1) }
        }
        .buttonStyle(PressableStyle())
        .disabled(!enabled)
        .accessibilityIdentifier(identifier)
    }
}
#endif
