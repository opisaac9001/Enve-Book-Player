#if os(iOS)
import SwiftUI

struct JournalNotebooks: View {
    let session: ProfileSession

    @State private var query = ""
    @State private var books: [Book] = []
    @State private var loaded = false

    var body: some View {
        List {
            if loaded && books.isEmpty {
                ContentUnavailableView(
                    "No books found", systemImage: "book.pages",
                    description: Text("Search your library by title or author.")
                )
            } else {
                Section(query.isEmpty ? "Recent books" : "Matching books") {
                    ForEach(books, id: \.uniqueId) { book in
                        NavigationLink {
                            ReaderNotebookScreen(book: book, profileSession: session)
                        } label: {
                            Label {
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(book.title).font(.headline)
                                    if let author = book.author {
                                        Text(author).font(.subheadline).foregroundStyle(.secondary)
                                    }
                                }
                            } icon: {
                                Image(systemName: book.mediaType == .ebook ? "book" : "headphones")
                            }
                        }
                    }
                }
            }
        }
        .tint(Hearth.accent)
        .navigationTitle("Notebooks")
        .hearthSearch(text: $query, prompt: "Title or author")
        .task(id: query) {
            let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
            let store = session.appState.bookStore
            let results: [Book]
            if term.isEmpty {
                results = await store.recentBooks(limit: 60)
            } else {
                do { try await Task.sleep(for: .milliseconds(200)) } catch { return }
                results = await store.searchBooks(query: term, limit: 100)
            }
            guard !Task.isCancelled else { return }
            books = results.filter { $0.mediaType == .ebook || $0.mediaType == .audiobook }
            loaded = true
        }
    }
}

struct ReaderNotebookScreen: View {
    let book: Book
    let profileSession: ProfileSession

    @Environment(\.hearth) private var hearth
    @Environment(\.openURL) private var openURL
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var entries: [ReaderNotebookEntry] = []
    @State private var ebook: Book?
    @State private var audiobook: Book?
    @State private var kind: ReaderNotebookKind = .all
    @State private var query = ""
    @State private var showsAhead = false
    @State private var revealed: Set<String> = []
    @State private var trailLinks: [ReaderNotebookTrails.Link] = []
    @State private var recorder: ReaderVoiceRecorder?
    @State private var studySheet: ReaderStudySheet?
    @State private var studyCollection: UUID?
    @State private var study = ReaderStudyState()
    @State private var loaded = false

    private var textBook: Book { ebook ?? book }
    private var spoilers: ReaderNotebookSpoilers { ReaderNotebookSpoilers(defaults: profileSession.defaults, bookStableID: textBook.stableId) }
    private var voiceStore: ReaderVoiceNoteStore { ReaderVoiceNoteStore(profileStorage: profileSession.storage) }

