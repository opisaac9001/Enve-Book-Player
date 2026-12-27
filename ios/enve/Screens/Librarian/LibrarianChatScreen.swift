import SwiftUI

struct LibrarianChatScreen: View {
    @Environment(\.profileSession) private var capturedSession
    let book: Book
    var readerConversation: LibrarianChatModel?
    var onPreviewPassage: ((LibrarianReadingCitation) -> Void)?

    var body: some View {
        let session = capturedSession ?? .owner
        if session.isOwner && !session.isRetired {
            OwnerLibrarianChatScreen(
                book: book, readerConversation: readerConversation,
                profileSession: session, onPreviewPassage: onPreviewPassage
            )
        } else {
            ContentUnavailableView("Librarian unavailable", systemImage: "books.vertical",
                description: Text("The Librarian is available in the owner profile."))
        }
    }
}

private struct OwnerLibrarianChatScreen: View {
    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss

    let profileSession: ProfileSession
    @State private var showingGuide = false
    @State private var model: LibrarianChatModel
    @State private var ambient: Color = Hearth.accent
    @State private var pendingRequest: LibrarianReadingRequest?
    @State private var pendingServer: URL?
    @State private var readingTask: Task<Void, Never>?
    @State private var showingSetup = false
    @State private var didStartLookup = false

    let onPreviewPassage: ((LibrarianReadingCitation) -> Void)?

    private var transcriptionService: AudiobookTranscriptionService { .shared }
    private var ebookContextService: EbookContextService { .shared }

    init(
        book: Book, readerConversation: LibrarianChatModel?, profileSession: ProfileSession,
        onPreviewPassage: ((LibrarianReadingCitation) -> Void)?
    ) {
        self.profileSession = profileSession
        _model = State(initialValue: readerConversation ?? LibrarianChatModel(book: book, profileSession: profileSession))
        self.onPreviewPassage = onPreviewPassage
    }

    var body: some View {
        VStack(spacing: 0) {
            header
                .padding(.horizontal, 24)
                .padding(.top, 24)
                .padding(.bottom, 14)
            statusPanel
            scopeRow
            quickPromptRow
            if model.hasHiddenHistory {
                Text("Later messages are hidden until you reach them again.")
                    .font(.hearthCaption).foregroundStyle(hearth.textSecondary)
            }
            conversation
            composer
        }
        .background(hearth.bgElevated.ignoresSafeArea())
        .sheet(isPresented: $showingGuide) {
            StoryCompanionSheet(book: model.book, session: profileSession, reading: model.readingContext)
        }
        .alert("The Librarian", isPresented: librarianAlertPresented) {
            Button("All right") { model.alertMessage = nil }
        } message: {
            Text(model.alertMessage ?? "")
        }
        .alert("Send book text?", isPresented: showingProviderConsent) {
            Button("Send text") {
                if let pendingRequest, let pendingServer,
                    pendingServer == BookIntelligenceSettingsStore.shared.librarianServerBaseURL
                {
                    model.approvedReadingServer = pendingServer
                    sendReading(pendingRequest)
                }
                pendingRequest = nil
                pendingServer = nil
            }
            Button("Cancel", role: .cancel) {
                pendingRequest = nil
                pendingServer = nil
            }
        } message: {
            Text("Your AI server will receive your question and book text. Recaps can send the entire selected section, up to your reading position, in multiple requests. This applies until you close the Librarian.")
        }
        .sheet(isPresented: $showingSetup) {
            PlaybackScreen(librarianOnly: true)
                .enveEnvironment()
        }
        .onDisappear { readingTask?.cancel() }
        .task(id: model.book.stableId) {
            if !didStartLookup, model.messages.isEmpty, let name = model.readingContext?.selectedName,
                model.modelAvailabilityMessage == nil
            {
                didStartLookup = true
                sendReading(.lookup(name, model.selectedScope))
            }
            ambient = await AmbientColorStore.shared.resolve(for: model.book)
        }
        .onAppear {
            guard model.readingContext == nil else { return }
            model.reloadTranscript()
            model.reloadEbookContext()
        }
        .onChange(of: transcriptionService.progress(for: model.book.stableId)) {
            model.reloadTranscript()
        }
        .onChange(of: transcriptionService.isGenerating(bookStableId: model.book.stableId)) {
            model.reloadTranscript()
        }
        .onChange(of: ebookContextService.progress(for: model.book.stableId)) {
            model.reloadEbookContext()
        }
        .onChange(of: ebookContextService.isBuilding(bookStableId: model.book.stableId)) {
            model.reloadEbookContext()
        }
    }

