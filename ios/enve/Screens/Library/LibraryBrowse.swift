import Combine
import SwiftUI

struct LibraryBookGrid: View {
    let books: [Book]
    let width: CGFloat
    var columns: Int = 3
    var showsSeriesPosition = false
    var onBookAppear: ((Book) -> Void)? = nil
    var onHide: ((Book) -> Void)? = nil
    var workRefFor: ((Book) -> LibraryWorkRef?)? = nil
    var isDownloaded: ((Book) -> Bool)? = nil
    var isSelecting = false
    var isSelected: ((Book) -> Bool)? = nil
    var onToggleSelect: ((Book) -> Void)? = nil
    /// Set while a detail pane is showing beside the grid; opens the book there instead of pushing.
    var onOpen: ((Book, LibraryWorkRef?) -> Void)? = nil

    @Environment(\.profileSession) private var profileSession

    var body: some View {
        let count = HearthAdaptive.bookGridCount(width: width, preferred: columns)
        let spacing: CGFloat = HearthAdaptive.isWide(width) ? 14 : 10
        let padding = HearthAdaptive.horizontalPadding(for: width)
        let cellWidth = max((width - padding * 2 - CGFloat(count - 1) * spacing) / CGFloat(count), 44)
        let cardStyle = (profileSession ?? .owner).preferences.bookCardStyle
        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: spacing, alignment: .top), count: count), spacing: 10) {
            ForEach(books, id: \.uniqueId) { book in
                LibraryBookCell(
                    book: book,
                    width: cellWidth,
                    cardStyle: cardStyle,
                    showsSeriesPosition: showsSeriesPosition,
                    workRef: workRefFor?(book),
                    isDownloaded: isDownloaded?(book) ?? false,
                    isSelecting: isSelecting,
                    isSelected: isSelected?(book) ?? false,
                    onToggleSelect: onToggleSelect,
                    onHide: onHide,
                    onOpen: onOpen
                )
                .id(book.uniqueId)
                .libraryShelfAnchor(book.uniqueId)
                .onAppear { onBookAppear?(book) }
            }
        }
        .padding(.horizontal, padding)
    }
}

struct LibraryBookCell: View {
    let book: Book
    let width: CGFloat
    var cardStyle: BookCardStyle = .standard
    var showsSeriesPosition = false
    var workRef: LibraryWorkRef? = nil
    var isDownloaded = false
    var isSelecting = false
    var isSelected = false
    var onToggleSelect: ((Book) -> Void)? = nil
    var onHide: ((Book) -> Void)?
    var onOpen: ((Book, LibraryWorkRef?) -> Void)? = nil

    @Environment(\.hearth) private var hearth
    @Environment(EnveEngine.self) private var engine
    @Environment(\.libraryShelfContinuity) private var shelfContinuity
    @State private var confirmDelete = false

    var body: some View {
        if isSelecting {
            Button {
                PlatformHaptics.selection()
                onToggleSelect?(book)
            } label: {
                cover.opacity(isSelected ? 0.85 : 1)
            }
            .buttonStyle(PressableStyle())
        } else {
            opener
                .buttonStyle(CoverLiftStyle())
                .contextMenu {
                    LibraryBookContextMenu(
                        book: book,
                        onHide: onHide,
                        onDelete: { _ in confirmDelete = true }
                    )
                }
                .alert("Delete local book?", isPresented: $confirmDelete) {
                    Button("Delete", role: .destructive) {
                        engine.library.permanentlyDelete(book)
                    }
                    Button("Cancel", role: .cancel) {}
                } message: {
                    Text("Removes \"\(book.title)\" from Enve and deletes its imported files from this device.")
                }
        }
    }

    private var transitionID: String { "library|\(book.uniqueId)" }

