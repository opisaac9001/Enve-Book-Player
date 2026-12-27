#if os(iOS)
import SwiftUI

struct ReaderNotebookView: View {
    @ObservedObject var model: ClassicReaderModel
    let profileSession: ProfileSession
    let query: String
    let onEditAnnotation: (ReaderAnnotation) -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.openURL) private var openURL
    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var kind: ReaderNotebookKind = .all
    @State private var meaning: ReaderMarkupInk?
    @State private var words: [VocabEntry] = []
    @State private var voiceNotes: [ReaderVoiceNote] = []
    @State private var clips: [ReaderNotebookClip] = []
    @State private var linkedAudiobook: Book?
    @State private var recorder: ReaderVoiceRecorder?
    @State private var showsAhead = false
    @State private var revealed: Set<String> = []
    @State private var selecting = false
    @State private var selected: Set<String> = []
    @State private var trailLinks: [ReaderNotebookTrails.Link] = []
    @State private var pinned: ReaderNotebookTrails.Passage?
    @State private var returns: [ReaderNotebookTrails.Return] = []
    @State private var practiceWord: VocabEntry?

    private var trails: ReaderNotebookTrails { ReaderNotebookTrails(defaults: profileSession.defaults) }
    private var spoilers: ReaderNotebookSpoilers { ReaderNotebookSpoilers(defaults: profileSession.defaults, bookStableID: model.book.stableId) }
    private var voiceStore: ReaderVoiceNoteStore { ReaderVoiceNoteStore(profileStorage: profileSession.storage) }

    var body: some View {
        VStack(spacing: 0) {
            filterBar
            if let place = returns.last {
                ReaderNotebookReturnBar(
                    place: place,
                    depth: returns.count,
                    isOtherBook: place.bookStableID != model.book.stableId,
                    onReturn: goBack,
                    onClear: {
                        trails.clearReturns()
                        reloadTrails()
                    }
                )
            }
            if let recorder {
                ReaderVoiceNotesPanel(model: model, profileSession: profileSession, recorder: recorder) { saved in
                    voiceNotes = saved
                }
            }
            if visibleEntries.isEmpty {
                emptyNote(allEntries.isEmpty ? "Your notebook for this book is empty." : "Nothing in the notebook matches.")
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
        .task(id: model.book.stableId) {
            words = await profileSession.bookStore.vocabEntries(forBookStableId: model.book.stableId)
            voiceNotes = voiceStore.notes(forBook: model.book.stableId)
            await loadClips()
            reloadTrails()
            let store = spoilers
            if readingPosition.progress != nil {
                store.prune(keeping: Set(allEntries.filter { ReaderNotebook.isAhead($0, of: readingPosition) }.map(\.id)))
            }
            revealed = store.revealed
        }
        .onAppear {
            if recorder == nil { recorder = ReaderVoiceRecorder(playback: profileSession.playback.composition.controller) }
        }
        .onDisappear {
            recorder?.close()
            recorder = nil
        }
        .sheet(item: $practiceWord) { word in
            ReaderNotebookPracticeCard(
                entry: word,
                pronunciation: bookPronunciation(for: word.word),
                vocabulary: profileSession.engine.vocabulary,
                onReturn: {
                    practiceWord = nil
                    navigate(to: ReaderNotebookEntry(content: .word(word)))
                },
                onReviewed: { updated in
                    if let index = words.firstIndex(where: { $0.id == updated.id }) { words[index] = updated }
                }
            )
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
            .hearthPresentationBackground()
            .enveEnvironment(session: profileSession)
        }
    }

    private var filterBar: some View {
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

            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                    ForEach(ReaderMarkupPalette(defaults: profileSession.defaults).inks) { item in
                        meaningChip(item)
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
                        Label(
                            anyRevealed ? "Hide ahead of your place" : "Reveal \(aheadCount) ahead",
                            systemImage: anyRevealed ? "eye.slash" : "eye"
                        )
                        .font(.hearthUI(13, weight: .medium))
                        .foregroundStyle(hearth.ember)
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(PressableStyle())
                    .accessibilityHint("Shows or hides notes, recordings, clips, words and bookmarks past your current reading position")
                }
                Spacer(minLength: 8)
                Button {
                    PlatformHaptics.selection()
                    selecting.toggle()
                    if !selecting { selected = [] }
                } label: {
                    Text(selecting ? "Done" : "Select")
                        .font(.hearthUI(13, weight: .medium))
                        .foregroundStyle(hearth.textSecondary)
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle())
                .accessibilityLabel(selecting ? "Finish selecting" : "Select entries to export")
                ReaderNotebookExportButton(
                    bookTitle: model.book.title,
                    entries: exportEntries,
                    selectedCount: selected.count,
                    packet: { studyPacket(includingRecordings: $0) },
                    recordingURL: { voiceStore.audioURL(for: $0, bookID: model.book.stableId) }
                )
            }
            .padding(.horizontal, 20)
        }
        .padding(.bottom, 4)
    }

    private func meaningChip(_ item: ReaderMarkupInk) -> some View {
        let isSelected = meaning == item
        return Button {
            PlatformHaptics.selection()
            meaning = isSelected ? nil : item
        } label: {
            HStack(spacing: 6) {
                Image(systemName: item.shapeSymbol)
                    .font(.hearthUI(11))
                    .foregroundStyle(Color(legacyHexString: item.hex) ?? hearth.ember)
                    .accessibilityHidden(true)
                Text(item.title)
                    .font(.hearthUI(13, weight: isSelected ? .semibold : .medium))
                    .foregroundStyle(isSelected ? hearth.text : hearth.textSecondary)
            }
            .padding(.horizontal, 12)
            .frame(minHeight: 44)
            .background {
                Capsule()
                    .strokeBorder(isSelected ? hearth.text : hearth.hairline, lineWidth: isSelected ? 1.5 : 1)
                    .padding(.vertical, 6)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle())
        .accessibilityLabel("Show \(item.title.lowercased()) marks")
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }

    @ViewBuilder
    private func row(_ entry: ReaderNotebookEntry) -> some View {
        if isHidden(entry) {
            ReaderNotebookHiddenRow(entry: entry) {
                withAnimation(reduceMotion ? nil : .easeInOut(duration: 0.2)) { reveal(entry) }
            }
        } else {
            HStack(alignment: .top, spacing: 4) {
                Button {
                    if selecting {
                        if selected.contains(entry.id) { selected.remove(entry.id) } else { selected.insert(entry.id) }
                    } else {
                        navigate(to: entry)
                    }
                } label: {
                    ReaderNotebookRowLabel(
                        entry: entry,
                        caption: ReaderNotebook.caption(entry) { model.positionSummaryText(atProgress: $0) },
                        isSelected: selecting ? selected.contains(entry.id) : nil
                    )
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(selecting && selected.contains(entry.id) ? .isSelected : [])
                .accessibilityHint(navigationHint(entry))
                .contextMenu { menu(entry) }
                if !selecting { playButton(entry) }
            }
            if case .annotation(let annotation) = entry.content {
                ForEach(links(for: annotation)) { link in
                    trailRow(link, from: annotation)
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
                recorder?.togglePlay(note, url: voiceStore.audioURL(for: note, bookID: model.book.stableId))
            } label: {
                Image(systemName: isPlaying ? "stop.circle.fill" : "play.circle.fill")
                    .font(.hearthUI(24))
                    .foregroundStyle(hearth.ember)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle())
            .disabled(recorder == nil || isCapturing)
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
            .disabled(linkedAudiobook?.stableId != clip.audiobookStableID || isCapturing)
            .accessibilityLabel("Play the narrator from \(PlaybackTime.clock(clip.clip.startTime))")
        default:
            EmptyView()
        }
    }

    private func navigationHint(_ entry: ReaderNotebookEntry) -> String {
        if selecting { return "Toggles this entry for export" }
        if case .clip = entry.content { return "Plays the narrator from the start of the clip" }
        return "Goes to the passage"
    }

    private var isCapturing: Bool {
        guard let phase = recorder?.phase else { return false }
        return phase == .recording || phase == .reviewing || phase == .requesting
    }

    @ViewBuilder
    private func menu(_ entry: ReaderNotebookEntry) -> some View {
        switch entry.content {
        case .annotation(let annotation):
            let origin = passage(for: annotation)
            Button { onEditAnnotation(annotation) } label: { Label("Edit", systemImage: "square.and.pencil") }
            if let pinned, !pinned.matches(origin) {
                Button {
                    trails.link(pinned, to: origin)
                    trails.clearPin()
                    PlatformHaptics.impact(.light)
                    reloadTrails()
                } label: {
                    Label("Link to “\(String(pinned.excerpt.prefix(40)))”", systemImage: "link")
                }
            }
            if pinned?.matches(origin) == true {
                Button {
                    trails.clearPin()
                    reloadTrails()
                } label: { Label("Clear trail start", systemImage: "pin.slash") }
            } else {
                Button {
                    trails.pin(origin)
                    reloadTrails()
                } label: { Label("Start a quotation trail", systemImage: "pin") }
            }
            Button { openURL(EnveNotesCaptureLink.url(book: model.book, annotation: annotation)) } label: {
                Label("Capture in Enve Notes", systemImage: "square.and.arrow.up")
            }
        case .bookmark(let bookmark):
            Button { openURL(EnveNotesCaptureLink.url(book: model.book, bookmark: bookmark)) } label: {
                Label("Capture in Enve Notes", systemImage: "square.and.arrow.up")
            }
        case .word(let word):
            Button { practiceWord = word } label: { Label("Practice in context", systemImage: "rectangle.on.rectangle.angled") }
        case .clip(let clip):
            Button { playClip(clip) } label: { Label("Play the narrator", systemImage: "play") }
                .disabled(linkedAudiobook?.stableId != clip.audiobookStableID)
        case .voiceNote(let note):
            Button(role: .destructive) { deleteVoiceNote(note) } label: { Label("Delete your recording", systemImage: "trash") }
        }
        if revealed.contains(entry.id), ReaderNotebook.isAhead(entry, of: readingPosition) {
            Button {
                spoilers.conceal(entry.id)
                revealed = spoilers.revealed
            } label: { Label("Hide again", systemImage: "eye.slash") }
        }
    }

    private func trailRow(_ link: ReaderNotebookTrails.Link, from annotation: ReaderAnnotation) -> some View {
        let origin = passage(for: annotation)
        let other = link.other(than: origin)
        return HStack(spacing: 8) {
            Image(systemName: "arrow.triangle.branch")
                .font(.hearthUI(11))
                .foregroundStyle(hearth.textTertiary)
                .accessibilityHidden(true)
            Button {
                if let other { follow(other) }
            } label: {
                VStack(alignment: .leading, spacing: 1) {
                    Text("“\(other?.excerpt ?? "")”")
                        .font(.hearthDisplay(13, weight: .regular))
                        .foregroundStyle(hearth.textSecondary)
                        .lineLimit(2)
                    if let other, other.bookStableID != model.book.stableId {
                        Text(other.bookTitle)
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textTertiary)
                            .lineLimit(1)
                    }
                }
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle())
            .accessibilityLabel("Go to linked passage")
            .accessibilityValue(other?.excerpt ?? "")
            Button {
                trails.remove(link)
                reloadTrails()
            } label: {
                Image(systemName: "xmark")
                    .font(.hearthUI(11, weight: .medium))
                    .foregroundStyle(hearth.textTertiary)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle())
            .accessibilityLabel("Remove link")
        }
        .padding(.leading, 26)
        .listRowBackground(Color.clear)
        .listRowSeparator(.hidden)
    }

    private var allEntries: [ReaderNotebookEntry] {
        ReaderNotebook.entries(
            bookmarks: model.annotationController.bookmarks,
            annotations: model.annotationController.annotations,
            words: words,
            clips: clips,
            voiceNotes: voiceNotes
        )
    }

    private var availableKinds: [ReaderNotebookKind] {
        let entries = allEntries
        return ReaderNotebookKind.allCases.filter { item in
            item == kind || (item != .clips && item != .recordings) || entries.contains(where: item.includes)
        }
    }

    private var readingPosition: ReaderNotebookReadingPosition {
        ReaderNotebookReadingPosition(
            progress: model.currentProgress,
            chapterTitle: model.currentSectionTitle,
            chapterOrder: model.tocEntries.map(\.displayTitle)
        )
    }

    private var visibleEntries: [ReaderNotebookEntry] {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        return allEntries.filter { entry in
            guard kind.includes(entry) else { return false }
            if let meaning {
                guard case .annotation(let mark) = entry.content, mark.colorHex.uppercased() == meaning.id else { return false }
            }
            guard !trimmed.isEmpty else { return true }
            return !isHidden(entry) && entry.searchableText.compactMap(\.self).contains { $0.localizedCaseInsensitiveContains(trimmed) }
        }
    }

    private var aheadCount: Int {
        allEntries.filter { ReaderNotebook.isAhead($0, of: readingPosition) }.count
    }

    private func isHidden(_ entry: ReaderNotebookEntry) -> Bool {
        !showsAhead && !revealed.contains(entry.id) && ReaderNotebook.isAhead(entry, of: readingPosition)
    }

    private var exportEntries: [ReaderNotebookEntry] {
        let shown = visibleEntries.filter { !isHidden($0) }
        return selected.isEmpty ? shown : shown.filter { selected.contains($0.id) }
    }

    private func studyPacket(includingRecordings: Bool) -> String {
        ReaderNotebook.studyPacket(
            bookTitle: model.book.title,
            author: model.book.author,
            bookStableID: model.book.stableId,
            entries: exportEntries,
            trails: trailLinks,
            includesRecordings: includingRecordings,
            location: { model.positionSummaryText(atProgress: $0) }
        )
    }

    private func reveal(_ entry: ReaderNotebookEntry) {
        spoilers.reveal([entry.id])
        revealed = spoilers.revealed
    }

    private func loadClips() async {
        guard let audiobook = profileSession.playback.linker.linkedAudiobook(for: model.book) else {
            linkedAudiobook = nil
            clips = []
            return
        }
        linkedAudiobook = audiobook
        let saved = AudiobookClipService.shared.clips(bookId: audiobook.stableId)
        guard !saved.isEmpty else {
            clips = []
            return
        }
        clips = ReaderNotebook.clips(
            saved,
            audiobookStableID: audiobook.stableId,
            audiobookDuration: audiobook.duration,
            bookmarks: await profileSession.bookStore.bookmarks(forBookStableId: audiobook.stableId)
        )
    }

    private func playClip(_ clip: ReaderNotebookClip) {
        guard let linkedAudiobook, linkedAudiobook.stableId == clip.audiobookStableID else { return }
        if let playing = voiceNotes.first(where: { $0.id == recorder?.playingNoteID }) {
            recorder?.togglePlay(playing, url: voiceStore.audioURL(for: playing, bookID: model.book.stableId))
        }
        let composition = profileSession.playback.composition
        if composition.controller.currentBook?.stableId == clip.audiobookStableID {
            composition.controller.seek(to: clip.clip.startTime)
            if !composition.controller.isPlaying { composition.controller.play() }
        } else {
            composition.bookStarter.play(linkedAudiobook, from: clip.clip.startTime, presentPlayer: false)
        }
        PlatformHaptics.selection()
    }

    private func deleteVoiceNote(_ note: ReaderVoiceNote) {
        if recorder?.playingNoteID == note.id {
            recorder?.togglePlay(note, url: voiceStore.audioURL(for: note, bookID: model.book.stableId))
        }
        if let remaining = try? voiceStore.delete(note, bookID: model.book.stableId) { voiceNotes = remaining }
    }

    private func goBack() {
        guard let place = trails.popReturn() else { return }
        reloadTrails()
        if place.bookStableID == model.book.stableId {
            guard let locator = place.locator else { return }
            model.navigateTo(locatorJSON: locator)
            dismiss()
        } else {
            openURL(EnveBookLink.readerURL(bookID: place.bookStableID, locator: EpubLocationBridge.compactReturnLocator(from: place.locator)))
        }
    }

    private func passage(for annotation: ReaderAnnotation) -> ReaderNotebookTrails.Passage {
        ReaderNotebookTrails.Passage(
            bookStableID: model.book.stableId,
            annotationID: annotation.id,
            bookTitle: model.book.title,
            excerpt: String(annotation.text.trimmingCharacters(in: .whitespacesAndNewlines).prefix(140)),
            locator: EpubLocationBridge.compactReturnLocator(from: annotation.locator)
        )
    }

    private func links(for annotation: ReaderAnnotation) -> [ReaderNotebookTrails.Link] {
        let origin = passage(for: annotation)
        return trailLinks.filter { $0.other(than: origin) != nil }
    }

    private func reloadTrails() {
        trailLinks = trails.links
        pinned = trails.pinned
        returns = trails.returns
    }

    private func follow(_ passage: ReaderNotebookTrails.Passage) {
        trails.pushReturn(.init(
            bookStableID: model.book.stableId,
            bookTitle: model.book.title,
            label: model.currentSectionTitle ?? model.book.title,
            locator: model.lastKnownLocatorJSON
        ))
        reloadTrails()
        guard passage.bookStableID == model.book.stableId else {
            openURL(EnveBookLink.readerURL(bookID: passage.bookStableID, locator: passage.locator))
            return
        }
        guard let annotation = model.annotationController.annotations.first(where: { $0.id == passage.annotationID }) else { return }
        navigate(to: ReaderNotebookEntry(content: .annotation(annotation)))
    }

    private func navigate(to entry: ReaderNotebookEntry) {
        switch entry.content {
        case .annotation(let annotation):
            if let locator = annotation.locator, model.annotationController.markRecovery == nil {
                model.navigateTo(locatorJSON: locator)
                dismiss()
            } else {
                Task {
                    await model.seekToAnnotation(annotation)
                    dismiss()
                }
            }
        case .bookmark(let bookmark):
            Task {
                await model.seekToBookmark(bookmark)
                dismiss()
            }
        case .word(let word):
            guard let locator = word.locator else { return }
            model.navigateTo(locatorJSON: locator)
            dismiss()
        case .clip(let clip):
            playClip(clip)
        case .voiceNote(let note):
            model.navigateToSavedPlace(note.locatorJSON, selectedText: note.excerpt)
            dismiss()
        }
    }

    private func bookPronunciation(for word: String) -> String? {
        let result = ReaderPronunciations(bookID: model.book.stableId, defaults: profileSession.defaults).matcher.apply(to: word)
        return result.edits.isEmpty ? nil : result.text
    }

    private func emptyNote(_ text: String) -> some View {
        VStack {
            Spacer()
            Text(text)
                .font(.hearthDisplay(16, weight: .regular))
                .foregroundStyle(hearth.textSecondary)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 32)
            Spacer()
        }
        .frame(maxWidth: .infinity)
    }
}

