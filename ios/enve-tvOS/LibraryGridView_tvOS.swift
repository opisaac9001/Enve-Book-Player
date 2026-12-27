import SwiftUI

struct LibraryGridView_tvOS: View {
    enum Filter: String, Hashable {
        case all = "All"
        case audiobooks = "Audiobooks"
        case ebooks = "Books"
        case readAlong = "Read Along"
        case search = "Search"
    }

    @Binding var filter: Filter
    @Binding var selectedBook: BookRoute_tvOS?
    @Environment(AppState.self) private var appState
    @Environment(LibraryCatalogCoordinator.self) private var catalog
    @Environment(\.hearth) private var hearth
    @State private var books: [Book] = []
    @State private var order = TVLibraryIndex.Order.title
    @State private var index = TVLibraryIndex()
    @State private var generation = 0
    @State private var searches = UserDefaults.standard.stringArray(forKey: "enveTV.searches") ?? []
    @State private var isLoading = true
    @State private var loadedQuery = ""
    @State private var searchText = ""
    @State private var initial: String?
    @FocusState private var searchFocused: Bool
    @FocusState private var focusedFilter: Filter?
    @State private var onlyDownloaded = false
    @State private var downloads = TVReadAlongDownloads.shared

    private struct GridSelection: Hashable {
        let order: TVLibraryIndex.Order
        let filter: Filter
        let initial: String?
        let downloaded: Bool
        let query: String
    }

    private struct IndexRequest: Equatable {
        let selection: GridSelection
        let generation: Int
    }

    private struct LoadRequest: Equatable {
        let query: String
        let refreshing: Bool
    }

    private var filteredBooks: [Book] {
        switch filter {
        case .search, .all: return books
        case .audiobooks: return books.filter { $0.mediaType != .ebook }
        case .ebooks: return books.filter { $0.mediaType == .ebook }
        case .readAlong:
            return books.filter {
                $0.epub3Features?.hasMediaOverlay == true && $0.readAloudSourceStableId == nil
                    && (!onlyDownloaded || downloads.isSaved($0))
            }
        }
    }

