import SwiftUI

struct LibraryDetailListScreen: View {
    enum Scope: Hashable {
        case author(String)
        case series(String)
        case narrator(String)
        case genre(String)
    }

    let scope: Scope

    @Environment(EnveEngine.self) private var engine
    @Environment(\.hearth) private var hearth
    @Environment(\.mantelInset) private var mantelInset
    @Environment(\.dismiss) private var dismiss

    @State private var options = FolderOptions()
    @State private var local: [Book] = []
    @State private var groups: [TitleGroup] = []
    @State private var groupingRevision = 0
    @State private var sections: [SeriesShelfSection] = []
    @State private var remote: [Book] = []
    @State private var remoteScope: Scope?
    @State private var catalogPhase = RelatedCatalogPhase.idle
    @State private var catalogAttempt = 0

    private struct CatalogRequest: Equatable {
        let scope: Scope
        let attempt: Int
    }

    private var facet: RemoteCatalogFacet {
        switch scope {
        case .author: .author
        case .series: .series
        case .narrator: .narrator
        case .genre: .genre
        }
    }
    @State private var loaded = false

    private var overline: String {
        switch scope {
        case .author: "Author"
        case .series: "Series"
        case .narrator: "Narrator"
        case .genre: "Genre or tag"
        }
    }

    private var title: String {
        switch scope {
        case let .author(name), let .series(name), let .narrator(name), let .genre(name): name
        }
    }

    var body: some View {
        GeometryReader { geo in
            ScrollView {
                VStack(alignment: .leading, spacing: 24) {
                    header
                    FolderControls(kind: facet, options: $options).padding(.horizontal, 20)

                    if !loaded && catalogPhase == .idle {
                        ProgressView("Loading books…")
                    } else if catalogPhase != .idle {
                        RelatedCatalogStatusRow(phase: catalogPhase) { catalogAttempt += 1 }
                            .padding(.horizontal, 24)
                    }

                    if loaded && groups.isEmpty {
                        if catalogPhase == .idle {
                            Text("Nothing shelved here yet.")
                                .font(.hearthBody)
                                .foregroundStyle(hearth.textSecondary)
                                .padding(.horizontal, 24)
                        }
                    } else if !sections.isEmpty {
                        authorShelves(width: geo.size.width)
                    } else {
                        grid(groups, width: geo.size.width, showsVolume: isSeriesScope)
                    }
                }
                .padding(.top, 8)
                .padding(.bottom, mantelInset + 16)
            }
            .scrollIndicators(.hidden)
        }
        .background(HearthBackground())
        .toolbar(.hidden, for: .navigationBar)
        .hearthInteractiveBack()
        .task(id: options) { await updateGroups() }
        .task(id: scope) {
            loaded = false
            await load()
            guard !Task.isCancelled else { return }
            loaded = true
            for await _ in engine.library.libraryChanges() {
                await load()
            }
        }
        .task(id: CatalogRequest(scope: scope, attempt: catalogAttempt)) {
            await loadRemote()
        }
    }

