import SwiftUI

struct RootView_tvOS: View {
    @Environment(AppState.self) private var appState
    @Environment(PlayerViewModel.self) private var player
    @State private var selectedTab: TVTab = .home
    @State private var filter: LibraryGridView_tvOS.Filter = .all
    @State private var selectedBook: BookRoute_tvOS?

    private enum TVTab: Hashable {
        case home, library, search, readTogether, playing, settings
    }

    @State private var companionReceiver = CompanionReceiverService_tvOS.shared

    #if DEBUG
    @State private var debugDetailBook: Book?
    @State private var debugReadBook: Book?
    @State private var debugReadAlongBook: Book?
    #endif

    @State private var showingCompanion = false

    private var companionSessionID: UUID? {
        if case .connected(let session) = companionReceiver.state { return session.id }
        return nil
    }

    var body: some View {
        @Bindable var presentation = appState.presentation
        NavigationStack {
            TabView(selection: $selectedTab) {
                LibraryHomeView_tvOS(selectedBook: $selectedBook)
                    .tabItem { Text("Home") }
                    .tag(TVTab.home)

                LibraryGridView_tvOS(filter: $filter, selectedBook: $selectedBook)
                    .tabItem { Text("Library") }
                    .tag(TVTab.library)

                LibraryGridView_tvOS(filter: .constant(.search), selectedBook: $selectedBook)
                    .tabItem { Label("Search", systemImage: "magnifyingglass") }
                    .tag(TVTab.search)

                ReadTogetherView_tvOS(showingCompanion: $showingCompanion)
                    .tabItem { Text("Read Together") }
                    .tag(TVTab.readTogether)

                if player.currentBook != nil {
                    PlayerView_tvOS()
                        .tabItem { Label("Now Playing", systemImage: "waveform") }
                        .tag(TVTab.playing)
                }

                SettingsView_tvOS(showingCompanion: $showingCompanion)
                    .tabItem { Image(systemName: "gear").accessibilityLabel("Settings") }
                    .tag(TVTab.settings)
            }
            .onPlayPauseCommand(perform: player.currentBook == nil ? nil : { player.toggleTVPlayback() })
            .toolbar(.hidden, for: .navigationBar)
            .navigationDestination(item: $selectedBook) { route in
                BookDetailView_tvOS(book: route.book)
            }
        }
        .fullScreenCover(isPresented: Binding(
            get: { showingCompanion || presentation.isPlayerPresented },
            set: { visible in
                if !visible {
                    showingCompanion = false
                    presentation.isPlayerPresented = false
                }
            }
        )) {
            if showingCompanion {
                CompanionSessionView_tvOS()
            } else {
                PlayerView_tvOS()
                    .onPlayPauseCommand { player.toggleTVPlayback() }
            }
        }
        .onChange(of: player.currentBook?.stableId) { _, newID in
            if newID == nil {
                if selectedTab == .playing { selectedTab = .home }
                presentation.isPlayerPresented = false
            } else if !player.currentBookWasRestored && !showingCompanion {
                presentation.isPlayerPresented = true
            }
        }
        .onChange(of: companionSessionID, initial: true) { _, id in
            if id != nil { presentation.isPlayerPresented = false }
            showingCompanion = id != nil
        }
        #if DEBUG
        .fullScreenCover(item: $debugDetailBook) { book in
            NavigationStack { BookDetailView_tvOS(book: book) }
        }
        .fullScreenCover(item: $debugReadBook) { book in
            TVBookReaderView(book: book)
        }
        .fullScreenCover(item: $debugReadAlongBook) { book in
            StorytellerReaderView_tvOS(book: book)
        }
        .task {
            await handleDebugLaunch()
        }
        #endif
    }

    #if DEBUG
    private func debugTrace(_ line: String) {
        let url = URL.documentsDirectory.appendingPathComponent("enve_tv_debug.txt")
        let stamped = "\(Date().formatted(date: .omitted, time: .standard)) \(line)\n"
        if let handle = try? FileHandle(forWritingTo: url) {
            handle.seekToEndOfFile()
            handle.write(Data(stamped.utf8))
            try? handle.close()
        } else {
            try? stamped.write(to: url, atomically: true, encoding: .utf8)
        }
    }

