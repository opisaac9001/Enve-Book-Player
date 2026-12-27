import Combine
import Foundation

@MainActor
@Observable
final class LibrarianChatModel: Identifiable {
    let book: Book
    let readingContext: LibrarianReadingContext?
    private var conversation: [LibrarianMessage] = []

    @ObservationIgnored private var playbackObservation: AnyCancellable?
    private(set) var currentPosition: Double

    var messages: [LibrarianMessage] {
        guard readingContext == nil else { return conversation }
        return history(at: currentPosition)
    }

    var hasHiddenHistory: Bool { messages.count < conversation.count }

    private func history(at position: Double) -> [LibrarianMessage] {
        let end = book.mediaType == .ebook ? 1 : book.duration ?? 0
        return conversation.filter { message in
            if let marker = message.position { return marker <= position }
            return end > 0 && position >= end
        }
    }

    private func save(_ message: LibrarianMessage) {
        conversation.append(message)
        conversation = Array(conversation.suffix(80))
        conversationStore.saveMessages(conversation, bookStableId: book.stableId)
    }
    var transcriptSegments: [TranscriptSegment] = []
    var ebookChunks: [EbookContextChunk] = []
    var ebookContextStatus: BookTranscriptStatus = .missing
    var isSending = false
    var sendStatusText: String?
    var alertMessage: String?
    var selectedScope: BookIntelligenceScope
    var draftQuestion = ""
    var approvedReadingServer: URL?
    var expandedSourceMessages = Set<UUID>()
    var sourceMessageToRestore: UUID?

    @ObservationIgnored private lazy var transcriptStore = BookTranscriptStore.shared
    @ObservationIgnored private lazy var ebookContextStore = EbookContextStore.shared
    @ObservationIgnored private lazy var conversationStore = LibrarianConversationStore.shared
    @ObservationIgnored private lazy var contextRetriever = BookContextRetriever.shared
    @ObservationIgnored private lazy var transcriptionService = AudiobookTranscriptionService.shared
    @ObservationIgnored private lazy var ebookContextService = EbookContextService.shared
    @ObservationIgnored private lazy var librarianService = EnveLibrarianService.shared

    @ObservationIgnored private let profileSession: ProfileSession
    private var isAvailable: Bool { profileSession.isOwner && !profileSession.isRetired }

    init(
        book: Book, readingContext: LibrarianReadingContext? = nil, profileSession: ProfileSession = .owner
    ) {
        self.profileSession = profileSession
        self.book = book
        self.readingContext = readingContext
        self.currentPosition = book.mediaType == .ebook ? book.canonicalEbookProgress : book.currentTime
        self.selectedScope = book.mediaType == .ebook ? .bookSoFar : .lastTenMinutes
        guard isAvailable, readingContext == nil else { return }
        if book.mediaType == .audiobook {
            let playback = profileSession.playback.controller
            let snapshot = playback.snapshot
            if snapshot.currentBook?.stableId == book.stableId { currentPosition = snapshot.position }
            playbackObservation = playback.snapshots
                .receive(on: RunLoop.main)
                .sink { [weak self] snapshot in
                    guard let self, self.isAvailable, snapshot.currentBook?.stableId == self.book.stableId else { return }
                    self.currentPosition = snapshot.position
                }
        }
        conversation = conversationStore.loadMessages(bookStableId: book.stableId)
        reloadTranscript()
        reloadEbookContext()
    }

    var modelAvailabilityMessage: String? {
        guard isAvailable else { return "The Librarian is available in the owner profile." }
        return librarianService.availabilityMessage()
    }

    func reloadTranscript() {
        guard isAvailable else { return }
        transcriptSegments = transcriptStore.loadTranscript(bookStableId: book.stableId)?.segments ?? []
    }

    func reloadEbookContext() {
        guard isAvailable else { return }
        let context = ebookContextStore.loadContext(bookStableId: book.stableId)
        ebookChunks = context?.chunks ?? []
        ebookContextStatus = context?.manifest.status ?? .missing
    }

    func prepareEbookContextIfNeeded() async {
        guard isAvailable else { return }
        guard book.mediaType == .ebook, ebookChunks.isEmpty else { return }
        do {
            try await ebookContextService.prepareContext(for: book)
        } catch {
            alertMessage = error.localizedDescription
        }
        reloadEbookContext()
    }

    func clearConversation() {
        guard isAvailable else { return }
        conversation = []
        expandedSourceMessages.removeAll()
        sourceMessageToRestore = nil
        if readingContext == nil { conversationStore.clear(bookStableId: book.stableId) }
    }

