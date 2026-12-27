import Foundation
#if os(iOS)
@preconcurrency import ReadiumShared
#endif

enum EnveLibrarianError: LocalizedError {
    case noTranscript
    case backendUnavailable(String)
    case emptyQuestion
    case responseTimedOut
    case generationDeclined
    case contextTooLarge
    case unverifiedReadingAnswer

    var errorDescription: String? {
        switch self {
        case .noTranscript:
            return "Prepare local book context before asking Enve Librarian."
        case .backendUnavailable(let reason):
            return reason
        case .emptyQuestion:
            return "Ask a question first."
        case .generationDeclined:
            return "The on-device model declined to generate an answer."
        case .responseTimedOut:
            return "Enve Librarian took too long to answer. Try a narrower question."
        case .contextTooLarge:
            return "That passage is too large for the model. Try a narrower scope."
        case .unverifiedReadingAnswer:
            return "The model did not return a usable answer with passages. Try again or choose another model."
        }
    }
}

@MainActor
final class EnveLibrarianService {
    static let shared = EnveLibrarianService()

    private let contextRetriever = BookContextRetriever.shared

    private init() {}

    func answer(
        question rawQuestion: String,
        book: Book,
        scope: BookIntelligenceScope,
        currentTime: TimeInterval,
        contextRange: ClosedRange<TimeInterval>? = nil,
        history: [LibrarianMessage] = [],
        historyStore: HistorySessionStore = .shared,
        progress: (String) -> Void = { _ in }
    ) async throws -> String {
        let question = rawQuestion.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !question.isEmpty else { throw EnveLibrarianError.emptyQuestion }

        #if os(iOS)
        let scope = LibrarianEvidence.scope(for: question, selected: scope)
        let summary = LibrarianEvidence.wantsSummary(question)
        if summary || LibrarianEvidence.intent(question) == .recap {
            let visit = await RecapVisit(book: book, question: question, position: currentTime, history: historyStore)
            if visit.missing { return Self.missingSession }
            let groups = try await contextRetriever.recapGroups(
                for: book, scope: scope, position: currentTime, preferred: contextRange, session: visit.range
            )
            let backend = BookIntelligenceSettingsStore.shared.activeBackend
            if let message = backend.availabilityMessage() { throw EnveLibrarianError.backendUnavailable(message) }
            if summary {
                let server = backend.keepsDataOnDevice ? nil : BookIntelligenceSettingsStore.shared.librarianServerBaseURL
                let digest = try await StoryDigest.prepare(
                    groups, scope: scope, budget: backend.summaryBudgetCharacters, question: question
                )
                return try await summarize(digest, backend: backend, approvedServer: server, file: visit.file, progress: progress)
            }
            let plan = try await StoryMemory.shared.recap(groups, file: visit.file, window: visit.window)
            return try await recap(plan, backend: backend)
        }
        let context = try await contextRetriever.answerContext(
            for: book, question: question, scope: scope, currentTime: currentTime, preferredRange: contextRange
        )
        let setting = LibrarianEvidence.intent(question) == .setting
        guard !context.isEmpty else { return setting ? StorySetting.unknown : Self.insufficientReadingContext }
        let instructions = LibrarianEvidence.instructions(for: question, citations: false)
        #else
        let context = contextRetriever.context(for: book, scope: scope, currentTime: currentTime)
        guard !context.isEmpty else { throw EnveLibrarianError.noTranscript }
        let instructions = "Answer only from the supplied passages."
        #endif

        let backend = BookIntelligenceSettingsStore.shared.activeBackend
        if let message = backend.availabilityMessage() {
            throw EnveLibrarianError.backendUnavailable(message)
        }

        func prompt(contextText: String) -> String {
            """
            Book: \(book.title)
            Author: \(book.author ?? "Unknown")
            Scope: \(context.scope.promptName(for: book.mediaType))
            \(rangeDescription(context))

            Local context:
            \(contextText)

            User question:
            \(question)
            """
        }

        func reply(budget: Int) async throws -> String {
            let source = truncatedContext(context.text, to: budget)
            #if os(iOS)
            let passages = source.components(separatedBy: "\n")
            let places = setting ? try await StorySetting.ranked(passages) : []
            #endif
            let answer: String
            do {
                answer = try await backend.answer(instructions: instructions, prompt: prompt(contextText: source), history: history)
            } catch EnveLibrarianError.generationDeclined {
                #if os(iOS)
                if setting { return StorySetting.answer(places, citing: passages) }
                #endif
                return "From the book\n\n" + source
            }
            #if os(iOS)
            if setting, !StorySetting.supports(answer, places: places, citing: passages) {
                return StorySetting.answer(places, citing: passages)
            }
            if !setting && !LibrarianEvidence.supported(answer, by: passages) {
                return LibrarianEvidence.excerpts(passages)
            }
            #endif
            return answer
        }
        let budget = backend.contextBudgetCharacters
        do {
            return try await reply(budget: budget)
        } catch EnveLibrarianError.contextTooLarge {
            return try await reply(budget: budget / 2)
        }
    }