    private func handleDebugLaunch() async {
        let args = ProcessInfo.processInfo.arguments
        func value(_ key: String) -> String? {
            guard let index = args.firstIndex(of: key), args.indices.contains(index + 1) else { return nil }
            return args[index + 1]
        }

        if args.contains("-tvReadTogether") { selectedTab = .readTogether }
        switch value("-tvTab") {
        case "home": selectedTab = .home
        case "library": selectedTab = .library
        case "audiobooks":
            filter = .audiobooks
            selectedTab = .library
        case "books":
            filter = .ebooks
            selectedTab = .library
        case "readalong":
            filter = .readAlong
            selectedTab = .library
        case "search": selectedTab = .search
        case "settings": selectedTab = .settings
        default: break
        }

        if let urlString = value("-tvConnectURL"),
            let typeRaw = value("-tvConnectType"),
            let type = ProviderType(rawValue: typeRaw),
            !appState.providerConnections.connections.contains(where: { $0.url == urlString && $0.type == type && !$0.isArchived })
        {
            var connection = ServerConnection(
                name: typeRaw.capitalized,
                url: urlString,
                type: type,
                username: value("-tvConnectUser"),
                password: value("-tvConnectPassword"),
                token: nil
            )
            if let provider = PluginRegistry.shared.makeLibraryProvider(for: connection),
                (try? await provider.validateConnection()) == true
            {
                connection = provider.connection
                connection.isConnected = true
                connection.lastVerified = Date()
                appState.providerConnections.connections.append(connection)
                await LibraryCatalogCoordinator.shared.refreshLibrary()
            }
        }

        func findBook(_ needle: String, mediaType: AppMediaType?) async -> Book? {
            let rawType: String? =
                switch mediaType {
                case .audiobook: "audiobook"
                case .ebook: "ebook"
                default: nil
                }
            for _ in 0..<45 {
                let books = await appState.bookStore.pagedBooks(offset: 0, limit: 1000, mediaType: rawType)
                if let match = needle.isEmpty
                    ? books.first
                    : books.first(where: { $0.title.localizedCaseInsensitiveContains(needle) })
                {
                    return match
                }
                try? await Task.sleep(for: .seconds(1))
            }
            return nil
        }

        if args.contains("-tvAutoPlay") {
            let needle = value("-tvAutoPlay") ?? ""
            if let book = await findBook(needle, mediaType: .audiobook) {
                debugTrace("autoplay: found '\(book.title)' source=\(book.source.rawValue)")
                PlayerViewModel.shared.play(book: book)
                try? await Task.sleep(for: .seconds(4))
                let vm = PlayerViewModel.shared
                debugTrace("autoplay: current=\(vm.currentBook?.title ?? "nil") playing=\(vm.isPlaying) err=\(ActivePlayback.controller.snapshot.errorDescription ?? "nil")")
            } else {
                debugTrace("autoplay: no match for '\(needle)' among \(appState.allBooks.count) books")
            }
        }
        if let needle = value("-tvOpenBook"), let book = await findBook(needle, mediaType: nil) {
            debugDetailBook = book
        }
        if let needle = value("-tvReadBook"), let book = await findBook(needle, mediaType: .ebook) {
            debugReadBook = book
        }
        if let path = value("-tvReadFile") {
            let url = URL(fileURLWithPath: path)
            debugReadBook = Book(
                id: "tv-publication-fixture:\(url.lastPathComponent)",
                title: url.deletingPathExtension().lastPathComponent,
                source: value("-tvReadSource").flatMap(Book.BookSource.init(rawValue:)) ?? .local,
                mediaType: .ebook,
                ebookFormat: url.pathExtension,
                ebookFileURL: url,
                lastUpdate: .distantPast
            )
        }
        if let needle = value("-tvReadAlongBook"), let book = await findBook(needle, mediaType: nil) {
            debugReadAlongBook = book
        }
        if let path = value("-tvReadAlongFile") {
            let url = URL(fileURLWithPath: path)
            debugReadAlongBook = Book(
                id: "tv-readalong-fixture:\(url.lastPathComponent)",
                title: value("-tvReadAlongTitle") ?? url.deletingPathExtension().lastPathComponent,
                author: value("-tvReadAlongAuthor"),
                thumb: value("-tvReadAlongCover"),
                source: .local,
                mediaType: .ebook,
                ebookFormat: "epub",
                ebookFileURL: url,
                lastUpdate: .distantPast
            )
        }
    }
    #endif
}