    @ViewBuilder
    private var opener: some View {
        if let onOpen {
            Button {
                shelfContinuity?.open(book.uniqueId)
                onOpen(book, workRef)
            } label: {
                cover
            }
        } else {
            NavigationLink {
                Group {
                    if let workRef {
                        WorkHubScreen(workKey: workRef.key, seed: book)
                    } else {
                        BookDetailScreen(book: book)
                    }
                }
                .coverTransitionDestination(transitionID)
                .onAppear { shelfContinuity?.open(book.uniqueId) }
                .environment(\.libraryShelfContinuity, nil)
            } label: {
                cover
            }
        }
    }

    private var cover: some View {
        VStack(alignment: .center, spacing: 7) {
            coverFrame
            if showsSeriesPosition {
                SeriesBookCaption(book: book, showsTitle: cardStyle == .coverOnly)
            }
            metadata
        }
        .frame(width: width, alignment: .top)
        .contentShape(Rectangle())
    }

    private var coverFrame: some View {
        VStack(spacing: 0) {
            Spacer(minLength: 0)
            CoverTile(book: book, width: artworkWidth, showsProgress: true)
                .coverTransitionSource(transitionID)
                .overlay(alignment: .topLeading) {
                    if isSelecting {
                        LibrarySelectionCircle(isSelected: isSelected)
                            .padding(7)
                    }
                }
                .overlay(alignment: .topTrailing) {
                    if let workRef {
                        LibraryClusterBadge(count: workRef.count)
                            .padding(7)
                    }
                }
                .overlay(alignment: .bottomTrailing) {
                    if isDownloaded {
                        Image(systemName: "arrow.down.circle.fill")
                            .font(.hearthUI(15, weight: .semibold))
                            .foregroundStyle(.white)
                            .padding(6)
                            .background(Circle().fill(Color.black.opacity(0.55)))
                            .padding(7)
                            .accessibilityLabel("Downloaded")
                    }
                }
        }
        .frame(width: width, height: width, alignment: .bottom)
    }

    private var artworkWidth: CGFloat {
        width / book.hearthCoverRatio
    }

    @ViewBuilder
    private var metadata: some View {
        switch cardStyle {
        case .coverOnly:
            EmptyView()
        case .compact:
            Text(LibraryDisplayFormatter.displayTitle(book.title))
                .font(.hearthUI(12, weight: .semibold))
                .foregroundStyle(hearth.text)
                .lineLimit(2)
                .multilineTextAlignment(.center)
                .frame(width: width, alignment: .center)
        case .standard:
            VStack(alignment: .center, spacing: 2) {
                Text(LibraryDisplayFormatter.displayTitle(book.title))
                    .font(.hearthDisplay(13, weight: .semibold))
                    .foregroundStyle(hearth.text)
                    .lineLimit(2)
                    .multilineTextAlignment(.center)
                if let author = book.author, !author.isEmpty {
                    Text(author)
                        .font(.hearthUI(10, weight: .medium))
                        .foregroundStyle(hearth.textSecondary)
                        .lineLimit(1)
                        .multilineTextAlignment(.center)
                }
            }
            .frame(width: width, alignment: .center)
        }
    }
}

struct LibrarySeriesFan: View {
    let books: [Book]
    var coverWidth: CGFloat = 38
    @Environment(\.hearth) private var hearth

    var body: some View {
        ZStack {
            if books.isEmpty {
                placeholder
            }
            ForEach(Array(books.prefix(3).enumerated()).reversed(), id: \.element.uniqueId) { index, book in
                CoverTile(book: book, width: coverWidth, showsProgress: false, corner: 6)
                    .rotationEffect(.degrees(Double(index - 1) * 7))
                    .offset(x: CGFloat(index - 1) * coverWidth * 0.34)
            }
        }
        .frame(width: coverWidth * 2, height: coverWidth * 1.74)
    }

    private var placeholder: some View {
        RoundedRectangle(cornerRadius: 6, style: .continuous)
            .fill(hearth.bgElevated)
            .overlay {
                RoundedRectangle(cornerRadius: 6, style: .continuous)
                    .strokeBorder(hearth.hairline, lineWidth: 1)
            }
            .overlay {
                Image(systemName: "books.vertical")
                    .font(.hearthUI(14))
                    .foregroundStyle(hearth.textTertiary)
            }
            .frame(width: coverWidth, height: coverWidth * 1.42)
    }
}