    #if os(iOS)
    private static let missingSession = "I don’t have a completed session with a start and stop for this book yet."

    struct RecapVisit {
        let window: ReturnWindow
        let file: URL
        let range: ClosedRange<Double>?
        let missing: Bool

        static func requestsLastSession(_ question: String) -> Bool {
            question.localizedCaseInsensitiveContains("last session") || question.localizedCaseInsensitiveContains("last time")
        }

        init(book: Book, question: String, position: Double, history: HistorySessionStore) async {
            let reading = book.mediaType == .ebook
            let sessions = reading ? await history.loadReadingSessions(bookId: book.stableId)
                : await history.loadListeningSessions(bookId: book.stableId)
            let scale = reading ? 1 : book.duration ?? 0
            let now = Date.now
            let previous = sessions.filter {
                $0.endTime <= now && ($0.endProgress ?? 0) * scale <= position + 0.000001
            }.max { $0.endTime < $1.endTime }
            let requested = Self.requestsLastSession(question)
            if requested, let from = previous?.startProgress, let to = previous?.endProgress,
               from >= 0, from < to, to <= 1, scale > 0, from * scale < position {
                range = (from * scale)...min(position, to * scale)
            } else {
                range = nil
            }
            missing = requested && range == nil
            window = requested || question.localizedCaseInsensitiveContains("so far") ? .extended : ReturnWindow(lastVisit: previous?.endTime)
            file = reading ? EbookContextStore.shared.memoryFile(bookStableId: book.stableId)
                : BookTranscriptStore.shared.memoryFile(bookStableId: book.stableId)
        }
    }

    func recap(_ plan: StoryRecap, backend: any LibrarianBackend) async throws -> String {
        try Task.checkCancellation()
        guard !plan.scene.isEmpty else { return Self.insufficientReadingContext }
        do {
            let response = try await backend.recap(instructions: plan.instructions, prompt: plan.prompt)
            if let supported = plan.supported(response) { return supported }
            if backend.keepsDataOnDevice, let retry = plan.retry {
                try Task.checkCancellation()
                let focused = try await backend.recap(instructions: retry.instructions, prompt: retry.prompt)
                if let supported = plan.supported(focused, focused: true) { return supported }
            }
        } catch EnveLibrarianError.generationDeclined {
            return plan.localAnswer()
        } catch EnveLibrarianError.contextTooLarge {
            let shorter = StoryRecap(scene: Array(plan.scene.suffix(4)), background: [], window: .brief)
            guard shorter.prompt.count < plan.prompt.count else { return plan.localAnswer() }
            return try await recap(shorter, backend: backend)
        } catch {
            try Task.checkCancellation()
            guard backend.keepsDataOnDevice, !(error is CancellationError),
                  (error as? URLError)?.code != .cancelled else { throw error }
        }
        return plan.localAnswer()
    }

