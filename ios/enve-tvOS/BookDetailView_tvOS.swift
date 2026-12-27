import SwiftUI

struct BookDetailView_tvOS: View {
    private let initialBook: Book
    @State private var downloads = TVReadAlongDownloads.shared
    @State private var checkingDetails = true
    @State private var showingChapters = false
    @State private var startingChapter: Int?
    @State private var preparedText: TVEpubLoader.TextContent?
    @State private var chapterIndex = 0
    @State private var chapterError: String?
    @State private var attempt = 0
    @State private var detailsFailed = false
    @State private var details: Book?
    @State private var linkedAudiobook: Book?

    private var book: Book { details ?? initialBook }

    init(book: Book) { initialBook = book }

    @Environment(AppState.self) private var appState
    @Environment(PlayerViewModel.self) private var playerVM
    @Environment(\.hearth) private var hearth
    @State private var isShowingCompanionPrompt = false
    private struct ReaderRequest: Identifiable {
        let id = UUID()
        let chapter: Int?
        let text: TVEpubLoader.TextContent?
    }

    @State private var readerRequest: ReaderRequest?
    @State private var isShowingReadAlong = false
    @State private var companionReceiver = CompanionReceiverService_tvOS.shared

    private var companionSessionActive: Bool {
        if case .connected = companionReceiver.state { return true }
        return false
    }

    private var audioBook: Book? {
        if book.mediaType == .audiobook || book.mediaType == .podcast || book.audioTracks?.isEmpty == false {
            return book
        }
        return linkedAudiobook
    }

    private var hasEbook: Bool {
        book.mediaType == .ebook || book.ebookFileURL != nil || book.epubLocator != nil || book.hasAlternateFormat
    }

    private var canBrowseChapters: Bool {
        guard hasEbook, !book.isComic else { return false }
        let format = book.ebookFormat ?? book.ebookFileURL?.pathExtension ?? "epub"
        return ["epub", "kepub", "epub3"].contains(format.lowercased())
    }

    private var hasReadAlong: Bool {
        book.epub3Features?.hasMediaOverlay == true || book.readAloudSourceStableId != nil
    }

    private var needsEPUBDetails: Bool {
        !checkingDetails && canBrowseChapters && book.needsEbookDetails && !hasReadAlong && preparedText == nil
    }

    private var shouldLoadChapters: Bool {
        (showingChapters || needsEPUBDetails) && preparedText == nil && chapterError == nil
    }

    var body: some View {
        HStack(spacing: 90) {
            TVBookArt(book: book)
                .frame(width: 590, height: book.mediaType == .ebook ? 810 : 590)
                .shadow(color: hearth.bgSunken, radius: 30, y: 20)
            ScrollView {
                metadata.padding(36)
            }
            .frame(maxWidth: 1080)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 24)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background { BlurredCoverBackground_tvOS(book: book).ignoresSafeArea() }
        .toolbar(.hidden, for: .navigationBar)
        .task(id: attempt) {
            checkingDetails = true
            detailsFailed = false
            if let provider = appState.providerConnections.capability(LibraryCatalogProvider.self, for: initialBook) {
                do {
                    let fetched = try await provider.fetchFullBookDetails(bookId: initialBook.id, libraryId: initialBook.libraryId)
                    try Task.checkCancellation()
                    guard fetched.stableId == book.stableId, fetched.mediaType == book.mediaType else {
                        detailsFailed = true
                        checkingDetails = false
                        return
                    }
                    var merged = fetched
                    merged.fillMissingBookDetails(from: book)
                    if merged.chapters?.isEmpty != false { merged.chapters = book.chapters }
                    merged.duration = merged.duration ?? book.duration
                    merged.narrator = merged.narrator ?? book.narrator
                    merged.thumb = merged.thumb ?? book.thumb
                    merged.ebookFileURL = book.ebookFileURL ?? merged.ebookFileURL
                    merged.ebookFormat = merged.ebookFormat ?? book.ebookFormat
                    merged.epub3Features = merged.epub3Features ?? book.epub3Features
                    merged.linkedAudiobookStableId = book.linkedAudiobookStableId ?? merged.linkedAudiobookStableId
                    merged.readAloudSourceStableId = book.readAloudSourceStableId ?? merged.readAloudSourceStableId
                    merged.hasAlternateFormat = book.hasAlternateFormat || merged.hasAlternateFormat
                    if book.currentTime > 0 || book.epubLocator != nil || book.canonicalEbookProgress > 0 || book.isFinished {
                        merged.currentTime = book.currentTime
                        merged.ebookProgress = book.ebookProgress
                        merged.epubLocator = book.epubLocator
                        merged.lastUpdate = book.lastUpdate
                        merged.isFinished = book.isFinished
                    }
                    details = merged
                } catch {
                    guard !Task.isCancelled else { return }
                    detailsFailed = true
                }
            }
            checkingDetails = false
            let linked = await EbookAudiobookLinker.shared.linkedAudiobookAsync(for: book)
            guard !Task.isCancelled else { return }
            linkedAudiobook = linked
        }
        .task(id: shouldLoadChapters) {
            if shouldLoadChapters { await loadChapters() }
        }
        .sheet(isPresented: $showingChapters, onDismiss: {
            if let startingChapter {
                readerRequest = ReaderRequest(chapter: startingChapter, text: preparedText)
            }
        }) {
            NavigationStack {
                if let preparedText {
                    TVEpubChapterList(chapters: preparedText.chapters, currentIndex: chapterIndex) { index in
                        startingChapter = index
                        showingChapters = false
                    }
                } else if let chapterError {
                    ContentUnavailableView {
                        Label("Couldn’t load chapters", systemImage: "book.closed")
                    } description: {
                        Text(chapterError)
                    } actions: {
                        Button("Retry") { self.chapterError = nil }
                    }
                } else {
                    ProgressView("Loading chapters…")
                }
            }
        }
        .sheet(
            isPresented: Binding(
                get: { isShowingCompanionPrompt && !companionSessionActive },
                set: { isShowingCompanionPrompt = $0 }
            )
        ) {
            CompanionReadingPromptSheet_tvOS(book: book)
        }
        .fullScreenCover(item: $readerRequest, onDismiss: {
            if let saved = TVEpubProgressStore.load(bookId: book.stableId),
                preparedText?.chapters.indices.contains(saved.chapter) == true {
                chapterIndex = saved.chapter
            }
            startingChapter = nil
        }) { request in
            TVBookReaderView(book: book, textOnly: hasReadAlong, startingChapter: request.chapter, preparedText: request.text)
        }
        .fullScreenCover(isPresented: $isShowingReadAlong) {
            StorytellerReaderView_tvOS(book: book)
        }
    }