private struct LibraryBrowseGridCard<Artwork: View>: View {
    let title: String
    let count: Int
    let status: String?
    let statusIsComplete: Bool
    let width: CGFloat
    let artwork: Artwork

    @Environment(\.hearth) private var hearth

    init(
        title: String,
        count: Int,
        status: String? = nil,
        statusIsComplete: Bool = false,
        width: CGFloat,
        @ViewBuilder artwork: () -> Artwork
    ) {
        self.title = title
        self.count = count
        self.status = status
        self.statusIsComplete = statusIsComplete
        self.width = width
        self.artwork = artwork()
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 9) {
            artwork
                .frame(maxWidth: .infinity, minHeight: width * 1.05, alignment: .bottom)
            Text(title)
                .font(.hearthDisplay(14, weight: .semibold))
                .foregroundStyle(hearth.text)
                .lineLimit(2)
                .multilineTextAlignment(.leading)
            Text(status ?? LibraryBrowseFormat.count(count))
                .font(.hearthCaption)
                .foregroundStyle(statusIsComplete ? hearth.statusOK : hearth.textTertiary)
        }
        .frame(width: width, alignment: .leading)
        .contentShape(Rectangle())
    }
}

private struct LibraryBrowseCoverArtwork: View {
    let book: Book?
    let width: CGFloat
    let systemImage: String

    @Environment(\.hearth) private var hearth

    var body: some View {
        if let book {
            CoverTile(book: book, width: width, showsProgress: false, corner: 10)
        } else {
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .fill(hearth.bgElevated)
                .overlay {
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .strokeBorder(hearth.hairline, lineWidth: 1)
                }
                .overlay {
                    Image(systemName: systemImage)
                        .font(.hearthUI(20))
                        .foregroundStyle(hearth.textTertiary)
                }
                .frame(width: width, height: width * 1.42)
        }
    }
}

struct LibrarySeriesGridCell: View {
    let aggregate: BrowseSeriesAggregate
    let mediaScope: [String]
    let width: CGFloat
    var comicFilter = ComicSeriesFilter()

    @Environment(EnveEngine.self) private var engine
    @State private var fan: [Book] = []

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            NavigationLink(value: aggregate) {
                LibraryBrowseGridCard(
                    title: aggregate.name, count: aggregate.bookCount,
                    status: aggregate.libraryStatusText, statusIsComplete: aggregate.unreadBookCount == 0, width: width
                ) {
                    LibrarySeriesFan(books: fan, coverWidth: min(width * 0.48, 78))
                }
            }
            .buttonStyle(PressableStyle())
            .accessibilityIdentifier("library-series-\(aggregate.id)")
            if aggregate.isComic { ComicSeriesQuickReadButton(aggregate: aggregate, filter: comicFilter) }
        }
        .task(id: aggregate.id) {
            guard fan.isEmpty else { return }
            fan = await engine.library.seriesFan(for: aggregate, mediaScope: mediaScope)
        }
    }
}

private struct ComicSeriesQuickReadButton: View {
    let aggregate: BrowseSeriesAggregate
    let filter: ComicSeriesFilter
    @Environment(EnveEngine.self) private var engine
    @Environment(\.hearth) private var hearth
    @State private var book: Book?

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            if let book {
                let actionTitle = book.canonicalEbookProgress > 0.001 ? "Resume" : "Read"
                Text(book.comicMetadata?.issueLabel ?? LibraryDisplayFormatter.displayTitle(book.title))
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .lineLimit(2)
                QuietButton(title: actionTitle, systemImage: "book") {
                    engine.playback.play(book)
                }
                .accessibilityLabel("\(actionTitle) \(aggregate.name), \(book.title)")
            }
        }
        .task(id: aggregate) { await loadBook() }
        .onChange(of: filter) {
            Task { await loadBook() }
        }
    }

    private func loadBook() async {
        guard let id = aggregate.resumeBookUniqueID, let next = await engine.library.book(uniqueId: id),
            engine.library.matchesStatus(next, status: filter.status),
            LibraryAdvancedFilterPolicy.matches(next, filters: filter.advancedFilters)
        else { book = nil; return }
        guard !Task.isCancelled else { return }
        book = next
    }
}