    private var query: String {
        searchText.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    var body: some View {
        let selection = GridSelection(order: order, filter: filter, initial: initial, downloaded: onlyDownloaded,
                                      query: query)
        VStack(spacing: 12) {
            controls
            ScrollView {
                if filter == .search && query.isEmpty {
                    recentSearches
                } else if filter == .search && query != loadedQuery {
                    loadingState
                } else if books.isEmpty && (isLoading || catalog.isRefreshing) {
                    loadingState
                } else if filter == .search {
                    searchResults
                } else if filter == .readAlong && onlyDownloaded && filteredBooks.isEmpty {
                    searchMessage("No downloads", detail: "Choose a read-along book and select Download on TV.")
                } else if order.grouped && !books.isEmpty {
                    groupGrid
                } else if index.books.isEmpty && !isLoading {
                    emptyState
                } else {
                    TVBookGrid(books: index.books, selectedBook: $selectedBook)
                }
            }
            .id(selection)
        }
        .task(id: IndexRequest(selection: selection, generation: generation)) {
            guard filter != .search else { return }
            let result = await TVLibraryIndex.browse(filteredBooks, order: order, letter: initial)
            guard !Task.isCancelled else { return }
            if let initial, !result.letters.contains(initial) {
                self.initial = nil
            } else {
                index = result
            }
        }
        .hearthCanvas()
        .onChange(of: filter) { _, _ in
            initial = nil
            onlyDownloaded = false
        }
        .onChange(of: searches) { _, values in
            UserDefaults.standard.set(values, forKey: "enveTV.searches")
        }
        .task(id: LoadRequest(query: query, refreshing: catalog.isRefreshing)) {
            if filter != .search { downloads.refresh() }
            if filter == .search || books.isEmpty || !catalog.isRefreshing {
                await loadBooks(query: query)
            }
        }
    }

    @ViewBuilder
    private var groupGrid: some View {
        if index.groups.isEmpty {
            searchMessage("No \(order.rawValue.lowercased()) found", detail: "Try another format or switch back to Titles.")
        } else {
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 440), spacing: 38)], spacing: 36) {
                ForEach(index.groups) { group in
                    NavigationLink {
                        TVCollectionGrid(group: group)
                    } label: {
                        HStack(spacing: 20) {
                            Image(systemName: order == .series ? "books.vertical" : "person")
                            Text(group.name).lineLimit(2).multilineTextAlignment(.leading)
                            Spacer(minLength: 0)
                            Text(group.books.count.formatted()).foregroundStyle(.secondary)
                        }
                        .font(.callout)
                        .frame(maxWidth: .infinity, minHeight: 96)
                    }
                    .buttonBorderShape(.roundedRectangle)
                }
            }
            .padding(32)
            .focusSection()
        }
    }

    @ViewBuilder
    private var recentSearches: some View {
        if searches.isEmpty {
            searchMessage("Search your library", detail: "Find a book by title, author, narrator or series.")
        } else {
            VStack(alignment: .leading, spacing: 32) {
                Text("Recent Searches").font(.hearthDisplay(40)).foregroundStyle(hearth.text)
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 440), spacing: 32)], spacing: 28) {
                    ForEach(searches, id: \.self) { value in
                        Button { searchText = value } label: {
                            Label(value, systemImage: "clock").lineLimit(1).frame(maxWidth: .infinity, alignment: .leading)
                        }
                    }
                }
                Button("Clear History") { searches.removeAll() }
            }
            .padding(36)
            .focusSection()
        }
    }

    @ViewBuilder
    private var searchResults: some View {
        if books.isEmpty {
            searchMessage("No results", detail: emptyMessage)
        } else {
            VStack(alignment: .leading, spacing: 16) {
                searchSection("Audiobooks", books.filter { $0.mediaType == .audiobook })
                searchSection("Books", books.filter { $0.mediaType == .ebook })
                searchSection("Podcasts", books.filter { $0.mediaType == .podcast })
            }
        }
    }

    @ViewBuilder
    private func searchSection(_ title: String, _ results: [Book]) -> some View {
        if !results.isEmpty {
            Text("\(title) · \(results.count)")
                .font(.hearthDisplay(36)).foregroundStyle(hearth.text)
                .padding(.horizontal, 32)
                .accessibilityAddTraits(.isHeader)
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(spacing: 36) {
                    ForEach(results, id: \.stableId) { book in
                        BookCard_tvOS(book: book, width: 216) {
                            let rest = searches.filter { $0.localizedCaseInsensitiveCompare(query) != .orderedSame }
                            searches = [query] + rest.prefix(5)
                            selectedBook = BookRoute_tvOS(book: book)
                        }
                    }
                }
                .padding(.vertical, 20)
            }
            .padding(.horizontal, 32)
            .scrollClipDisabled()
            .focusSection()
        }
    }

    private var controls: some View {
        let count = filter == .search ? books.count : order.grouped ? index.groups.count : index.books.count
        return HStack(spacing: 20) {
            if filter == .search {
                TextField("Search books", text: $searchText)
                    .frame(maxWidth: 960)
                    .focused($searchFocused)
                    .accessibilityHint("Search by title, author, narrator or series")
                if !searchText.isEmpty {
                    Button("Clear") {
                        searchText = ""
                        searchFocused = true
                    }
                }
            } else {
                ForEach([Filter.all, .audiobooks, .ebooks, .readAlong], id: \.self) { option in
                    Button {
                        filter = option
                    } label: {
                        HStack {
                            if filter == option { Image(systemName: "checkmark") }
                            Text(option.rawValue)
                        }
                    }
                    .accessibilityAddTraits(filter == option ? .isSelected : [])
                    .focused($focusedFilter, equals: option)
                }
                if filter == .readAlong {
                    Button {
                        initial = nil
                        onlyDownloaded.toggle()
                    } label: {
                        Label("Saved", systemImage: onlyDownloaded ? "checkmark.circle.fill" : "arrow.down.circle")
                    }
                    .accessibilityLabel("Downloaded")
                    .accessibilityValue(onlyDownloaded ? "On" : "Off")
                    .accessibilityIdentifier("readAlong.downloaded")
                }
                Menu {
                    ForEach(TVLibraryIndex.Order.allCases, id: \.self) { value in
                        Button {
                            initial = nil
                            order = value
                        } label: {
                            if order == value { Label(value.rawValue, systemImage: "checkmark") }
                            else { Text(value.rawValue) }
                        }
                    }
                } label: {
                    Label(order.rawValue, systemImage: "arrow.up.arrow.down")
                }
                if (count > 30 && index.letters.count > 1) || initial != nil {
                    Menu {
                        Button("All letters") { initial = nil }
                        ForEach(index.letters, id: \.self) { letter in
                            Button(letter) { initial = letter }
                        }
                    } label: {
                        Label(initial ?? "A–Z", systemImage: "textformat")
                    }
                    .accessibilityLabel(initial.map { "Beginning with " + $0 } ?? "Filter by first letter")
                }
            }
            Spacer()
            if filter != .search || (!query.isEmpty && query == loadedQuery) {
                Text(order.grouped ? count.formatted() : count == 1 ? "1 book" : "\(count) books")
                    .lineLimit(1).minimumScaleFactor(0.72)
                    .foregroundStyle(hearth.textSecondary)
            }
        }
        .font(.callout)
        .padding(.horizontal, 32)
        .padding(.vertical, 24)
        .defaultFocus($focusedFilter, filter == .search ? nil : filter, priority: .userInitiated)
        .focusSection()
    }

    private var loadingState: some View {
        VStack(spacing: 20) {
            ProgressView()
                .progressViewStyle(.circular)
                .scaleEffect(1.5)
            Text(catalog.isRefreshing ? "Loading your library…" : "Loading…")
                .font(.title3)
                .foregroundStyle(hearth.textSecondary)
        }
        .frame(maxWidth: .infinity)
        .padding(.top, 120)
    }

    private var emptyState: some View {
        VStack(spacing: 16) {
            if appState.providerConnections.connections.isEmpty {
                OnboardingPlaceholder_tvOS()
            } else {
                Image(systemName: "books.vertical")
                    .font(.system(size: 64))
                    .foregroundStyle(hearth.textSecondary)
                Text("No books found")
                    .font(.title2.weight(.semibold))
                    .foregroundStyle(hearth.text)
                Text(emptyMessage)
                    .font(.title3)
                    .foregroundStyle(hearth.textSecondary)
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: 760)
                Button {
                    Task { await catalog.refreshLibrary() }
                } label: {
                    Label("Refresh", systemImage: "arrow.clockwise")
                }
                .buttonStyle(.borderedProminent)
                .padding(.top, 8)
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.top, 120)
    }

    private var emptyMessage: String {
        switch filter {
        case .all: return "Refresh to check your connected libraries."
        case .audiobooks:
            return "This library has no audiobooks, or it's still loading. Try Refresh."
        case .ebooks:
            return "This library has no ebooks."
        case .readAlong:
            return "Connect a Storyteller library with narrated EPUBs, then refresh."
        case .search:
            return "Try another title, author, narrator or series."
        }
    }

    private func searchMessage(_ title: String, detail: String) -> some View {
        VStack(spacing: 16) {
            Image(systemName: "magnifyingglass")
                .font(.system(size: 64))
                .foregroundStyle(hearth.textSecondary)
            Text(title)
                .font(.title2.weight(.semibold))
                .foregroundStyle(hearth.text)
            Text(detail)
                .font(.title3)
                .foregroundStyle(hearth.textSecondary)
        }
        .frame(maxWidth: .infinity)
        .padding(.top, 120)
    }

    @concurrent
    private static func sortedByTitle(_ books: [Book]) async -> [Book] {
        books.sorted { $0.title.localizedStandardCompare($1.title) == .orderedAscending }
    }

    private func loadBooks(query: String) async {
        isLoading = books.isEmpty
        let store = appState.bookStore
        if filter == .search {
            if !query.isEmpty {
                try? await Task.sleep(for: .milliseconds(240))
                guard !Task.isCancelled else { return }
            }
            let matches = query.isEmpty ? [] : await store.searchBooks(query: query, limit: 0)
            guard !Task.isCancelled else { return }
            books = matches
            loadedQuery = query
        } else {
            let pageSize = 400
            var loaded: [Book] = []
            repeat {
                let page = await store.pagedBooks(after: loaded.last, limit: pageSize, mediaType: nil)
                guard !Task.isCancelled else { return }
                loaded.append(contentsOf: page)
                if page.count < pageSize { break }
                if books.isEmpty {
                    books = loaded
                    generation += 1
                    isLoading = false
                }
                await Task.yield()
            } while true
            let sorted = await Self.sortedByTitle(loaded)
            guard !Task.isCancelled else { return }
            books = sorted
            generation += 1
        }
        isLoading = false
    }
}

private struct TVCollectionGrid: View {
    let group: TVLibraryIndex.Group
    @State private var selectedBook: BookRoute_tvOS?
    @Environment(\.hearth) private var hearth

    var body: some View {
        VStack(alignment: .leading) {
            Text(group.name)
                .font(.hearthDisplay(52)).foregroundStyle(hearth.text)
                .lineLimit(1).padding(.horizontal, 28)
            ScrollView {
                TVBookGrid(books: group.books, selectedBook: $selectedBook)
            }
        }
        .hearthCanvas()
        .navigationDestination(item: $selectedBook) { route in
            BookDetailView_tvOS(book: route.book)
        }
    }
}

private struct TVBookGrid: View {
    let books: [Book]
    @Binding var selectedBook: BookRoute_tvOS?

    var body: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 244, maximum: 284), spacing: 32)], spacing: 36) {
            ForEach(books, id: \.stableId) { book in
                BookCard_tvOS(book: book) { selectedBook = BookRoute_tvOS(book: book) }
            }
        }
        .padding(28)
        .focusSection()
    }
}