    private static let unavailableSummary = "I couldn’t put together a reliable recap from this text. Try a shorter section."

    func summarize(
        _ digest: StoryDigest, backend: any LibrarianBackend, approvedServer: URL? = nil,
        file: URL? = nil, progress: (String) -> Void = { _ in }
    ) async throws -> String {
        guard !digest.sections.isEmpty else { return Self.insufficientReadingContext }
        let cache = backend.keepsDataOnDevice
            ? file?.deletingLastPathComponent().appendingPathComponent("librarian-notes-v1.json") : nil
        let answer = try await digest.compose(cache: cache, progress: progress) { instructions, prompt in
            guard backend.keepsDataOnDevice ||
                    (approvedServer != nil && BookIntelligenceSettingsStore.shared.librarianServerBaseURL == approvedServer) else {
                throw EnveLibrarianError.backendUnavailable("Approve sending book text to your AI provider before asking.")
            }
            return try await backend.summarize(instructions: instructions, prompt: prompt)
        }
        return answer ?? Self.unavailableSummary
    }

    func answerReading(
        _ request: LibrarianReadingRequest,
        context: LibrarianReadingContext,
        approvedServer: URL?,
        book: Book,
        historyStore: HistorySessionStore,
        progress: (String) -> Void = { _ in }
    ) async throws -> (text: String, citations: [LibrarianReadingCitation]) {
        let settings = BookIntelligenceSettingsStore.shared
        let backend = settings.activeBackend
        if let message = backend.availabilityMessage() { throw EnveLibrarianError.backendUnavailable(message) }

        let mode = LibrarianEvidence.intent(request.question)
        let summary = LibrarianEvidence.wantsSummary(request.question)
        if summary || mode == .recap {
            let position = context.locator.locations.totalProgression ?? book.canonicalEbookProgress
            let visit = await RecapVisit(book: book, question: request.question, position: position, history: historyStore)
            if visit.missing { return (Self.missingSession, []) }
            let groups = try await context.groups(
                for: request, includeEarlier: !summary && request.scope == .lastTenMinutes, session: visit.range
            )
            try Task.checkCancellation()
            guard backend.keepsDataOnDevice || (approvedServer != nil && settings.librarianServerBaseURL == approvedServer) else {
                throw EnveLibrarianError.backendUnavailable("Approve sending excerpts to your AI provider before asking.")
            }
            let text = groups.map { $0.map(\.text) }
            if groups.isEmpty, request.scope == .previousChapter {
                return ("I couldn’t find an earlier chapter with readable text before this point.", [])
            }
            if summary {
                let digest = try await StoryDigest.prepare(
                    text, scope: request.scope, budget: backend.summaryBudgetCharacters, question: request.question
                )
                let answer = try await summarize(
                    digest, backend: backend, approvedServer: approvedServer, file: visit.file, progress: progress
                )
                guard answer != Self.unavailableSummary, answer != Self.insufficientReadingContext else { return (answer, []) }
                let hits = try await digest.evidence(for: answer)
                let evidence = Self.readingEvidence(groups.flatMap { $0 }, for: request, budget: .max, ranked: hits)
                return (answer, evidence)
            }
            let plan = try await StoryMemory.shared.recap(text, file: visit.file, window: visit.window)
            let evidence = Self.readingEvidence(groups.flatMap { $0 }, for: request, budget: backend.contextBudgetCharacters,
                                                ranked: plan.scene + plan.background)
            guard !evidence.isEmpty else { return (Self.insufficientReadingContext, []) }
            return (try await recap(plan, backend: backend), evidence)
        }
        return try await answerQuestion(request, context: context, approvedServer: approvedServer, backend: backend)
    }