struct LibrarySeriesDestination: View {
    let aggregate: BrowseSeriesAggregate
    let mediaScope: [String]
    let comicFilter: ComicSeriesFilter

    @Environment(EnveEngine.self) private var engine

    var body: some View {
        if aggregate.isComic {
            ComicSeriesScreen(aggregate: aggregate, mediaScope: mediaScope, filter: comicFilter, library: engine.library)
        } else {
            LibraryFilteredGridScreen(
                kind: .series, title: aggregate.name, showsSeriesPosition: true,
                seriesDownload: (aggregate, mediaScope)
            ) {
                await engine.library.books(forSeries: aggregate, mediaScope: mediaScope)
            }
        }
    }
}

struct SeriesDownloadButton: View {
    let aggregate: BrowseSeriesAggregate
    let mediaScope: [String]

    @Environment(EnveEngine.self) private var engine
    @Environment(\.hearth) private var hearth
    @State private var stored: [Book] = []
    /// Books the server lists for this series that the library has not stored.
    @State private var unstored: [Book] = []
    @State private var downloadedIDs: Set<String> = []
    @State private var hasUnlistedBooks = false
    @State private var confirmCellular = false
    @State private var confirmStop = false

    private enum Phase {
        case listing
        case downloading
        case complete
        case failed
        case idle
    }

    private var runID: String { "\(aggregate.id)|\(mediaScope.joined(separator: ","))" }

    private var members: [Book] {
        if let listed = engine.downloads.listedSeriesBooks(runID) { return listed }
        let known = Set(stored.map(\.uniqueId))
        return stored + unstored.filter { !known.contains($0.uniqueId) }
    }

    private func currentPhase(_ status: SeriesDownloadStatus) -> Phase {
        let downloads = engine.downloads
        if downloads.isListingSeries(runID) { return .listing }
        if downloads.isSeriesDownloadRunning(runID) { return .downloading }
        if hasUnlistedBooks && status.remaining == 0 { return .failed }
        if status.isComplete { return .complete }
        // Transfers started from the books' own pages cover everything that is left.
        if status.remaining == 0 { return .downloading }
        return status.failed == status.remaining ? .failed : .idle
    }

    var body: some View {
        let downloads = engine.downloads
        let status = downloads.seriesDownloadStatus(for: members, downloadedIDs: downloadedIDs)
        let phase = currentPhase(status)
        let isListing = downloads.isListingSeries(runID)
        // Always present so its tasks run; the top padding sits inside because a host's spacing would show while empty.
        VStack(alignment: .leading, spacing: 8) {
            if status.total > 0 || isListing || hasUnlistedBooks {
                Button {
                    handleTap()
                } label: {
                    DetailActionLabel(title: title(status, phase: phase), tint: hearth.ember) {
                        glyph(status, phase: phase)
                    }
                }
                .buttonStyle(PressableStyle())
                .disabled(!downloads.isSeriesDownloadRunning(runID) && status.remaining == 0 && !hasUnlistedBooks)
                .padding(.top, 14)
                .accessibilityLabel(accessibilityText(status, phase: phase))
                .accessibilityIdentifier("series-download-button")
                if let caption = caption(status) {
                    Text(caption)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("series-download-caption")
                }
            }
        }
        .alert("You're on cellular", isPresented: $confirmCellular) {
            Button("Download anyway") { start(overrideCellular: true) }
            Button("Wait for Wi-Fi", role: .cancel) {}
        } message: {
            Text("Cellular downloads are off in settings.")
        }
        .alert("Stop downloading this series?", isPresented: $confirmStop) {
            Button("Stop", role: .destructive) { downloads.stopSeriesDownload(id: runID) }
            Button("Keep downloading", role: .cancel) {}
        } message: {
            Text("Books already saved stay on this device. A book that is mid-download finishes.")
        }
        .task(id: runID) {
            let changes = engine.library.libraryChanges()
            await refresh(reloading: true)
            // Asked once per visit: a remote-catalog series can hold books that no browsed page has stored.
            let listing = await engine.library.seriesDownloadListing(for: aggregate, mediaScope: mediaScope)
            guard !Task.isCancelled else { return }
            hasUnlistedBooks = !listing.unreachedSources.isEmpty
            let known = Set(stored.map(\.uniqueId))
            unstored = listing.books.filter { !known.contains($0.uniqueId) }
            await refresh(reloading: false)
            for await _ in changes {
                await refresh(reloading: true)
            }
        }
        .task(id: runID) {
            for await _ in AppRefreshEvents.stream(
                names: [UnifiedDownloadService.downloadCompletedNotification],
                debounce: .milliseconds(150)
            ) {
                await refresh(reloading: false)
            }
        }
        // Server books found by a run are not stored yet, so their saved state is read when the listing lands.
        .onChange(of: isListing) { _, listing in
            if !listing { Task { await refresh(reloading: false) } }
        }
    }

