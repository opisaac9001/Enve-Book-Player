package com.enve.app.data.librarian

import android.content.Context
import android.util.AtomicFile
import com.enve.core.data.local.DEFAULT_ADULT_PROFILE_ID
import com.enve.core.data.local.ProfileStorageLocations
import com.enve.core.auth.CredentialVault
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class LibrarianRemoteServerSettings(
    val serverUrl: String = "",
    val model: String = "",
) {
    val normalizedBaseUrl: String get() = normalizeLlmBaseUrl(serverUrl)
    val isConfigured: Boolean get() = normalizedBaseUrl.isNotBlank() && model.isNotBlank()
}

@Singleton
class LibrarianRemoteServerStore @Inject constructor(
    @ApplicationContext context: Context,
    private val vault: CredentialVault,
    private val locations: ProfileStorageLocations = ProfileStorageLocations.forProfile(context, DEFAULT_ADULT_PROFILE_ID),
) {
    private val file = AtomicFile(File(locations.filesDirectory, "enve-librarian/remote-server.json"))
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutex = Mutex()

    suspend fun load(): LibrarianRemoteServerSettings = withContext(Dispatchers.IO) {
        mutex.withLock { readSettings() }
    }

    suspend fun save(settings: LibrarianRemoteServerSettings, apiKey: String? = null) = withContext(Dispatchers.IO) {
        mutex.withLock {
            readSettings()
            val endpoint = settings.normalizedBaseUrl
            require(settings.serverUrl.isBlank() || endpoint.isNotEmpty()) { "Enter a valid HTTP or HTTPS API server URL." }
            if (apiKey != null && endpoint.isNotEmpty()) {
                val key = "librarian_remote_api_key:$endpoint"
                if (apiKey.isBlank()) vault.remove(key) else vault.put(key, apiKey)
            }
            writeSettings(settings)
        }
    }

    fun apiKey(endpoint: String): String? =
        endpoint.takeIf(String::isNotEmpty)?.let { vault.get("librarian_remote_api_key:$it") }?.takeIf(String::isNotBlank)

    private fun readSettings(): LibrarianRemoteServerSettings {
        val stored = try {
            file.openRead().bufferedReader().use { json.decodeFromString<StoredSettings>(it.readText()) }
        } catch (_: java.io.FileNotFoundException) {
            null
        } catch (_: kotlinx.serialization.SerializationException) {
            null
        }
        if (stored?.version == 2) return LibrarianRemoteServerSettings(stored.serverUrl, stored.model)

        val oldUrl = stored?.serverUrl.orEmpty().trim().trimEnd('/')
        val url = if (oldUrl.isBlank()) "" else {
            val base = if ("://" in oldUrl) oldUrl else "http://$oldUrl"
            if (base.endsWith("/v1")) base else "$base/v1"
        }
        val settings = LibrarianRemoteServerSettings(url, stored?.model.orEmpty())
        vault.get(LEGACY_KEY)?.let { key ->
            if (settings.normalizedBaseUrl.isNotEmpty()) vault.put("librarian_remote_api_key:${settings.normalizedBaseUrl}", key)
            vault.remove(LEGACY_KEY)
        }
        if (stored != null) writeSettings(settings)
        return settings
    }

    private fun writeSettings(settings: LibrarianRemoteServerSettings) {
        file.baseFile.parentFile?.mkdirs()
        val stream = file.startWrite()
        try {
            stream.write(json.encodeToString(StoredSettings(settings.serverUrl, settings.model, 2)).toByteArray())
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }

    @Serializable
    private data class StoredSettings(val serverUrl: String = "", val model: String = "", val version: Int = 1)

    private companion object {
        const val LEGACY_KEY = "librarian_remote_api_key"
    }
}

class LibrarianRemoteConsentDeclined : Exception()

@Singleton
class RemoteServerLibrarianEngine @Inject constructor(
    private val store: LibrarianRemoteServerStore,
) {
    val preference = LibrarianEnginePreference.REMOTE_SERVER
    val title = "API Server"

    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(300, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    suspend fun status(): LibrarianEngineStatus {
        val settings = store.load()
        return if (settings.isConfigured) {
            LibrarianEngineStatus(
                preference = preference,
                availability = LibrarianEngineAvailability.AVAILABLE,
                title = title,
                detail = "${settings.model} @ ${settings.normalizedBaseUrl}",
                isUsable = true,
            )
        } else {
            LibrarianEngineStatus(
                preference = preference,
                availability = LibrarianEngineAvailability.MODEL_MISSING,
                title = title,
                detail = "Add a server URL and model to use your own LLM server",
                isUsable = false,
            )
        }
    }

    suspend fun answer(
        question: String,
        context: BookContextResult,
        requestRemoteConsent: suspend (String) -> Boolean,
    ): LibrarianAnswer {
        val text = complete(
            instruction = LIBRARIAN_SYSTEM_INSTRUCTION,
            prompt = context.readingPrompt(question) ?: buildRemotePrompt(question, context),
            requestRemoteConsent = requestRemoteConsent,
        )
        return context.generatedAnswer(text, title)
    }

    suspend fun complete(
        instruction: String,
        prompt: String,
        requestRemoteConsent: suspend (String) -> Boolean,
    ): String {
        val settings = store.load()
        if (!settings.isConfigured) throw EnveLibrarianException("Set up the API server in model settings first.")
        val endpoint = settings.normalizedBaseUrl
        if (!requestRemoteConsent(endpoint)) throw LibrarianRemoteConsentDeclined()
        val request = ChatRequestDto(
            model = settings.model,
            messages = listOf(
                ChatMessageDto(role = "system", content = instruction),
                ChatMessageDto(role = "user", content = prompt),
            ),
        )
        val response = withContext(Dispatchers.IO) {
            execute(
                Request.Builder()
                    .url("$endpoint/chat/completions")
                    .post(json.encodeToString(ChatRequestDto.serializer(), request).toRequestBody(JSON_MEDIA_TYPE))
                    .authorized(endpoint)
                    .build()
            ) { body -> json.decodeFromString(ChatResponseDto.serializer(), body) }
        }
        val text = response.choices.firstOrNull()?.message?.content?.trim().orEmpty()
        if (text.isBlank()) throw EnveLibrarianException("The API server did not return an answer.")
        return text
    }

    suspend fun availableModels(settings: LibrarianRemoteServerSettings): List<String> = withContext(Dispatchers.IO) {
        val base = settings.normalizedBaseUrl
        if (base.isBlank()) throw EnveLibrarianException("Enter a server URL first.")
        val response = execute(
            Request.Builder().url("$base/models").get().authorized(base).build()
        ) { body -> json.decodeFromString(ModelListDto.serializer(), body) }
        response.data.map { it.id }.filter { it.isNotBlank() }
    }

    private fun <T> execute(request: Request, parse: (String) -> T): T {
        val response = try {
            client.newCall(request).execute()
        } catch (_: java.io.IOException) {
            throw EnveLibrarianException("Could not reach the API server.")
        }
        response.use {
            if (!it.isSuccessful) throw EnveLibrarianException("The API server returned HTTP ${it.code}.")
            val body = it.body?.string().orEmpty()
            return runCatching { parse(body) }
                .getOrElse { throw EnveLibrarianException("The API server returned an unexpected response.") }
        }
    }

    private fun Request.Builder.authorized(endpoint: String): Request.Builder = apply {
        store.apiKey(endpoint)?.let { header("Authorization", "Bearer $it") }
    }

    @Serializable
    private data class ChatMessageDto(val role: String, val content: String)

    @Serializable
    private data class ChatRequestDto(
        val model: String,
        val messages: List<ChatMessageDto>,
        val stream: Boolean = false,
    )

    @Serializable
    private data class ChatResponseDto(val choices: List<Choice> = emptyList()) {
        @Serializable
        data class Choice(val message: Message? = null)

        @Serializable
        data class Message(val content: String? = null)
    }

    @Serializable
    private data class ModelListDto(val data: List<Entry> = emptyList()) {
        @Serializable
        data class Entry(val id: String = "")
    }

    private companion object {
        val JSON_MEDIA_TYPE = "application/json".toMediaType()
    }
}

private fun buildRemotePrompt(question: String, context: BookContextResult): String =
    """
    Scope: ${context.scope.promptName}

    ${LibrarianEvidence.intent(question).instruction}
    Relevant ebook context:
    ${context.text.replace(Regex("\\s+"), " ").trim().takeLast(REMOTE_PROMPT_CONTEXT_CHARS)}

    Question:
    $question
    """.trimIndent()

internal fun normalizeLlmBaseUrl(raw: String): String {
    val input = raw.trim()
    if (input.isEmpty()) return ""
    val explicitScheme = "://" in input
    val url = (if (explicitScheme) input else "https://$input").toHttpUrlOrNull() ?: return ""
    if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) return ""
    val host = url.host
    val octets = host.split('.').map { it.toIntOrNull() }
    val localIpv4 = octets.size == 4 && octets.all { it != null && it in 0..255 } &&
        (octets[0] in listOf(10, 127) || octets[0] == 192 && octets[1] == 168 || octets[0] == 172 && (octets[1] ?: -1) in 16..31)
    val localIpv6 = host == "::1" || ':' in host && (host.startsWith("fc") || host.startsWith("fd") || host.startsWith("fe80:"))
    val local = ('.' !in host && ':' !in host) || localIpv6 || host.endsWith(".local") || host.endsWith(".lan") || localIpv4
    val path = url.encodedPath.trimEnd('/').removeSuffix("/chat/completions").ifEmpty { "/v1" }
    val base = if (!explicitScheme && local) "http://$input".toHttpUrlOrNull() ?: return "" else url
    return base.newBuilder().encodedPath(path).build().toString()
}

private const val REMOTE_PROMPT_CONTEXT_CHARS = 24_000
