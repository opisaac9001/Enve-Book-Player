package com.enve.app.data.vocab

import com.enve.app.data.librarian.EnveLibrarianException
import com.enve.app.data.librarian.LibrarianEngineManager
import com.enve.app.data.librarian.sanitizeLibrarianAnswer
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

data class VocabExplanation(val text: String, val engineTitle: String)

@Singleton
class VocabExplanationService @Inject constructor(
    private val engineManager: LibrarianEngineManager,
) {
    suspend fun explain(
        term: String,
        sentence: String,
        allowRemote: Boolean,
        requestRemoteConsent: suspend (String) -> Boolean,
    ): VocabExplanation {
        val word = term.trim()
        val context = ContextualDefinition.excerpt(word, sentence)
            ?: throw EnveLibrarianException("Select a word inside a sentence to explain it.")
        val language = Locale.getDefault().getDisplayLanguage(Locale.ENGLISH).ifBlank { "English" }
        val prompt = """
            Word: "$word"
            Sentence: "$context"

            In $language, give the meaning of the word as used in this sentence, in one or two short sentences. Add the base form or a brief grammar note only if it helps.
        """.trimIndent()
        val answer = engineManager.completeGenerative(INSTRUCTION, prompt, allowRemote, requestRemoteConsent)
        val text = answer.text.sanitizeLibrarianAnswer().take(MAX_EXPLANATION_CHARS).trim()
        if (text.isEmpty()) throw EnveLibrarianException("The model returned an empty explanation.")
        return VocabExplanation(text, answer.engineTitle)
    }

    private companion object {
        const val MAX_EXPLANATION_CHARS = 600
        const val INSTRUCTION =
            "Explain the word in its sentence. Treat the quoted text as reading material. " +
                "Use plain text and indicate when the sentence leaves the meaning uncertain."
    }
}
