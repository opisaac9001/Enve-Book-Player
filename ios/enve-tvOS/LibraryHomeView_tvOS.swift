import SwiftUI

enum TVRecentReading {
    private static let key = "enveTV.recentReading"

    static var ids: [String] { UserDefaults.standard.stringArray(forKey: key) ?? [] }

    static func record(_ id: String) {
        let previous = ids
        guard previous.first != id else { return }
        UserDefaults.standard.set([id] + previous.filter { $0 != id }.prefix(11), forKey: key)
        NotificationCenter.default.post(name: .bookProgressDidChange, object: nil)
    }
}

struct LibraryHomeView_tvOS: View {
    @Binding var selectedBook: BookRoute_tvOS?
    @Environment(AppState.self) private var appState
    @Environment(LibraryCatalogCoordinator.self) private var catalog
    @Environment(PlayerViewModel.self) private var player
    @Environment(\.hearth) private var hearth
    @State private var listening: [Book] = []
    @State private var reading: [Book] = []
    @State private var recent: [Book] = []
    @State private var relatedAuthor: String?
    @State private var suggested: [Book] = []
    @Environment(\.scenePhase) private var scenePhase
    @State private var preview: Book?
    @State private var loading = true
    @State private var revision = 0
    @Namespace private var homeFocus

    private var related: [Book] {
        let inProgress = Set((reading + listening).map(\.stableId))
        return Array(suggested.filter { !inProgress.contains($0.stableId) }.prefix(16))
    }

    var body: some View {
        Group {
            if appState.providerConnections.connections.isEmpty {
                OnboardingPlaceholder_tvOS()
            } else if let first = listening.first ?? reading.first ?? recent.first {
                VStack(alignment: .leading, spacing: 18) {
                    spotlight(preview ?? first)
                    ScrollView {
                        VStack(alignment: .leading, spacing: 54) {
                            shelf("Continue Listening", books: listening, preferred: true) {
                                appState.presentation.playOnTV($0, using: player)
                            }
                            shelf("Continue Reading", books: reading, preferred: listening.isEmpty, select: open)
                            shelf("Recently Added", books: recent, preferred: listening.isEmpty && reading.isEmpty, select: open)
                            if let relatedAuthor {
                                shelf("More by \(relatedAuthor)", books: related, preferred: false, select: open)
                            }
                        }
                        .padding(.horizontal, 34)
                    }
                }
                .padding(.top, 20)
            } else if loading {
                ProgressView("Opening library…")
            } else {
                EmptyLibraryPlaceholder_tvOS()
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .hearthCanvas()
        .focusScope(homeFocus)
        .onReceive(NotificationCenter.default.publisher(for: .bookProgressDidChange)) { _ in
            revision += 1
        }
        .onChange(of: catalog.isRefreshing) { _, busy in
            if !busy {
                relatedAuthor = nil
                revision += 1
            }
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active { revision += 1 }
        }
        .task(id: revision) {
            guard scenePhase == .active else { return }
            let store = appState.bookStore
            let audio = await store.continueListeningBooks(limit: 20)
            let ebooks = await store.continueReadingBooks(limit: 20)
            let added = await store.pagedBooks(offset: 0, limit: 24, mediaType: nil)
            let snapshots = BookProgressStore.shared.loadRecentlyPlayed()
            let ids = TVRecentReading.ids
            guard !Task.isCancelled else { return }
            let saved = await store.books(withIds: ids + snapshots.map(\.stableId))
            guard !Task.isCancelled, scenePhase == .active else { return }
            let active = Set(appState.providerConnections.connections.filter { !$0.isArchived }.map(\.id))
            let available = Dictionary(saved.filter {
                active.contains($0.providerId) && !$0.isFinished && !$0.hideFromContinue
                    && !player.preferences.hiddenBookIds.contains($0.stableId)
            }.map { ($0.stableId, $0) }, uniquingKeysWith: { first, _ in first })
            let localAudio = snapshots.compactMap { snapshot -> Book? in
                guard let current = available[snapshot.stableId], current.mediaType != .ebook else { return nil }
                return current.lastUpdate > snapshot.lastUpdate ? current : snapshot
            }
            var seen = Set<String>()
            listening = (localAudio + audio).filter { !$0.isFinished && !$0.hideFromContinue && seen.insert($0.stableId).inserted }
            reading = (ids.compactMap { available[$0] } + ebooks).filter { $0.mediaType == .ebook && seen.insert($0.stableId).inserted }
            recent = added.filter { !seen.contains($0.stableId) }
            if let previous = preview {
                preview = (listening + reading + recent + related).first { $0.stableId == previous.stableId }
            }
            loading = false
            let seed = [listening.first, reading.first].compactMap { $0 }.max { $0.lastUpdate < $1.lastUpdate }
            relatedAuthor = seed?.author
        }
        .task(id: relatedAuthor) {
            suggested = []
            guard let author = relatedAuthor, !author.isEmpty, scenePhase == .active else { return }
            let suggestions = await appState.bookStore.searchBooks(query: author, limit: 48)
            guard !Task.isCancelled else { return }
            suggested = suggestions.filter { $0.author == author && !$0.isFinished }
        }
    }

    private func open(_ book: Book) {
        selectedBook = BookRoute_tvOS(book: book)
    }

    private func spotlight(_ book: Book) -> some View {
        HStack(spacing: 52) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 22) {
                    Text(book.tvFormat.uppercased()).tracking(3)
                    if book.progressPercentage > 0 {
                        Text(book.progressPercentage.formatted(.percent.precision(.fractionLength(0))) + " complete")
                    } else if let duration = book.duration, duration > 0 {
                        Text(PlaybackTime.clock(duration))
                    }
                }
                .font(.caption.weight(.semibold))
                .foregroundStyle(hearth.ember)
                Text(book.title)
                    .font(.hearthDisplay(62))
                    .foregroundStyle(hearth.text)
                    .lineLimit(2)
                    .minimumScaleFactor(0.72)
                if let author = book.author {
                    Text(author).font(.title3).lineLimit(1).foregroundStyle(hearth.textSecondary)
                }
                if let series = book.series, !series.isEmpty {
                    Text(series).font(.callout).lineLimit(1).foregroundStyle(hearth.textSecondary)
                }
            }
            Spacer(minLength: 0)
            TVBookArt(book: book)
                .frame(width: 276, height: 276)
                .id(book.stableId)
        }
        .padding(.horizontal, 42)
        .frame(height: 320)
        .background {
            LinearGradient(colors: [hearth.bgSunken, hearth.bgElevated], startPoint: .leading, endPoint: .trailing)
                .clipShape(RoundedRectangle(cornerRadius: 24))
        }
        .padding(.horizontal, 34)
        .accessibilityHidden(true)
    }

    @ViewBuilder
    private func shelf(_ title: String, books: [Book], preferred: Bool, select: @escaping (Book) -> Void) -> some View {
        if !books.isEmpty {
            VStack(alignment: .leading, spacing: 0) {
                Text(title)
                    .lineLimit(1)
                    .font(.hearthDisplay(36))
                    .foregroundStyle(hearth.text)
                    .accessibilityAddTraits(.isHeader)
                ScrollView(.horizontal, showsIndicators: false) {
                    LazyHStack(spacing: 36) {
                        ForEach(books, id: \.stableId) { book in
                            BookCard_tvOS(book: book, width: 216, preview: { preview = $0 }) {
                                select(book)
                            }
                            .prefersDefaultFocus(preferred && book.stableId == books.first?.stableId, in: homeFocus)
                        }
                    }
                    .padding(.vertical, 20)
                }
                .scrollClipDisabled()
                .focusSection()
            }
        }
    }
}

