// AGENT-LOCKED
package com.enve.plex.auth

import com.enve.core.data.util.asObjectOrNull
import com.enve.core.data.util.optArray
import com.enve.core.data.util.optBoolean
import com.enve.core.data.util.optString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.IOException
import java.io.StringReader
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.coroutines.resumeWithException

data class PlexResolvedServer(
    val url: String,
    val accessToken: String,
    val machineIdentifier: String? = null,
    val name: String? = null,
)

@Singleton
class PlexPinAuthService internal constructor(private val plexHttpClient: OkHttpClient) {

    @Inject constructor() : this(
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .build(),
    )

    private val probeClient = plexHttpClient.newBuilder().followRedirects(false).build()

    private val jsonSerializer = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = true
    }

    suspend fun createPlexPin(clientId: String, appName: String): Result<Pair<Long, String>> =
        withContext(Dispatchers.IO) {
            try {
                val url = "https://plex.tv/api/v2/pins?" +
                    "strong=true" +
                    "&X-Plex-Product=${appName.replace(" ", "%20")}" +
                    "&X-Plex-Client-Identifier=$clientId"
                val request = Request.Builder()
                    .url(url)
                    .post("".toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                    .header("Accept", "application/json")
                    .build()
                val response = plexHttpClient.newCall(request).execute()
                val body = response.body?.string()
                    ?: return@withContext Result.failure(Exception("Empty response from plex.tv"))
                val jsonElement = jsonSerializer.parseToJsonElement(body).jsonObject
                val pinId = jsonElement["id"]?.jsonPrimitive?.longOrNull
                    ?: return@withContext Result.failure(Exception("No PIN id in plex.tv response"))
                val pinCode = jsonElement["code"]?.jsonPrimitive?.contentOrNull
                    ?: return@withContext Result.failure(Exception("No PIN code in plex.tv response"))
                Result.success(Pair(pinId, pinCode))
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun checkPlexPin(pinId: Long, code: String, clientId: String): Result<String?> =
        withContext(Dispatchers.IO) {
            try {
                val url = "https://plex.tv/api/v2/pins/$pinId?" +
                    "code=$code" +
                    "&X-Plex-Client-Identifier=$clientId"
                val request = Request.Builder()
                    .url(url)
                    .get()
                    .header("Accept", "application/json")
                    .build()
                val response = plexHttpClient.newCall(request).execute()
                val body = response.body?.string()
                    ?: return@withContext Result.success(null)
                val jsonElement = jsonSerializer.parseToJsonElement(body).jsonObject
                val authToken = jsonElement["authToken"]?.jsonPrimitive?.contentOrNull
                Result.success(authToken)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun resolvePlexServerForToken(
        userToken: String,
        clientId: String,
        appName: String,
    ): Result<PlexResolvedServer> =
        resolveAllPlexServers(userToken, clientId, appName).mapCatching { servers ->
            servers.firstOrNull() ?: throw IOException("No reachable Plex servers found")
        }

    suspend fun resolveAllPlexServers(
        userToken: String,
        clientId: String,
        appName: String,
    ): Result<List<PlexResolvedServer>> = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url("https://plex.tv/api/v2/resources?includeHttps=1&includeRelay=1&includeIPv6=1")
                .header("Accept", "application/json")
                .header("X-Plex-Product", appName)
                .header("X-Plex-Client-Identifier", clientId)
                .header("X-Plex-Token", userToken)
                .build()
            val body = probeClient.newCall(request).readPlexResponse()
            val parsed = jsonSerializer.parseToJsonElement(body)
            val devices: JsonArray = when (parsed) {
                is JsonArray -> parsed
                is JsonObject -> when {
                    parsed["MediaContainer"] is JsonObject -> {
                        (parsed["MediaContainer"] as JsonObject).optArray("Device")
                            ?: (parsed["MediaContainer"] as JsonObject).optArray("devices")
                            ?: JsonArray(emptyList())
                    }
                    parsed["Device"] is JsonArray -> parsed.optArray("Device") ?: JsonArray(emptyList())
                    parsed["devices"] is JsonArray -> parsed.optArray("devices") ?: JsonArray(emptyList())
                    else -> JsonArray(emptyList())
                }
                else -> JsonArray(emptyList())
            }
            val servers = devices.mapNotNull { it.asObjectOrNull() }
                .filter { it.optString("provides").orEmpty().contains("server", ignoreCase = true) }
            val resolved = servers.map { server ->
                async {
                    val machineId = server.optString("clientIdentifier")?.takeIf { it.isNotBlank() }
                        ?: return@async null
                    val token = server.optString("accessToken").takeUnless { it.isNullOrBlank() } ?: userToken
                    val connections = server.optArray("connections") ?: server.optArray("Connection")
                        ?: server.optArray("Connections") ?: return@async null
                    val candidates = connections.mapNotNull { element ->
                        val conn = element.asObjectOrNull() ?: return@mapNotNull null
                        val uri = conn.optString("uri")?.toHttpUrlOrNull() ?: return@mapNotNull null
                        if (uri.username.isNotEmpty() || uri.password.isNotEmpty() || uri.query != null || uri.fragment != null) {
                            return@mapNotNull null
                        }
                        PlexCandidate(
                            url = uri.toString().trimEnd('/'),
                            local = conn.optBoolean("local") ?: false,
                            secure = uri.isHttps,
                            relay = conn.optBoolean("relay") ?: false,
                        )
                    }.distinctBy { it.url }.sortedWith(
                        compareBy<PlexCandidate> { it.relay }.thenByDescending { it.local }.thenByDescending { it.secure },
                    )
                    val best = coroutineScope {
                        val probes = candidates.map { candidate ->
                            async {
                                val timeout = if (candidate.local && !candidate.relay) 4_000L else 8_000L
                                withTimeoutOrNull(timeout) {
                                    if (verifyConnection(candidate.url, machineId, token, clientId, appName)) candidate else null
                                }
                            }
                        }
                        try {
                            probes.firstNotNullOfOrNull { it.await() }
                        } finally {
                            probes.forEach { it.cancel() }
                        }
                    } ?: return@async null
                    PlexResolvedServer(best.url, token, machineId, server.optString("name"))
                }
            }.awaitAll().filterNotNull()
            Result.success(resolved)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getHomeUsers(ownerToken: String, clientId: String): Result<List<PlexHomeUser>> =
        withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder()
                    .url("https://plex.tv/api/v2/home/users?X-Plex-Client-Identifier=$clientId")
                    .get()
                    .header("Accept", "application/json")
                    .header("X-Plex-Token", ownerToken)
                    .build()
                val response = plexHttpClient.newCall(request).execute()
                if (!response.isSuccessful) {
                    return@withContext Result.failure(Exception("Plex home users HTTP ${response.code}"))
                }
                val body = response.body?.string() ?: return@withContext Result.success(emptyList())
                val root = jsonSerializer.parseToJsonElement(body).jsonObject
                val users = root["users"] as? JsonArray
                    ?: (root["MediaContainer"] as? JsonObject)?.optArray("User")
                    ?: JsonArray(emptyList())
                val parsed = users.mapNotNull { el ->
                    val obj = el.asObjectOrNull() ?: return@mapNotNull null
                    val id = obj.optString("id")?.toLongOrNull() ?: return@mapNotNull null
                    PlexHomeUser(
                        id = id,
                        uuid = obj.optString("uuid"),
                        title = obj.optString("title") ?: obj.optString("username") ?: "User",
                        username = obj.optString("username"),
                        email = obj.optString("email"),
                        admin = obj.optBoolean("admin") ?: false,
                        restricted = obj.optBoolean("restricted") ?: false,
                        protected = obj.optBoolean("protected") ?: false,
                        guest = obj.optBoolean("guest") ?: false,
                        thumb = obj.optString("thumb"),
                    )
                }
                Result.success(parsed)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun switchHomeUser(
        ownerToken: String,
        clientId: String,
        userId: Long,
        pin: String? = null,
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val pinSuffix = pin?.takeUnless { it.isBlank() }?.let { "&pin=$it" }.orEmpty()
            val url = "https://plex.tv/api/home/users/$userId/switch?X-Plex-Client-Identifier=$clientId$pinSuffix"
            val request = Request.Builder()
                .url(url)
                .post("".toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                .header("Accept", "application/json")
                .header("X-Plex-Token", ownerToken)
                .build()
            val response = plexHttpClient.newCall(request).execute()
            if (!response.isSuccessful) {
                return@withContext Result.failure(Exception("Plex switch HTTP ${response.code}"))
            }
            val body = response.body?.string()
                ?: return@withContext Result.failure(Exception("Empty switch response"))
            val token = parseSwitchUserToken(body)
                ?: return@withContext Result.failure(Exception("No authToken in switch response"))
            Result.success(token)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun parseSwitchUserToken(body: String): String? {
        return runCatching {
            val obj = jsonSerializer.parseToJsonElement(body).jsonObject
            obj.optString("authToken")
                ?: (obj["user"] as? JsonObject)?.optString("authToken")
        }.getOrNull() ?: run {
            Regex("""authToken="([^"]+)"""").find(body)?.groupValues?.getOrNull(1)
        }
    }

    private suspend fun verifyConnection(
        baseUrl: String,
        machineId: String,
        token: String,
        clientId: String,
        appName: String,
    ): Boolean {
        try {
            val identity = Request.Builder()
                .url("$baseUrl/identity")
                .header("Accept", "application/json")
                .build()
            val body = probeClient.newCall(identity).readPlexResponse()
            val identifier = if (body.trimStart().startsWith("<")) {
                if (body.contains("<!DOCTYPE")) return false
                val builder = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                builder.setErrorHandler(DefaultHandler())
                val root = builder.parse(InputSource(StringReader(body))).documentElement
                if (root.tagName != "MediaContainer") return false
                root.getAttribute("machineIdentifier")
            } else {
                val container = jsonSerializer.parseToJsonElement(body).asObjectOrNull()
                    ?.get("MediaContainer")?.asObjectOrNull()
                container?.optString("machineIdentifier")
            }
            if (identifier != machineId) return false
            val sections = Request.Builder()
                .url("$baseUrl/library/sections")
                .header("Accept", "application/json")
                .header("X-Plex-Token", token)
                .header("X-Plex-Product", appName)
                .header("X-Plex-Client-Identifier", clientId)
                .header("X-Plex-Device", "Android")
                .header("X-Plex-Platform", "Android")
                .header("X-Plex-Platform-Version", android.os.Build.VERSION.RELEASE ?: "")
                .header("X-Plex-Version", "1.0")
                .build()
            probeClient.newCall(sections).readPlexResponse(readBody = false)
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
    }
}

private suspend fun Call.readPlexResponse(readBody: Boolean = true): String =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                continuation.resumeWith(runCatching {
                    response.use {
                        if (it.code != 200) throw IOException("Plex request failed (HTTP ${it.code})")
                        if (readBody) it.body?.string() ?: throw IOException("Empty Plex response") else ""
                    }
                })
            }
        })
    }

private data class PlexCandidate(
    val url: String,
    val local: Boolean,
    val secure: Boolean,
    val relay: Boolean,
)

data class PlexHomeUser(
    val id: Long,
    val uuid: String? = null,
    val title: String,
    val username: String? = null,
    val email: String? = null,
    val admin: Boolean = false,
    val restricted: Boolean = false,
    val protected: Boolean = false,
    val guest: Boolean = false,
    val thumb: String? = null,
)
