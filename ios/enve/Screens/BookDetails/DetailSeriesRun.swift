#if os(iOS)
import SwiftUI

struct DetailSeriesRun: View {
    let current: Book
    let siblings: [Book]

    @Environment(\.hearth) private var hearth
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var expanded = false

    private enum Slot: Identifiable {
        case book(Book)
        case gap(Int)

        var id: String {
            switch self {
            case .book(let book): book.stableId
            case .gap(let number): "gap-\(number)"
            }
        }
    }

    private static let spineWidth: CGFloat = 24
    private static let spineHeight: CGFloat = 104
    private static let maximumGapRun = 12

    private var ordered: [Book] {
        DetailSeriesOrder.sorted(siblings + [current])
    }

    private var slots: [Slot] {
        var result: [Slot] = []
        var previous: Int?
        for book in ordered {
            if let number = Self.wholeNumber(book) {
                if let previous, number - previous > 1, number - previous <= Self.maximumGapRun {
                    result += (previous + 1..<number).map { .gap($0) }
                }
                previous = number
            }
            result.append(.book(book))
        }
        return result
    }

    private var missingNumbers: [Int] {
        slots.compactMap { slot -> Int? in
            guard case .gap(let number) = slot else { return nil }
            return number
        }
    }

    private var nextUnread: Book? {
        let books = ordered
        let start = books.firstIndex { $0.stableId == current.stableId } ?? 0
        return books[start...].first { $0.stableId != current.stableId && !$0.isFinished }
            ?? books.first { $0.stableId != current.stableId && !$0.isFinished }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            ShelfHeader(title: "In this series", actionTitle: expanded ? "Show spines" : "Show covers") {
                toggle()
            }
            if expanded {
                covers
                    .transition(.opacity)
            } else {
                spines
                    .transition(.opacity)
            }
        }
    }

    private func toggle() {
        PlatformHaptics.selection()
        withAnimation(reduceMotion ? .easeOut(duration: 0.15) : .snappy(duration: 0.3)) {
            expanded.toggle()
        }
    }

    private var spines: some View {
        Button(action: toggle) {
            ScrollView(.horizontal) {
                HStack(alignment: .bottom, spacing: 3) {
                    ForEach(slots) { slot in
                        switch slot {
                        case .book(let book): spine(book)
                        case .gap(let number): gap(number)
                        }
                    }
                }
                .padding(.horizontal, 24)
                .padding(.bottom, 10)
                .background(alignment: .bottom) {
                    ShelfLedge()
                        .padding(.horizontal, 14)
                }
            }
            .scrollIndicators(.hidden)
        }
        .buttonStyle(PressableStyle())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(runSummary)
        .accessibilityHint("Shows the series covers")
    }

    private func spine(_ book: Book) -> some View {
        let palette = DesignedCoverPalette(seed: book.stableId)
        let isCurrent = book.stableId == current.stableId
        let isNext = book.stableId == nextUnread?.stableId
        return VStack(spacing: 4) {
            Text(book.seriesInfo?.sequence ?? "")
                .font(.hearthUI(10, weight: .bold))
                .monospacedDigit()
                .lineLimit(1)
                .minimumScaleFactor(0.6)
            Text(book.title)
                .font(.hearthDisplay(10, weight: .semibold))
                .lineLimit(1)
                .frame(width: Self.spineHeight - 34, height: 14)
                .rotationEffect(.degrees(90))
                .frame(width: Self.spineWidth, height: Self.spineHeight - 34)
            Circle()
                .fill(isNext ? hearth.ember : .clear)
                .frame(width: 5, height: 5)
        }
        .foregroundStyle(palette.ink)
        .padding(.vertical, 6)
        .frame(width: Self.spineWidth, height: Self.spineHeight)
        .background {
            RoundedRectangle(cornerRadius: 3, style: .continuous)
                .fill(LinearGradient(colors: [palette.deep, palette.base, palette.deep], startPoint: .leading, endPoint: .trailing))
        }
        .overlay {
            RoundedRectangle(cornerRadius: 3, style: .continuous)
                .strokeBorder(isCurrent ? hearth.ember : hearth.outline.opacity(0.5), lineWidth: isCurrent ? 2 : 0.75)
        }
        .opacity(book.isFinished && !isCurrent ? 0.55 : 1)
    }

    private func gap(_ number: Int) -> some View {
        VStack {
            Text("\(number)")
                .font(.hearthUI(10, weight: .semibold))
                .monospacedDigit()
                .foregroundStyle(hearth.textTertiary)
                .lineLimit(1)
                .minimumScaleFactor(0.6)
            Spacer(minLength: 0)
        }
        .padding(.vertical, 6)
        .frame(width: Self.spineWidth, height: Self.spineHeight)
        .overlay {
            RoundedRectangle(cornerRadius: 3, style: .continuous)
                .strokeBorder(hearth.hairline, style: StrokeStyle(lineWidth: 1, dash: [3, 3]))
        }
    }

    private var covers: some View {
        ScrollViewReader { proxy in
            ScrollView(.horizontal) {
                LazyHStack(alignment: .bottom, spacing: 16) {
                    ForEach(ordered, id: \.stableId) { book in
                        cover(book)
                            .id(book.stableId)
                    }
                }
                .padding(.horizontal, 24)
            }
            .scrollIndicators(.hidden)
            .onAppear {
                if let next = nextUnread {
                    proxy.scrollTo(next.stableId, anchor: .center)
                }
            }
        }
    }

    @ViewBuilder
    private func cover(_ book: Book) -> some View {
        if book.stableId == current.stableId {
            ShelfCoverCell(book: book, width: 104)
                .overlay(alignment: .bottom) { marker("This book") }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("\(book.title), this book")
        } else {
            NavigationLink {
                BookDetailScreen(book: book)
            } label: {
                ShelfCoverCell(book: book, width: 104)
                    .overlay(alignment: .bottom) {
                        if book.stableId == nextUnread?.stableId { marker("Next") }
                    }
            }
            .buttonStyle(CoverLiftStyle())
            .accessibilityLabel(book.stableId == nextUnread?.stableId ? "\(book.title), next unread" : book.title)
        }
    }

    private func marker(_ text: String) -> some View {
        Text(text)
            .font(.hearthUI(10, weight: .bold))
            .foregroundStyle(hearth.readableOnEmber)
            .padding(.horizontal, 8)
            .padding(.vertical, 3)
            .background(Capsule().fill(hearth.ember))
            .padding(.bottom, 8)
    }

    private var runSummary: String {
        var parts = ["Series run, \(ordered.count) books"]
        let missing = missingNumbers
        if !missing.isEmpty {
            parts.append("missing " + missing.map(String.init).joined(separator: ", "))
        }
        if let nextUnread {
            parts.append("next unread \(nextUnread.title)")
        }
        return parts.joined(separator: ", ")
    }

    private static func wholeNumber(_ book: Book) -> Int? {
        guard let raw = book.seriesInfo?.sequence?.trimmingCharacters(in: .whitespaces),
              let value = Double(raw), value == value.rounded(), value >= 0, value < 100_000
        else { return nil }
        return Int(value)
    }
}
#endif
