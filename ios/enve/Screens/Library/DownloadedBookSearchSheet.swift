#if os(iOS)
@preconcurrency import ReadiumShared
import SwiftUI

struct DownloadedBookSearchSheet: View {
    let session: ProfileSession
    let initialQuery: String
    let open: (Book, String?) -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var search = DownloadedBookSearch()
    @State private var text = ""
    @State private var query = ""
    @State private var expanded: Set<String> = []
    @State private var personal: [LibraryPersonalMatch] = []
    @State private var includesFullText = false
    @State private var hidesUnread = false
    @State private var restoredHit: UUID?

    struct Snapshot {
        let query: String
        let includesFullText: Bool
        let hidesUnread: Bool
        let expanded: Set<String>
        let results: DownloadedBookSearch.Results?
        let openedHit: UUID?
    }

    static let memory = DownloadedBookSearchMemory<Snapshot>()

    private struct FullTextRequest: Equatable {
        let query: String
        let enabled: Bool
    }

    var body: some View {
        NavigationStack {
            ScrollViewReader { proxy in
                List {
                    if !query.isEmpty {
                        ForEach(LibraryPersonalMatch.Kind.allCases, id: \.self) { kind in
                            let hits = personal.filter { $0.kind == kind }
                            if !hits.isEmpty {
                                Section(kind.title) {
                                    ForEach(hits) { personalRow($0) }
                                }
                                .listRowBackground(hearth.bgElevated)
                            }
                        }
                        Section {
                            Toggle("Search inside downloaded books", isOn: $includesFullText)
                            if includesFullText {
                                Toggle("Hide unread passages", isOn: $hidesUnread)
                                fullTextStatus
                            }
                        } footer: {
                            Text("Notes, highlights and bookmarks come from downloaded, in-progress and matching books. Full-text search opens each downloaded ebook on this device and shows the passages nearest your place. Hiding unread passages also hides passages whose position is unknown.")
                                .font(.hearthCaption)
                                .foregroundStyle(hearth.textSecondary)
                        }
                        .listRowBackground(hearth.bgElevated)
                        if personal.isEmpty && !includesFullText {
                            Text("No titles, notes, highlights or saved words match “\(query)”.")
                                .foregroundStyle(hearth.textSecondary)
                        }
                    }
                    ForEach(includesFullText && !query.isEmpty ? search.groups : []) { group in
                        let visible = hidesUnread ? group.before.count : group.before.count + group.ahead.count + group.unknown.count
                        if visible > 0 { groupSection(group) }
                    }
                }
                .onChange(of: restoredHit) {
                    guard let restoredHit else { return }
                    proxy.scrollTo(restoredHit, anchor: .center)
                    self.restoredHit = nil
                }
            }
            .scrollContentBackground(.hidden)
            .background(hearth.bg)
            .tint(hearth.ember)
            .navigationTitle("Search my books")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Done") { dismiss() } }
            .hearthSearch(
                text: $text, prompt: "Titles, notes, highlights, words",
                aboveMantel: false, initiallyExpanded: true
            ) { query = text.trimmingCharacters(in: .whitespacesAndNewlines) }
            .onChange(of: text) { if text.isEmpty { query = "" } }
            .onAppear(perform: restore)
            .task(id: query) {
                personal = await personalMatches(for: query)
            }
            .task(id: FullTextRequest(query: query, enabled: includesFullText)) {
                if search.results?.query != query { expanded.removeAll() }
                await search.search(query: includesFullText ? query : "", session: session)
            }
        }
    }

    @ViewBuilder
    private var fullTextStatus: some View {
        if search.running {
            HStack {
                ProgressView()
                Text("Searching \(search.searched) of \(search.total) books")
            }
            .accessibilityElement(children: .combine)
        } else {
            let covered = max(search.searched - search.skipped, 0)
            VStack(alignment: .leading, spacing: 4) {
                Text("Covered \(covered) of \(search.total) downloaded books")
                if search.skipped > 0 {
                    Text("\(search.skipped) unavailable or unsupported.")
                        .foregroundStyle(hearth.textSecondary)
                }
                let hidden = hiddenCount
                if hidesUnread && hidden > 0 {
                    Text("\(hidden) unread or unplaced \(hidden == 1 ? "passage" : "passages") hidden.")
                        .foregroundStyle(hearth.textSecondary)
                }
                if search.groups.isEmpty {
                    Text("No passages match “\(query)”.")
                        .foregroundStyle(hearth.textSecondary)
                }
            }
            .font(.hearthCaption)
            .accessibilityElement(children: .combine)
        }
    }

    private var hiddenCount: Int {
        search.groups.reduce(0) { $0 + $1.ahead.count + $1.unknown.count }
    }

