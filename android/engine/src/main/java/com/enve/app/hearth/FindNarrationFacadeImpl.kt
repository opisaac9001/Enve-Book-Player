package com.enve.app.hearth

import com.enve.core.data.model.Book
import com.enve.engine.playback.FindNarrationFacade
import com.enve.engine.playback.NarrationMatch
import com.enve.engine.playback.NarrationPage
import com.enve.envelibrary.spoken.EnveSpokenSearch
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FindNarrationFacadeImpl @Inject constructor(
    private val enveLibrary: EnveSpokenSearch,
) : FindNarrationFacade {
    override fun searchesLibrary(book: Book): Boolean = enveLibrary.supports(book)

    override suspend fun search(book: Book, phrase: String, untilMs: Long?, after: Long?): Result<NarrationPage> =
        enveLibrary.search(book, phrase, untilMs, after).map { page ->
            NarrationPage(
                matches = page.items.map { NarrationMatch(it.id, it.title, it.text, it.startMs, it.endMs) },
                next = page.next,
                version = page.version,
            )
        }
}