    var body: some View {
        VStack(spacing: 0) {
            Text(book.title)
                .font(.hearthUI(15, weight: .semibold))
                .foregroundStyle(hearth.textSecondary)
                .lineLimit(2)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 20)
                .padding(.vertical, 8)
            if !entries.isEmpty { controls }
            if !loaded {
                Spacer()
                ProgressView().tint(hearth.ember)
                Spacer()
            } else if visibleEntries.isEmpty {
                Spacer()
                Text(entries.isEmpty ? "Nothing saved for this title yet." : "Nothing in the notebook matches.")
                    .font(.hearthDisplay(16, weight: .regular))
                    .foregroundStyle(hearth.textSecondary)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 32)
                Spacer()
            } else {
                List(visibleEntries) { entry in
                    row(entry)
                        .listRowBackground(Color.clear)
                        .listRowSeparatorTint(hearth.hairline)
                }
                .listStyle(.plain)
                .scrollContentBackground(.hidden)
            }
        }
        .background(hearth.bg)
        .navigationTitle("Notebook")
        .hearthSearch(text: $query, prompt: "Search the notebook")
        .task(id: book.stableId) { await load() }
        .onAppear {
            if recorder == nil { recorder = ReaderVoiceRecorder(playback: profileSession.playback.composition.controller) }
        }
        .onDisappear {
            recorder?.close()
            recorder = nil
        }
        .readerStudySheets($studySheet, store: studyStore, profileSession: profileSession) { item in
            openURL(EnveBookLink.readerURL(bookID: item.bookStableID, locator: EpubLocationBridge.compactReturnLocator(from: item.annotation.locator)))
        } onChange: {
            study = ReaderStudyState(store: studyStore)
            trailLinks = ReaderNotebookTrails(defaults: profileSession.defaults).links
        }
    }

    private var studyStore: ReaderStudyStore { ReaderStudyStore(defaults: profileSession.defaults) }

    private func studyItem(_ annotation: ReaderAnnotation) -> ReaderStudyItem {
        ReaderStudyItem(annotation: annotation, bookStableID: textBook.stableId, bookTitle: textBook.title, author: textBook.author)
    }

    private var reviewItems: [ReaderStudyItem] {
        visibleEntries.compactMap { entry in
            guard !isHidden(entry), case .annotation(let annotation) = entry.content, !annotation.isRemotePlaceholder else { return nil }
            return studyItem(annotation)
        }
    }

    private var controls: some View {
        VStack(alignment: .leading, spacing: 8) {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(availableKinds) { item in
                        HearthChip(title: item.title, isSelected: kind == item) {
                            PlatformHaptics.selection()
                            kind = item
                        }
                    }
                }
                .padding(.horizontal, 20)
            }
            HStack(spacing: 4) {
                if aheadCount > 0 {
                    let anyRevealed = showsAhead || !revealed.isEmpty
                    Button {
                        PlatformHaptics.selection()
                        withAnimation(reduceMotion ? nil : .easeInOut(duration: 0.2)) {
                            if anyRevealed {
                                showsAhead = false
                                spoilers.concealAll()
                                revealed = []
                            } else {
                                showsAhead = true
                            }
                        }
                    } label: {
                        Label(anyRevealed ? "Hide ahead of your place" : "Reveal \(aheadCount) ahead", systemImage: anyRevealed ? "eye.slash" : "eye")
                            .font(.hearthUI(13, weight: .medium))
                            .foregroundStyle(hearth.ember)
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(PressableStyle())
                    .accessibilityHint("Shows or hides entries past your current reading position")
                }
                Spacer(minLength: 8)
                ReaderNotebookExportButton(
                    bookTitle: textBook.title,
                    entries: exportEntries,
                    selectedCount: 0,
                    packet: { includes in
                        ReaderNotebook.studyPacket(
                            bookTitle: textBook.title,
                            author: textBook.author,
                            bookStableID: textBook.stableId,
                            entries: exportEntries,
                            trails: trailLinks,
                            includesRecordings: includes,
                            location: Self.percent
                        )
                    },
                    recordingURL: { voiceStore.audioURL(for: $0, bookID: textBook.stableId) }
                )
            }
            .padding(.horizontal, 20)
            if entries.contains(where: { ReaderNotebookKind.passages.includes($0) }) {
                ReaderStudyBar(state: study, collection: $studyCollection, dueCount: study.dueCount(reviewItems)) {
                    studySheet = .review(title: "Review \(textBook.title)", items: reviewItems)
                }
            }
        }
        .padding(.vertical, 4)
    }

    @ViewBuilder
    private func row(_ entry: ReaderNotebookEntry) -> some View {
        if isHidden(entry) {
            ReaderNotebookHiddenRow(entry: entry) {
                withAnimation(reduceMotion ? nil : .easeInOut(duration: 0.2)) {
                    spoilers.reveal([entry.id])
                    revealed = spoilers.revealed
                }
            }
        } else {
            HStack(alignment: .top, spacing: 4) {
                Button { open(entry) } label: {
                    ReaderNotebookRowLabel(entry: entry, caption: ReaderNotebook.caption(entry, location: Self.percent))
                }
                .buttonStyle(.plain)
                .accessibilityHint(entry.locator == nil ? "Plays the narrator from the start of the clip" : "Opens the passage in the reader")
                .contextMenu {
                    if case .annotation(let annotation) = entry.content, !annotation.isRemotePlaceholder {
                        ReaderStudyMenuItems(item: studyItem(annotation), sheet: $studySheet)
                    }
                    if revealed.contains(entry.id), ReaderNotebook.isAhead(entry, of: readingPosition) {
                        Button {
                            spoilers.conceal(entry.id)
                            revealed = spoilers.revealed
                        } label: { Label("Hide again", systemImage: "eye.slash") }
                    }
                }
                playButton(entry)
            }
            if case .annotation(let annotation) = entry.content {
                let origin = ReaderNotebookTrails.Passage(bookStableID: textBook.stableId, annotationID: annotation.id)
                ForEach(trailLinks.compactMap { $0.other(than: origin) }) { other in
                    Button {
                        openURL(EnveBookLink.readerURL(bookID: other.bookStableID, locator: other.locator))
                    } label: {
                        Label {
                            Text(other.bookStableID == textBook.stableId ? "“\(other.excerpt)”" : "“\(other.excerpt)” · \(other.bookTitle)")
                                .font(.hearthDisplay(13, weight: .regular))
                                .foregroundStyle(hearth.textSecondary)
                                .lineLimit(2)
                        } icon: {
                            Image(systemName: "arrow.triangle.branch").foregroundStyle(hearth.textTertiary)
                        }
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(PressableStyle())
                    .padding(.leading, 26)
                    .accessibilityLabel("Go to linked passage")
                    .accessibilityValue(other.excerpt)
                }
            }
        }
    }

    @ViewBuilder
    private func playButton(_ entry: ReaderNotebookEntry) -> some View {
        switch entry.content {
        case .voiceNote(let note):
            let isPlaying = recorder?.playingNoteID == note.id
            Button {
                recorder?.togglePlay(note, url: voiceStore.audioURL(for: note, bookID: textBook.stableId))
            } label: {
                Image(systemName: isPlaying ? "stop.circle.fill" : "play.circle.fill")
                    .font(.hearthUI(24))
                    .foregroundStyle(hearth.ember)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle())
            .accessibilityLabel(isPlaying ? "Stop your recording" : "Play your recording")
        case .clip(let clip):
            Button { playClip(clip) } label: {
                Image(systemName: "play.circle")
                    .font(.hearthUI(24))
                    .foregroundStyle(hearth.textSecondary)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle())
            .accessibilityLabel("Play the narrator from \(PlaybackTime.clock(clip.clip.startTime))")
        default:
            EmptyView()
        }
    }

    private var availableKinds: [ReaderNotebookKind] {
        ReaderNotebookKind.allCases.filter { item in item == .all || item == kind || entries.contains(where: item.includes) }
    }

    private var readingPosition: ReaderNotebookReadingPosition {
        let listened = audiobook.flatMap { audio in audio.duration.flatMap { $0 > 0 ? min(audio.currentTime / $0, 1) : nil } }
        return ReaderNotebookReadingPosition(progress: ebook.map(\.canonicalEbookProgress) ?? listened, chapterTitle: nil, chapterOrder: [])
    }

    private var aheadCount: Int {
        entries.filter { ReaderNotebook.isAhead($0, of: readingPosition) }.count
    }

    private func isHidden(_ entry: ReaderNotebookEntry) -> Bool {
        !showsAhead && !revealed.contains(entry.id) && ReaderNotebook.isAhead(entry, of: readingPosition)
    }

    private var visibleEntries: [ReaderNotebookEntry] {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        let members = studyCollection.flatMap { id in study.collections.first { $0.id == id } }
        return entries.filter { entry in
            guard kind.includes(entry) else { return false }
            if let members {
                guard case .annotation(let annotation) = entry.content, members.contains(studyItem(annotation).id) else { return false }
            }
            guard !trimmed.isEmpty else { return true }
            return !isHidden(entry) && (entry.searchableText + collectionNames(entry)).compactMap(\.self).contains { $0.localizedCaseInsensitiveContains(trimmed) }
        }
    }

    private func collectionNames(_ entry: ReaderNotebookEntry) -> [String?] {
        guard case .annotation(let annotation) = entry.content else { return [] }
        let id = studyItem(annotation).id
        return study.collections.filter { $0.contains(id) }.map(\.name)
    }

    private var exportEntries: [ReaderNotebookEntry] {
        visibleEntries.filter { !isHidden($0) }
    }

    private static func percent(_ progress: Double) -> String {
        min(max(progress, 0), 1).formatted(.percent.precision(.fractionLength(0)))
    }

    private func load() async {
        let linker = profileSession.playback.linker
        let text = book.mediaType == .ebook ? book : linker.linkedEbook(for: book)
        let audio = book.mediaType == .audiobook ? book : linker.linkedAudiobook(for: book)
        ebook = text
        audiobook = audio

        var bookmarks: [Bookmark] = []
        var annotations: [ReaderAnnotation] = []
        var words: [VocabEntry] = []
        var notes: [ReaderVoiceNote] = []
        if let text {
            bookmarks = await profileSession.bookStore.bookmarks(forBookStableId: text.stableId)
            annotations = await profileSession.bookStore.annotations(forBookStableId: text.stableId)
            words = await profileSession.bookStore.vocabEntries(forBookStableId: text.stableId)
            notes = voiceStore.notes(forBook: text.stableId)
        }
        var clips: [ReaderNotebookClip] = []
        if let audio {
            let saved = AudiobookClipService.shared.clips(bookId: audio.stableId)
            if !saved.isEmpty {
                clips = ReaderNotebook.clips(
                    saved,
                    audiobookStableID: audio.stableId,
                    audiobookDuration: audio.duration,
                    bookmarks: await profileSession.bookStore.bookmarks(forBookStableId: audio.stableId)
                )
            }
        }
        entries = ReaderNotebook.entries(bookmarks: bookmarks, annotations: annotations, words: words, clips: clips, voiceNotes: notes)
        trailLinks = ReaderNotebookTrails(defaults: profileSession.defaults).links
        study = ReaderStudyState(store: studyStore)
        let store = spoilers
        if readingPosition.progress != nil {
            store.prune(keeping: Set(entries.filter { ReaderNotebook.isAhead($0, of: readingPosition) }.map(\.id)))
        }
        revealed = store.revealed
        loaded = true
    }

    private func open(_ entry: ReaderNotebookEntry) {
        if case .clip(let clip) = entry.content {
            playClip(clip)
            return
        }
        openURL(EnveBookLink.readerURL(bookID: textBook.stableId, locator: EpubLocationBridge.compactReturnLocator(from: entry.locator)))
    }

    private func playClip(_ clip: ReaderNotebookClip) {
        guard let audiobook, audiobook.stableId == clip.audiobookStableID else { return }
        let composition = profileSession.playback.composition
        if composition.controller.currentBook?.stableId == clip.audiobookStableID {
            composition.controller.seek(to: clip.clip.startTime)
            if !composition.controller.isPlaying { composition.controller.play() }
        } else {
            composition.bookStarter.play(audiobook, from: clip.clip.startTime, presentPlayer: true)
        }
        PlatformHaptics.selection()
    }
}
#endif
