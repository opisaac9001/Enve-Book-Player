#if os(iOS)
import SwiftUI

enum KavitaShelfScope {
    /// Mirrors catalog browsing: the connection's selected libraries, minus the ones hidden in display preferences.
    static func includes(libraryId: String, connection: ServerConnection, excludedLibraryKeys: Set<String>) -> Bool {
        let selected = connection.selectedLibraryIds ?? []
        return (selected.isEmpty || selected.contains(libraryId))
            && !excludedLibraryKeys.contains("\(connection.id.uuidString)_\(libraryId)")
    }
}

/// Pages one server shelf on demand and keeps what it has when a later page fails.
@MainActor
@Observable
final class KavitaShelfLoader<Item: Identifiable> {
    private(set) var items: [Item] = []
    private(set) var isLoading = false
    private(set) var hasLoaded = false
    private(set) var hasMore = true
    private(set) var error: String?
    /// The server predates this shelf, so it is not offered.
    private(set) var isUnsupported = false

    @ObservationIgnored private var nextPage = 0
    @ObservationIgnored private var generation = 0
    private let fetch: @MainActor (Int) async throws -> KavitaShelfPage<Item>

    private static var emptyPageAllowance: Int { 3 }

    init(fetch: @escaping @MainActor (Int) async throws -> KavitaShelfPage<Item>) {
        self.fetch = fetch
    }

    func loadNext() async {
        guard hasMore, !isLoading, !isUnsupported else { return }
        await load(restarting: false)
    }

    /// Replaces the shelf with a fresh first page; the old one stays visible until it arrives.
    func reload() async {
        generation += 1
        await load(restarting: true)
    }

    private func load(restarting: Bool) async {
        let generation = generation
        isLoading = true
        error = nil
        defer { if generation == self.generation { isLoading = false } }
        do {
            var page = restarting ? 0 : nextPage
            var gathered: [Item] = restarting ? [] : items
            var seen = Set(gathered.map(\.id))
            var more = true
            // Filtering hidden libraries can empty a page, so a few are read before the shelf is called empty.
            for _ in 0..<Self.emptyPageAllowance {
                let result = try await fetch(page)
                guard generation == self.generation else { return }
                let fresh = result.items.filter { seen.insert($0.id).inserted }
                gathered += fresh
                page += 1
                more = result.hasMore
                if !fresh.isEmpty || !more { break }
            }
            items = gathered
            nextPage = page
            hasMore = more
            isUnsupported = false
            hasLoaded = true
        } catch ProviderError.notImplemented {
            guard generation == self.generation else { return }
            items = []
            hasMore = false
            isUnsupported = true
            hasLoaded = true
        } catch {
            guard generation == self.generation, !(error is CancellationError),
                (error as? URLError)?.code != .cancelled else { return }
            self.error = error.localizedDescription
        }
    }
}

enum HearthKavitaDestination: Hashable {
    case wantToRead(UUID)
    case readingLists(UUID)
    case readingList(UUID, KavitaReadingList)
}

@MainActor
@Observable
final class HearthKavitaModel {
    struct Source: Identifiable {
        let id: UUID
        let name: String
        let wantToRead: KavitaShelfLoader<Book>
        let readingLists: KavitaShelfLoader<KavitaReadingList>
    }

    private struct Scope: Equatable {
        let id: UUID
        let name: String
        let url: String
        let username: String?
        let selectedLibraryIds: Set<String>?
        let hiddenLibraryKeys: Set<String>
    }

    @MainActor
    private final class EntryCache {
        var entries: [KavitaReadingListEntry]?
    }

    static let pageSize = 24
    static let previewCount = 12

    private(set) var sources: [Source] = []
    @ObservationIgnored private var scope: [Scope] = []
    @ObservationIgnored private weak var session: ProfileSession?

    init(session: ProfileSession) {
        self.session = session
    }

    func source(_ id: UUID) -> Source? {
        sources.first { $0.id == id }
    }

