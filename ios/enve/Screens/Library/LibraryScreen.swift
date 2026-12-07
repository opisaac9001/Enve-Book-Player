import Combine
import SwiftUI

struct LibraryScreen: View {
    @Environment(PodcastsModel.self) private var podcastsModel

    var isActive: Bool = true

    @Environment(\.profileSession) private var profileSession
    @Environment(EnveEngine.self) private var engine
    @Environment(\.hearth) private var hearth
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.mantelInset) private var mantelInset

    @Environment(LibraryModel.self) private var model
    @State private var searchText = ""
    @State private var searchExpanded = false
    @FocusState private var searchFocused: Bool
    @State private var showFilesImport = false
    @State private var showAddSource = false
    @State private var showWebImport = false
    @State private var showOPDSCatalog = false
    @State private var opdsCatalogConnectionId: UUID?
    @State private var showLibraryControls = false
    @State private var collectionSelection: LibraryCollectionSelection?
    @State private var destination: LibraryDestination?
    @State private var visibleScopeRefreshInProgress = false
    @State private var showPositionScanner = false
    #if os(iOS)
    @State private var showBookClubs = false
    #endif
    @State private var detailSplit = BookDetailSplitState()
    #if DEBUG
    @State private var didPresentDebugCollectionSelection = false
    @State private var didPresentDebugLibraryControls = false
    #endif
    @AppStorage("library.gridColumns") private var gridColumns = 0


    var body: some View {
        BookDetailSplit(state: detailSplit) {
            GeometryReader { geo in
                let contentWidth = HearthAdaptive.contentWidth(for: geo.size.width, maximum: HearthAdaptive.wideReadableWidth)
                ScrollView {
                    VStack(alignment: .leading, spacing: 12) {
                        header(width: contentWidth)
                        scopeRow
                        if let failure = refreshFailure {
                            refreshFailureNotice(failure)
                        }
                        controlsRow
                        if model.remoteFacet == nil, !model.nameFilters.isEmpty {
                            nameFilterRow
                        }
                        if !model.isSearchActive {
                            facetRow
                        }
                        content(width: contentWidth)
                    }
                    .hearthReadableFrame(width: geo.size.width, maximum: HearthAdaptive.wideReadableWidth)
                    .padding(.top, 8)

                    .padding(.bottom, mantelInset + (model.isSelecting ? 76 : 80))
                }
                .scrollIndicators(.hidden)
                .scrollDismissesKeyboard(.interactively)
                .refreshable {
                    await refreshVisibleLibraryScope()
                }
            }
            .overlay(alignment: .bottom) {
                if model.isSelecting {
                    LibrarySelectionBar(model: model) { books in
                        guard !books.isEmpty else { return }
                        collectionSelection = LibraryCollectionSelection(books: books)
                    }
                    .padding(.bottom, mantelInset + 10)
                } else {
                    HearthFloatingSearch(
                        text: $searchText,
                        expanded: $searchExpanded,
                        focused: $searchFocused,
                        restInset: mantelInset - 4,
                        prompt: model.remoteFacet?.searchPrompt ?? "Find a story…"
                    )
                }
            }
        }
        .navigationDestination(for: BrowseSeriesAggregate.self) { aggregate in
            LibrarySeriesDestination(aggregate: aggregate, mediaScope: model.mediaScope, comicFilter: model.comicSeriesFilter)
        }
        .background(HearthBackground())
        .accessibilityIdentifier("library-screen")
        .toolbar(.hidden, for: .navigationBar)
        .navigationDestination(isPresented: $showAddSource) {
            SourcesQuickConnectScreen()
        }
        .navigationDestination(isPresented: $showOPDSCatalog) {
            SourcesOPDSBrowseScreen(connectionId: opdsCatalogConnectionId)
        }
        .navigationDestination(item: $destination) { destination in
            switch destination {
            case .favorites:
                SavedBooksDetailScreen(list: .favorites)
            case .later:
                SavedBooksDetailScreen(list: .later)
            case .collections:
                CollectionsScreen()
            case .discover:
                DiscoverScreen()
            case .settings:
                SettingsScreen(profileSession: profileSession ?? .owner)
            case .bookOrbitScopes(let connectionId):
                BookOrbitSmartScopesScreen(connectionId: connectionId)
            case .bookOrbitDrop(let connectionId):
                BookOrbitBookDropScreen(connectionId: connectionId)
            }
        }
        .sheet(isPresented: $showFilesImport) {
            SourcesFilesScreen(onAdded: { showFilesImport = false })
                .enveEnvironment()
                .hearthPresentationBackground()
        }
        .sheet(isPresented: $showWebImport) {
            SourcesWebImportScreen(onAdded: {
                model.focus(status: .all, media: .all, source: .device)
                model.clearFilters()
                searchText = ""
                model.updateSearch("")
                showWebImport = false
            })
                .enveEnvironment()
                .hearthPresentationBackground()
        }
        .sheet(isPresented: $showLibraryControls) {
            LibraryControlsSheet(model: model)
                .enveEnvironment()
                .hearthPresentationBackground()
                .presentationDetents([.medium, .large])
        }
        .sheet(isPresented: $showPositionScanner) {
            ListeningPositionScanScreen()
                .enveEnvironment()
                .hearthPresentationBackground()
        }
        #if os(iOS)
        .sheet(isPresented: $showBookClubs, onDismiss: {
            (profileSession ?? .owner).clubs?.openQueuedBook(using: engine.playback)
        }) {
            let session = profileSession ?? .owner
            if let clubs = session.clubs {
                ClubsHomeScreen(connections: clubs, session: session)
                    .enveEnvironment(session: session)
                    .hearthPresentationBackground()
            }
        }
        #endif
        .sheet(item: $collectionSelection) { selection in
            CollectionsBatchAddSheet(books: selection.books)
                .enveEnvironment()
                .presentationDetents([.medium, .large])
        }
        .task(id: isActive) {
            guard isActive else { return }
            if model.hasLoaded {
                await model.reload()
            } else {
                await model.bootstrap()
            }
            presentDebugCollectionSelectionIfRequested()
            presentDebugLibraryControlsIfRequested()
            var pendingReload: Task<Void, Never>?
            defer { pendingReload?.cancel() }
            for await _ in engine.library.libraryChanges() {
                pendingReload?.cancel()
                pendingReload = Task {
                    try? await Task.sleep(nanoseconds: 150_000_000)
                    guard !Task.isCancelled else { return }
                    await model.reload()
                }
            }
        }
        .task(id: isActive) {
            guard isActive else { return }
            await engine.sources.refreshLibrarySourceNamesIfNeeded()
        }
        .task(id: isActive) {
            guard isActive else { return }
            for await _ in AppRefreshEvents.stream(
                names: [
                    UnifiedDownloadService.downloadCompletedNotification,
                    .localLibraryUpdated,
                    .preferencesDidChange,
                ],
                debounce: .milliseconds(150)
            ) {
                await model.reload()
            }
        }
        .onChange(of: searchText) { _, newValue in
            if model.remoteFacet == nil {
                model.updateSearch(newValue)
            } else {
                model.updateRemoteFacetSearch(newValue)
            }
        }
        .onChange(of: model.remoteFacet) { old, new in
            // Text typed to find a facet name is not a book search once the directory closes.
            guard old != nil, new == nil, !model.isSearchActive, !searchText.isEmpty else { return }
            searchText = ""
            searchFocused = false
            searchExpanded = false
        }
        .onChange(of: searchFocused) { _, isFocused in

            if !isFocused && searchText.isEmpty {
                searchExpanded = false
            }
        }
    }

    private func header(width: CGFloat) -> some View {
        let effectiveColumns = HearthAdaptive.bookGridCount(width: width, preferred: gridColumns)
        // The cover-size cycle must share the grid's breakpoint, or it loops without ever reaching the list layout.
        let cycleRange = HearthAdaptive.displayCycleRange(for: width)
        let stacked = dynamicTypeSize.isAccessibilitySize
        let layout = stacked
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
            : AnyLayout(HStackLayout(alignment: .top, spacing: 8))
        return layout {
            VStack(alignment: .leading, spacing: 6) {
                Overline("The Reading Room")
                Text("Library")
                    .font(.hearthScreenTitle)
                    .foregroundStyle(hearth.text)
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
                    .accessibilityAddTraits(.isHeader)
            }
            if !stacked {
                Spacer(minLength: 8)
            }
            headerControls(effectiveColumns: effectiveColumns, cycleRange: cycleRange)
        }
        .padding(.horizontal, 24)
    }

    private func headerControls(effectiveColumns: Int, cycleRange: ClosedRange<Int>) -> some View {
        HStack(spacing: 8) {
            if visibleScopeRefreshInProgress {
                ProgressView()
                    .tint(hearth.ember)
                    .frame(minWidth: 44, minHeight: 44)
                    .accessibilityLabel("Refreshing sources")
            }
            if model.isSelecting {
                GlyphButton(
                    systemImage: "checkmark.circle.fill",
                    glyphSize: 16,
                    prominent: true,
                    label: "Done choosing"
                ) {
                    PlatformHaptics.selection()
                    model.toggleSelecting()
                }
            }
            importMenu
            moreMenu(effectiveColumns: effectiveColumns, cycleRange: cycleRange)
        }
        .fixedSize()
    }

    private func moreMenu(effectiveColumns: Int, cycleRange: ClosedRange<Int>) -> some View {
        Menu {
            Button {
                PlatformHaptics.impact(.light)
                Task { await refreshVisibleLibraryScope() }
            } label: {
                Label(
                    visibleScopeRefreshInProgress ? "Refreshing sources" : "Refresh sources",
                    systemImage: "arrow.clockwise"
                )
            }
            .disabled(visibleScopeRefreshInProgress)
            if showsBookControls && !model.isSelecting {
                Button {
                    PlatformHaptics.selection()
                    model.toggleSelecting()
                } label: {
                    Label("Choose books", systemImage: "checkmark.circle")
                }
            }
            Button {
                PlatformHaptics.selection()
                cycleDisplay(effectiveColumns: effectiveColumns, cycleRange: cycleRange)
            } label: {
                Label(displayCycleLabel(effectiveColumns: effectiveColumns, cycleRange: cycleRange), systemImage: displayGlyph)
            }
            Button {
                showPositionScanner = true
            } label: {
                Label("Scan book position", systemImage: "qrcode.viewfinder")
            }
            #if os(iOS)
            if (profileSession ?? .owner).clubs != nil {
                Button { showBookClubs = true } label: { Label("Book Clubs", systemImage: "person.2") }
            }
            #endif
            Divider()
            Button {
                destination = .settings
            } label: {
                Label("Settings", systemImage: "gearshape")
            }
        } label: {
            headerMenuGlyph("ellipsis")
        }
        .accessibilityLabel("More")
        .accessibilityShowsLargeContentViewer()
        .accessibilityIdentifier("library-more-menu")
    }

    private func headerMenuGlyph(_ systemImage: String) -> some View {
        Image(systemName: systemImage)
            .font(.hearthUI(16, weight: .semibold))
            .foregroundStyle(hearth.text)
            .frame(minWidth: 44, minHeight: 44)
            .background {
                HearthChromeBackground(
                    shape: .circle,
                    fill: hearth.bgElevated,
                    stroke: hearth.hairline,
                    tint: hearth.bgElevated
                )
            }
            .contentShape(Rectangle())
    }

    private var showsBookControls: Bool {
        model.isSearchActive || model.facet == .books
    }

    private func refreshVisibleLibraryScope() async {
        guard !visibleScopeRefreshInProgress else { return }
        visibleScopeRefreshInProgress = true
        defer { visibleScopeRefreshInProgress = false }
        await engine.sources.refreshVisibleLibraryScope(model.sourceFilter)
        await engine.sources.refreshLibrarySourceNamesIfNeeded(force: true)
        if model.remoteFacet == nil {
            await model.refreshFromServer()
        } else {
            await model.refreshRemoteFacet()
        }
    }

    private func presentDebugCollectionSelectionIfRequested() {
        #if DEBUG
        let arguments = ProcessInfo.processInfo.arguments
        guard !didPresentDebugCollectionSelection,
            let routeIndex = arguments.firstIndex(of: "-imagineScreen"),
            arguments.indices.contains(routeIndex + 1),
            ["librarybatch", "librarybatchbar"].contains(arguments[routeIndex + 1])
        else { return }
        didPresentDebugCollectionSelection = true
        let books = Array(model.displayBooks.prefix(2))
        guard !books.isEmpty else { return }
        if !model.isSelecting {
            model.toggleSelecting()
        }
        for book in books where !model.isSelected(book) {
            model.toggleSelected(book)
        }
        if arguments[routeIndex + 1] == "librarybatch" {
            collectionSelection = LibraryCollectionSelection(books: books)
        }
        #endif
    }

    private func presentDebugLibraryControlsIfRequested() {
        #if DEBUG
        let arguments = ProcessInfo.processInfo.arguments
        guard !didPresentDebugLibraryControls,
            let routeIndex = arguments.firstIndex(of: "-imagineScreen"),
            arguments.indices.contains(routeIndex + 1),
            arguments[routeIndex + 1] == "libraryfilters"
        else { return }
        didPresentDebugLibraryControls = true
        showLibraryControls = true
        #endif
    }

    private var shelfPresets: [LibraryShelfPreset] {
        var presets = [
            LibraryShelfPreset(title: "Everything", glyph: "books.vertical", status: .all, media: .all),
            LibraryShelfPreset(title: "In progress", glyph: "play.circle", status: .listening, media: .all),
        ]
        if model.readingEnabled {
            presets.append(LibraryShelfPreset(title: "Reading", glyph: "book.pages", status: .reading, media: .ebooks))
        }
        presets.append(LibraryShelfPreset(title: "Downloaded", glyph: "arrow.down.circle", status: .downloaded, media: .all))
        return presets
    }

    private var shelvesMenu: some View {
        let active = shelfPresets.first { isShelfActive(status: $0.status, media: $0.media, source: .all) }
        let narrowed = active.flatMap { $0.status == .all ? nil : $0 }
        return Menu {
            Section {
                ForEach(shelfPresets, id: \.title) { preset in
                    Button {
                        focusShelf(status: preset.status, media: preset.media, source: .all)
                    } label: {
                        Label(preset.title, systemImage: preset.title == active?.title ? "checkmark" : preset.glyph)
                    }
                }
            }
            Section {
                Button {
                    destination = .favorites
                } label: {
                    Label("Favorites", systemImage: "heart")
                }
                Button {
                    destination = .later
                } label: {
                    Label("For Later", systemImage: "bookmark")
                }
                Button {
                    destination = .collections
                } label: {
                    Label("Collections", systemImage: "folder")
                }
                Button {
                    destination = .discover
                } label: {
                    Label("Discover", systemImage: "sparkles")
                }
            }
            if !bookOrbitConnections.isEmpty {
                Section("BookOrbit smart scopes") {
                    ForEach(bookOrbitConnections, id: \.id) { connection in
                        Button {
                            destination = .bookOrbitScopes(connection.id)
                        } label: {
                            Label(connectionLabel(connection), systemImage: "line.3.horizontal.decrease.circle")
                        }
                        .accessibilityIdentifier("library-bookorbit-scopes-\(connection.id.uuidString)")
                    }
                }
            }
        } label: {
            LibraryMenuChip(
                title: narrowed?.title ?? "Shelves",
                systemImage: "books.vertical",
                isActive: narrowed != nil
            )
        }
        .accessibilityLabel("Shelves")
        .accessibilityValue(active?.title ?? "")
        .accessibilityIdentifier("library-shelves-menu")
    }

    private var importMenu: some View {
        Menu {
            Button {
                showWebImport = true
            } label: {
                Label("Import from link", systemImage: "link")
            }
            Button {
                showFilesImport = true
            } label: {
                Label("Import from Files", systemImage: "folder")
            }
            Button {
                openOPDSCatalog()
            } label: {
                Label("Browse an OPDS catalogue", systemImage: "books.vertical")
            }
            Button {
                showAddSource = true
            } label: {
                Label("Add a source", systemImage: "externaldrive.badge.plus")
            }
            if !bookOrbitConnections.isEmpty {
                Section("BookOrbit Book Drop") {
                    ForEach(bookOrbitConnections, id: \.id) { connection in
                        Button {
                            destination = .bookOrbitDrop(connection.id)
                        } label: {
                            Label("Send to \(connectionLabel(connection))", systemImage: "tray.and.arrow.down")
                        }
                        .accessibilityIdentifier("library-bookorbit-drop-\(connection.id.uuidString)")
                    }
                }
            }
        } label: {
            headerMenuGlyph("plus")
        }
        .accessibilityLabel("Add books")
        .accessibilityShowsLargeContentViewer()
    }

    private var displayGlyph: String {
        model.layout == .grid ? "square.grid.3x3" : "list.bullet"
    }

    private func displayCycleLabel(effectiveColumns: Int, cycleRange: ClosedRange<Int>) -> String {
        if model.layout == .list {
            return "Show grid"
        }
        if effectiveColumns >= cycleRange.upperBound {
            return "Show as list"
        }
        return "Cover size, \(effectiveColumns + 1) columns"
    }

    private func cycleDisplay(effectiveColumns: Int, cycleRange: ClosedRange<Int>) {
        if model.layout == .list {
            gridColumns = cycleRange.lowerBound
            model.selectLayout(.grid)
        } else if effectiveColumns >= cycleRange.upperBound {
            model.selectLayout(.list)
        } else {
            gridColumns = min(effectiveColumns + 1, cycleRange.upperBound)
        }
    }

    private var controlsRow: some View {
        let stacked = dynamicTypeSize.isAccessibilitySize || model.resultTotalCount > model.books.count
        let layout = stacked
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
            : AnyLayout(HStackLayout(alignment: .top, spacing: 8))
        let chipLayout = dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
            : AnyLayout(HStackLayout(spacing: 8))
        return layout {
            chipLayout {
                controlChips
            }
            if !stacked {
                Spacer(minLength: 8)
            }
            resultSummary
        }
        .padding(.horizontal, 24)
    }

    @ViewBuilder
    private var controlChips: some View {
        if !model.isSearchActive {
            shelvesMenu
        }
        Button {
            showLibraryControls = true
        } label: {
            LibraryMenuChip(
                title: controlsTitle,
                systemImage: "line.3.horizontal.decrease",
                isActive: model.isNarrowed || !model.usesDefaultSorting
            )
        }
        .accessibilityLabel(controlsTitle)
        .accessibilityIdentifier("library-controls-button")
    }

    @ViewBuilder
    private var resultSummary: some View {
        if model.facet == .books || model.isSearchActive {
            Text(model.resultSummary)
                .font(.hearthCaption.monospacedDigit())
                .foregroundStyle(hearth.textTertiary)
                .lineLimit(1)
                .layoutPriority(-1)
        }
    }

    private var scopeRow: some View {
        let layout = dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 0))
            : AnyLayout(HStackLayout(spacing: 16))
        return layout {
            Menu {
                Button {
                    selectSource(.all)
                } label: {
                    sourceMenuLabel("All sources", isSelected: model.sourceFilter == .all)
                }
                Button {
                    selectSource(.device)
                } label: {
                    sourceMenuLabel("This device", isSelected: model.sourceFilter == .device)
                }
                if !activeConnections.isEmpty {
                    Divider()
                }
                ForEach(activeConnections, id: \.id) { connection in
                    if connection.type == .opds {
                        Button {
                            openOPDSCatalog(connection.id)
                        } label: {
                            Label(connectionLabel(connection), systemImage: "books.vertical")
                        }
                        .accessibilityIdentifier("library-opds-catalog-\(connection.id.uuidString)")
                    } else {
                        Button {
                            selectSource(.connection(connection.id))
                        } label: {
                            sourceMenuLabel(connectionLabel(connection), isSelected: model.sourceFilter == .connection(connection.id))
                        }
                    }
                }
            } label: {
                LibraryScopeMenuLabel(
                    title: sourceFilterTitle,
                    systemImage: "externaldrive.connected.to.line.below",
                    isActive: model.sourceFilter != .all
                )
            }
            .accessibilityLabel("Source")
            .accessibilityValue(sourceFilterTitle)
            .accessibilityIdentifier("library-source-menu")
            libraryMenu
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 24)
    }

    private var libraryMenu: some View {
        Menu {
            libraryMenuContent
        } label: {
            LibraryScopeMenuLabel(
                title: libraryFilterTitle,
                systemImage: "books.vertical",
                isActive: model.sourceFilter.libraryId != nil
            )
        }
        .accessibilityLabel("Library")
        .accessibilityValue(libraryFilterTitle)
        .accessibilityIdentifier("library-library-menu")
    }

    @ViewBuilder
    private var libraryMenuContent: some View {
        if let providerId = model.sourceFilter.providerId,
            let connection = activeConnections.first(where: { $0.id == providerId })
        {
            Button {
                selectSource(.connection(providerId))
            } label: {
                sourceMenuLabel("All in \(connectionLabel(connection))", isSelected: model.sourceFilter == .connection(providerId))
            }
            ForEach(libraries(for: providerId), id: \.uniqueId) { library in
                Button {
                    selectSource(.library(providerId: providerId, libraryId: library.id))
                } label: {
                    sourceMenuLabel(library.name, isSelected: model.sourceFilter == .library(providerId: providerId, libraryId: library.id))
                }
            }
        } else if activeProviderLibraries.isEmpty {
            Text("No server libraries")
        } else {
            ForEach(activeConnections, id: \.id) { connection in
                let libraries = libraries(for: connection.id)
                if !libraries.isEmpty {
                    Section(connectionLabel(connection)) {
                        Button {
                            selectSource(.connection(connection.id))
                        } label: {
                            sourceMenuLabel("All libraries", isSelected: model.sourceFilter == .connection(connection.id))
                        }
                        ForEach(libraries, id: \.uniqueId) { library in
                            Button {
                                selectSource(.library(providerId: connection.id, libraryId: library.id))
                            } label: {
                                sourceMenuLabel(
                                    library.name,
                                    isSelected: model.sourceFilter == .library(providerId: connection.id, libraryId: library.id)
                                )
                            }
                        }
                    }
                }
            }
        }

    }

    private var mediaBinding: Binding<LibraryMediaFilter> {
        Binding(get: { model.media }, set: { model.select($0) })
    }

    private var controlsTitle: String {
        if model.activeFilterCount > 0 {
            return "Filters \(model.activeFilterCount)"
        }
        return model.usesDefaultSorting ? "Filter & Sort" : "Sort: \(model.sort.title)"
    }

    private var sourceSnapshot: LibrarySourceSnapshot {
        engine.sources.librarySourceSnapshot
    }

    private var activeConnections: [LibrarySourceConnectionSummary] {
        sourceSnapshot.connections
    }

    private var bookOrbitConnections: [LibrarySourceConnectionSummary] {
        activeConnections.filter { $0.type == .bookOrbit }
    }

    private var activeProviderLibraries: [LibrarySourceLibrarySummary] {
        sourceSnapshot.libraries
    }

    private var sourceFilterTitle: String {
        switch model.sourceFilter {
        case .all: "All sources"
        case .device: "This device"
        case let .connection(id), let .library(id, _):
            sourceTitle(id)
        }
    }

    private var libraryFilterTitle: String {
        switch model.sourceFilter {
        case let .library(providerId, libraryId):
            libraries(for: providerId).first { $0.id == libraryId }?.name ?? "Library"
        case .connection:
            "All libraries"
        case .all:
            "All libraries"
        case .device:
            "Device"
        }
    }

    private func sourceTitle(_ id: UUID) -> String {
        activeConnections.first { $0.id == id }.map(connectionLabel) ?? "Source"
    }

    private func connectionLabel(_ connection: LibrarySourceConnectionSummary) -> String {
        guard let username = connection.username?.trimmingCharacters(in: .whitespaces), !username.isEmpty,
            activeConnections.contains(where: { $0.id != connection.id && $0.name == connection.name })
        else { return connection.name }
        return "\(connection.name) · \(username)"
    }

    private func libraries(for providerId: UUID) -> [LibrarySourceLibrarySummary] {
        activeProviderLibraries
            .filter { $0.providerId == providerId }
            .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    }

    private func sourceMenuLabel(_ title: String, isSelected: Bool) -> Label<Text, Image> {
        Label(title, systemImage: isSelected ? "checkmark.circle.fill" : "circle")
    }

    private func selectSource(_ source: LibrarySourceFilter) {
        PlatformHaptics.selection()
        model.select(source)
    }

    private func openOPDSCatalog(_ connectionId: UUID? = nil) {
        PlatformHaptics.selection()
        opdsCatalogConnectionId = connectionId
        showOPDSCatalog = true
    }

    private func focusShelf(
        status: LibraryStatusFilter,
        media: LibraryMediaFilter,
        source: LibrarySourceFilter,
        facet: LibraryFacet = .books
    ) {
        PlatformHaptics.selection()
        model.focus(status: status, media: media, source: source, facet: facet)
    }

    private func isShelfActive(
        status: LibraryStatusFilter,
        media: LibraryMediaFilter,
        source: LibrarySourceFilter,
        facet: LibraryFacet = .books
    ) -> Bool {
        let media = !model.readingEnabled && (media == .ebooks || media == .comics) ? .all : media
        return model.status == status && model.media == media && model.sourceFilter == source && model.facet == facet
    }

    private var facetRow: some View {
        ScrollView(.horizontal) {
            HStack(spacing: 24) {
                ForEach(model.availableFacets, id: \.self) { facet in
                    Button {
                        PlatformHaptics.selection()
                        model.select(facet)
                    } label: {
                        VStack(spacing: 5) {
                            Overline(model.title(for: facet), color: model.facet == facet ? hearth.ember : nil)
                            Capsule()
                                .fill(model.facet == facet ? hearth.ember : .clear)
                                .frame(width: 22, height: 2)
                        }
                        .frame(minHeight: 44)
                    }
                    .buttonStyle(PressableStyle())
                    .frame(minHeight: 45)
                    .contentShape(Rectangle())
                }
            }
            .padding(.horizontal, 24)
        }
        .scrollIndicators(.hidden)
        .hearthHorizontalEdgeFade()
    }

    @ViewBuilder
    private func content(width: CGFloat) -> some View {
        if let message = model.searchAttribution {
            quietNote(message)
        }
        if let notice = model.localScopeNotice {
            Text(notice)
                .font(.hearthCaption)
                .foregroundStyle(hearth.textTertiary)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 24)
                .accessibilityIdentifier("library-local-scope-notice")
        }
        if !model.hasLoaded {
            loadingStacks
        } else if let facet = model.remoteFacet {
            remoteFacetContent(facet)
        } else if let remote = model.remoteCatalog {
            remoteCatalogContent(remote, width: width)
        } else if model.totalLibraryCount == 0 && !model.isSearchActive {
            if model.searchAttribution == nil && refreshFailure == nil {
                emptyLibrary
            }
        } else if model.isSearchActive {
            if model.displayBooks.isEmpty {
                if model.searchAttribution == nil {
                    quietNote("Nothing answers to that name.")
                }
            } else {
                bookResults(width: width)
            }
        } else {
            switch model.facet {
            case .books:
                if model.media == .podcasts {
                    browseShowsLink
                }
                if model.displayBooks.isEmpty {
                    if model.status == .downloaded {
                        downloadsEmpty
                    } else if model.isNarrowed {
                        filteredEmpty
                    } else {
                        quietNote("Nothing here yet.")
                    }
                } else {
                    bookResults(width: width)
                }
            case .series:
                if !model.loadedAggregateFacets.contains(.series) {
                    loadingStacks
                } else if model.seriesAggregates.isEmpty {
                    quietNote("No series shelved yet.")
                } else if model.layout == .grid {
                    let spec = browseGridSpec(width: width)
                    LazyVGrid(columns: spec.columns, spacing: 20) {
                        ForEach(model.seriesAggregates, id: \.id) { aggregate in
                            LibrarySeriesGridCell(
                                aggregate: aggregate,
                                mediaScope: model.mediaScope,
                                width: spec.cellWidth,
                                comicFilter: model.comicSeriesFilter
                            )
                        }
                    }
                    .padding(.horizontal, spec.padding)
                } else {
                    LazyVStack(spacing: 18) {
                        ForEach(model.seriesAggregates, id: \.id) { aggregate in
                            LibrarySeriesRow(aggregate: aggregate, mediaScope: model.mediaScope, comicFilter: model.comicSeriesFilter)
                        }
                    }
                    .padding(.horizontal, 24)
                }
            case .authors:
                if !model.loadedAggregateFacets.contains(.authors) {
                    loadingStacks
                } else if model.authorAggregates.isEmpty {
                    quietNote("No authors on the shelves yet.")
                } else if model.layout == .grid {
                    let spec = browseGridSpec(width: width)
                    LazyVGrid(columns: spec.columns, spacing: 20) {
                        ForEach(model.authorAggregates, id: \.name) { aggregate in
                            LibraryAuthorGridCell(aggregate: aggregate, mediaScope: model.mediaScope, width: spec.cellWidth)
                        }
                    }
                    .padding(.horizontal, spec.padding)
                } else {
                    LazyVStack(spacing: 18) {
                        ForEach(model.authorAggregates, id: \.name) { aggregate in
                            LibraryAuthorRow(aggregate: aggregate, mediaScope: model.mediaScope)
                        }
                    }
                    .padding(.horizontal, 24)
                }
            case .narrators:
                if !model.loadedAggregateFacets.contains(.narrators) {
                    loadingStacks
                } else if model.narratorAggregates.isEmpty {
                    quietNote("No narrators on record yet.")
                } else if model.layout == .grid {
                    let spec = browseGridSpec(width: width)
                    LazyVGrid(columns: spec.columns, spacing: 20) {
                        ForEach(model.narratorAggregates, id: \.name) { aggregate in
                            LibraryNarratorGridCell(aggregate: aggregate, mediaScope: model.mediaScope, width: spec.cellWidth)
                        }
                    }
                    .padding(.horizontal, spec.padding)
                } else {
                    LazyVStack(spacing: 18) {
                        ForEach(model.narratorAggregates, id: \.name) { aggregate in
                            LibraryNarratorRow(aggregate: aggregate, mediaScope: model.mediaScope)
                        }
                    }
                    .padding(.horizontal, 24)
                }
            case .genres:
                if !model.loadedAggregateFacets.contains(.genres) {
                    loadingStacks
                } else if model.genreAggregates.isEmpty {
                    quietNote("No genres on record yet.")
                } else if model.layout == .grid {
                    let spec = browseGridSpec(width: width)
                    LazyVGrid(columns: spec.columns, spacing: 20) {
                        ForEach(model.genreAggregates, id: \.name) { aggregate in
                            LibraryGenreGridCell(aggregate: aggregate, width: spec.cellWidth) {
                                await model.books(forGenre: aggregate)
                            }
                        }
                    }
                    .padding(.horizontal, spec.padding)
                } else {
                    LazyVStack(spacing: 12) {
                        ForEach(model.genreAggregates, id: \.name) { aggregate in
                            LibraryGenreRow(aggregate: aggregate) {
                                await model.books(forGenre: aggregate)
                            }
                        }
                    }
                    .padding(.horizontal, 24)
                }
            case .shows:
                showsContent
            }
        }
    }

    @ViewBuilder
    private func bookResults(width: CGFloat) -> some View {

        if model.layout == .grid {
            LibraryBookGrid(
                books: model.displayBooks,
                width: width,
                columns: gridColumns,
                onBookAppear: { model.loadNextPageIfNeeded(currentBookId: $0.uniqueId) },
                onHide: { model.hide($0) },
                workRefFor: { model.consolidatedWork(for: $0) },
                isDownloaded: { model.isDownloaded($0) },
                isSelecting: model.isSelecting,
                isSelected: { model.isSelected($0) },
                onToggleSelect: { model.toggleSelected($0) },
                onOpen: detailSplit.openHandler
            )
        } else {
            LazyVStack(spacing: 14) {
                ForEach(model.displayBooks, id: \.uniqueId) { book in
                    LibraryBookRow(
                        book: book,
                        workRef: model.consolidatedWork(for: book),
                        isDownloaded: model.isDownloaded(book),
                        isSelecting: model.isSelecting,
                        isSelected: model.isSelected(book),
                        onToggleSelect: { model.toggleSelected($0) },
                        onHide: { model.hide($0) },
                        onOpen: detailSplit.openHandler
                    )
                    .onAppear { model.loadNextPageIfNeeded(currentBookId: book.uniqueId) }
                }
            }
            .padding(.horizontal, 24)
        }
    }

    @ViewBuilder
    private func remoteCatalogContent(_ state: LibraryRemoteCatalogState, width: CGFloat) -> some View {
        switch state {
        case .loading:
            loadingStacks
        case .loaded(let hasMore):
            remoteIssuesNotice
            let filters = model.nameFilters
            if filters.count == 1, let series = filters.first, series.facet == .series,
                !model.isSearchActive, model.media != .comics {
                SeriesDownloadButton(
                    aggregate: BrowseSeriesAggregate(
                        name: series.value, bookCount: 0, representativeThumb: nil,
                        providerId: model.sourceFilter.providerId, libraryId: model.sourceFilter.libraryId
                    ),
                    mediaScope: model.mediaScope
                )
                .padding(.horizontal, 24)
            }
            if model.displayBooks.isEmpty {
                if !hasMore {
                    if model.isNarrowed && !model.isSearchActive {
                        filteredEmpty
                    } else {
                        quietNote(model.isSearchActive ? "Nothing answers to that name." : "Nothing here yet.")
                    }
                }
            } else {
                bookResults(width: width)
            }
            remotePageFooter(hasMore: hasMore)
        case .onDeviceOnly:
            remoteCatalogNotice(
                title: "Server unavailable",
                systemImage: "wifi.slash",
                message: "Showing books downloaded to this device."
            )
            if model.displayBooks.isEmpty {
                quietNote(model.isSearchActive ? "No downloaded book answers to that name." : "No downloads from this source.")
            } else {
                bookResults(width: width)
            }
        case .failed(let message):
            remoteCatalogNotice(
                title: "Couldn't load this source",
                systemImage: "exclamationmark.triangle",
                message: message
            )
        }
    }

    @ViewBuilder
    private func remoteFacetContent(_ facet: RemoteCatalogFacet) -> some View {
        if let error = model.remoteFacetError {
            remoteCatalogNotice(
                title: "Some sources are unavailable",
                systemImage: "exclamationmark.triangle",
                message: error
            ) {
                Task { await model.refreshRemoteFacet() }
            }
        }
        if model.remoteFacetHasMore {
            Text(model.remoteFacetSearch.isEmpty || facet == .genre ? facet.moreNote : facet.narrowNote)
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 24)
                .padding(.top, 4)
                .accessibilityIdentifier("library-remote-facet-more-note")
        }
        if model.isLoadingRemoteFacet {
            loadingStacks
        } else if model.remoteFacetValues.isEmpty {
            if model.remoteFacetError == nil, !model.canLoadMoreRemoteFacet {
                quietNote(model.remoteFacetSearch.isEmpty ? facet.emptyNote : "Nothing answers to that name.")
            }
        } else {
            LazyVStack(spacing: 0) {
                ForEach(model.remoteFacetValues, id: \.self) { value in
                    Button {
                        PlatformHaptics.selection()
                        model.selectRemoteFacetValue(value, facet: facet)
                    } label: {
                        HStack(spacing: 12) {
                            Text(value)
                                .font(.hearthUI(16, weight: .medium))
                                .foregroundStyle(hearth.text)
                                .multilineTextAlignment(.leading)
                            Spacer(minLength: 8)
                            Image(systemName: "chevron.right")
                                .font(.hearthUI(12, weight: .semibold))
                                .foregroundStyle(hearth.textTertiary)
                        }
                        .frame(minHeight: 48)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(PressableStyle())
                    .accessibilityHint("Shows matching books")
                    Rectangle()
                        .fill(hearth.hairline)
                        .frame(height: 1)
                }
            }
            .padding(.horizontal, 24)
            .accessibilityIdentifier("library-remote-facet-list")
        }
        if !model.isLoadingRemoteFacet {
            remoteFacetFooter
        }
    }

    @ViewBuilder
    private var remoteFacetFooter: some View {
        if model.isLoadingMoreRemoteFacet {
            ProgressView()
                .tint(hearth.ember)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 16)
                .accessibilityLabel("Loading more names")
                .accessibilityIdentifier("library-remote-facet-loading-more")
        } else if let error = model.remoteFacetPageError {
            VStack(spacing: 10) {
                Text(error)
                    .font(.hearthUI(14))
                    .foregroundStyle(hearth.textSecondary)
                    .multilineTextAlignment(.center)
                if model.canLoadMoreRemoteFacet {
                    Button("Try again") { model.loadMoreRemoteFacet() }
                        .buttonStyle(.bordered)
                        .tint(hearth.ember)
                }
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 16)
            .padding(.horizontal, 24)
            .accessibilityIdentifier("library-remote-facet-page-error")
        } else if model.canLoadMoreRemoteFacet {
            Button("Load more") { model.loadMoreRemoteFacet() }
                .buttonStyle(.bordered)
                .tint(hearth.ember)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 16)
                .accessibilityIdentifier("library-remote-facet-load-more")
        }
    }

    private var nameFilterRow: some View {
        ScrollView(.horizontal) {
            HStack(spacing: 8) {
                ForEach(model.nameFilters, id: \.self) { filter in
                    Button {
                        PlatformHaptics.selection()
                        model.remove(filter)
                    } label: {
                        HStack(spacing: 6) {
                            Text("\(filter.facet.filterLabel): \(filter.value)")
                                .font(.hearthUI(14, weight: .semibold))
                                .lineLimit(1)
                            Image(systemName: "xmark")
                                .font(.hearthUI(10, weight: .bold))
                        }
                        .foregroundStyle(hearth.ember)
                        .padding(.horizontal, 14)
                        .frame(minHeight: 44)
                        .background {
                            HearthChromeBackground(
                                shape: .capsule,
                                fill: hearth.bgElevated,
                                stroke: hearth.ember.opacity(0.35),
                                tint: hearth.bgElevated
                            )
                        }
                    }
                    .buttonStyle(PressableStyle())
                    .accessibilityLabel("\(filter.facet.filterLabel), \(filter.value)")
                    .accessibilityHint("Removes this filter")
                }
            }
            .padding(.horizontal, 24)
        }
        .scrollIndicators(.hidden)
        .hearthHorizontalEdgeFade()
        .accessibilityIdentifier("library-name-filters")
    }

    @ViewBuilder
    private func remotePageFooter(hasMore: Bool) -> some View {
        if model.isLoadingRemotePage {
            ProgressView()
                .tint(hearth.ember)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 16)
                .accessibilityLabel("Loading more books")
        } else if let error = model.remotePageError {
            VStack(spacing: 10) {
                Text(error)
                    .font(.hearthUI(14))
                    .foregroundStyle(hearth.textSecondary)
                    .multilineTextAlignment(.center)
                Button("Try again") { model.loadMoreRemote() }
                    .buttonStyle(.bordered)
                    .tint(hearth.ember)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 16)
            .padding(.horizontal, 24)
            .accessibilityIdentifier("library-remote-page-error")
        } else if hasMore {
            Button("Load more") { model.loadMoreRemote() }
                .buttonStyle(.bordered)
                .tint(hearth.ember)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 16)
                .accessibilityIdentifier("library-remote-load-more")
        }
    }

    @ViewBuilder
    private var remoteIssuesNotice: some View {
        if !model.remoteIssues.isEmpty {
            remoteCatalogNotice(
                title: "Some sources are unavailable",
                systemImage: "exclamationmark.triangle",
                message: model.remoteIssues.map { issue in
                    issue.message.map { "\(issue.sourceName): \($0)" }
                        ?? "\(issue.sourceName) couldn't be reached. Showing its downloads."
                }
                .joined(separator: "\n")
            )
        }
    }

    private func remoteCatalogNotice(
        title: String, systemImage: String, message: String, retry: (() -> Void)? = nil
    ) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Label(title, systemImage: systemImage)
                .font(.hearthUI(15, weight: .semibold))
                .foregroundStyle(hearth.text)
            Text(message)
                .font(.hearthUI(14))
                .foregroundStyle(hearth.textSecondary)
            Button("Retry") {
                if let retry {
                    retry()
                } else {
                    Task { await model.refreshFromServer() }
                }
            }
            .buttonStyle(.bordered)
            .tint(hearth.ember)
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background {
            HearthChromeBackground(
                shape: .rounded(16), fill: hearth.bgElevated,
                stroke: hearth.hairline, tint: hearth.bgElevated
            )
        }
        .padding(.horizontal, 24)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("library-remote-catalog-notice")
    }

    private func browseGridSpec(width: CGFloat) -> (columns: [GridItem], cellWidth: CGFloat, padding: CGFloat) {
        let count = HearthAdaptive.bookGridCount(width: width, preferred: gridColumns)
        let spacing: CGFloat = HearthAdaptive.isWide(width) ? 18 : 12
        let padding = HearthAdaptive.horizontalPadding(for: width)
        let cellWidth = max((width - padding * 2 - CGFloat(count - 1) * spacing) / CGFloat(count), 72)
        return (Array(repeating: GridItem(.flexible(), spacing: spacing, alignment: .top), count: count), cellWidth, padding)
    }

    private var showsContent: some View {
        let podcasts = podcastsModel
        return VStack(alignment: .leading, spacing: 18) {
            browseShowsLink
            if podcasts.isLoading && podcasts.playableShows.isEmpty {
                HStack(spacing: 10) {
                    ProgressView()
                        .tint(hearth.ember)
                    Text("Gathering the feeds…")
                        .font(.hearthBody)
                        .foregroundStyle(hearth.textSecondary)
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 40)
            } else if podcasts.playableShows.isEmpty {
                quietNote("No shows on the shelf yet.")
            } else {
                LazyVStack(spacing: 18) {
                    ForEach(podcasts.playableShows, id: \.id) { show in
                        LibraryShowRow(show: show)
                    }
                }
                .padding(.horizontal, 24)
            }
        }
    }

    private var browseShowsLink: some View {
        NavigationLink {
            PodcastBrowseScreen()
        } label: {
            HStack(spacing: 12) {
                Image(systemName: "sparkle.magnifyingglass")
                    .font(.hearthUI(15, weight: .medium))
                    .foregroundStyle(hearth.ember)
                Text("Browse shows")
                    .font(.hearthUI(15, weight: .medium))
                    .foregroundStyle(hearth.text)
                Spacer()
                Image(systemName: "chevron.right")
                    .font(.hearthUI(12, weight: .semibold))
                    .foregroundStyle(hearth.textTertiary)
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 13)
            .background {
                HearthChromeBackground(
                    shape: .rounded(16),
                    fill: hearth.bgElevated,
                    stroke: hearth.hairline,
                    tint: hearth.bgElevated
                )
            }
        }
        .buttonStyle(PressableStyle())
        .padding(.horizontal, 24)
    }

    private var refreshFailure: LibraryRefreshFailure? {
        engine.library.refreshFailure(for: model.sourceFilter)
    }

    private func refreshFailureNotice(_ failure: LibraryRefreshFailure) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Label("Library refresh failed", systemImage: "exclamationmark.triangle")
                .font(.hearthUI(15, weight: .semibold))
                .foregroundStyle(hearth.text)
            Text(failure.message)
                .font(.hearthUI(14))
                .foregroundStyle(hearth.textSecondary)
            if model.totalLibraryCount > 0 {
                Text("Your saved library is still available.")
                    .font(.hearthUI(14))
                    .foregroundStyle(hearth.textSecondary)
            }
            Button("Retry") {
                Task { await refreshVisibleLibraryScope() }
            }
            .buttonStyle(.bordered)
            .tint(hearth.ember)
            .disabled(engine.library.isRefreshing)
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background {
            HearthChromeBackground(
                shape: .rounded(16), fill: hearth.bgElevated,
                stroke: hearth.hairline, tint: hearth.bgElevated
            )
        }
        .padding(.horizontal, 24)
        .accessibilityIdentifier("library-refresh-failure")
    }

    private var loadingStacks: some View {
        VStack(spacing: 16) {
            ProgressView()
                .tint(hearth.ember)
            Text("Walking the stacks…")
                .font(.hearthBody)
                .foregroundStyle(hearth.textSecondary)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 56)
    }

    private func quietNote(_ text: String) -> some View {
        Text(text)
            .font(.hearthBody)
            .foregroundStyle(hearth.textSecondary)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 56)
    }

    @ViewBuilder
    private var downloadsEmpty: some View {
        if model.hasAdditionalDownloadFilters {
            filterEmpty(
                title: "No downloads match these filters.",
                message: "Clear the other filters to see all downloaded books.",
                actionTitle: "Show all downloads"
            ) {
                model.clearAdditionalDownloadFilters()
            }
        } else {
            filterEmpty(
                title: "No downloaded books yet.",
                message: "Open a book and tap Download to keep it on this device.",
                actionTitle: "Show all books",
                action: model.clearFilters
            )
        }
    }

    private var filteredEmpty: some View {
        filterEmpty(
            title: "Nothing matches this filter.",
            message: "Your shelves aren't empty. A filter is just hiding them.",
            actionTitle: "Show everything",
            action: model.clearFilters
        )
    }

    private func filterEmpty(title: String, message: String, actionTitle: String, action: @escaping () -> Void) -> some View {
        VStack(spacing: 16) {
            Text(title)
                .font(.hearthDisplay(22))
                .foregroundStyle(hearth.text)
                .multilineTextAlignment(.center)
            Text(message)
                .font(.hearthUI(14))
                .foregroundStyle(hearth.textSecondary)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
            QuietButton(title: actionTitle, systemImage: "line.3.horizontal.decrease.circle") {
                action()
                PlatformHaptics.selection()
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.horizontal, 40)
        .padding(.vertical, 64)
    }

    private var emptyLibrary: some View {
        VStack(spacing: 18) {
            Text("The stacks are empty.")
                .font(.hearthDisplay(24))
                .foregroundStyle(hearth.text)
            NavigationLink {
                SourcesQuickConnectScreen()
            } label: {
                HStack(spacing: 7) {
                    Image(systemName: "plus")
                        .font(.hearthUI(14, weight: .medium))
                    Text("Add a source")
                        .font(.hearthUI(15, weight: .medium))
                }
                .foregroundStyle(hearth.text)
                .padding(.horizontal, 18)
                .padding(.vertical, 12)
                .background {
                    HearthChromeBackground(
                        shape: .capsule,
                        fill: hearth.bgElevated,
                        stroke: hearth.hairline,
                        tint: hearth.bgElevated
                    )
                }
            }
            .buttonStyle(PressableStyle())
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 72)
    }
}

