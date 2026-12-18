package com.enve.bookorbit

import com.enve.bookorbit.dto.BookOrbitOidcProviderDto
import com.enve.bookorbit.dto.BookOrbitOidcStateDto
import com.enve.bookorbit.dto.BookOrbitUserDto
import com.enve.core.auth.CredentialVault
import com.enve.core.auth.OAuthRedirectUris
import com.enve.core.data.auth.PasswordLogin
import com.enve.core.data.local.PreferencesManager
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.provider.isEnveLibraryV1
import com.enve.core.data.remote.LoginAttemptScope
import com.enve.core.data.remote.TokenRefreshContext
import com.enve.core.data.remote.TokenRefreshStrategy
import com.enve.core.data.remote.auth.applyConnectionAuthHeaders
import com.enve.core.data.util.runSuspendCatching
import com.enve.core.di.RefreshClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class EnveLibrarySession @Inject constructor(
    @RefreshClient client: OkHttpClient,
    private val prefs: PreferencesManager,
    private val vault: CredentialVault,
) : PasswordLogin, TokenRefreshStrategy {
    override val source = BookSource.ENVE_LIBRARY
    private val api = EnveLibraryAuthApi(client)

    override suspend fun login(serverUrl: String, username: String, password: String): Result<Unit> = runSuspendCatching {
        val attempt = LoginAttemptScope.get()
        check(attempt?.source == source && attempt.serverUrl.trimEnd('/') == serverUrl.trimEnd('/')) {
            "Start a new Enve Library connection to sign in"
        }
        withContext(Dispatchers.IO) {
            val tokens = api.login(serverUrl, username, password, attempt.headers)
            ensureActive()
            prefs.saveAuth(tokens.accessToken, tokens.refreshToken)
        }
    }

    @Synchronized
    override fun refresh(context: TokenRefreshContext): String? {
        val connection = context.connection ?: return null
        val token = context.refreshToken ?: return null
        if (connection.id != context.connectionId || connection.source != source || context.source != source ||
            connection.serverUrl.trimEnd('/') != context.serverUrl.trimEnd('/')
        ) return null

        val refreshKey = CredentialVault.refreshTokenKey(connection.id)
        if (vault.get(refreshKey) != token) return null
        val rotated = try {
            api.refresh(connection, token)
        } catch (_: IOException) {
            return null
        }
        if (vault.get(refreshKey) != token) return null
        vault.put(refreshKey, rotated.refreshToken)
        vault.put(CredentialVault.accessTokenKey(connection.id), rotated.accessToken)
        return rotated.accessToken
    }

    suspend fun logout(connection: ProviderConnection) = withContext(Dispatchers.IO) {
        if (connection.source != source) return@withContext
        synchronized(this@EnveLibrarySession) {
            val key = CredentialVault.refreshTokenKey(connection.id)
            val token = vault.get(key) ?: return@synchronized
            vault.remove(key)
            api.logout(connection, token)
        }
    }
}

@Serializable
internal class EnveLibraryTokens(val accessToken: String, val refreshToken: String)

internal class EnveLibraryAuthApi(client: OkHttpClient) {
    private val json = Json { ignoreUnknownKeys = true }
    private val http = client.newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    @Serializable
    private class LoginOptions(val oidcProviders: List<BookOrbitOidcProviderDto>)

    @Serializable
    private class LoginResult(val mode: String, val user: BookOrbitUserDto)

    fun startOidc(
        serverUrl: String, headers: Map<String, String>,
    ): Pair<BookOrbitOidcProviderDto, BookOrbitOidcStateDto> {
        discover(serverUrl, headers)
        val options = json.decodeFromString<LoginOptions>(request(serverUrl, "auth/login-options", headers = headers))
        val provider = options.oidcProviders.firstOrNull { it.enabled }
            ?: throw IOException("No single sign-on provider is enabled for this library.")
        if (!provider.slug.matches(Regex("[a-zA-Z0-9_-]+")) || provider.clientId.isBlank()) {
            throw IOException("Invalid Enve Library sign-in provider")
        }
        val state = json.decodeFromString<BookOrbitOidcStateDto>(
            request(serverUrl, "auth/oidc/${provider.slug}/state", buildJsonObject {}, headers),
        )
        if (state.state.isBlank()) throw IOException("Invalid Enve Library sign-in state")
        return provider to state
    }

