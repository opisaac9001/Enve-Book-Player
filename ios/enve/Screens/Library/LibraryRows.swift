import SwiftUI

struct LibraryBookContextMenu: View {
    let book: Book
    var onHide: ((Book) -> Void)?
    var onDelete: ((Book) -> Void)?

    @Environment(\.profileSession) private var capturedSession
    @Environment(EnveEngine.self) private var engine
    private var savedBooks: SavedBooksStore { (capturedSession ?? .owner).savedBooks }

    private var isDownloaded: Bool { engine.downloads.isLibraryDownloaded(book) }

    private var plan: LibraryQuickActionPlan {
        LibraryQuickActionPlan.make(
            book: book,
            isDownloaded: isDownloaded,
            isConnectionReachable: !engine.library.unreachableCatalogProviderIds(for: .connection(book.providerId)).contains(book.providerId)
        )
    }

    var body: some View {
        let plan = self.plan
        let canOpen = plan.canUseOffline || plan.offersServerActions
        if canOpen {
            Button {
                PlatformHaptics.impact(.light)
                engine.playback.play(book)
            } label: {
                Label(
                    book.mediaType == .ebook ? "Read" : "Play",
                    systemImage: book.mediaType == .ebook ? "book" : "play.fill"
                )
            }
            breakMenu(isAvailable: canOpen)
        }
        if book.mediaType != .ebook, canOpen {
            Button {
                PlatformHaptics.impact(.light)
                engine.playback.addNext(book)
            } label: {
                Label("Play Next", systemImage: "text.insert")
            }
            Button {
                PlatformHaptics.impact(.light)
                engine.playback.addLast(book)
            } label: {
                Label("Add to Up Next", systemImage: "text.append")
            }
        }
        if book.mediaType == .audiobook || book.mediaType == .ebook {
            Button {
                PlatformHaptics.impact(.light)
                Task { await engine.library.toggleSaved(book, in: .favorites) }
            } label: {
                Label(
                    engine.library.isSaved(book, in: .favorites) ? "Remove from Favorites" : "Add to Favorites",
                    systemImage: engine.library.isSaved(book, in: .favorites) ? "heart.slash" : "heart"
                )
            }
            .disabled(savedBooks.isUpdating(book.uniqueId, in: .favorites))
            Button {
                PlatformHaptics.impact(.light)
                Task { await engine.library.toggleSaved(book, in: .later) }
            } label: {
                Label(
                    engine.library.isSaved(book, in: .later) ? "Remove from For Later" : (book.mediaType == .ebook ? "Read Later" : "Listen Later"),
                    systemImage: engine.library.isSaved(book, in: .later) ? "bookmark.slash" : "bookmark"
                )
            }
            .disabled(savedBooks.isUpdating(book.uniqueId, in: .later))
        }
        Button {
            _ = engine.library.toggleFinished(book)
        } label: {
            Label(
                book.isFinished ? "Mark unfinished" : "Mark finished",
                systemImage: book.isFinished ? "circle" : "checkmark.circle"
            )
        }
        if isDownloaded, book.source != .local {
            Button(role: .destructive) {
                Task { await engine.downloads.removeLibraryDownload(for: book) }
            } label: {
                Label("Remove download", systemImage: "arrow.down.circle.dotted")
            }
        }
        if !isDownloaded, book.source != .local {
            Divider()
            if plan.offersServerActions {
                Button {
                    Task { await engine.downloads.download(book) }
                } label: {
                    Label("Download for offline", systemImage: "arrow.down.circle")
                }
            } else if let notice = plan.serverNotice {
                Text(notice)
            }
        }
        if onHide != nil || (book.source == .local && onDelete != nil) {
            Divider()
        }
        if let onHide {
            Button(role: .destructive) {
                onHide(book)
            } label: {
                Label("Hide", systemImage: "eye.slash")
            }
        }
        if book.source == .local, let onDelete {
            Button(role: .destructive) {
                onDelete(book)
            } label: {
                Label("Delete from library", systemImage: "trash")
            }
        }
    }

