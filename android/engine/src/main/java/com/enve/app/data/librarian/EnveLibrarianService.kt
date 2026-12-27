package com.enve.app.data.librarian

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

class EnveLibrarianException(message: String) : Exception(message)

@Singleton
class EnveLibrarianService @Inject constructor(
    private val contextService: EbookContextService,
    private val contextRetriever: BookContextRetriever,
    private val memory: StoryMemory,
    private val engineManager: LibrarianEngineManager,
) {
    fun isRecap(question: String): Boolean = LibrarianEvidence.intent(question) == LibrarianEvidence.Intent.RECAP

    suspend fun answer(
        question: String,
        book: LibrarianBookRef,
        scope: BookIntelligenceScope,
        currentProgress: Double,
        readingAnchor: LibrarianReadingAnchor? = null,
        history: List<LibrarianMessage> = emptyList(),
        requestRemoteConsent: suspend (String) -> Boolean = { false },
    ): LibrarianAnswer {
        val turn = StoryDialogue.resolve(question.trim(), history, scope)
        turn.clarification?.let { return LibrarianAnswer(it, "Enve Librarian") }
        val trimmed = turn.question
        if (trimmed.isBlank()) throw EnveLibrarianException("Ask a question first.")
        val ebook = contextService.prepareContext(book, readingAnchor)
        if (isRecap(trimmed) || readingAnchor != null && LibrarianEvidence.intent(trimmed) == LibrarianEvidence.Intent.SUMMARY) {
            val recap = memory.recap(ebook, book, readingAnchor, currentProgress, scope, trimmed)
                ?: return LibrarianAnswer(
                    if (trimmed.contains("last session", true) || trimmed.contains("last time", true)) {
                        "I don’t have a completed reading session with a start and stop for this book yet."
                    } else INSUFFICIENT_READING_CONTEXT, "Enve Librarian",
                )
            if (engineManager.selectedPreference() != LibrarianEnginePreference.LOCAL_EXTRACTIVE) {
                try {
                    val generated = engineManager.completeGenerative(
                        recap.instruction, recap.prompt, true, requestRemoteConsent,
                        liteRtPrompt = "Retell only the following facts.\n\n" + recap.rewrite,
                    )
                    val answer = generated.text.sanitizeLibrarianAnswer()
                    if (recap.accepts(answer)) return generated.copy(text = answer, citations = recap.citations)
                } catch (e: EnveLibrarianException) {
                    if (engineManager.selectedPreference() != LibrarianEnginePreference.AUTOMATIC) throw e
                }
            }
            return withContext(Dispatchers.Default) { recap.localAnswer() }
        }
        val context = if (readingAnchor == null) {
            contextRetriever.contextForWithFallback(book, scope, currentProgress, trimmed)
        } else {
            withContext(Dispatchers.Default) { readingContext(ebook.chunks, readingAnchor, scope, trimmed) }
        }
        if (context.isEmpty) return LibrarianAnswer(INSUFFICIENT_READING_CONTEXT, "Enve Librarian")
        val answer = engineManager.answer(trimmed, book, context, requestRemoteConsent = requestRemoteConsent)
        val text = answer.text.sanitizeLibrarianAnswer()
        if (answer.engineTitle == "Basic Local") return answer.copy(text = text)
        val sources = if (answer.citations.isEmpty()) context.text.lines() else answer.citations.map { it.excerpt }
        val direct = readingAnchor != null && LibrarianEvidence.intent(trimmed) in setOf(LibrarianEvidence.Intent.QUESTION, LibrarianEvidence.Intent.LOOKUP)
        val verified = withContext(Dispatchers.Default) {
            if (direct) StoryQuestion(trimmed).accepts(text, sources) else LibrarianEvidence.supported(text, sources)
        }
        if (!verified) {
            return withContext(Dispatchers.Default) { context.extractiveReadingAnswer(trimmed, "Basic Local") }
        }
        return answer.copy(text = text)
    }
}

@Singleton
class LocalExtractiveLibrarianEngine @Inject constructor() : LibrarianGenerationEngine {
    override val preference = LibrarianEnginePreference.LOCAL_EXTRACTIVE
    override val title = "Basic Local"

    override suspend fun status(): LibrarianEngineStatus =
        LibrarianEngineStatus(
            preference = preference,
            availability = LibrarianEngineAvailability.AVAILABLE,
            title = title,
            detail = "Always available",
            isUsable = true,
        )

    override suspend fun answer(question: String, book: LibrarianBookRef, context: BookContextResult): LibrarianAnswer {
        return withContext(Dispatchers.Default) { context.extractiveReadingAnswer(question, title) }
    }
}

internal fun String.sanitizeLibrarianAnswer(): String {
    val withoutClosedThinkBlocks = replace(Regex("(?is)<think\\b[^>]*>.*?</think>"), " ")
    val withoutDanglingThinkBlock = withoutClosedThinkBlocks.replace(Regex("(?is)<think\\b[^>]*>.*$"), " ")
    val withoutStrayThinkTags = withoutDanglingThinkBlock
        .replace(Regex("(?is)</?think\\b[^>]*>"), " ")
    return withoutStrayThinkTags
        .replace(Regex("\\n{3,}"), "\n\n")
        .trim()
}