    fun exchangeOidc(
        serverUrl: String, headers: Map<String, String>, code: String,
        verifier: String, nonce: String, state: String, expectedUsername: String?,
    ): Pair<EnveLibraryTokens, String> {
        val raw = request(serverUrl, "auth/oidc/callback", buildJsonObject {
            put("code", code)
            put("codeVerifier", verifier)
            put("nonce", nonce)
            put("state", state)
            put("redirectUri", OAuthRedirectUris.ENVE_LIBRARY)
            put("clientKind", "native")
            put("deviceLabel", "Enve Book Player for Android")
        }, headers)
        val tokens = decode(raw)
        try {
            val result = json.decodeFromString<LoginResult>(raw)
            if (result.mode != "login") throw IOException("Enve Library sign-in did not complete")
            val active = json.decodeFromString<BookOrbitUserDto>(
                request(serverUrl, "auth/me", headers = headers, bearer = tokens.accessToken),
            )
            if (active.id != result.user.id || active.username.isBlank() ||
                (expectedUsername != null && !active.username.equals(expectedUsername, ignoreCase = true))
            ) throw IOException("Sign in with the original Enve Library account or add a new source.")
            return tokens to active.username
        } catch (failure: Exception) {
            runCatching {
                request(serverUrl, "auth/logout", buildJsonObject { put("refreshToken", tokens.refreshToken) }, headers)
            }
            throw failure
        }
    }

    private fun discover(serverUrl: String, headers: Map<String, String>) {
        val marker = request(serverUrl, "enve", headers = headers)
        if (!isEnveLibraryV1(marker)) throw IOException("This server does not support Enve Library v1")
    }

    fun login(
        serverUrl: String,
        username: String,
        password: String,
        headers: Map<String, String> = emptyMap(),
    ): EnveLibraryTokens {
        discover(serverUrl, headers)
        return decode(request(serverUrl, "auth/login", buildJsonObject {
            put("username", username)
            put("password", password)
            put("clientKind", "native")
            put("deviceLabel", "Enve Book Player for Android")
        }, headers))
    }

    fun refresh(connection: ProviderConnection, token: String): EnveLibraryTokens =
        decode(request(connection.serverUrl, "auth/refresh", buildJsonObject {
            put("refreshToken", token)
        }, connection = connection))

    fun logout(connection: ProviderConnection, token: String) {
        request(connection.serverUrl, "auth/logout", buildJsonObject {
            put("refreshToken", token)
        }, connection = connection)
    }

    private fun decode(raw: String): EnveLibraryTokens {
        val tokens = try {
            json.decodeFromString<EnveLibraryTokens>(raw)
        } catch (_: IllegalArgumentException) {
            throw IOException("Invalid Enve Library session")
        }
        if (tokens.accessToken.isBlank() || tokens.refreshToken.isBlank()) throw IOException("Empty Enve Library session")
        return tokens
    }

    private fun request(
        serverUrl: String,
        path: String,
        body: JsonObject? = null,
        headers: Map<String, String> = emptyMap(),
        connection: ProviderConnection? = null,
        bearer: String? = null,
    ): String {
        val base = serverUrl.trimEnd('/').toHttpUrlOrNull()?.takeIf {
            it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
        } ?: throw IOException("Enter an Enve Library server URL")
        val url = base.newBuilder().addPathSegments("api/v1/$path").build()
        val request = Request.Builder().url(url)
        try {
            headers.forEach { (key, value) -> request.header(key, value) }
            request.applyConnectionAuthHeaders(connection)
        } catch (_: IllegalArgumentException) {
            throw IOException("Invalid Enve Library proxy headers")
        }
        for (header in listOf("Authorization", "Proxy-Authorization", "Cookie", "Host", "Content-Length", "Transfer-Encoding")) {
            request.removeHeader(header)
        }
        if (bearer != null) request.header("Authorization", "Bearer $bearer")
        request.header("Accept", "application/json")
        if (body != null) request.post(body.toString().toRequestBody("application/json".toMediaType()))
        val call = http.newCall(request.build())
        if (path == "auth/logout") call.timeout().timeout(3, TimeUnit.SECONDS)
        return call.execute().use { response ->
            when (response.code) {
                401, 403 -> throw IOException("Enve Library sign-in was denied")
                in 300..399 -> throw IOException("Enter the final Enve Library server URL")
            }
            if (!response.isSuccessful) throw IOException("Enve Library request failed (HTTP ${response.code})")
            response.peekBody(256 * 1024L).string()
        }
    }
}