    private var header: some View {
        HStack(spacing: 14) {
            CoverTile(book: model.book, width: 46)
            VStack(alignment: .leading, spacing: 3) {
                Overline("The Librarian", color: ambient)
                Text(model.book.title)
                    .font(.hearthDisplay(17, weight: .semibold))
                    .foregroundStyle(hearth.text)
                    .lineLimit(1)
            }
            Spacer()
            Menu {
                Button("Clear the conversation", role: .destructive) {
                    model.clearConversation()
                }
            } label: {
                Image(systemName: "ellipsis")
                    .font(.hearthUI(15, weight: .semibold))
                    .foregroundStyle(hearth.text)
                    .frame(width: 44, height: 44)
                    .background {
                        Circle()
                            .fill(hearth.bg)
                            .overlay(Circle().strokeBorder(hearth.hairline, lineWidth: 1))
                    }
            }
            .accessibilityLabel("Conversation options")
            GlyphButton(systemImage: "xmark", label: "Close the Librarian") { dismiss() }
        }
    }

    @ViewBuilder
    private var statusPanel: some View {
        if model.readingContext != nil {
            if let availability = model.modelAvailabilityMessage {
                librarianSetupCard(availability)
            }
        } else if model.book.mediaType == .ebook {
            librarianEbookStatus
        } else if let availability = model.modelAvailabilityMessage {
            librarianSetupCard(availability)
        } else if transcriptionService.isGenerating(bookStableId: model.book.stableId) {
            librarianProgressCard(
                title: transcriptionService.statusText(for: model.book.stableId) ?? "Listening to that passage",
                progress: transcriptionService.progress(for: model.book.stableId)
            )
        }
    }

    @ViewBuilder
    private var librarianEbookStatus: some View {
        if ebookContextService.isBuilding(bookStableId: model.book.stableId) {
            librarianProgressCard(
                title: ebookContextService.statusText(for: model.book.stableId) ?? "Reading the book's text",
                progress: ebookContextService.progress(for: model.book.stableId)
            )
        } else if model.ebookChunks.isEmpty {
            VStack(alignment: .leading, spacing: 12) {
                librarianNoticeText(
                    glyph: "books.vertical",
                    glyphColor: ambient,
                    title: model.ebookContextStatus == .failed ? "The text could not be read" : "The book's text is needed first",
                    text: "The Librarian reads a local copy of this book before answering."
                )
                QuietButton(title: "Prepare the book's text", systemImage: "text.book.closed") {
                    Task { await model.prepareEbookContextIfNeeded() }
                }
            }
            .padding(16)
            .background(librarianCardBackground)
            .padding(.horizontal, 24)
            .padding(.bottom, 12)
        } else if let availability = model.modelAvailabilityMessage {
            librarianSetupCard(availability)
        }
    }