    @ViewBuilder
    private func breakMenu(isAvailable: Bool) -> some View {
        let rate = (capturedSession ?? .owner).playback.composition.controller.snapshot.playbackSpeed
        let options = LibraryChapterFit.breakMinutes.compactMap { minutes in
            LibraryChapterFit.choices(book: book, rate: rate, breakDuration: TimeInterval(minutes * 60), isAvailable: isAvailable)
                .map { (minutes, $0) }
        }
        if options.contains(where: { !$0.1.isEmpty }) {
            Menu {
                ForEach(options, id: \.0) { option in
                    let (minutes, choices) = option
                    if let last = choices.last {
                        Button {
                            PlatformHaptics.impact(.light)
                            engine.playback.play(book)
                        } label: {
                            Label(
                                "\(minutes) min: through \(last.chapter.title)",
                                systemImage: "clock"
                            )
                        }
                        .accessibilityHint("\(choices.count) chapters, about \(Int((last.elapsedAtEnd / 60).rounded())) minutes at \(rate.formatted()) times speed")
                    } else {
                        Text("\(minutes) min: next chapter runs longer")
                    }
                }
            } label: {
                Label("Fit a break", systemImage: "timer")
            }
        }
    }
}

struct LibraryPlayAllButton: View {
    let playableCount: Int
    let action: () -> Void

    var body: some View {
        QuietButton(title: "Play All", systemImage: "play.fill") {
            PlatformHaptics.impact(.light)
            action()
        }
        .disabled(playableCount == 0)
        .opacity(playableCount == 0 ? 0.45 : 1)
        .accessibilityHint(
            playableCount == 1
                ? "Plays the available audiobook"
                : "Plays \(playableCount) available audiobooks in order"
        )
    }
}

struct LibrarySelectionCircle: View {
    let isSelected: Bool
    @Environment(\.hearth) private var hearth
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        ZStack {
            Circle()
                .fill(isSelected ? hearth.ember : Color.black.opacity(0.32))
                .frame(width: 26, height: 26)
            if isSelected {
                Image(systemName: "checkmark")
                    .font(.hearthUI(12, weight: .bold))
                    .foregroundStyle(hearth.readableOnEmber)
                    .transition(reduceMotion ? .opacity : .scale(scale: 0.3).combined(with: .opacity))
            } else {
                Circle()
                    .strokeBorder(.white.opacity(0.85), lineWidth: 1.5)
                    .frame(width: 26, height: 26)
            }
        }
        .scaleEffect(isSelected && !reduceMotion ? 1.08 : 1)
        .animation(reduceMotion ? .easeOut(duration: 0.15) : .spring(response: 0.28, dampingFraction: 0.55), value: isSelected)
    }
}

struct LibraryWorkRef: Equatable {
    let key: String
    let count: Int
}

struct LibraryClusterBadge: View {
    let count: Int
    @Environment(\.hearth) private var hearth

    var body: some View {
        HStack(spacing: 3) {
            Image(systemName: "square.stack.3d.up.fill")
                .font(.hearthUI(8))
            Text("\(count)")
                .font(.hearthUI(10, weight: .semibold))
        }
        .foregroundStyle(hearth.readableOnEmber)
        .padding(.horizontal, 7)
        .padding(.vertical, 3)
        .background(Capsule().fill(hearth.ember))
    }
}

struct LibraryBookRow: View {
    let book: Book
    var workRef: LibraryWorkRef? = nil
    var isDownloaded = false
    var offlineGap: String? = nil
    var isSelecting = false
    var isSelected = false
    var onToggleSelect: ((Book) -> Void)? = nil
    var onHide: ((Book) -> Void)? = nil
    var onOpen: ((Book, LibraryWorkRef?) -> Void)? = nil

    @Environment(\.hearth) private var hearth
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(EnveEngine.self) private var engine
    @Environment(\.libraryShelfContinuity) private var shelfContinuity
    @State private var confirmDelete = false