private extension RemoteCatalogFacet {
    var filterLabel: String {
        switch self {
        case .author: "Author"
        case .narrator: "Narrator"
        case .series: "Series"
        case .genre: "Genre"
        }
    }

    var searchPrompt: String {
        switch self {
        case .author: "Find an author…"
        case .narrator: "Find a narrator…"
        case .series: "Find a series…"
        case .genre: "Find a genre…"
        }
    }

    var emptyNote: String {
        switch self {
        case .author: "No authors on the shelves yet."
        case .narrator: "No narrators on record yet."
        case .series: "No series shelved yet."
        case .genre: "No genres on record yet."
        }
    }

    var moreNote: String {
        self == .genre
            ? "Search to find more genres."
            : "Silo limits this list. Search from the start of a name to find more."
    }

    var narrowNote: String {
        switch self {
        case .author: "More authors match. Keep typing to narrow the list."
        case .narrator: "More narrators match. Keep typing to narrow the list."
        case .series: "More series match. Keep typing to narrow the list."
        case .genre: "More genres match. Keep typing to narrow the list."
        }
    }
}

private struct LibraryCollectionSelection: Identifiable {
    let id = UUID()
    let books: [Book]
}

private enum LibraryDestination: Hashable {
    case favorites
    case later
    case collections
    case discover
    case settings
    case bookOrbitScopes(UUID)
    case bookOrbitDrop(UUID)
}