    private func title(_ status: SeriesDownloadStatus, phase: Phase) -> String {
        switch phase {
        case .listing: "Queued"
        case .downloading: "\(status.downloaded.formatted()) of \(status.total.formatted())"
        case .complete: "Available offline"
        case .failed: "Try again"
        case .idle: "Download series"
        }
    }

    private func caption(_ status: SeriesDownloadStatus) -> String? {
        if let notice = engine.downloads.seriesDownloadNotice(runID) { return notice }
        var parts: [String] = []
        if hasUnlistedBooks { parts.append("Couldn't list the whole series") }
        if status.downloaded > 0, !status.isComplete, status.remaining > 0 {
            parts.append("\(status.downloaded.formatted()) of \(status.total.formatted()) available offline")
        }
        if status.failed > 0 { parts.append("\(status.failed.formatted()) failed") }
        if status.unsupported > 0 { parts.append("\(status.unsupported.formatted()) can't be downloaded") }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    private func accessibilityText(_ status: SeriesDownloadStatus, phase: Phase) -> String {
        let saved = "\(status.downloaded.formatted()) of \(status.total.formatted()) available offline"
        let stop = engine.downloads.isSeriesDownloadRunning(runID) ? ". Stop download" : ""
        switch phase {
        case .listing: return "Queued\(stop)"
        case .downloading: return "Downloading series, \(saved)\(stop)"
        case .complete: return "Series available offline"
        case .failed: return "Series download incomplete, \(saved). Try again"
        case .idle: return "Download series for offline, \(saved)"
        }
    }

    @ViewBuilder
    private func glyph(_ status: SeriesDownloadStatus, phase: Phase) -> some View {
        switch phase {
        case .listing, .downloading:
            ZStack {
                Circle()
                    .stroke(hearth.hairline, lineWidth: 2.5)
                Circle()
                    .trim(from: 0, to: max(status.progress, 0.02))
                    .stroke(hearth.ember, style: StrokeStyle(lineWidth: 2.5, lineCap: .round))
                    .rotationEffect(.degrees(-90))
                    .animation(.linear, value: status.progress)
            }
            .frame(width: 15, height: 15)
        case .complete:
            Image(systemName: "checkmark.circle.fill")
                .foregroundStyle(hearth.statusOK)
        case .failed:
            Image(systemName: "arrow.clockwise")
        case .idle:
            Image(systemName: "arrow.down.circle")
        }
    }

    private func handleTap() {
        if engine.downloads.isSeriesDownloadRunning(runID) {
            confirmStop = true
        } else if engine.downloads.isCellularWithDownloadsDisabled {
            confirmCellular = true
        } else {
            start()
        }
    }

    private func start(overrideCellular: Bool = false) {
        PlatformHaptics.impact(.light)
        let library = engine.library
        engine.downloads.downloadSeries(id: runID, overrideCellular: overrideCellular) { [aggregate, mediaScope] in
            var listing = await library.seriesDownloadListing(for: aggregate, mediaScope: mediaScope)
            if !Task.isCancelled {
                hasUnlistedBooks = !listing.unreachedSources.isEmpty
                let known = Set(stored.map(\.uniqueId))
                unstored = listing.books.filter { !known.contains($0.uniqueId) }
            }
            if aggregate.isComic { listing.books = ComicSeriesGrouping(books: listing.books).orderedBooks }
            return listing
        }
    }

    private func refresh(reloading: Bool) async {
        if reloading {
            let books = await engine.library.books(forSeries: aggregate, mediaScope: mediaScope)
            guard !Task.isCancelled else { return }
            stored = books
        }
        let ids = await engine.downloads.downloadedBookIDs(in: members)
        guard !Task.isCancelled else { return }
        downloadedIDs = ids
    }
}

private extension BrowseSeriesAggregate {
    var libraryStatusText: String {
        isComic ? ComicSeriesFormat.summary(total: bookCount, unread: unreadBookCount) : readingStatusText
    }
}

struct LibraryAuthorGridCell: View {
    let aggregate: BrowseAuthorAggregate
    let mediaScope: [String]
    let width: CGFloat

