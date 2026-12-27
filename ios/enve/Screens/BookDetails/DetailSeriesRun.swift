#if os(iOS)
import SwiftUI

struct DetailSeriesRun: View {
    let current: Book
    let currentEditions: [Book]
    let groups: [TitleGroup]
    let catalogPhase: RelatedCatalogPhase
    let retryCatalog: () -> Void

    @Environment(\.hearth) private var hearth
    @Environment(EnveEngine.self) private var engine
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

    private struct Run {
        let books: [Book]
        let slots: [Slot]
        let missing: [Int]
        let next: Book?
        let unavailable: Set<String>
        let editions: [String: [Book]]

        func isAvailable(_ book: Book) -> Bool { !unavailable.contains(book.stableId) }
    }

    private static let spineWidth: CGFloat = 24
    private static let spineHeight: CGFloat = 104

    var body: some View {
        let run = makeRun()
        VStack(alignment: .leading, spacing: 14) {
            ShelfHeader(title: "In this series", actionTitle: expanded ? "Show spines" : "Show covers") {
                toggle()
            }
            if expanded {
                covers(run)
                    .transition(.opacity)
            } else {
                spines(run)
                    .transition(.opacity)
            }
            if let next = run.next {
                nextLink(next, editions: run.editions[next.uniqueId] ?? [])
                    .padding(.horizontal, 24)
            }
            if catalogPhase != .idle {
                RelatedCatalogStatusRow(phase: catalogPhase, retry: retryCatalog)
                    .padding(.horizontal, 24)
            }
        }
    }

    private func makeRun() -> Run {
        var editions = [current.uniqueId: currentEditions]
        let ranked = groups.map { group in
            let volume = SeriesShelfSection.volumeBook(of: group)
            let available = group.members.contains { engine.isShelfBookAvailable($0) }
            editions[volume.uniqueId] = group.members
            return (book: volume, available: available)
        }
        var seen: Set<String> = [current.stableId]
        let kept = (ranked.filter { $0.available } + ranked.filter { !$0.available })
            .filter { seen.insert($0.book.stableId).inserted }
        let books = SeriesVolume.sorted([current] + kept.map { $0.book })
        let unavailable = Set(kept.filter { !$0.available }.map { $0.book.stableId })
        let missing = catalogPhase == .idle ? SeriesVolume.missingNumbers(in: books) : []
        return Run(
            books: books,
            slots: Self.slots(for: books, missing: missing),
            missing: missing,
            next: nextUnread(in: books, unavailable: unavailable),
            unavailable: unavailable,
            editions: editions
        )
    }

    private func nextUnread(in books: [Book], unavailable: Set<String>) -> Book? {
        let currentVolume = SeriesVolume.of(current)
        let finishedVolumes = Set(books.filter(\.isFinished).compactMap(SeriesVolume.of))
        func isCandidate(_ book: Book) -> Bool {
            guard book.stableId != current.stableId, !book.isFinished, !unavailable.contains(book.stableId) else { return false }
            guard let volume = SeriesVolume.of(book) else { return true }
            return volume != currentVolume && !finishedVolumes.contains(volume)
        }
        let start = books.firstIndex { $0.stableId == current.stableId } ?? 0
        return books[start...].first(where: isCandidate)
    }

    private static func slots(for books: [Book], missing: [Int]) -> [Slot] {
        var pending = missing[...]
        var result: [Slot] = []
        for book in books {
            if let volume = SeriesVolume.of(book) {
                while let number = pending.first, Double(number) < volume {
                    result.append(.gap(number))
                    pending.removeFirst()
                }
            }
            result.append(.book(book))
        }
        return result
    }

    private func toggle() {
        PlatformHaptics.selection()
        withAnimation(reduceMotion ? .easeOut(duration: 0.15) : .snappy(duration: 0.3)) {
            expanded.toggle()
        }
    }