    private func groupSection(_ group: DownloadedBookSearch.Group) -> some View {
        let isExpanded = expanded.contains(group.id)
        let before = isExpanded ? group.before : Array(group.before.suffix(2))
        let ahead = hidesUnread ? [] : isExpanded ? group.ahead : Array(group.ahead.prefix(2))
        let unknown = hidesUnread ? [] : isExpanded ? group.unknown : Array(group.unknown.prefix(2))
        let collapsed = (group.before.count - before.count) + (hidesUnread ? 0 : group.ahead.count - ahead.count + group.unknown.count - unknown.count)
        return Section(group.book.title) {
            if !before.isEmpty {
                sideHeader(group.earlierCount > 0 ? "Before your place · \(group.earlierCount) earlier not shown" : "Before your place")
                ForEach(before) { hitRow($0, in: group, side: "Before your place") }
            }
            if !ahead.isEmpty {
                sideHeader("Ahead of your place")
                ForEach(ahead) { hitRow($0, in: group, side: "Ahead of your place") }
            }
            if !unknown.isEmpty {
                sideHeader("Position unknown")
                ForEach(unknown) { hitRow($0, in: group, side: "Position unknown") }
            }
            if collapsed > 0 {
                Button("Show \(collapsed) more") { expanded.insert(group.id) }
            } else if group.moreAhead && !hidesUnread {
                Text("More matches further ahead")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textTertiary)
            }
        }
        .listRowBackground(hearth.bgElevated)
    }

    private func sideHeader(_ title: String) -> some View {
        Text(title)
            .font(.hearthCaption)
            .foregroundStyle(hearth.textSecondary)
            .accessibilityAddTraits(.isHeader)
    }

    private func hitRow(_ hit: EbookSearchResult, in group: DownloadedBookSearch.Group, side: String) -> some View {
        Button {
            guard !session.isRetired, let locator = hit.locatorJSON ?? (try? hit.locator.jsonString()) else { return }
            expanded.insert(group.id)
            remember(openedHit: hit.id)
            open(group.book, locator)
            dismiss()
        } label: {
            VStack(alignment: .leading, spacing: 6) {
                if let title = hit.chapterTitle { Overline(title) }
                (Text(hit.contextBefore) + Text(hit.text).bold().foregroundStyle(hearth.ember) + Text(hit.contextAfter))
                    .font(.hearthDisplay(16, weight: .regular))
                    .foregroundStyle(hearth.text)
                    .lineLimit(4)
            }
        }
        .id(hit.id)
        .accessibilityHint(side)
    }

    private func remember(openedHit: UUID?) {
        Self.memory.remember(
            Snapshot(
                query: query, includesFullText: includesFullText, hidesUnread: hidesUnread,
                expanded: expanded, results: search.results, openedHit: openedHit
            ),
            for: session
        )
    }

    private func restore() {
        let initial = initialQuery.trimmingCharacters(in: .whitespacesAndNewlines)
        if !session.isRetired, let saved = Self.memory.take(for: session), initial.isEmpty || initial == saved.query {
            text = saved.query
            query = saved.query
            includesFullText = saved.includesFullText
            hidesUnread = saved.hidesUnread
            expanded = saved.expanded
            if let results = saved.results, results.query == saved.query { search.restore(results) }
            restoredHit = saved.openedHit
        } else {
            text = initialQuery
            query = initial
        }
    }

    private func personalRow(_ match: LibraryPersonalMatch) -> some View {
        Button {
            guard !session.isRetired, let book = match.book else { return }
            if let position = match.position {
                session.engine.playback.play(book, from: position, presentPlayer: false)
            } else {
                open(book, match.kind == .title ? nil : match.locator)
            }
            remember(openedHit: nil)
            dismiss()
        } label: {
            VStack(alignment: .leading, spacing: 4) {
                if match.kind != .title, let title = match.book?.title { Overline(title) }
                Text(match.text)
                    .font(.hearthDisplay(16, weight: match.kind == .savedWord ? .semibold : .regular))
                    .foregroundStyle(hearth.text)
                    .lineLimit(4)
                if let detail = match.detail, !detail.isEmpty {
                    Text(detail)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .lineLimit(3)
                }
                if let position = match.position {
                    Label(HearthFormat.clock(position), systemImage: "headphones")
                        .font(.hearthCaption)
                        .monospacedDigit()
                        .foregroundStyle(hearth.textTertiary)
                }
            }
        }
        .disabled(match.book == nil || !match.opensAtMatch)
        .accessibilityHint(match.position == nil ? "" : "Plays from this bookmark")
    }

    private func personalMatches(for query: String) async -> [LibraryPersonalMatch] {
        guard !query.isEmpty, !session.isRetired else { return [] }
        let store = session.bookStore
        let library = session.engine.library
        var books = await store.downloadedEbooks(limit: .max)
        let titleHits = await library.searchBooks(query: query, sourceFilter: .all, limit: 50)
        let inProgress = await library.continueReadingBooks(limit: 50) + library.continueListeningBooks(limit: 50)
        var known = Set(books.map(\.stableId))
        books += (titleHits + inProgress).filter { known.insert($0.stableId).inserted }
        let vocab = await store.allVocabEntries()
        for stableId in Set(vocab.map(\.bookStableId)) where !known.contains(stableId) {
            if let book = await store.book(stableId: stableId) {
                known.insert(stableId)
                books.append(book)
            }
        }
        var annotations: [String: [ReaderAnnotation]] = [:]
        var bookmarks: [String: [Bookmark]] = [:]
        for book in books where book.mediaType != .podcast {
            guard !Task.isCancelled else { return [] }
            if book.mediaType == .ebook {
                let found = await store.annotations(forBookStableId: book.stableId)
                if !found.isEmpty { annotations[book.stableId] = found }
            }
            let noted = await store.bookmarks(forBookStableId: book.stableId).filter { $0.note?.isEmpty == false }
            if !noted.isEmpty { bookmarks[book.stableId] = noted }
        }
        guard !Task.isCancelled, !session.isRetired else { return [] }
        let titleIds = Set(titleHits.map(\.stableId))
        return LibraryPersonalSearchIndex.matches(
            query: query, books: books, annotationsByBook: annotations, bookmarksByBook: bookmarks, vocab: vocab
        )
        .filter { $0.kind != .title || titleIds.contains($0.book?.stableId ?? "") }
    }
}
#endif