private struct LibraryShelfPreset {
    let title: String
    let glyph: String
    let status: LibraryStatusFilter
    let media: LibraryMediaFilter
}

private struct LibraryScopeMenuLabel: View {
    let title: String
    let systemImage: String
    var isActive: Bool

    @Environment(\.hearth) private var hearth
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        HStack(spacing: 7) {
            Image(systemName: systemImage)
                .font(.hearthUI(13, weight: .semibold))
                .foregroundStyle(isActive ? hearth.ember : hearth.textTertiary)
            Text(title)
                .font(.hearthUI(15, weight: .semibold))
                .foregroundStyle(hearth.text)
                .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
                .multilineTextAlignment(.leading)
            Image(systemName: "chevron.down")
                .font(.hearthUI(9, weight: .semibold))
                .foregroundStyle(hearth.textTertiary)
        }
        .frame(minHeight: 44)
        .contentShape(Rectangle())
    }
}

struct HearthFloatingSearch: View {
    @Binding var text: String
    @Binding var expanded: Bool
    var focused: FocusState<Bool>.Binding

    let restInset: CGFloat
    var prompt = "Find a story…"

    @Environment(\.hearth) private var hearth

    var body: some View {
        HStack(spacing: 0) {
            if expanded {
                field
            } else {
                Spacer(minLength: 0)
                glass
            }
        }
        // Keep the open field reachable from the trailing edge on wide canvases instead of spanning them.
        .frame(maxWidth: 680)
        .frame(maxWidth: .infinity, alignment: .trailing)
        .padding(.horizontal, 20)

        .padding(.bottom, restInset)
        .animation(.spring(response: 0.34, dampingFraction: 0.86), value: expanded)
    }