    func answerQuestion(
        _ request: LibrarianReadingRequest,
        context: LibrarianReadingContext,
        approvedServer: URL?,
        backend: any LibrarianBackend
    ) async throws -> (text: String, citations: [LibrarianReadingCitation]) {
        let settings = BookIntelligenceSettingsStore.shared
        let mode = LibrarianEvidence.intent(request.question)
        let passages = try await context.passages(for: request)
        try Task.checkCancellation()
        let places = mode == .setting ? try await StorySetting.ranked(passages.map(\.text)) : []
        if mode == .setting && places.isEmpty { return (StorySetting.unknown, []) }
        let question = String(request.question.prefix(1_200))
        let direct = mode == .lookup || mode == .question ? StoryQuestion(question) : nil
        let hits: [LibrarianEvidence.Hit]
        if let direct {
            hits = try await direct.scenes(
                passages.map(\.text), sections: passages.map { $0.locator.href.string },
                budget: min(backend.contextBudgetCharacters, 7_000)
            )
        } else {
            hits = mode == .setting ? StorySetting.evidence(places, limit: 6)
                : try await LibrarianEvidence.ranked(passages.map(\.text), question: request.question)
        }
        func answer(budget: Int) async throws -> (text: String, citations: [LibrarianReadingCitation]) {
            guard backend.keepsDataOnDevice || (approvedServer != nil && settings.librarianServerBaseURL == approvedServer) else {
                throw EnveLibrarianError.backendUnavailable("Approve sending excerpts to your AI provider before asking.")
            }
            let evidence = Self.readingEvidence(passages, for: request, budget: budget, ranked: hits)
            guard !evidence.isEmpty else { return (Self.insufficientReadingContext, []) }
            if let direct, !direct.keywords.isDisjoint(with: ["stole", "win", "propose", "want"]) || direct.meeting || direct.housing,
               let answer = direct.reply(evidence.map(\.excerpt)) {
                return (answer, evidence)
            }
            let excerpts = evidence.map { "[\($0.id)] \($0.excerpt)" }.joined(separator: "\n\n")
            do {
                let response = try await backend.answerReading(
                    instructions: direct?.instruction ?? LibrarianEvidence.instructions(for: mode, citations: true),
                    prompt: "Question: \(question)\n\nExcerpts (in reading order):\n\(excerpts)"
                )
                return try Self.validatedReadingAnswer(response, evidence: evidence, places: places, question: direct)
            } catch EnveLibrarianError.unverifiedReadingAnswer, EnveLibrarianError.generationDeclined {
                if mode == .setting { return (StorySetting.answer(places, citing: evidence.map(\.excerpt)), evidence) }
                if let direct { return Self.localReply(direct, evidence: evidence) }
                return Self.quotedAnswer(evidence)
            }
        }

        let budget = min(backend.contextBudgetCharacters, 9_000)
        do {
            return try await answer(budget: budget)
        } catch EnveLibrarianError.contextTooLarge {
            return try await answer(budget: budget / 2)
        }
    }

    static func readingEvidence(
        _ passages: [LibrarianReadingContext.Passage],
        for request: LibrarianReadingRequest,
        budget: Int,
        ranked: [LibrarianEvidence.Hit]? = nil
    ) -> [LibrarianReadingCitation] {
        let hits = ranked ?? (try? LibrarianEvidence.select(passages.map(\.text), question: request.question, limit: 6)) ?? []
        var remaining = budget
        var result: [LibrarianReadingCitation] = []
        for hit in hits {
            let excerpt = hit.text
            guard remaining >= excerpt.count + 16 else { continue }
            let locator = passages[hit.source].locator.copy(text: {
                $0 = Locator.Text(highlight: String(excerpt.prefix(160)))
            })
            guard let json = try? locator.jsonString() else { continue }
            result.append(.init(id: result.count + 1, excerpt: excerpt, locatorJSON: json))
            remaining -= excerpt.count + 16
        }
        return result
    }

