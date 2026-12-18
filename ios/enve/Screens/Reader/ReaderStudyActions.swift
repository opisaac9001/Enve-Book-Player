#if os(iOS)
import SwiftUI

enum ReaderStudySheet: Identifiable {
    case collections(ReaderStudyItem)
    case quote(ReaderStudyItem)
    case link(ReaderStudyItem)
    case review(title: String, items: [ReaderStudyItem])

    var id: String {
        switch self {
        case .collections(let item): "collections-\(item.id)"
        case .quote(let item): "quote-\(item.id)"
        case .link(let item): "link-\(item.id)"
        case .review(let title, _): "review-\(title)"
        }
    }
}

/// Snapshot of study state for one list, refreshed explicitly so views do not decode defaults on every render.
struct ReaderStudyState {
    var collections: [ReaderStudyCollection] = []
    var cards: [String: ReaderStudyCard] = [:]

    init() {}

    @MainActor
    init(store: ReaderStudyStore) {
        collections = store.collections
        cards = store.cards
    }

    func dueCount(_ items: [ReaderStudyItem], at date: Date = Date()) -> Int {
        ReaderStudyReview.queue(passageIDs: items.map(\.id), cards: cards, at: date).count
    }
}

struct ReaderStudyBar: View {
    let state: ReaderStudyState
    @Binding var collection: UUID?
    let dueCount: Int
    let onReview: () -> Void

    @Environment(\.hearth) private var hearth

    var body: some View {
        HStack(spacing: 8) {
            if !state.collections.isEmpty {
                Menu {
                    Picker("Collection", selection: $collection) {
                        Text("All highlights").tag(UUID?.none)
                        ForEach(state.collections) { item in
                            Text(item.name).tag(UUID?.some(item.id))
                        }
                    }
                } label: {
                    Label(selectedName ?? "Collections", systemImage: "square.stack")
                        .font(.hearthUI(14, weight: .medium))
                        .foregroundStyle(collection == nil ? hearth.textSecondary : hearth.ember)
                        .lineLimit(1)
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                }
                .accessibilityLabel("Filter by collection")
                .accessibilityValue(selectedName ?? "All highlights")
            }
            Spacer(minLength: 8)
            Button(action: onReview) {
                Label(dueCount > 0 ? "Review \(dueCount)" : "Review", systemImage: "rectangle.stack.badge.play")
                    .font(.hearthUI(14, weight: .medium))
                    .foregroundStyle(dueCount > 0 ? hearth.ember : hearth.textSecondary)
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle())
            .accessibilityLabel("Review highlights")
            .accessibilityValue(dueCount == 1 ? "1 due" : "\(dueCount) due")
        }
        .padding(.horizontal, 20)
    }

    private var selectedName: String? {
        collection.flatMap { id in state.collections.first { $0.id == id }?.name }
    }
}

struct ReaderStudyMenuItems: View {
    let item: ReaderStudyItem
    @Binding var sheet: ReaderStudySheet?

    var body: some View {
        Button { sheet = .collections(item) } label: { Label("Collections…", systemImage: "square.stack") }
        Button { sheet = .quote(item) } label: { Label("Share as quote card", systemImage: "quote.bubble") }
        Button { sheet = .link(item) } label: { Label("Link to another passage…", systemImage: "link") }
    }
}

extension View {
    func readerStudySheets(
        _ sheet: Binding<ReaderStudySheet?>,
        store: ReaderStudyStore,
        profileSession: ProfileSession,
        onOpen: @escaping (ReaderStudyItem) -> Void,
        onChange: @escaping () -> Void
    ) -> some View {
        self.sheet(item: sheet, onDismiss: onChange) { presentation in
            Group {
                switch presentation {
                case .collections(let item):
                    ReaderStudyCollectionsSheet(item: item, store: store, onChange: onChange)
                        .presentationDetents([.medium, .large])
                case .quote(let item):
                    ReaderStudyQuoteShareSheet(item: item)
                        .presentationDetents([.large])
                case .link(let item):
                    ReaderStudyLinkSheet(origin: item, profileSession: profileSession) { sheet.wrappedValue = nil }
                        .presentationDetents([.large])
                case .review(let title, let items):
                    ReaderStudyReviewSheet(title: title, items: items, store: store, onOpen: onOpen)
                        .presentationDetents([.large])
                }
            }
            .presentationDragIndicator(.visible)
            .hearthPresentationBackground()
            .enveEnvironment(session: profileSession)
        }
    }
}
#endif