    private var glass: some View {
        Button {
            expanded = true
        } label: {
            Image(systemName: "magnifyingglass")
                .font(.system(size: 19 * Hearth.visionFactor, weight: .semibold))
                .foregroundStyle(hearth.ember)
                .frame(width: 54, height: 54)
                .background {
                    HearthChromeBackground(
                        shape: .circle,
                        fill: hearth.bgElevated,
                        stroke: hearth.hairline,
                        tint: hearth.ember
                    )
                }
                .shadow(color: .black.opacity(hearth.isInk ? 0.55 : 0.18), radius: 12, y: 4)
        }
        .buttonStyle(PressableStyle())
        .accessibilityLabel("Search the library")
        .accessibilityShowsLargeContentViewer()
        .transition(.scale.combined(with: .opacity))
    }

    private var field: some View {
        HStack(spacing: 11) {
            Image(systemName: "magnifyingglass")
                .font(.hearthUI(16, weight: .medium))
                .foregroundStyle(hearth.textTertiary)
            ZStack(alignment: .leading) {
                if text.isEmpty {
                    Text(prompt)
                        .font(.hearthDisplay(19, weight: .regular))
                        .italic()
                        .foregroundStyle(hearth.textTertiary)
                }
                TextField("", text: $text)
                    .font(.hearthDisplay(19, weight: .regular))
                    .foregroundStyle(hearth.text)
                    .focused(focused)
                    .submitLabel(.search)
                    .autocorrectionDisabled()
                    .textInputAutocapitalization(.never)
                    .onSubmit { focused.wrappedValue = false }
            }
            Button {
                text = ""
                focused.wrappedValue = false
                expanded = false
            } label: {
                Image(systemName: "xmark.circle.fill")
                    .font(.hearthUI(17))
                    .foregroundStyle(hearth.textTertiary)
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Close search")
        }
        .padding(.leading, 16)
        .padding(.trailing, 4)
        .padding(.vertical, 3)
        .background {
            HearthChromeBackground(
                shape: .capsule,
                fill: hearth.bgElevated,
                stroke: hearth.hairline,
                tint: hearth.bgElevated
            )
            .contentShape(Capsule())
        }
        .shadow(color: .black.opacity(hearth.isInk ? 0.55 : 0.18), radius: 14, y: 4)
        .transition(.move(edge: .trailing).combined(with: .opacity))
        .onAppear { focused.wrappedValue = true }
    }
}

struct LibraryMenuChip: View {
    let title: String
    var systemImage: String? = nil
    var isActive: Bool
    @Environment(\.hearth) private var hearth
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        HStack(spacing: 6) {
            if let systemImage {
                Image(systemName: systemImage)
                    .font(.hearthUI(12, weight: .semibold))
            }
            Text(title)
                .font(.hearthUI(14, weight: isActive ? .semibold : .medium))
            Image(systemName: "chevron.down")
                .font(.hearthUI(9, weight: .semibold))
        }
        .fixedSize(horizontal: !dynamicTypeSize.isAccessibilitySize, vertical: true)
        .foregroundStyle(isActive ? hearth.ember : hearth.textSecondary)
        .padding(.horizontal, 14)
        .padding(.vertical, 8)
        .frame(minHeight: 44)
        .background {
            HearthChromeBackground(
                shape: .capsule,
                fill: hearth.bgElevated,
                stroke: isActive ? hearth.ember.opacity(0.35) : hearth.hairline,
                tint: hearth.bgElevated
            )
        }
    }
}