    @Environment(EnveEngine.self) private var engine
    @State private var cover: Book?

    var body: some View {
        NavigationLink {
            LibraryFilteredGridScreen(kind: .author, title: aggregate.name, fetch: fetchBooks)
        } label: {
            LibraryBrowseGridCard(title: aggregate.name, count: aggregate.bookCount, width: width) {
                LibraryBrowseCoverArtwork(book: cover, width: min(width * 0.68, 104), systemImage: "person")
            }
        }
        .buttonStyle(PressableStyle())
        .task(id: aggregate.representativeBookUniqueID) {
            guard cover?.uniqueId != aggregate.representativeBookUniqueID else { return }
            cover = await engine.library.coverBook(forAuthor: aggregate, mediaScope: mediaScope)
        }
    }

    private func fetchBooks() async -> [Book] {
        await engine.library.books(forAuthor: aggregate, mediaScope: mediaScope)
    }
}

struct LibraryNarratorGridCell: View {
    let aggregate: BrowseNarratorAggregate
    let mediaScope: [String]
    let width: CGFloat

    @Environment(EnveEngine.self) private var engine
    @State private var cover: Book?

    var body: some View {
        NavigationLink {
            LibraryFilteredGridScreen(kind: .narrator, title: aggregate.name, fetch: fetchBooks)
        } label: {
            LibraryBrowseGridCard(title: aggregate.name, count: aggregate.bookCount, width: width) {
                LibraryBrowseCoverArtwork(book: cover, width: min(width * 0.68, 104), systemImage: "person.wave.2")
            }
        }
        .buttonStyle(PressableStyle())
        .task(id: aggregate.name) {
            guard cover == nil else { return }
            cover = await engine.library.coverBook(forNarrator: aggregate, mediaScope: mediaScope)
        }
    }

    private func fetchBooks() async -> [Book] {
        await engine.library.books(forNarrator: aggregate, mediaScope: mediaScope)
    }
}

struct LibraryGenreGridCell: View {
    let aggregate: BrowseGenreAggregate
    let width: CGFloat
    let fetch: @MainActor () async -> [Book]

    @Environment(\.hearth) private var hearth

    var body: some View {
        NavigationLink {
            LibraryFilteredGridScreen(kind: .genre, title: aggregate.name, fetch: fetch)
        } label: {
            LibraryBrowseGridCard(title: aggregate.name, count: aggregate.bookCount, width: width) {
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(hearth.bgElevated)
                    .overlay {
                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                            .strokeBorder(hearth.hairline, lineWidth: 1)
                    }
                    .overlay {
                        Image(systemName: "tag")
                            .font(.hearthUI(24, weight: .semibold))
                            .foregroundStyle(hearth.ember)
                    }
                    .frame(width: min(width * 0.68, 104), height: min(width * 0.68, 104) * 1.42)
            }
        }
        .buttonStyle(PressableStyle())
    }
}

struct LibrarySeriesRow: View {
    let aggregate: BrowseSeriesAggregate
    let mediaScope: [String]
    var comicFilter = ComicSeriesFilter()