    private var header: some View {
        HStack(alignment: .top, spacing: 14) {
            GlyphButton(systemImage: "chevron.left", size: 40, glyphSize: 15, label: "Back") { dismiss() }
            VStack(alignment: .leading, spacing: 6) {
                Overline(overline)
                Text(title)
                    .font(.hearthDisplay(28))
                    .foregroundStyle(hearth.text)
                    .fixedSize(horizontal: false, vertical: true)
                HearthChip(title: "\(overline): \(title)", isSelected: true) { dismiss() }
                    .accessibilityLabel("Active filter, \(overline) \(title)")
                    .accessibilityHint("Clears the filter and goes back")
                if !groups.isEmpty {
                    Text(groups.count == 1 ? "One book" : "\(groups.count) books")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textTertiary)
                }
            }
            Spacer(minLength: 0)
            LibraryPlayAllButton(playableCount: playableBooks.count) {
                engine.playback.playAll(playableBooks, groupKey: "\(overline.lowercased()):\(title)")
            }
        }
        .padding(.horizontal, 20)
    }

    private var isSeriesScope: Bool {
        if case .series = scope { true } else { false }
    }

    private var playableBooks: [Book] {
        (sections.isEmpty ? groups : sections.flatMap(\.groups)).compactMap { group in
            if TitleFormat(group.representative) == .audiobook && engine.isShelfBookAvailable(group.representative) {
                return group.representative
            }
            return group.members.first { TitleFormat($0) == .audiobook && engine.isShelfBookAvailable($0) }
        }
    }

    private func authorShelves(width: CGFloat) -> some View {
        VStack(alignment: .leading, spacing: 28) {
            ForEach(sections) { section in
                VStack(alignment: .leading, spacing: 14) {
                    if let name = section.seriesName {
                        seriesHeader(name, count: section.groups.count)
                    } else if sections.count > 1 {
                        ShelfHeader(title: "Standalone titles")
                    }
                    grid(section.groups, width: width, showsVolume: section.seriesName != nil)
                }
            }
        }
    }

    private func seriesHeader(_ name: String, count: Int) -> some View {
        NavigationLink {
            LibraryDetailListScreen(scope: .series(name))
        } label: {
            HStack(spacing: 6) {
                Text(name)
                    .font(.hearthDisplay(19, weight: .semibold))
                    .foregroundStyle(hearth.text)
                    .multilineTextAlignment(.leading)
                    .fixedSize(horizontal: false, vertical: true)
                Image(systemName: "chevron.right")
                    .font(.hearthUI(11, weight: .semibold))
                    .foregroundStyle(hearth.textTertiary)
                    .accessibilityHidden(true)
                Spacer(minLength: 8)
                Text(count == 1 ? "One book" : "\(count) books")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textTertiary)
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle())
        .padding(.horizontal, 24)
        .accessibilityElement(children: .combine)
        .accessibilityHint("Shows the whole series")
        .accessibilityAddTraits(.isHeader)
    }

    private func grid(_ groups: [TitleGroup], width: CGFloat, showsVolume: Bool) -> some View {
        let cellWidth = (width - 48 - 28) / 3
        return LazyVGrid(
            columns: Array(repeating: GridItem(.flexible(), spacing: 14, alignment: .top), count: 3),
            spacing: 20
        ) {
            ForEach(groups) { group in
                NavigationLink {
                    BookDetailScreen(book: group.representative, titleEditions: group.members)
                } label: {
                    VStack(spacing: 7) {
                        ShelfCoverCell(book: group.representative, width: cellWidth)
                        if showsVolume {
                            SeriesBookCaption(book: SeriesShelfSection.volumeBook(of: group), showsTitle: true)
                        }
                        TitleFormatBadges(formats: group.formats)
                    }
                    .frame(width: cellWidth)
                }
                .buttonStyle(PressableStyle())
                .accessibilityLabel(accessibilityLabel(group, showsVolume: showsVolume))
            }
        }
        .padding(.horizontal, 24)
    }

    private func accessibilityLabel(_ group: TitleGroup, showsVolume: Bool) -> String {
        let formats = group.formats.map(\.label).joined(separator: ", ")
        let title = LibraryDisplayFormatter.displayTitle(group.representative.title)
        if showsVolume,
           let sequence = SeriesShelfSection.volumeBook(of: group).seriesInfo?.sequence?.trimmingCharacters(in: .whitespacesAndNewlines),
           !sequence.isEmpty {
            return "Book \(sequence), \(title), \(formats)"
        }
        return "\(title), \(formats)"
    }

    private func loadRemote() async {
        if remoteScope != scope {
            remote = []
            remoteScope = scope
        }
        catalogPhase = .loading
        let result = await engine.library.relatedCatalogResult(facet, named: title)
        guard !Task.isCancelled else { return }
        remote = result.incomplete
            ? LibraryEngine.mergingRelatedBooks(result.books, remote: remote)
            : result.books
        catalogPhase = result.incomplete ? .incomplete : .idle
        await updateGroups()
    }

    private func load() async {
        let books: [Book]
        switch scope {
        case let .author(name):
            books = await engine.library.detailBooks(author: name)
        case let .series(name):
            books = await engine.library.detailBooks(series: name)
        case let .narrator(name):
            books = await engine.library.detailBooks(narrator: name)
        case let .genre(name):
            books = await engine.library.detailBooks(genre: name)
        }
        guard !Task.isCancelled else { return }
        local = books
        await updateGroups()
    }

    private func updateGroups() async {
        groupingRevision += 1
        let revision = groupingRevision
        let source = remote.isEmpty ? local : LibraryEngine.mergingRelatedBooks(local, remote: remote)
        let dates = options.needsDates ? await engine.downloads.folderDownloadDates(source) : [:]
        guard !Task.isCancelled, revision == groupingRevision else { return }
        let ordered = engine.library.folderBooks(source, options: options, dates: dates)
        let titles = await engine.library.titleGroups(ordered)
        guard !Task.isCancelled, revision == groupingRevision else { return }
        if !options.rules.isEmpty {
            var ranks: [String: Int] = [:]
            for (index, book) in ordered.enumerated() { ranks[book.uniqueId] = index }
            groups = titles.sorted { lhs, rhs in
                func rank(_ group: TitleGroup) -> Int {
                    group.members.compactMap { ranks[$0.uniqueId] }.min() ?? .max
                }
                return rank(lhs) < rank(rhs)
            }
            sections = []
        } else {
            groups = isSeriesScope ? titles.sorted {
                SeriesVolume.precedes(SeriesShelfSection.volumeBook(of: $0), SeriesShelfSection.volumeBook(of: $1))
            } : titles
            sections = facet == .author ? SeriesShelfSection.sections(titles) : []
        }
    }
}

struct TitleFormatBadges: View {
    let formats: [TitleFormat]

    @Environment(\.hearth) private var hearth

    var body: some View {
        HStack(spacing: 4) {
            ForEach(formats, id: \.self) { format in
                Image(systemName: format.glyph)
                    .font(.hearthUI(10, weight: .semibold))
                    .foregroundStyle(hearth.textSecondary)
                    .frame(width: 22, height: 18)
                    .background(hearth.bgElevated, in: Capsule())
                    .overlay(Capsule().strokeBorder(hearth.hairline, lineWidth: 1))
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(formats.map(\.label).joined(separator: ", "))
    }
}

struct SeriesBookCaption: View {
    let book: Book
    let showsTitle: Bool

    @Environment(\.hearth) private var hearth

    var body: some View {
        VStack(spacing: 3) {
            if let sequence = book.seriesInfo?.sequence?.trimmingCharacters(in: .whitespacesAndNewlines),
                !sequence.isEmpty {
                Text("Book \(sequence)")
                    .font(.hearthUI(12, weight: .semibold))
                    .foregroundStyle(hearth.textSecondary)
            }
            if showsTitle {
                Text(LibraryDisplayFormatter.displayTitle(book.title))
                    .font(.hearthDisplay(13, weight: .semibold))
                    .foregroundStyle(hearth.text)
                    .lineLimit(2)
            }
        }
        .multilineTextAlignment(.center)
    }
}