    private func librarianSetupCard(_ availability: String) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            librarianNoticeText(glyph: "exclamationmark.triangle", glyphColor: hearth.statusWarn, title: nil, text: availability)
            QuietButton(title: "Set up Librarian", systemImage: "gearshape") {
                showingSetup = true
            }
        }
        .padding(16)
        .background(librarianCardBackground)
        .padding(.horizontal, 24)
        .padding(.bottom, 12)
    }

    private func librarianNoticeText(glyph: String, glyphColor: Color, title: String?, text: String) -> some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: glyph)
                .font(.hearthUI(15))
                .foregroundStyle(glyphColor)
            VStack(alignment: .leading, spacing: 3) {
                if let title {
                    Text(title)
                        .font(.hearthUI(14, weight: .semibold))
                        .foregroundStyle(hearth.text)
                }
                Text(text)
                    .font(.hearthUI(12))
                    .foregroundStyle(hearth.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 0)
        }
    }

    private func librarianProgressCard(title: String, progress: Double) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(title)
                .font(.hearthUI(13, weight: .medium))
                .foregroundStyle(hearth.textSecondary)
            ProgressView(value: progress)
                .tint(ambient)
        }
        .padding(16)
        .background(librarianCardBackground)
        .padding(.horizontal, 24)
        .padding(.bottom, 12)
    }

    private var librarianCardBackground: some View {
        RoundedRectangle(cornerRadius: 14, style: .continuous)
            .fill(hearth.bg)
            .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).strokeBorder(hearth.hairline, lineWidth: 1))
    }

    private var displayedScopes: [BookIntelligenceScope] {
        model.book.mediaType == .audiobook
            ? [.lastTenMinutes, .currentChapterSoFar, .previousChapter, .bookSoFar]
            : [.bookSoFar, .currentChapterSoFar, .lastTenMinutes, .previousChapter]
    }

    private var scopeRow: some View {
        VStack(alignment: .leading, spacing: 6) {
            ScrollView(.horizontal) {
                HStack(spacing: 8) {
                    ForEach(displayedScopes) { scope in
                        PlayerAudioChip(
                            title: scope.title(for: model.book.mediaType),
                            isSelected: model.selectedScope == scope,
                            tint: ambient
                        ) {
                            model.selectedScope = scope
                        }
                    }
                }
                .padding(.horizontal, 24)
            }
            .scrollIndicators(.hidden)
            Text(model.readingContext != nil ? "Passages stop at your current reading position." : "The Librarian reads only up to where you are.")
                .font(.hearthUI(11))
                .foregroundStyle(hearth.textTertiary)
                .padding(.horizontal, 24)
        }
        .padding(.bottom, 10)
    }

    private var quickPromptRow: some View {
        ScrollView(.horizontal) {
            HStack(spacing: 8) {
                Button("Story Guide") { showingGuide = true }
                    .font(.hearthUI(13, weight: .semibold))
                    .foregroundStyle(hearth.ember)
                if let context = model.readingContext {
                    if let name = context.selectedName {
                        librarianQuickPrompt("Who is this?") {
                            sendReading(.lookup(name, model.selectedScope))
                        }
                    }
                    librarianQuickPrompt("Catch me up") { sendReading(.catchUp(model.selectedScope)) }
                } else {
                    librarianQuickPrompt("Catch me up") {
                        readingTask = Task { await model.sendCatchUp(currentTime: currentContextPosition) }
                    }
                    ForEach(["Who was involved?", "Important details", "Open threads"], id: \.self) { question in
                        librarianQuickPrompt(question) {
                            readingTask = Task { await model.send(question: question, scope: model.selectedScope, currentTime: currentContextPosition) }
                        }
                    }
                }
            }
            .padding(.horizontal, 24)
        }
        .scrollIndicators(.hidden)
        .padding(.bottom, 10)
    }

    private func librarianQuickPrompt(_ text: String, action: @escaping () -> Void) -> some View {
        Button {
            PlatformHaptics.selection()
            action()
        } label: {
            Text(text)
                .font(.hearthUI(12, weight: .medium))
                .foregroundStyle(hearth.textSecondary)
                .padding(.horizontal, 12)
                .padding(.vertical, 8)
                .background {
                    Capsule()
                        .fill(hearth.bg)
                        .overlay(Capsule().strokeBorder(hearth.hairline, lineWidth: 1))
                }
        }
        .buttonStyle(PressableStyle())
        .disabled(!canAskQuestion)
        .opacity(canAskQuestion ? 1 : 0.4)
    }

    private func sendReading(_ request: LibrarianReadingRequest) {
        let settings = BookIntelligenceSettingsStore.shared
        if !settings.activeBackend.keepsDataOnDevice, let endpoint = settings.librarianServerBaseURL, model.approvedReadingServer != endpoint {
            pendingServer = endpoint
            pendingRequest = request
            return
        }

        if case .question = request { model.draftQuestion = "" }
        readingTask = Task { await model.sendReading(request, approvedServer: model.approvedReadingServer) }
    }

    private var showingProviderConsent: Binding<Bool> {
        Binding(get: { pendingRequest != nil }, set: { _ in })
    }

    private var conversation: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(spacing: 12) {
                    if model.messages.isEmpty {
                        librarianEmptyState
                            .padding(.top, 40)
                    }
                    ForEach(model.messages) { message in
                        LibrarianMessageRow(
                            message: message, mediaType: model.book.mediaType, tint: ambient,
                            sourcesExpanded: Binding(
                                get: { model.expandedSourceMessages.contains(message.id) },
                                set: { expanded in
                                    if expanded {
                                        model.expandedSourceMessages.insert(message.id)
                                    } else {
                                        model.expandedSourceMessages.remove(message.id)
                                    }
                                }
                            )
                        ) { passage in
                            guard let onPreviewPassage else { return }
                            model.sourceMessageToRestore = message.id
                            onPreviewPassage(passage)
                            dismiss()
                        }
                        .id(message.id)
                    }
                    if model.isSending {
                        HStack(spacing: 10) {
                            ProgressView()
                                .tint(ambient)
                            Text(model.sendStatusText ?? "Thinking")
                                .font(.hearthUI(12))
                                .foregroundStyle(hearth.textTertiary)
                            Spacer()
                            Button("Stop") { readingTask?.cancel() }
                                .foregroundStyle(ambient)
                                .frame(minHeight: 44)
                        }
                        .padding(.horizontal, 4)
                        .id("librarian-progress")
                    }
                }
                .padding(.horizontal, 24)
                .padding(.bottom, 16)
            }
            .scrollIndicators(.hidden)
            .onAppear {
                if let message = model.sourceMessageToRestore {
                    proxy.scrollTo(message, anchor: .bottom)
                    model.sourceMessageToRestore = nil
                }
            }
            .onChange(of: model.messages.count) {
                guard let last = model.messages.last else { return }
                withAnimation(.smooth(duration: 0.25)) {
                    if model.isSending, last.role == .user {
                        proxy.scrollTo("librarian-progress", anchor: .bottom)
                    } else {
                        proxy.scrollTo(last.id, anchor: last.role == .assistant ? .top : .bottom)
                    }
                }
            }
        }
    }

    private var librarianEmptyState: some View {
        VStack(spacing: 10) {
            Image(systemName: "books.vertical")
                .font(.hearthUI(26))
                .foregroundStyle(hearth.textTertiary)
            Text(model.readingContext?.selectedName ?? "Ask about the story so far.")
                .font(.hearthDisplay(19))
                .foregroundStyle(hearth.textSecondary)
            Text(librarianEmptyDescription)
                .font(.hearthUI(12))
                .foregroundStyle(hearth.textTertiary)
                .multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity)
        .padding(.horizontal, 12)
    }

    private var librarianEmptyDescription: String {
        if model.book.mediaType == .ebook {
            return "Answers come from this book's local text, kept short of anywhere you haven't read."
        }
        return "Answers come from a small local transcript near your listening position, never from ahead of you."
    }

    private var composer: some View {
        VStack(spacing: 8) {
            HStack(spacing: 10) {
                TextField(model.readingContext == nil ? "Ask the Librarian" : "Ask about this book",
                    text: $model.draftQuestion, axis: .vertical)
                    .font(.hearthUI(15))
                    .foregroundStyle(hearth.text)
                    .lineLimit(1...4)
                    .textFieldStyle(.plain)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 11)
                    .background {
                        RoundedRectangle(cornerRadius: 14, style: .continuous)
                            .fill(hearth.bg)
                            .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).strokeBorder(hearth.hairline, lineWidth: 1))
                    }
                Button {
                    let question = model.draftQuestion.trimmingCharacters(in: .whitespacesAndNewlines)
                    if model.readingContext != nil {
                        sendReading(.question(question, model.selectedScope))
                    } else {
                        model.draftQuestion = ""
                        readingTask = Task {
                            await model.send(question: question, scope: model.selectedScope, currentTime: currentContextPosition)
                        }
                    }
                } label: {
                    Image(systemName: "arrow.up.circle.fill")
                        .font(.hearthUI(30))
                        .foregroundStyle(canSend ? ambient : hearth.textTertiary)
                        .frame(width: 44, height: 44)
                }
                .buttonStyle(PressableStyle())
                .disabled(!canSend)
                .accessibilityLabel("Send question")
            }
            Text(
                BookIntelligenceSettingsStore.shared.activeBackend.keepsDataOnDevice
                    ? "The book's text and this conversation stay on this device."
                    : "Your AI server receives questions and book text, including full sections for recaps."
            )
            .font(.hearthUI(11))
            .foregroundStyle(hearth.textTertiary)
        }
        .padding(.horizontal, 24)
        .padding(.top, 8)
        .padding(.bottom, 14)
    }

    private var canSend: Bool {
        !model.draftQuestion.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && canAskQuestion
    }

    private var canAskQuestion: Bool {
        !model.isSending && model.modelAvailabilityMessage == nil
    }

    private var currentContextPosition: TimeInterval {
        model.currentPosition
    }

    private var librarianAlertPresented: Binding<Bool> {
        Binding(
            get: { model.alertMessage != nil },
            set: { if !$0 { model.alertMessage = nil } }
        )
    }
}