private struct LibraryControlsSheet: View {
    let model: LibraryModel
    @State private var filterSearch = ""
    @State private var filterOptionsRetry = 0

    @Environment(\.dismiss) private var dismiss
    @Environment(\.hearth) private var hearth

    private let columns = [
        GridItem(.adaptive(minimum: 132), spacing: 8, alignment: .leading)
    ]

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                HStack(alignment: .firstTextBaseline) {
                    VStack(alignment: .leading, spacing: 6) {
                        Overline("Library")
                        Text("Filter & Sort")
                            .font(.hearthDisplay(28))
                            .foregroundStyle(hearth.text)
                    }
                    Spacer()
                    Button("Done") { dismiss() }
                        .font(.hearthUI(15, weight: .semibold))
                        .foregroundStyle(hearth.ember)
                }

                controlSection("Sort priority") {
                    VStack(spacing: 8) {
                        ForEach(Array(model.sortDescriptors.enumerated()), id: \.element.field) { index, descriptor in
                            LibrarySortPriorityRow(
                                index: index,
                                descriptor: descriptor,
                                canMoveUp: index > 0,
                                canMoveDown: index < model.sortDescriptors.count - 1,
                                onDirection: { direction in
                                    PlatformHaptics.selection()
                                    model.select(direction, for: descriptor.field)
                                },
                                onMoveUp: {
                                    PlatformHaptics.selection()
                                    model.moveSortUp(descriptor.field)
                                },
                                onMoveDown: {
                                    PlatformHaptics.selection()
                                    model.moveSortDown(descriptor.field)
                                },
                                onRemove: {
                                    PlatformHaptics.selection()
                                    model.removeSort(descriptor.field)
                                }
                            )
                        }
                        if model.sortDescriptors.isEmpty {
                            Text("Default order: recently added, newest first.")
                                .font(.hearthUI(14))
                                .foregroundStyle(hearth.textSecondary)
                                .frame(maxWidth: .infinity, alignment: .leading)
                        }
                    }
                }