    /// Loads each visible connection's first pages once; later calls with the same connections and library choices keep what is shown.
    func sync(connections: [ServerConnection], hiddenLibraryKeys: Set<String>) async {
        let wanted = connections.map {
            Scope(
                id: $0.id, name: $0.name, url: $0.url, username: $0.username,
                selectedLibraryIds: $0.selectedLibraryIds, hiddenLibraryKeys: hiddenLibraryKeys
            )
        }
        if wanted != scope {
            scope = wanted
            sources = connections.map { connection in
                Source(
                    id: connection.id, name: connection.name,
                    wantToRead: wantToReadLoader(connectionID: connection.id),
                    readingLists: readingListsLoader(connectionID: connection.id)
                )
            }
        }
        await withTaskGroup(of: Void.self) { group in
            for source in sources {
                let (wantToRead, readingLists) = (source.wantToRead, source.readingLists)
                if !wantToRead.hasLoaded { group.addTask { await wantToRead.loadNext() } }
                if !readingLists.hasLoaded { group.addTask { await readingLists.loadNext() } }
            }
        }
    }

    func refresh() async {
        await withTaskGroup(of: Void.self) { group in
            for source in sources {
                let (wantToRead, readingLists) = (source.wantToRead, source.readingLists)
                group.addTask { await wantToRead.reload() }
                group.addTask { await readingLists.reload() }
            }
        }
    }

    /// Resolves a list a window at a time, so a long list costs only the issues scrolled to.
    func readingListLoader(connectionID: UUID, list: KavitaReadingList) -> KavitaShelfLoader<Book> {
        let cache = EntryCache()
        return KavitaShelfLoader { [weak self] page in
            guard let self, let provider = kavitaProvider(connectionID) else { throw CancellationError() }
            if page == 0 { cache.entries = nil }
            let entries: [KavitaReadingListEntry]
            if let cached = cache.entries {
                entries = cached
            } else {
                entries = try await provider.fetchReadingListEntries(listId: list.id).filter { entry in
                    entry.libraryId.map { self.includes(libraryId: String($0), connectionID: connectionID) } ?? true
                }
                cache.entries = entries
            }
            let start = page * Self.pageSize
            let window = Array(entries.dropFirst(start).prefix(Self.pageSize))
            let books = window.isEmpty ? [] : try await provider.fetchReadingListBooks(window)
            return KavitaShelfPage(
                items: await presentable(books, connectionID: connectionID),
                hasMore: start + window.count < entries.count
            )
        }
    }

    private func wantToReadLoader(connectionID: UUID) -> KavitaShelfLoader<Book> {
        KavitaShelfLoader { [weak self] page in
            guard let self, let provider = kavitaProvider(connectionID) else { throw CancellationError() }
            let result = try await provider.fetchWantToRead(page: page, pageSize: Self.pageSize)
            return KavitaShelfPage(items: await presentable(result.items, connectionID: connectionID), hasMore: result.hasMore)
        }
    }

    private func readingListsLoader(connectionID: UUID) -> KavitaShelfLoader<KavitaReadingList> {
        KavitaShelfLoader { [weak self] page in
            guard let self, let provider = kavitaProvider(connectionID) else { throw CancellationError() }
            return try await provider.fetchReadingLists(page: page, pageSize: Self.pageSize)
        }
    }

    private func kavitaProvider(_ connectionID: UUID) -> KavitaProvider? {
        session?.appState.getProvider(connectionID) as? KavitaProvider
    }

    private func includes(libraryId: String, connectionID: UUID) -> Bool {
        guard let session,
            let connection = session.appState.providerConnections.connections.first(where: { $0.id == connectionID })
        else { return false }
        return KavitaShelfScope.includes(
            libraryId: libraryId, connection: connection,
            excludedLibraryKeys: session.preferences.loadPreferences().excludedLibraryIds
        )
    }

    // Stored rows carry this device's progress and downloads; the server's copy stands in for issues not imported yet.
    private func presentable(_ books: [Book], connectionID: UUID) async -> [Book] {
        guard let session else { return [] }
        let visible = books.filter {
            includes(libraryId: $0.libraryId, connectionID: connectionID) && session.preferences.includesLibraryBook($0)
        }
        return await session.engine.library.presentableBooks(for: visible.map { CatalogEntry(book: $0, isSummary: false) })
    }
}