private struct LibrarianMessageRow: View {
    let message: LibrarianMessage
    let mediaType: AppMediaType
    let tint: Color
    @Binding var sourcesExpanded: Bool
    let onCitation: (LibrarianReadingCitation) -> Void

    @Environment(\.hearth) private var hearth

    private var isUser: Bool { message.role == .user }

    var body: some View {
        HStack {
            if isUser { Spacer(minLength: 48) }

            VStack(alignment: .leading, spacing: 5) {
                if let scope = message.scope, !isUser {
                    Overline(scope.title(for: mediaType))
                }
                Text(message.text)
                    .font(isUser ? .hearthUI(15) : .hearthDisplay(15, weight: .regular))
                    .foregroundStyle(isUser ? hearth.onEmber : hearth.text)
                    .textSelection(.enabled)
                if let passages = message.readingCitations, !passages.isEmpty {
                    DisclosureGroup("Passages used", isExpanded: $sourcesExpanded) {
                        ForEach(passages) { passage in
                            Button {
                                onCitation(passage)
                            } label: {
                                HStack(alignment: .top, spacing: 6) {
                                    Image(systemName: "text.book.closed")
                                        .accessibilityHidden(true)
                                    Text(passage.excerpt)
                                        .lineLimit(2)
                                        .multilineTextAlignment(.leading)
                                }
                                .padding(.vertical, 6)
                            }
                            .buttonStyle(.plain)
                            .accessibilityHint("Preview this passage")
                        }
                    }
                    .font(.hearthUI(12))
                    .foregroundStyle(hearth.textSecondary)
                    .tint(tint)
                    .padding(.top, 5)
                }
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 11)
            .background {
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .fill(isUser ? tint : hearth.bg)
                    .overlay {
                        if !isUser {
                            RoundedRectangle(cornerRadius: 16, style: .continuous)
                                .strokeBorder(hearth.hairline, lineWidth: 1)
                        }
                    }
            }

            if !isUser { Spacer(minLength: 48) }
        }
    }
}