                let availableSorts = LibrarySort.allCases.filter { sort in
                    !model.sortDescriptors.contains(where: { $0.field == sort })
                }
                if !availableSorts.isEmpty {
                    controlSection("Add sort") {
                        LazyVGrid(columns: columns, alignment: .leading, spacing: 8) {
                            ForEach(availableSorts, id: \.self) { sort in
                                LibraryControlPill(
                                    title: sort.title,
                                    systemImage: "plus",
                                    isSelected: false
                                ) {
                                    PlatformHaptics.selection()
                                    model.addSort(sort)
                                }
                            }
                        }
                    }
                }

                if !model.sortDescriptors.isEmpty {
                    controlSection("Primary direction") {
                        HStack(spacing: 8) {
                            ForEach(LibrarySortDirection.allCases, id: \.self) { direction in
                                LibraryControlPill(
                                    title: direction.title,
                                    systemImage: direction.glyph,
                                    isSelected: model.sortDirection == direction
                                ) {
                                    PlatformHaptics.selection()
                                    model.select(direction)
                                }
                            }
                        }
                    }
                }

                controlSection("Status") {
                    LazyVGrid(columns: columns, alignment: .leading, spacing: 8) {
                        ForEach(model.availableStatusFilters, id: \.self) { status in
                            LibraryControlPill(
                                title: status.title,
                                isSelected: model.status == status
                            ) {
                                PlatformHaptics.selection()
                                model.select(status)
                            }
                        }
                    }
                }