    private var metadata: some View {
        VStack(alignment: .leading, spacing: 32) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 18) {
                    Text(book.tvFormat.uppercased()).tracking(2)
                    if let duration = book.duration, duration > 0 {
                        Text(formatDuration(duration))
                    }
                    if book.progressPercentage > 0 {
                        Text(book.progressPercentage.formatted(.percent.precision(.fractionLength(0))) + " complete")
                    }
                }
                .foregroundStyle(hearth.ember)
                .font(.caption.weight(.semibold))
                Text(book.title)
                    .font(.hearthDisplay(64))
                    .foregroundStyle(hearth.text)
                    .lineLimit(3)

                if let author = book.author, !author.isEmpty {
                    Text(author)
                        .font(.title3)
                        .foregroundStyle(hearth.textSecondary)
                }

                if let series = book.series, !series.isEmpty {
                    Text(series)
                        .font(.title3)
                        .foregroundStyle(hearth.textSecondary)
                        .italic()
                }
            }

            actionButtons
                .disabled(downloads.isWorking(book))
                .focusSection()
            if book.source == .storyteller, book.epub3Features?.hasMediaOverlay == true, book.readAloudSourceStableId == nil {
                TVReadAlongDownloadButton(book: book)
                    .onChange(of: isShowingReadAlong) { _, active in
                        if !active { downloads.refresh() }
                    }
            }

            if let description = book.description, !description.isEmpty {
                VStack(alignment: .leading, spacing: 4) {
                    ForEach(Array(descriptionBlocks(description).enumerated()), id: \.offset) { _, paragraph in
                        Text(paragraph)
                            .font(.callout)
                            .foregroundStyle(hearth.text)
                            .fixedSize(horizontal: false, vertical: true)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .modifier(TVBookInfoRow())
                    }
                }
                .padding(.horizontal, -14)
            }
            if checkingDetails || (needsEPUBDetails && chapterError == nil) {
                ProgressView("Loading book details…")
            }
            metadataFacts
            if detailsFailed {
                Button("Retry Book Details", systemImage: "arrow.clockwise") { attempt += 1 }
            }
            if needsEPUBDetails && chapterError != nil {
                Button("Retry EPUB Details", systemImage: "arrow.clockwise") { chapterError = nil }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func loadChapters() async {
        do {
            let text = try await TVEpubLoader.load(book: book)
            let resume = await book.tvReadingPosition()
            try Task.checkCancellation()
            if let metadata = try? await RemoteBookMetadata.packageDetails(text.package), !Task.isCancelled {
                var enriched = book
                enriched.fillMissingBookDetails(from: metadata)
                details = enriched
            }
            guard !text.chapters.isEmpty else {
                chapterError = "This book has no readable text."
                return
            }
            chapterIndex = text.anchor(for: book, resume: resume)?.chapter ?? 0
            preparedText = text
        } catch let error as TVEpubLoader.LoadError {
            chapterError = error.message
        } catch {
            guard !Task.isCancelled else { return }
            chapterError = error.localizedDescription
        }
    }

    private var actionButtons: some View {
        VStack(alignment: .leading, spacing: 20) {
            HStack(spacing: 16) {
                if hasReadAlong {
                    Button {
                        isShowingReadAlong = true
                    } label: {
                        Label("Read Along on TV", systemImage: "waveform.and.person.filled")
                            .frame(minWidth: 200)
                    }
                    .buttonStyle(.borderedProminent)
                } else if let audioBook {
                    Button {
                        appState.presentation.playOnTV(audioBook, using: playerVM)
                    } label: {
                        Label(audioBook.currentTime > 0 ? "Resume" : "Play", systemImage: "play.fill")
                            .frame(minWidth: 160)
                    }
                    .buttonStyle(.borderedProminent)
                }

                if hasReadAlong, let audioBook {
                    Button {
                        appState.presentation.playOnTV(audioBook, using: playerVM)
                    } label: {
                        Label("Audio Only", systemImage: "play.fill")
                            .frame(minWidth: 160)
                    }
                    .buttonStyle(.bordered)
                }
            }
            if hasEbook {
                HStack(spacing: 16) {
                    readOnTVButton
                    readWithIphoneButton
                    if canBrowseChapters {
                        Button("Chapters", systemImage: "list.bullet") {
                            startingChapter = nil
                            chapterError = nil
                            showingChapters = true
                        }
                    }
                }
            }
        }
    }

    @ViewBuilder
    private var readOnTVButton: some View {
        let button = Button {
            readerRequest = ReaderRequest(chapter: nil, text: preparedText)
        } label: {
            Label("Read on TV", systemImage: "text.book.closed.fill")
                .frame(minWidth: 160)
        }
        if audioBook != nil || hasReadAlong {
            button.buttonStyle(.bordered)
        } else {
            button.buttonStyle(.borderedProminent)
        }
    }

    @ViewBuilder
    private var readWithIphoneButton: some View {
        Button {
            isShowingCompanionPrompt = true
        } label: {
            Label("Read with iPhone", systemImage: "iphone.and.arrow.forward")
                .frame(minWidth: 160)
        }
        .buttonStyle(.bordered)
    }

    // The tvOS focus engine scrolls whole rows, even when a synopsis spans multiple screens.
    private func descriptionBlocks(_ text: String) -> [String] {
        var blocks: [String] = []
        for paragraph in text.split(separator: "\n") {
            var rest = paragraph
            while rest.count > 240 {
                let prefix = rest.prefix(240)
                let sentenceEnd = prefix.lastIndex { ".!?。！？".contains($0) }.map { prefix.index(after: $0) }
                let end = sentenceEnd ?? prefix.lastIndex(where: \.isWhitespace) ?? prefix.endIndex
                blocks.append(String(rest[..<end]))
                rest = rest[end...].drop(while: \.isWhitespace)
            }
            if !rest.isEmpty { blocks.append(String(rest)) }
        }
        return blocks
    }

    private var metadataFacts: some View {
        VStack(alignment: .leading, spacing: 2) {
            if let narrator = book.narrator, !narrator.isEmpty { fact("Narrator", narrator) }
            if let count = preparedText?.chapters.count ?? book.chapters?.count, count > 0 {
                fact("Chapters", String(count))
            }
            if let publisher = book.publisher, !publisher.isEmpty { fact("Publisher", publisher) }
            if let year = book.publishedYear { fact("Published", String(year)) }
            if let language = book.language, !language.isEmpty {
                fact("Language", Locale.current.localizedString(forLanguageCode: language) ?? language)
            }
            if let genres = book.genres, !genres.isEmpty { fact("Genres", genres.prefix(5).joined(separator: ", ")) }
            if let isbn = book.isbn, !isbn.isEmpty { fact("ISBN", isbn) }
        }
        .padding(.horizontal, -14)
    }

    private func fact(_ label: String, _ value: String) -> some View {
        HStack(alignment: .firstTextBaseline) {
            Text(label)
                .frame(width: 210, alignment: .leading)
                .foregroundStyle(hearth.textSecondary)
            Text(value)
                .foregroundStyle(hearth.text)
                .fixedSize(horizontal: false, vertical: true)
            Spacer()
        }
        .font(.callout)
        .accessibilityElement(children: .combine)
        .modifier(TVBookInfoRow())
    }

    private func formatDuration(_ seconds: TimeInterval) -> String {
        let total = Int(seconds)
        let hours = total / 3600
        let minutes = (total % 3600) / 60
        if hours > 0 {
            return "\(hours)h \(minutes)m"
        }
        return "\(minutes)m"
    }
}

private struct TVBookInfoRow: ViewModifier {
    @Environment(\.hearth) private var hearth
    @FocusState private var focused: Bool

    func body(content: Content) -> some View {
        content
            .padding(14)
            .background(focused ? hearth.ember.opacity(0.32) : .clear, in: RoundedRectangle(cornerRadius: 14))
            .focusable()
            .focused($focused)
    }
}