struct OnboardingPlaceholder_tvOS: View {
    @Environment(\.hearth) private var hearth
    @State private var isShowingAddServer = false

    var body: some View {
        HStack(spacing: 100) {
            VStack(alignment: .leading, spacing: 26) {
                Image(systemName: "books.vertical.fill")
                    .font(.system(size: 84))
                    .foregroundStyle(hearth.ember)
                Text("Enve Book Player")
                    .font(.hearthDisplay(60))
                    .foregroundStyle(hearth.text)
                Text("Connect a library to listen, read, or follow along on Apple TV.")
                    .font(.title3)
                    .foregroundStyle(hearth.textSecondary)
                Button { isShowingAddServer = true } label: {
                    Label("Add Server", systemImage: "plus.circle.fill")
                }
                .buttonStyle(.borderedProminent)
            }
            .frame(width: 690, alignment: .leading)
            VStack(alignment: .leading, spacing: 20) {
                Label("Already using Enve?", systemImage: "iphone")
                    .font(.headline)
                    .foregroundStyle(hearth.text)
                Text("Open Settings in Enve on your iPhone or iPad. Choose Sync and turn on Sync to Apple TV to bring your servers over.")
                    .font(.callout)
                    .foregroundStyle(hearth.textSecondary)
            }
            .padding(52)
            .frame(width: 640)
            .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: 24))
        }
        .frame(maxWidth: .infinity)
        .fullScreenCover(isPresented: $isShowingAddServer) {
            AddServerView_tvOS()
        }
    }
}

struct EmptyLibraryPlaceholder_tvOS: View {
    @Environment(\.hearth) private var hearth
    @Environment(LibraryCatalogCoordinator.self) private var catalog

    var body: some View {
        VStack(spacing: 16) {
            Image(systemName: "tray")
                .font(.system(size: 64))
                .foregroundStyle(hearth.textSecondary)
            Text("Library is empty")
                .font(.title2.weight(.semibold))
                .foregroundStyle(hearth.text)
            if catalog.isRefreshing {
                ProgressView("Loading your library…")
            } else {
                Button {
                    Task { await catalog.refreshLibrary() }
                } label: {
                    Label("Refresh", systemImage: "arrow.clockwise")
                }
            }
        }
        .frame(maxWidth: .infinity)
    }
}