    @Environment(EnveEngine.self) private var engine
    @Environment(\.hearth) private var hearth
    @State private var fan: [Book] = []

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            NavigationLink(value: aggregate) {
                HStack(spacing: 16) {
                    LibrarySeriesFan(books: fan)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(aggregate.name)
                            .font(.hearthDisplay(17, weight: .semibold))
                            .foregroundStyle(hearth.text)
                            .lineLimit(2)
                            .multilineTextAlignment(.leading)
                        Label(aggregate.libraryStatusText, systemImage: aggregate.unreadBookCount == 0 ? "checkmark.circle.fill" : "book.closed")
                            .font(.hearthCaption)
                            .foregroundStyle(aggregate.unreadBookCount == 0 ? hearth.statusOK : hearth.textTertiary)
                    }
                    Spacer()
                    Image(systemName: "chevron.right")
                        .font(.hearthUI(12, weight: .semibold))
                        .foregroundStyle(hearth.textTertiary)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle())
            .accessibilityIdentifier("library-series-\(aggregate.id)")
            if aggregate.isComic { ComicSeriesQuickReadButton(aggregate: aggregate, filter: comicFilter) }
        }
        .task(id: aggregate.id) {
            guard fan.isEmpty else { return }
            fan = await engine.library.seriesFan(for: aggregate, mediaScope: mediaScope)
        }
    }
}

struct LibraryAuthorRow: View {
    let aggregate: BrowseAuthorAggregate
    let mediaScope: [String]

    @Environment(EnveEngine.self) private var engine
    @Environment(\.hearth) private var hearth
    @State private var cover: Book?

    var body: some View {
        NavigationLink {
            LibraryFilteredGridScreen(kind: .author, title: aggregate.name, fetch: fetchBooks)
        } label: {
            HStack(spacing: 16) {
                thumb
                VStack(alignment: .leading, spacing: 3) {
                    Text(aggregate.name)
                        .font(.hearthDisplay(17, weight: .semibold))
                        .foregroundStyle(hearth.text)
                        .lineLimit(2)
                        .multilineTextAlignment(.leading)
                    Text(LibraryBrowseFormat.count(aggregate.bookCount))
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textTertiary)
                }
                Spacer()
                Image(systemName: "chevron.right")
                    .font(.hearthUI(12, weight: .semibold))
                    .foregroundStyle(hearth.textTertiary)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle())
        .task(id: aggregate.representativeBookUniqueID) {
            guard cover?.uniqueId != aggregate.representativeBookUniqueID else { return }
            cover = await engine.library.coverBook(forAuthor: aggregate, mediaScope: mediaScope)
        }
    }

    @ViewBuilder
    private var thumb: some View {
        if let cover {
            CoverTile(book: cover, width: 44, showsProgress: false, corner: 8)
                .frame(width: 44, height: 44 * cover.hearthCoverRatio, alignment: .bottom)
        } else {
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .fill(hearth.bgElevated)
                .overlay {
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .strokeBorder(hearth.hairline, lineWidth: 1)
                }
                .overlay {
                    Image(systemName: "person")
                        .font(.hearthUI(15))
                        .foregroundStyle(hearth.textTertiary)
                }
                .frame(width: 44, height: 60)
        }
    }

    private func fetchBooks() async -> [Book] {
        await engine.library.books(forAuthor: aggregate, mediaScope: mediaScope)
    }
}

struct LibraryGenreRow: View {
    let aggregate: BrowseGenreAggregate
    let fetch: @MainActor () async -> [Book]

    @Environment(\.hearth) private var hearth