    static func validatedReadingAnswer(
        _ raw: String,
        evidence: [LibrarianReadingCitation],
        places: [StorySetting] = [],
        question: StoryQuestion? = nil
    ) throws -> (text: String, citations: [LibrarianReadingCitation]) {
        var text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if text.hasPrefix("```"), text.hasSuffix("```"), let firstLine = text.firstIndex(of: "\n") {
            text = String(text[text.index(after: firstLine)...].dropLast(3))
        }
        guard let response = try? JSONDecoder().decode(ReadingReply.self, from: Data(text.utf8)) else {
            throw EnveLibrarianError.unverifiedReadingAnswer
        }
        let answer = response.answer.trimmingCharacters(in: .whitespacesAndNewlines)
        if !places.isEmpty {
            let cited = evidence.filter { response.sources.contains($0.id) }
            guard answer.count <= 600, !cited.isEmpty, Set(response.sources).count == cited.count,
                  StorySetting.supports(answer, places: places, citing: cited.map(\.excerpt)) else {
                return (StorySetting.answer(places, citing: evidence.map(\.excerpt)), evidence)
            }
            return (answer, cited)
        }
        if let question {
            let cited = evidence.filter { response.sources.contains($0.id) }
            guard !cited.isEmpty, Set(response.sources).count == cited.count else {
                return localReply(question, evidence: evidence)
            }
            if let verified = question.verified(answer, sources: cited.map(\.excerpt)) {
                return (verified, cited)
            }
            if let match = evidence.first(where: { scene in
                !response.sources.contains(scene.id) && question.accepts(answer, sources: [scene.excerpt])
            }) {
                return (answer, [match])
            }
            return localReply(question, evidence: evidence)
        }
        if answer.isEmpty, response.sources.isEmpty { return (insufficientReadingContext, []) }
        let numbers = Set(response.sources)
        let citations = evidence.filter { numbers.contains($0.id) }
        guard !answer.isEmpty, answer.count <= 1_200, !citations.isEmpty, citations.count == numbers.count else {
            throw EnveLibrarianError.unverifiedReadingAnswer
        }
        let excerpts = citations.map(\.excerpt)
        if !LibrarianEvidence.supported(answer, by: excerpts) {
            return quotedAnswer(evidence)
        }
        return (answer, citations)
    }

    private static func localReply(
        _ question: StoryQuestion, evidence: [LibrarianReadingCitation]
    ) -> (text: String, citations: [LibrarianReadingCitation]) {
        guard let answer = question.reply(evidence.map(\.excerpt)) else { return (insufficientReadingContext, []) }
        return (answer, evidence)
    }

    private static func quotedAnswer(_ evidence: [LibrarianReadingCitation]) -> (text: String, citations: [LibrarianReadingCitation]) {
        (LibrarianEvidence.excerpts(evidence.map(\.excerpt)), evidence)
    }

    private struct ReadingReply: Decodable {
        let answer: String
        let sources: [Int]
    }

    static let insufficientReadingContext = "The passages available up to this point don’t show enough to answer."
    #endif

    func availabilityMessage() -> String? {
        BookIntelligenceSettingsStore.shared.activeBackend.availabilityMessage()
    }

    private func truncatedContext(_ text: String, to maxCharacters: Int) -> String {
        guard text.count > maxCharacters else { return text }
        let suffix = String(text.suffix(maxCharacters))
        guard let newline = suffix.firstIndex(of: "\n") else { return suffix }
        let trimmed = String(suffix[suffix.index(after: newline)...])
        return trimmed.isEmpty ? suffix : trimmed
    }

    private func rangeDescription(_ context: BookContextResult) -> String {
        switch context.source {
        case .audiobookTranscript:
            return "Allowed time range: \(PlaybackTime.clock(context.range.lowerBound)) to \(PlaybackTime.clock(context.range.upperBound))"
        case .ebookText:
            return "Allowed reading range: \(formatProgress(context.range.lowerBound)) to \(formatProgress(context.range.upperBound))"
        }
    }

    private func formatProgress(_ progress: Double) -> String {
        "\(Int((min(max(progress, 0), 1) * 100).rounded()))%"
    }
}