    private func spines(_ run: Run) -> some View {
        Button(action: toggle) {
            ScrollView(.horizontal) {
                HStack(alignment: .bottom, spacing: 3) {
                    ForEach(run.slots) { slot in
                        switch slot {
                        case .book(let book): spine(book, in: run)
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
        .accessibilityLabel(runSummary(run))
        .accessibilityHint("Shows the series covers")
    }

    private func spine(_ book: Book, in run: Run) -> some View {
        let palette = DesignedCoverPalette(seed: book.stableId)
        let isCurrent = book.stableId == current.stableId
        let isNext = book.stableId == run.next?.stableId
        let available = run.isAvailable(book)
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
        .overlay {
            if !isCurrent && !available {
                Image(systemName: "icloud.slash")
                    .font(.hearthUI(10, weight: .semibold))
                    .foregroundStyle(palette.ink)
                    .padding(3)
                    .background(Circle().fill(palette.deep))
            }
        }
        .opacity((book.isFinished || !available) && !isCurrent ? 0.55 : 1)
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

    private func covers(_ run: Run) -> some View {
        let ratio = run.books.map(\.hearthCoverRatio).max()
        return ScrollViewReader { proxy in
            ScrollView(.horizontal) {
                LazyHStack(alignment: .bottom, spacing: 16) {
                    ForEach(run.books, id: \.stableId) { book in
                        cover(book, in: run, ratio: ratio)
                            .id(book.stableId)
                    }
                }
                .padding(.horizontal, 24)
            }
            .scrollIndicators(.hidden)
            .onAppear {
                if let next = run.next {
                    proxy.scrollTo(next.stableId, anchor: .center)
                }
            }
        }
    }

    @ViewBuilder
    private func cover(_ book: Book, in run: Run, ratio: CGFloat?) -> some View {
        let members = run.editions[book.uniqueId] ?? [book]
        let formats = Set(members.map(TitleFormat.init)).sorted()
        let tile = VStack(spacing: 7) {
            ShelfCoverCell(book: book, width: 104, cellRatio: ratio)
                .overlay(alignment: .bottom) {
                    if book.stableId == current.stableId {
                        marker("This book")
                    } else if book.stableId == run.next?.stableId {
                        marker("Next")
                    } else if !run.isAvailable(book) {
                        marker("Unavailable", muted: true)
                    }
                }
            TitleFormatBadges(formats: formats)
        }
        if book.stableId == current.stableId {
            tile
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("\(book.title), this book")
                .accessibilityValue(formats.map(\.label).joined(separator: ", "))
        } else {
            NavigationLink {
                BookDetailScreen(book: book, titleEditions: members)
            } label: {
                tile
            }
            .buttonStyle(CoverLiftStyle())
            .accessibilityLabel(coverLabel(book, in: run))
            .accessibilityValue(formats.map(\.label).joined(separator: ", "))
        }
    }

    private func nextLink(_ book: Book, editions: [Book]) -> some View {
        NavigationLink {
            BookDetailScreen(book: book, titleEditions: editions)
        } label: {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 3) {
                    Overline("Up next", color: hearth.textTertiary)
                    Text(volumeTitle(book))
                        .font(.hearthDisplay(15, weight: .semibold))
                        .foregroundStyle(hearth.text)
                        .lineLimit(2)
                }
                Spacer(minLength: 8)
                HStack(spacing: 4) {
                    Text("Details")
                        .font(.hearthUI(13, weight: .semibold))
                    Image(systemName: "chevron.right")
                        .font(.hearthUI(10, weight: .semibold))
                }
                .foregroundStyle(hearth.ember)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .frame(minHeight: 48)
            .background {
                RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous)
                    .fill(hearth.bgElevated)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Up next, \(volumeTitle(book))")
        .accessibilityHint("Opens book details")
        .accessibilityAddTraits(.isLink)
    }

    private func volumeTitle(_ book: Book) -> String {
        let title = LibraryDisplayFormatter.displayTitle(book.title)
        guard let sequence = book.seriesInfo?.sequence?.trimmingCharacters(in: .whitespacesAndNewlines), !sequence.isEmpty else {
            return title
        }
        return "Book \(sequence) · \(title)"
    }

    private func marker(_ text: String, muted: Bool = false) -> some View {
        Text(text)
            .font(.hearthUI(10, weight: .bold))
            .foregroundStyle(muted ? hearth.text : hearth.readableOnEmber)
            .padding(.horizontal, 8)
            .padding(.vertical, 3)
            .background(Capsule().fill(muted ? hearth.bgElevated : hearth.ember))
            .padding(.bottom, 8)
    }

    private func coverLabel(_ book: Book, in run: Run) -> String {
        if book.stableId == run.next?.stableId { return "\(book.title), next unread" }
        return run.isAvailable(book) ? book.title : "\(book.title), unavailable"
    }

    private func runSummary(_ run: Run) -> String {
        var parts = ["Series run, \(run.books.count) books"]
        if !run.missing.isEmpty {
            parts.append("missing " + run.missing.map(String.init).joined(separator: ", "))
        }
        let unavailable = run.books.filter { !run.isAvailable($0) }
        if !unavailable.isEmpty {
            parts.append("unavailable " + unavailable.map(\.title).joined(separator: ", "))
        }
        if let next = run.next {
            parts.append("next unread \(next.title)")
        }
        return parts.joined(separator: ", ")
    }
}
#endif