    var body: some View {
        NavigationLink {
            LibraryFilteredGridScreen(kind: .genre, title: aggregate.name, fetch: fetch)
        } label: {
            HStack(spacing: 16) {
                Image(systemName: "tag")
                    .font(.hearthUI(17, weight: .semibold))
                    .foregroundStyle(hearth.ember)
                    .frame(width: 44, height: 60)
                    .background {
                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                            .fill(hearth.bgElevated)
                            .overlay {
                                RoundedRectangle(cornerRadius: 8, style: .continuous)
                                    .strokeBorder(hearth.hairline, lineWidth: 1)
                            }
                    }
                VStack(alignment: .leading, spacing: 3) {
                    Text(aggregate.name)
                        .font(.hearthDisplay(17, weight: .semibold))
                        .foregroundStyle(hearth.text)
                        .lineLimit(2)
                        .multilineTextAlignment(.leading)
                    Text(LibraryBrowseFormat.count(aggregate.bookCount))
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textTertiary)
                }
                Spacer()
                Image(systemName: "chevron.right")
                    .font(.hearthUI(12, weight: .semibold))
                    .foregroundStyle(hearth.textTertiary)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle())
    }
}

struct LibraryFilteredGridScreen: View {
    let kind: RemoteCatalogFacet
    private var overline: String { kind.rawValue.capitalized }
    let title: String
    var showsSeriesPosition = false
    var seriesDownload: (aggregate: BrowseSeriesAggregate, mediaScope: [String])? = nil
    let fetch: @MainActor () async -> [Book]

    @Environment(EnveEngine.self) private var engine
    @Environment(\.hearth) private var hearth
    @Environment(\.mantelInset) private var mantelInset
    @State private var books: [Book] = []

    @State private var options = FolderOptions()
    @State private var source: [Book] = []
    @State private var revision = 0

    private struct DisplayRequest: Equatable {
        let revision: Int
        let options: FolderOptions
    }

    var body: some View {
        GeometryReader { geo in
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    VStack(alignment: .leading, spacing: 0) {
                        HStack(alignment: .bottom, spacing: 16) {
                            VStack(alignment: .leading, spacing: 6) {
                                Overline(overline)
                                Text(title)
                                    .font(.hearthDisplay(28))
                                    .foregroundStyle(hearth.text)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                            Spacer(minLength: 0)
                            LibraryPlayAllButton(playableCount: playableBooks.count) {
                                engine.playback.playAll(books, groupKey: "\(overline.lowercased()):\(title)")
                            }
                        }
                        if let seriesDownload {
                            SeriesDownloadButton(aggregate: seriesDownload.aggregate, mediaScope: seriesDownload.mediaScope)
                        }
                    }
                    .padding(.horizontal, 24)
                    FolderControls(kind: kind, options: $options).padding(.horizontal, 24)
                    LibraryBookGrid(
                        books: books,
                        width: geo.size.width,
                        showsSeriesPosition: showsSeriesPosition,
                        onHide: { book in
                            LibraryModel.markHidden(book)
                            source.removeAll { $0.uniqueId == book.uniqueId }
                            books.removeAll { $0.uniqueId == book.uniqueId }
                        }
                    )
                }
                .padding(.top, 8)
                .padding(.bottom, mantelInset + 16)
            }
            .scrollIndicators(.hidden)
        }
        .background(HearthBackground())
        .toolbarBackground(.hidden, for: .navigationBar)
        .task {
            await reload()
            for await _ in engine.library.libraryChanges() {
                await reload()
            }
        }
        .task(id: DisplayRequest(revision: revision, options: options)) {
            let dates = options.needsDates ? await engine.downloads.folderDownloadDates(source) : [:]
            guard !Task.isCancelled else { return }
            books = engine.library.folderBooks(source, options: options, dates: dates)
        }
    }

    private func reload() async {
        let fetched = await fetch()
        guard !Task.isCancelled else { return }
        source = fetched
        revision += 1
    }

    private var playableBooks: [Book] {
        books.filter { $0.mediaType != .ebook }
    }
}

enum LibraryBrowseFormat {
    static func count(_ n: Int) -> String {
        n == 1 ? "1 book" : "\(n) books"
    }
}
