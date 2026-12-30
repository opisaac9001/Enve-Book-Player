package com.enve.envelibrary

import com.enve.core.data.util.runSuspendCatching
import com.enve.envelibrary.api.EnveLibraryApi
import com.enve.envelibrary.dto.EnveSpokenItemDto
import com.enve.envelibrary.dto.EnveSpokenPageDto
import com.enve.envelibrary.playback.EnveAudioApi
import java.io.IOException
import retrofit2.Retrofit
import javax.inject.Inject
import javax.inject.Singleton

private const val QUERY_MIN = 2
private const val QUERY_MAX = 200
private const val PAGE_LIMIT = 50
private const val TITLE_LIMIT = 300
private const val TEXT_LIMIT = 600

class EnveSpokenSearchException(val code: Int) : IOException("Enve Library narration search failed (HTTP $code)")

data class EnveSpokenPage(val items: List<EnveSpokenItemDto>, val next: Long?)

@Singleton
class EnveLibrarySpoken @Inject constructor(
    private val api: EnveLibraryApi,
    private val endpoints: EnveLibraryEndpoints,
    retrofit: Retrofit,
) {
    private val audio = retrofit.create(EnveAudioApi::class.java)

    suspend fun isCurrent(book: Int, media: String, startMs: Long): Boolean = runSuspendCatching {
        val connection = endpoints.currentConnection() ?: return@runSuspendCatching false
        val manifest = audio.audiobookManifest(book).body() ?: return@runSuspendCatching false
        endpoints.currentConnection() == connection && manifest.revision == media && startMs in 0L until manifest.totalDurationMs
    }.getOrDefault(false)

    suspend fun search(query: String, after: Long?): Result<EnveSpokenPage> = runSuspendCatching {
        val phrase = query.trim()
        require(phrase.length in QUERY_MIN..QUERY_MAX) { "Enter a phrase of 2 to 200 characters" }
        val connection = endpoints.currentConnection() ?: error("No Enve Library server configured")
        val response = api.spoken(phrase, after)
        if (!response.isSuccessful) throw EnveSpokenSearchException(response.code())
        val body = response.body() ?: throw IOException("Enve Library returned an empty narration search")
        check(endpoints.currentConnection() == connection) { "Library connection changed" }
        boundedSpokenPage(body, after)
    }
}

internal fun boundedSpokenPage(body: EnveSpokenPageDto, after: Long?): EnveSpokenPage {
    val items = body.items.asSequence()
        .filter { it.id > 0 && it.book > 0 && it.startMs >= 0 && it.endMs >= it.startMs && it.text.isNotBlank() }
        .distinctBy { it.id }
        .take(PAGE_LIMIT)
        .map {
            it.copy(
                title = it.title.trim().take(TITLE_LIMIT),
                text = it.text.trim().take(TEXT_LIMIT),
            )
        }
        .toList()
    val next = body.next?.takeIf { it > (after ?: 0L) }
    return EnveSpokenPage(items, next)
}
