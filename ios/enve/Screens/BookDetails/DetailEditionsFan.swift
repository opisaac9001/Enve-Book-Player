#if os(iOS)
import SwiftUI

struct DetailEditionsFan: View {
    let workKey: String?
    let current: Book
    let linked: Book?

    @Environment(EnveEngine.self) private var engine
    @Environment(\.hearth) private var hearth
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Namespace private var coverSpace

    @State private var editions: [EditionView] = []
    @State private var selectedID: String?

    private static let spread: CGFloat = 44
    private static let coverHeight: CGFloat = 128

    private var others: [EditionView] {
        Array(editions.filter { !$0.sources.contains { $0.uniqueId == current.uniqueId } }.prefix(5))
    }

    private var selected: EditionView? {
        others.first { $0.id == selectedID } ?? others.first
    }

    var body: some View {
        Group {
            if let selected {
                VStack(alignment: .leading, spacing: 14) {
                    ShelfHeader(title: "Other editions")
                    if horizontalSizeClass == .regular {
                        HStack(alignment: .center, spacing: 28) {
                            fan(selected)
                            details(selected)
                        }
                    } else {
                        VStack(alignment: .leading, spacing: 16) {
                            fan(selected)
                                .frame(maxWidth: .infinity)
                            details(selected)
                        }
                    }
                }
                .environment(\.coverTransitionNamespace, coverSpace)
            }
        }
        .task(id: "\(workKey ?? "")-\(current.uniqueId)-\(linked?.stableId ?? "")") {
            var found: [EditionView] = []
            if let workKey {
                found = await engine.library.workView(workKey: workKey)?.editions ?? []
            }
            if let linked, !found.contains(where: { $0.sources.contains { $0.stableId == linked.stableId } }) {
                found.append(EditionView(editionKey: "linked|\(linked.stableId)", sources: [linked], representative: linked))
            }
            editions = found
        }
    }

    private func fan(_ selected: EditionView) -> some View {
        let fanned = others
        let middle = Double(fanned.count - 1) / 2
        return ZStack {
            ForEach(Array(fanned.enumerated()), id: \.element.id) { index, edition in
                let position = Double(index) - middle
                let isSelected = edition.id == selected.id
                Button {
                    selectedID = edition.id
                    PlatformHaptics.selection()
                } label: {
                    cover(edition.representative)
                        .coverTransitionSource(transitionID(edition), corner: 8)
                }
                .buttonStyle(CoverLiftStyle())
                .rotationEffect(.degrees(position * 6), anchor: .bottom)
                .offset(x: position * Self.spread, y: isSelected ? -12 : 0)
                .zIndex(isSelected ? Double(fanned.count) : Double(index))
                .accessibilityLabel("\(edition.label), \(edition.format.displayName)")
                .accessibilityAddTraits(isSelected ? .isSelected : [])
                .accessibilityHint("Shows this edition's details")
            }
        }
        .frame(width: CGFloat(fanned.count - 1) * Self.spread + Self.coverHeight, height: Self.coverHeight + 24)
        .animation(reduceMotion ? nil : .smooth(duration: 0.3), value: selected.id)
    }

    private func cover(_ book: Book) -> some View {
        CachedAsyncCoverImage(
            url: book.coverURL,
            fallbackColor: "Blue",
            headers: CachedAsyncCoverImage.authHeaders(for: book),
            book: book
        )
        .aspectRatio(contentMode: .fill)
        .frame(width: Self.coverHeight / book.hearthCoverRatio, height: Self.coverHeight)
        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .strokeBorder(hearth.hairline, lineWidth: 1)
        }
        .shadow(color: .black.opacity(hearth.isInk ? 0.4 : 0.16), radius: 8, y: 4)
    }

    private func details(_ edition: EditionView) -> some View {
        let book = edition.resumeSource
        let offline = book.source == .local || engine.downloads.isDownloaded(book)
        return VStack(alignment: .leading, spacing: 8) {
            Text(edition.label)
                .font(.hearthDisplay(19, weight: .semibold))
                .foregroundStyle(hearth.text)
                .lineLimit(2)

            VStack(alignment: .leading, spacing: 5) {
                fact(glyph: edition.format == .ebook ? "book" : "headphones", text: edition.format.displayName)
                if edition.format != .ebook, let narrator = book.narrator, !narrator.isEmpty {
                    fact(glyph: "person.wave.2", text: "Read by \(narrator)")
                }
                if let language = languageName(book.language) {
                    fact(glyph: "globe", text: language)
                }
                fact(glyph: "server.rack", text: sourceName(book))
                fact(
                    glyph: offline ? "arrow.down.circle.fill" : "icloud",
                    text: offline ? "Available offline" : "Streams from server",
                    tint: offline ? hearth.ember : nil
                )
            }

            NavigationLink {
                BookDetailScreen(book: book)
                    .coverTransitionDestination(transitionID(edition))
                    .environment(\.coverTransitionNamespace, coverSpace)
            } label: {
                Label("Switch to this edition", systemImage: "arrow.left.arrow.right")
                    .font(.hearthUI(14, weight: .semibold))
                    .foregroundStyle(hearth.ember)
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle())
            .accessibilityIdentifier("detail-switch-edition")
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .contain)
    }

    private func fact(glyph: String, text: String, tint: Color? = nil) -> some View {
        Label {
            Text(text)
                .foregroundStyle(hearth.textSecondary)
        } icon: {
            Image(systemName: glyph)
                .foregroundStyle(tint ?? hearth.textTertiary)
        }
        .font(.hearthUI(13))
    }

    private func transitionID(_ edition: EditionView) -> String {
        "edition-\(edition.id)"
    }

    private func languageName(_ code: String?) -> String? {
        guard let code, !code.isEmpty else { return nil }
        return Locale.current.localizedString(forLanguageCode: code) ?? code
    }

    private func sourceName(_ book: Book) -> String {
        if let backend = book.backendName, !backend.isEmpty { return backend }
        if book.source == .local { return "On this device" }
        return book.source.rawValue.capitalized
    }
}
#endif