                controlSection("Media") {
                    LazyVGrid(columns: columns, alignment: .leading, spacing: 8) {
                        ForEach(model.availableMediaFilters, id: \.self) { media in
                            LibraryControlPill(
                                title: media.title,
                                isSelected: model.media == media
                            ) {
                                PlatformHaptics.selection()
                                model.select(media)
                            }
                        }
                    }
                }

                if model.usesServerFilterOptions {
                    Text(model.usesServerCatalogFilters
                        ? "Status, genres, languages, and names picked from Authors, Narrators, or Series search the server. Rating and series status use cached books and may be incomplete."
                        : "These selections use cached books and may be incomplete. Use Books with any rating and any series status to search the server.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                }

                controlSection(model.usesServerFilterOptions ? "Rating · cached books" : "Rating") {
                    LazyVGrid(columns: columns, alignment: .leading, spacing: 8) {
                        ForEach([nil, 3.0, 4.0, 4.5] as [Double?], id: \.self) { rating in
                            LibraryControlPill(
                                title: rating.map { "\(String(format: "%.1f", $0))+ stars" } ?? "Any rating",
                                isSelected: model.advancedFilters.minimumRating == rating
                            ) {
                                PlatformHaptics.selection()
                                model.selectMinimumRating(rating)
                            }
                        }
                    }
                }

                controlSection(model.usesServerFilterOptions ? "Series · cached books" : "Series") {
                    LazyVGrid(columns: columns, alignment: .leading, spacing: 8) {
                        ForEach(LibrarySeriesFilter.allCases, id: \.self) { series in
                            LibraryControlPill(
                                title: series.title,
                                isSelected: model.advancedFilters.series == series
                            ) {
                                PlatformHaptics.selection()
                                model.selectSeriesFilter(series)
                            }
                        }
                    }
                }

                controlSection("Find filters") {
                    TextField("Find a genre or language", text: $filterSearch)
                        .font(.hearthUI(16))
                        .foregroundStyle(hearth.text)
                        .padding(14)
                        .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: 12))
                        .autocorrectionDisabled()
                        .textInputAutocapitalization(.never)
                        .accessibilityIdentifier("library-filter-search")
                    if model.hasMoreAdvancedFilterOptions {
                        Text("Search to find more genres and languages.")
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                    }
                    if let error = model.advancedFilterOptionsError {
                        Text(error)
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                        Button("Retry filters") { filterOptionsRetry += 1 }
                            .foregroundStyle(hearth.ember)
                    }
                }