    func send(
        question: String,
        scope: BookIntelligenceScope,
        currentTime: TimeInterval,
        contextRange: ClosedRange<TimeInterval>? = nil
    ) async {
        let trimmed = question.trimmingCharacters(in: .whitespacesAndNewlines)
        guard isAvailable, readingContext == nil, !trimmed.isEmpty, !isSending else { return }

        isSending = true
        sendStatusText = "Preparing context"
        defer {
            isSending = false
            sendStatusText = nil
        }

        let scope = LibrarianEvidence.scope(for: trimmed, selected: scope)
        let history = history(at: currentTime)
        save(LibrarianMessage(role: .user, text: trimmed, scope: scope, position: currentTime))

        do {
            let resolvedRange = await resolvedContextRange(
                question: trimmed,
                scope: scope,
                currentTime: currentTime,
                contextRange: contextRange
            )
            try await prepareContext(range: resolvedRange)
            guard isAvailable, !Task.isCancelled else { return }
            sendStatusText = "Thinking"
            let summary = book.mediaType == .audiobook && LibrarianEvidence.wantsSummary(trimmed) && scope != .lastTenMinutes
            let range = summary ? contextRetriever.contextRange(for: book, scope: scope, currentTime: currentTime) : resolvedRange
            var answer = try await librarianService.answer(
                question: trimmed,
                book: book,
                scope: scope,
                currentTime: currentTime,
                contextRange: range,
                history: history,
                historyStore: profileSession.historyStore,
                progress: { self.sendStatusText = $0 }
            )
            guard isAvailable, !Task.isCancelled else { return }
            if summary, let range, !librarianContextCovers(range: range), answer != EnveLibrarianService.insufficientReadingContext {
                answer = "I only have part of this transcribed, so this recap may skip events.\n\n" + answer
            }
            save(LibrarianMessage(role: .assistant, text: answer, scope: scope, position: currentTime))
        } catch {
            guard isAvailable, !Task.isCancelled else { return }
            alertMessage = error.localizedDescription
        }
    }

    func sendReading(_ request: LibrarianReadingRequest, approvedServer: URL?) async {
        guard isAvailable, let readingContext, !isSending else { return }

        isSending = true
        sendStatusText = "Finding passages"
        defer {
            isSending = false
            sendStatusText = nil
        }
        let turn = StoryDialogue.resolve(request, history: conversation)
        conversation.append(LibrarianMessage(role: .user, text: request.question, scope: request.scope))
        if let clarification = turn.clarification {
            conversation.append(LibrarianMessage(role: .assistant, text: clarification, scope: request.scope))
            return
        }
        do {
            let answer = try await librarianService.answerReading(
                turn.request, context: readingContext, approvedServer: approvedServer,
                book: book, historyStore: profileSession.historyStore,
                progress: { self.sendStatusText = $0 }
            )
            guard isAvailable, !Task.isCancelled else { return }
            conversation.append(LibrarianMessage(
                role: .assistant,
                text: answer.text,
                scope: request.scope,
                readingCitations: answer.citations
            ))
        } catch {
            guard isAvailable, !Task.isCancelled else { return }
            alertMessage = error.localizedDescription
        }
    }

    func sendCatchUp(currentTime: TimeInterval) async {
        guard isAvailable else { return }
        await send(question: "Catch me up.", scope: selectedScope, currentTime: currentTime)
    }

    private func resolvedContextRange(
        question: String,
        scope: BookIntelligenceScope,
        currentTime: TimeInterval,
        contextRange: ClosedRange<TimeInterval>?
    ) async -> ClosedRange<TimeInterval>? {
        guard book.mediaType == .audiobook else { return contextRange }
        if LibrarianEvidence.intent(question) == .recap, EnveLibrarianService.RecapVisit.requestsLastSession(question) {
            let visit = await EnveLibrarianService.RecapVisit(
                book: book, question: question, position: currentTime, history: profileSession.historyStore
            )
            guard let range = visit.range else { return nil }
            return max(range.lowerBound, range.upperBound - 180)...range.upperBound
        }
        return contextRetriever.librarianRange(
            for: book,
            question: question,
            scope: scope,
            currentTime: currentTime,
            preferredRange: contextRange
        )
    }

    private func prepareContext(range: ClosedRange<TimeInterval>?) async throws {
        if book.mediaType == .ebook {
            try await ebookContextService.prepareContext(for: book)
            reloadEbookContext()
            return
        }

        guard book.mediaType == .audiobook else { return }
        reloadTranscript()
        guard let range, !librarianContextCovers(range: range) else { return }

        sendStatusText = "Listening to that passage"
        _ = try await transcriptionService.generateTranscript(
            for: book,
            startTime: range.lowerBound,
            endTime: range.upperBound
        )
        reloadTranscript()
    }

    private func librarianContextCovers(range: ClosedRange<TimeInterval>) -> Bool {
        let selected =
            transcriptSegments
            .filter { $0.endTime >= range.lowerBound && $0.startTime <= range.upperBound }
            .sorted { $0.startTime < $1.startTime }
        guard let first = selected.first, let last = selected.last else { return false }

        let tolerance: TimeInterval = 45
        return first.startTime <= range.lowerBound + tolerance
            && last.endTime >= range.upperBound - tolerance
            && zip(selected, selected.dropFirst()).allSatisfy { $1.startTime - $0.endTime <= tolerance }
    }
}