    var body: some View {
        if isSelecting {
            Button {
                PlatformHaptics.selection()
                onToggleSelect?(book)
            } label: {
                rowContent
            }
            .buttonStyle(PressableStyle())
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(accessibilityLabel)
            .accessibilityValue(isSelected ? "Selected" : "Not selected")
            .accessibilityHint("Double tap to change selection")
        } else {
            opener
                .buttonStyle(PressableStyle())
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(accessibilityLabel)
                .accessibilityHint("Double tap to view details")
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
                rowContent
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
                rowContent
            }
        }
    }

    private var accessibilityLabel: String {
        var details = [book.title]
        if let author = book.author, !author.isEmpty {
            details.append(author)
        }
        let progress = book.canonicalProgress
        if book.isFinished {
            details.append("Finished")
        } else if progress > 0.001 {
            details.append("\(Int((progress * 100).rounded())) percent complete")
        }
        if isDownloaded {
            details.append("Downloaded")
        }
        if let offlineGap {
            details.append("Partly offline: \(offlineGap)")
        }
        if let workRef, workRef.count > 1 {
            details.append("\(workRef.count) matching copies")
        }
        return details.joined(separator: ", ")
    }

    private var rowContent: some View {
        HStack(spacing: 14) {
            if isSelecting {
                LibrarySelectionCircle(isSelected: isSelected)
            }
            ShelfCoverCell(book: book, width: 46, showsProgress: false)
                .coverTransitionSource(transitionID)
            VStack(alignment: .leading, spacing: 4) {
                Text(book.title)
                    .font(.hearthDisplay(16, weight: .semibold))
                    .foregroundStyle(hearth.text)
                    .lineLimit(dynamicTypeSize.isAccessibilitySize ? 4 : 2)
                    .multilineTextAlignment(.leading)
                if let author = book.author, !author.isEmpty {
                    Text(author)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .lineLimit(dynamicTypeSize.isAccessibilitySize ? 2 : 1)
                }
                if let offlineGap {
                    Label(offlineGap, systemImage: "exclamationmark.icloud")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .lineLimit(dynamicTypeSize.isAccessibilitySize ? 4 : 2)
                }
                let fraction = book.canonicalProgress
                if fraction > 0.001, !book.isFinished {
                    Ribbon(progress: fraction, tint: hearth.ember)
                        .padding(.top, 2)
                }
            }
            Spacer(minLength: 8)
            if let workRef {
                LibraryClusterBadge(count: workRef.count)
            }
            if isDownloaded {
                Image(systemName: "arrow.down.circle.fill")
                    .font(.hearthUI(14))
                    .foregroundStyle(hearth.textTertiary)
                    .accessibilityLabel("Downloaded")
            }
            if !isSelecting {
                Image(systemName: "chevron.right")
                    .font(.hearthUI(12, weight: .semibold))
                    .foregroundStyle(hearth.textTertiary)
            }
        }
        .contentShape(Rectangle())
        .opacity(isSelecting && isSelected ? 0.85 : 1)
    }
}

struct LibraryNarratorRow: View {
    let aggregate: BrowseNarratorAggregate
    let mediaScope: [String]

    @Environment(EnveEngine.self) private var engine
    @Environment(\.hearth) private var hearth
    @State private var cover: Book?

    var body: some View {
        NavigationLink {
            LibraryFilteredGridScreen(kind: .narrator, title: aggregate.name, fetch: fetchBooks)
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
        .task(id: aggregate.name) {
            guard cover == nil else { return }
            cover = await engine.library.coverBook(forNarrator: aggregate, mediaScope: mediaScope)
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
                    Image(systemName: "person.wave.2")
                        .font(.hearthUI(14))
                        .foregroundStyle(hearth.textTertiary)
                }
                .frame(width: 44, height: 60)
        }
    }

    private func fetchBooks() async -> [Book] {
        await engine.library.books(forNarrator: aggregate, mediaScope: mediaScope)
    }
}

struct LibraryShowRow: View {
    let show: AudiobookshelfProvider.PodcastShow
    @Environment(\.hearth) private var hearth