private struct ReaderNotebookPracticeCard: View {
    let entry: VocabEntry
    let pronunciation: String?
    let onReturn: () -> Void
    let onReviewed: (VocabEntry) -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var session: VocabStudySession

    init(
        entry: VocabEntry,
        pronunciation: String?,
        vocabulary: VocabularyEngine,
        onReturn: @escaping () -> Void,
        onReviewed: @escaping (VocabEntry) -> Void
    ) {
        self.entry = entry
        self.pronunciation = pronunciation
        self.onReturn = onReturn
        self.onReviewed = onReviewed
        let session = VocabStudySession(mode: .scheduled, vocabulary: vocabulary)
        session.start(with: [entry])
        _session = State(initialValue: session)
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                Overline("Practice in context")

                Text(session.isRevealed || session.isFinished ? entry.sentence : cloze)
                    .font(.hearthDisplay(18, weight: .regular))
                    .foregroundStyle(hearth.text)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.leading, 12)
                    .overlay(alignment: .leading) {
                        RoundedRectangle(cornerRadius: 1).fill(hearth.ember).frame(width: 2)
                    }

                if let chapter = entry.chapterTitle, !chapter.isEmpty {
                    Text(chapter)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textTertiary)
                }

                if session.isRevealed || session.isFinished {
                    VStack(alignment: .leading, spacing: 8) {
                        Text(entry.word)
                            .font(.hearthDisplay(24, weight: .medium))
                            .foregroundStyle(hearth.text)
                        if let definition = entry.definitionSnapshot, !definition.isEmpty {
                            Text(definition)
                                .font(.hearthUI(15))
                                .foregroundStyle(hearth.textSecondary)
                        }
                        if let pronunciation {
                            Text("Pronounced in this book as “\(pronunciation)”")
                                .font(.hearthCaption)
                                .foregroundStyle(hearth.textSecondary)
                        }
                        WordListeningControls(word: pronunciation ?? entry.word, sentence: entry.sentence, language: entry.sourceLanguage)
                    }
                    .transition(reduceMotion ? .identity : .opacity)
                }

                if session.isFinished {
                    Text("Reviewed. It will come back when it is due.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.statusOK)
                } else if session.isRevealed {
                    HStack(spacing: 10) {
                        QuietButton(title: "Again", systemImage: "arrow.counterclockwise") { grade(.again) }
                        Spacer()
                        EmberButton(title: "Got it") { grade(.gotIt) }
                    }
                    .disabled(session.isGrading)
                } else {
                    HStack {
                        Spacer()
                        EmberButton(title: "Show word") {
                            withAnimation(reduceMotion ? nil : .easeInOut(duration: 0.2)) { session.isRevealed = true }
                        }
                    }
                }

                if session.saveFailed {
                    Text("Couldn’t save this review.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.statusError)
                }

                if entry.locator != nil {
                    QuietButton(title: "Return to the paragraph", systemImage: "arrow.uturn.backward") {
                        dismiss()
                        onReturn()
                    }
                }
            }
            .padding(.horizontal, 24)
            .padding(.top, 26)
            .padding(.bottom, 28)
        }
        .background(hearth.bg)
    }

    private var cloze: String {
        entry.sentence.isEmpty
            ? "Recall the word you saved here."
            : entry.sentence.replacingOccurrences(of: entry.word, with: "_____", options: .caseInsensitive)
    }

    private func grade(_ action: LeitnerScheduler.Action) {
        Task {
            await session.grade(action)
            if let reviewed = session.graded.last?.entry { onReviewed(reviewed) }
        }
    }
}
#endif