                if model.isLoadingAdvancedFilterOptions {
                    HStack(spacing: 10) {
                        ProgressView()
                            .tint(hearth.ember)
                        Text("Gathering genres and languages…")
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                    }
                } else {
                    let genres = LibraryAdvancedFilterPolicy.uniqueSorted(model.advancedFilterOptions.genres + model.advancedFilters.genres.sorted())
                    if !genres.isEmpty {
                        controlSection("Genres") {
                            LazyVGrid(columns: columns, alignment: .leading, spacing: 8) {
                                ForEach(genres, id: \.self) { genre in
                                    LibraryControlPill(
                                        title: genre,
                                        isSelected: model.advancedFilters.genres.contains(genre)
                                    ) {
                                        PlatformHaptics.selection()
                                        model.toggleGenre(genre)
                                    }
                                }
                            }
                        }
                    }

                    let languages = LibraryAdvancedFilterPolicy.uniqueSorted(model.advancedFilterOptions.languages + model.advancedFilters.languages.sorted())
                    if !languages.isEmpty {
                        controlSection("Languages") {
                            LazyVGrid(columns: columns, alignment: .leading, spacing: 8) {
                                ForEach(languages, id: \.self) { language in
                                    LibraryControlPill(
                                        title: language,
                                        isSelected: model.advancedFilters.languages.contains(language)
                                    ) {
                                        PlatformHaptics.selection()
                                        model.toggleLanguage(language)
                                    }
                                }
                            }
                        }
                    }
                }

                Button {
                    PlatformHaptics.selection()
                    model.clearFilters()
                    model.clearSorting()
                } label: {
                    Label("Reset filters and sorting", systemImage: "arrow.counterclockwise")
                        .font(.hearthUI(15, weight: .semibold))
                        .foregroundStyle(hearth.text)
                        .frame(maxWidth: .infinity, minHeight: 48)
                        .background {
                            HearthChromeBackground(
                                shape: .capsule,
                                fill: hearth.bgElevated,
                                stroke: hearth.hairline,
                                tint: hearth.bgElevated
                            )
                        }
                }
                .buttonStyle(PressableStyle())
            }
            .padding(.horizontal, 24)
            .padding(.top, 28)
            .padding(.bottom, 32)
        }
        .accessibilityIdentifier("library-controls-sheet")
        .background(HearthBackground())
        .task(id: "\(model.advancedFilterOptionsScope)|\(filterSearch)|\(filterOptionsRetry)") {
            do {
                try await Task.sleep(for: .milliseconds(250))
                await model.loadAdvancedFilterOptions(search: filterSearch)
            } catch {}
        }
    }

    @ViewBuilder
    private func controlSection<Content: View>(
        _ title: String,
        @ViewBuilder content: () -> Content
    ) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Overline(title)
            content()
        }
    }
}

private struct LibrarySortPriorityRow: View {
    let index: Int
    let descriptor: LibrarySortDescriptor
    let canMoveUp: Bool
    let canMoveDown: Bool
    let onDirection: (LibrarySortDirection) -> Void
    let onMoveUp: () -> Void
    let onMoveDown: () -> Void
    let onRemove: () -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 10) {
                Text("\(index + 1)")
                    .font(.hearthUI(13, weight: .bold))
                    .foregroundStyle(hearth.readableOnEmber)
                    .frame(width: 26, height: 26)
                    .background(Circle().fill(hearth.ember))

                Text(descriptor.title)
                    .font(.hearthUI(15, weight: .semibold))
                    .foregroundStyle(hearth.text)
                    .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
                    .minimumScaleFactor(dynamicTypeSize.isAccessibilitySize ? 1 : 0.8)

                Spacer(minLength: 8)

                HStack(spacing: 0) {
                    sortIconButton("chevron.up", label: "Move \(descriptor.title) up", isEnabled: canMoveUp, action: onMoveUp)
                    sortIconButton("chevron.down", label: "Move \(descriptor.title) down", isEnabled: canMoveDown, action: onMoveDown)
                    sortIconButton("xmark", label: "Remove \(descriptor.title)", isEnabled: true, action: onRemove)
                }
            }

            HStack(spacing: 8) {
                ForEach(LibrarySortDirection.allCases, id: \.self) { direction in
                    Button {
                        onDirection(direction)
                    } label: {
                        Label(direction.title, systemImage: direction.glyph)
                            .font(.hearthUI(13, weight: .semibold))
                            .foregroundStyle(descriptor.direction == direction ? hearth.readableOnEmber : hearth.text)
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .background {
                                HearthChromeBackground(
                                    shape: .capsule,
                                    fill: descriptor.direction == direction ? hearth.ember : hearth.bgElevated,
                                    stroke: descriptor.direction == direction ? hearth.ember : hearth.hairline,
                                    tint: descriptor.direction == direction ? hearth.ember : hearth.bgElevated
                                )
                            }
                    }
                    .buttonStyle(PressableStyle())
                }
            }
        }
        .padding(12)
        .background {
            HearthChromeBackground(
                shape: .rounded(22),
                fill: hearth.bgElevated,
                stroke: hearth.hairline,
                tint: hearth.bgElevated
            )
        }
    }

    private func sortIconButton(
        _ systemImage: String,
        label: String,
        isEnabled: Bool,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            Image(systemName: systemImage)
                .font(.hearthUI(12, weight: .bold))
                .foregroundStyle(isEnabled ? hearth.text : hearth.textTertiary)
                .frame(width: 30, height: 30)
                .background {
                    HearthChromeBackground(
                        shape: .circle,
                        fill: hearth.bg,
                        stroke: hearth.hairline,
                        tint: hearth.bg
                    )
                }
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .disabled(!isEnabled)
        .buttonStyle(PressableStyle())
        .accessibilityLabel(label)
    }
}

private struct LibraryControlPill: View {
    let title: String
    var systemImage: String?
    var isSelected: Bool
    let action: () -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        Button(action: action) {
            HStack(spacing: 7) {
                if let systemImage {
                    Image(systemName: systemImage)
                        .font(.hearthUI(12, weight: .semibold))
                }
                Text(title)
                    .font(.hearthUI(14, weight: isSelected ? .semibold : .medium))
                    .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
                    .minimumScaleFactor(dynamicTypeSize.isAccessibilitySize ? 1 : 0.78)
            }
            .foregroundStyle(isSelected ? hearth.readableOnEmber : hearth.text)
            .frame(maxWidth: .infinity, minHeight: 44)
            .padding(.horizontal, 12)
            .background {
                HearthChromeBackground(
                    shape: .capsule,
                    fill: isSelected ? hearth.ember : hearth.bgElevated,
                    stroke: isSelected ? hearth.ember : hearth.hairline,
                    tint: isSelected ? hearth.ember : hearth.bgElevated
                )
            }
        }
        .buttonStyle(PressableStyle())
    }
}