    var body: some View {
        let showBook = PodcastsModel.shared.showBook(for: show)
        NavigationLink {
            PodcastShowScreen(show: showBook)
        } label: {
            HStack(spacing: 16) {
                CoverTile(book: showBook, width: 46, showsProgress: false, corner: 8)
                VStack(alignment: .leading, spacing: 3) {
                    Text(show.title)
                        .font(.hearthDisplay(17, weight: .semibold))
                        .foregroundStyle(hearth.text)
                        .lineLimit(2)
                        .multilineTextAlignment(.leading)
                    Text(show.episodes.count == 1 ? "1 episode" : "\(show.episodes.count) episodes")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textTertiary)
                }
                Spacer()
                Image(systemName: "chevron.right")
                    .font(.hearthUI(12, weight: .semibold))
                    .foregroundStyle(hearth.textTertiary)
            }
        }
        .buttonStyle(PressableStyle())
    }
}

struct LibrarySelectionBar: View {
    let model: LibraryModel
    let onAddToCollection: ([Book]) -> Void
    @Environment(\.hearth) private var hearth
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        HStack(spacing: 0) {
            VStack(alignment: .leading, spacing: 1) {
                Text("\(model.selectedIds.count) chosen")
                    .font(.hearthUI(13, weight: .semibold))
                    .foregroundStyle(hearth.text)
                    .contentTransition(reduceMotion ? .opacity : .numericText(value: Double(model.selectedIds.count)))
                    .animation(reduceMotion ? nil : .snappy(duration: 0.22), value: model.selectedIds.count)
                Button {
                    PlatformHaptics.selection()
                    model.toggleSelectionScope()
                } label: {
                    Text(model.selectionScopeTitle)
                        .font(.hearthUI(12, weight: .medium))
                        .foregroundStyle(hearth.ember)
                        .frame(minHeight: 24)
                }
            }
            Spacer(minLength: 8)
            librarySelectionGlyph(
                "play.fill",
                label: "Play selected",
                isEnabled: model.hasPlayableSelection
            ) {
                model.playSelected()
            }
            librarySelectionGlyph("arrow.down.circle", label: "Download") {
                model.downloadSelected()
            }
            librarySelectionGlyph("folder.badge.plus", label: "Add selected to a shelf") {
                onAddToCollection(model.selectedBooks)
            }
            selectionMenu
        }
        .padding(.leading, 16)
        .padding(.trailing, 4)
        .padding(.vertical, 4)
        .background {
            HearthChromeBackground(
                shape: .rounded(22),
                fill: hearth.bgElevated,
                stroke: hearth.hairline,
                tint: hearth.bgElevated,
                shadow: true
            )
        }
        .frame(maxWidth: 720)
        .padding(.horizontal, 20)
    }

    private var selectionMenu: some View {
        Menu {
            Button {
                model.queueSelected()
            } label: {
                Label("Add to Up Next", systemImage: "text.line.first.and.arrowtriangle.forward")
            }
            .disabled(!model.hasPlayableSelection)

            Button {
                model.removeSelectedDownloads()
            } label: {
                Label("Remove downloads", systemImage: "arrow.down.circle.dotted")
            }

            Button {
                model.markSelectedFinished()
            } label: {
                Label("Mark finished", systemImage: "checkmark.circle")
            }

            Button(role: .destructive) {
                model.hideSelected()
            } label: {
                Label("Hide", systemImage: "eye.slash")
            }
        } label: {
            Image(systemName: "ellipsis")
                .font(.hearthUI(17, weight: .medium))
                .foregroundStyle(model.selectedIds.isEmpty ? hearth.textTertiary : hearth.text)
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .disabled(model.selectedIds.isEmpty)
        .accessibilityLabel("More actions for selected books")
    }

    private func librarySelectionGlyph(
        _ systemImage: String,
        label: String,
        isEnabled: Bool? = nil,
        action: @escaping () -> Void
    ) -> some View {
        let enabled = isEnabled ?? !model.selectedIds.isEmpty
        return Button(action: action) {
            Image(systemName: systemImage)
                .font(.hearthUI(17, weight: .medium))
                .foregroundStyle(enabled ? hearth.text : hearth.textTertiary)
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .disabled(!enabled)
        .accessibilityLabel(label)
    }
}