struct HearthKavitaShelves<Shelf: View>: View {
    let model: HearthKavitaModel
    @ViewBuilder let shelf: ([Book]) -> Shelf
    let open: (HearthKavitaDestination) -> Void

    @Environment(\.hearth) private var hearth

    var body: some View {
        let showsSource = model.sources.count > 1
        ForEach(model.sources) { source in
            wantToRead(source, showsSource: showsSource)
            readingLists(source, showsSource: showsSource)
        }
    }

    @ViewBuilder
    private func wantToRead(_ source: HearthKavitaModel.Source, showsSource: Bool) -> some View {
        let loader = source.wantToRead
        let title = showsSource ? "Want to Read · \(source.name)" : "Want to Read"
        if !loader.items.isEmpty {
            VStack(alignment: .leading, spacing: 14) {
                if loader.hasMore || loader.items.count > HearthKavitaModel.previewCount {
                    ShelfHeader(title: title, actionTitle: "See all") { open(.wantToRead(source.id)) }
                } else {
                    ShelfHeader(title: title)
                }
                shelf(Array(loader.items.prefix(HearthKavitaModel.previewCount)))
            }
            .accessibilityIdentifier("hearth-kavita-want-to-read-\(source.id.uuidString)")
        } else if let error = loader.error {
            failure(title: title, message: error) { Task { await loader.reload() } }
        }
    }

    @ViewBuilder
    private func readingLists(_ source: HearthKavitaModel.Source, showsSource: Bool) -> some View {
        let loader = source.readingLists
        let title = showsSource ? "Reading Lists · \(source.name)" : "Reading Lists"
        if !loader.items.isEmpty {
            VStack(alignment: .leading, spacing: 14) {
                if loader.hasMore || loader.items.count > HearthKavitaModel.previewCount {
                    ShelfHeader(title: title, actionTitle: "See all") { open(.readingLists(source.id)) }
                } else {
                    ShelfHeader(title: title)
                }
                ScrollView(.horizontal) {
                    LazyHStack(alignment: .top, spacing: 16) {
                        ForEach(loader.items.prefix(HearthKavitaModel.previewCount)) { list in
                            Button {
                                open(.readingList(source.id, list))
                            } label: {
                                KavitaReadingListCard(list: list)
                            }
                            .buttonStyle(PressableStyle())
                            .accessibilityElement(children: .combine)
                            .accessibilityHint("Opens the reading list")
                            .accessibilityIdentifier("hearth-kavita-reading-list-\(list.id)")
                        }
                    }
                    .padding(.horizontal, 24)
                }
                .scrollIndicators(.hidden)
            }
            .accessibilityIdentifier("hearth-kavita-reading-lists-\(source.id.uuidString)")
        } else if let error = loader.error {
            failure(title: title, message: error) { Task { await loader.reload() } }
        }
    }

    private func failure(title: String, message: String, retry: @escaping () -> Void) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            ShelfHeader(title: title)
            VStack(alignment: .leading, spacing: 10) {
                Text(message)
                    .font(.hearthUI(13))
                    .foregroundStyle(hearth.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                QuietButton(title: "Try again", systemImage: "arrow.clockwise", action: retry)
            }
            .padding(.horizontal, 24)
        }
    }
}

private struct KavitaReadingListCard: View {
    let list: KavitaReadingList

    @Environment(\.hearth) private var hearth
    @ScaledMetric(relativeTo: .footnote) private var width: CGFloat = 132

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Image(systemName: "list.bullet.rectangle.portrait")
                .font(.hearthUI(22))
                .foregroundStyle(hearth.ember)
                .accessibilityHidden(true)
            Text(list.title)
                .font(.hearthDisplay(14, weight: .medium))
                .foregroundStyle(hearth.text)
                .lineLimit(3)
                .multilineTextAlignment(.leading)
            if let count = list.itemCount {
                Text(KavitaShelfFormat.itemCount(count))
                    .font(.hearthUI(12))
                    .foregroundStyle(hearth.textSecondary)
            }
        }
        .padding(12)
        .frame(width: width, alignment: .leading)
        .frame(minHeight: 120, alignment: .topLeading)
        .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous))
        .hearthOutlined(RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous))
    }
}

