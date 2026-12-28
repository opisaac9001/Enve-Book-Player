package com.enve.storyteller

import android.content.Context
import com.enve.core.data.sync.SupersededAudioProgress
import com.enve.core.data.sync.SupersededReadingProgress
import com.enve.core.data.sync.SyncSnapshot
import com.enve.storyteller.api.StorytellerApi
import com.enve.storyteller.dto.StorytellerProgressDevice
import com.enve.storyteller.dto.StorytellerProgressDocument
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

@Singleton
class StorytellerProgressClient internal constructor(
    private val api: StorytellerApi,
    deviceProvider: () -> StorytellerProgressDevice,
) {
    private val device by lazy(deviceProvider)

    @Inject constructor(api: StorytellerApi, @ApplicationContext context: Context) : this(api, {
        val preferences = context.getSharedPreferences("storyteller-progress", Context.MODE_PRIVATE)
        val id = preferences.getString("device", null) ?: UUID.randomUUID().toString().also {
            preferences.edit().putString("device", it).apply()
        }
        StorytellerProgressDevice("urn:uuid:$id", "Enve for Android")
    })

    private data class Capability(val server: String, val supported: Boolean, val expiresAt: Long)
    private data class TextFormat(val server: String, val book: String, val format: String, val expiresAt: Long)

    @Volatile private var capability: Capability? = null
    @Volatile private var textFormat: TextFormat? = null

    fun clear() {
        capability = null
        textFormat = null
    }

    internal suspend fun supported(server: String): Boolean {
        val now = System.currentTimeMillis()
        capability?.takeIf { it.server == server && now < it.expiresAt }?.let { return it.supported }
        val response = api.serverInfo()
        if (!response.isSuccessful && response.code() !in listOf(404, 405)) {
            error("Storyteller capability check failed: HTTP ${response.code()}")
        }
        val supported = "progress-sync/v3" in response.body()?.capabilities.orEmpty()
        capability = Capability(server, supported, now + 300_000L)
        return supported
    }

    private suspend fun document(id: String, format: String): StorytellerProgressDocument? {
        val response = api.getProgress(id, format)
        if (response.code() == 404 || response.code() == 204) return null
        if (!response.isSuccessful) error("Storyteller progress fetch failed: HTTP ${response.code()}")
        return response.body()
    }

    internal suspend fun read(id: String, format: String, timeline: StorytellerAudioTimeline? = null): SyncSnapshot? {
        val current = document(id, format) ?: return null
        return if (format == "audiobook") timeline?.let { current.mappedAudio(it, 1L) } else current.textSnapshot()
    }

    internal suspend fun write(
        server: String,
        id: String,
        locator: JsonObject,
        observedAt: Long,
        timeline: StorytellerAudioTimeline?,
        enabled: () -> Boolean,
    ): Boolean {
        val audio = timeline != null
        val reference = locator.progressReference(audio) ?: return false
        val locations = locator["locations"] as? JsonObject ?: return false
        val progress = (locations["totalProgression"] as? JsonPrimitive)?.doubleOrNull ?: return false
        if (progress !in 0.0..1.0 || !supported(server)) return false
        val format = if (audio) "audiobook" else {
            val now = System.currentTimeMillis()
            textFormat?.takeIf { it.server == server && it.book == id && now < it.expiresAt }?.format ?: run {
                val book = api.getBook(id).body() ?: error("Storyteller book format unavailable")
                val value = if (book.readaloud?.isReady == true) "readaloud" else "ebook"
                textFormat = TextFormat(server, id, value, now + 300_000L)
                value
            }
        }
        if (!enabled()) return true
        val submitted = StorytellerProgressDocument(Instant.ofEpochMilli(observedAt).toString(), progress, listOf(reference), device)
        val response = api.updateProgress(id, format, submitted)
        if (response.code() == 409 || response.code() == 200) {
            val stored = document(id, format) ?: error("Storyteller conflicting position unavailable")
            val current = (if (timeline != null) stored.mappedAudio(timeline, 1L) else stored.textSnapshot())
                ?: error("Storyteller conflicting position invalid")
            if (response.code() == 200 && current.updatedAt == observedAt &&
                stored.progression == progress && reference in stored.references
            ) return true
            if (audio) throw SupersededAudioProgress(current)
            throw SupersededReadingProgress(id, current)
        }
        if (response.code() != 201 && response.code() != 204) {
            error("Storyteller progress update failed: HTTP ${response.code()}")
        }
        return true
    }
}