enum KavitaShelfFormat {
    static func itemCount(_ count: Int) -> String {
        count == 1 ? "1 item" : "\(count.formatted()) items"
    }
}

struct HearthKavitaScreen: View {
    let destination: HearthKavitaDestination
    let model: HearthKavitaModel

    var body: some View {
        switch destination {
        case .wantToRead(let id):
            if let source = model.source(id) {
                KavitaShelfBooksScreen(overline: source.name, title: "Want to Read", loader: source.wantToRead)
            }
        case .readingLists(let id):
            if let source = model.source(id) {
                KavitaReadingListsScreen(source: source, model: model)
            }
        case .readingList(let id, let list):
            KavitaReadingListScreen(connectionID: id, list: list, model: model)
        }
    }
}

private struct KavitaReadingListScreen: View {
    let list: KavitaReadingList
    @State private var loader: KavitaShelfLoader<Book>

    init(connectionID: UUID, list: KavitaReadingList, model: HearthKavitaModel) {
        self.list = list
        _loader = State(initialValue: model.readingListLoader(connectionID: connectionID, list: list))
    }

    var body: some View {
        KavitaShelfBooksScreen(
            overline: list.itemCount.map(KavitaShelfFormat.itemCount) ?? "Reading List",
            title: list.title, loader: loader
        )
    }
}

private struct KavitaReadingListsScreen: View {
    let source: HearthKavitaModel.Source
    let model: HearthKavitaModel

    @Environment(\.hearth) private var hearth
    @Environment(\.mantelInset) private var mantelInset

    var body: some View {
        let loader = source.readingLists
        GeometryReader { geo in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 20) {
                    VStack(alignment: .leading, spacing: 6) {
                        Overline(source.name)
                        Text("Reading Lists")
                            .font(.hearthScreenTitle)
                            .foregroundStyle(hearth.text)
                    }
                    .padding(.horizontal, 24)
                    LazyVStack(spacing: 1) {
                        ForEach(loader.items) { list in
                            NavigationLink {
                                KavitaReadingListScreen(connectionID: source.id, list: list, model: model)
                            } label: {
                                row(list)
                            }
                            .buttonStyle(PressableStyle())
                            .accessibilityIdentifier("kavita-reading-list-\(list.id)")
                        }
                    }
                    .padding(.horizontal, 24)
                    KavitaShelfFooter(loader: loader, emptyNote: "No reading lists yet.")
                }
                .hearthReadableFrame(width: geo.size.width, maximum: HearthAdaptive.wideReadableWidth)
                .padding(.bottom, mantelInset + 16)
            }
            .scrollIndicators(.hidden)
            .refreshable { await loader.reload() }
        }
        .background(HearthBackground())
        .hearthBackBar()
        .toolbarBackground(.hidden, for: .navigationBar)
    }

    private func row(_ list: KavitaReadingList) -> some View {
        HStack(spacing: 14) {
            Image(systemName: "list.bullet.rectangle.portrait")
                .font(.hearthUI(16, weight: .medium))
                .foregroundStyle(hearth.ember)
                .frame(width: 30)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(list.title)
                    .font(.hearthUI(15, weight: .semibold))
                    .foregroundStyle(hearth.text)
                    .multilineTextAlignment(.leading)
                if let count = list.itemCount {
                    Text(KavitaShelfFormat.itemCount(count))
                        .font(.hearthUI(12))
                        .foregroundStyle(hearth.textTertiary)
                }
            }
            Spacer(minLength: 8)
            Image(systemName: "chevron.right")
                .font(.hearthUI(12, weight: .semibold))
                .foregroundStyle(hearth.textTertiary)
                .accessibilityHidden(true)
        }
        .padding(.vertical, 13)
        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
        .contentShape(Rectangle())
    }
}

/// A server shelf's books in the server's order; each opens the exact issue it names.
private struct KavitaShelfBooksScreen: View {
    let overline: String
    let title: String
    let loader: KavitaShelfLoader<Book>

    @Environment(EnveEngine.self) private var engine
    @Environment(\.hearth) private var hearth
    @Environment(\.mantelInset) private var mantelInset

    var body: some View {
        GeometryReader { geo in
            let contentWidth = HearthAdaptive.contentWidth(for: geo.size.width, maximum: HearthAdaptive.wideReadableWidth)
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 20) {
                    VStack(alignment: .leading, spacing: 6) {
                        Overline(overline)
                        Text(title)
                            .font(.hearthScreenTitle)
                            .foregroundStyle(hearth.text)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    .padding(.horizontal, 24)

                    LazyVGrid(
                        columns: HearthAdaptive.gridColumns(width: contentWidth, minimum: 128, maximum: 7, compactFallback: 3),
                        spacing: 14
                    ) {
                        ForEach(loader.items) { book in
                            NavigationLink {
                                BookDetailScreen(book: book)
                            } label: {
                                VStack(spacing: 6) {
                                    GeometryReader { cell in
                                        ShelfCoverCell(book: book, width: cell.size.width, showsProgress: true)
                                    }
                                    .aspectRatio(1 / book.hearthCoverRatio, contentMode: .fit)
                                    Text(book.title)
                                        .font(.hearthDisplay(13, weight: .medium))
                                        .foregroundStyle(hearth.text)
                                        .lineLimit(3)
                                        .multilineTextAlignment(.center)
                                }
                            }
                            .buttonStyle(PressableStyle())
                            .contextMenu {
                                Button("Read", systemImage: "book") { engine.playback.play(book) }
                            }
                            .accessibilityLabel(book.title)
                            .accessibilityHint("Opens book details")
                            .accessibilityAction(named: "Read") { engine.playback.play(book) }
                        }
                    }
                    .padding(.horizontal, 24)

                    KavitaShelfFooter(loader: loader, emptyNote: "Nothing here yet.")
                }
                .hearthReadableFrame(width: geo.size.width, maximum: HearthAdaptive.wideReadableWidth)
                .padding(.bottom, mantelInset + 16)
            }
            .scrollIndicators(.hidden)
            .refreshable { await loader.reload() }
        }
        .background(HearthBackground())
        .hearthBackBar()
        .toolbarBackground(.hidden, for: .navigationBar)
        .task {
            if !loader.hasLoaded { await loader.loadNext() }
        }
    }
}

private struct KavitaShelfFooter<Item: Identifiable>: View {
    let loader: KavitaShelfLoader<Item>
    let emptyNote: String

    @Environment(\.hearth) private var hearth

    var body: some View {
        if loader.isLoading {
            HStack(spacing: 10) {
                ProgressView()
                    .tint(hearth.ember)
                Text(loader.items.isEmpty ? "Loading…" : "Loading more…")
                    .font(.hearthBody)
                    .foregroundStyle(hearth.textSecondary)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 24)
        } else if let error = loader.error {
            VStack(spacing: 12) {
                Text(error)
                    .font(.hearthBody)
                    .foregroundStyle(hearth.textSecondary)
                    .multilineTextAlignment(.center)
                QuietButton(title: "Try again", systemImage: "arrow.clockwise") {
                    Task { if loader.items.isEmpty { await loader.reload() } else { await loader.loadNext() } }
                }
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 24)
            .padding(.horizontal, 24)
        } else if loader.hasMore {
            QuietButton(title: "Load more", systemImage: "arrow.down.circle") {
                Task { await loader.loadNext() }
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 16)
            .onAppear {
                Task { await loader.loadNext() }
            }
        } else if loader.items.isEmpty {
            Text(loader.isUnsupported ? "This Kavita server doesn't offer this shelf." : emptyNote)
                .font(.hearthBody)
                .foregroundStyle(hearth.textSecondary)
                .multilineTextAlignment(.center)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 56)
                .padding(.horizontal, 24)
        }
    }
}
#endif
