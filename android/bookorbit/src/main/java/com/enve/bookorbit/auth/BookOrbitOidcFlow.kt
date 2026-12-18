// AGENT-LOCKED
package com.enve.bookorbit.auth

import android.net.Uri
import android.util.Base64
import com.enve.bookorbit.EnveLibraryAuthApi
import com.enve.bookorbit.dto.BookOrbitOidcCallbackRequest
import com.enve.bookorbit.dto.BookOrbitOidcProviderDto
import com.enve.bookorbit.dto.BookOrbitOidcStateDto
import com.enve.bookorbit.dto.BookOrbitOidcTokenDto
import com.enve.core.auth.CredentialVault
import com.enve.core.auth.OAuthRedirectUris
import com.enve.core.data.local.PreferencesManager
import com.enve.core.data.model.BookSource
import com.enve.core.data.remote.LoginAttemptScope
import com.enve.core.di.RefreshClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

sealed class BookOrbitOidcStart {
    data class Ready(val authUrl: String, val serverUrl: String) : BookOrbitOidcStart()
    data class Failed(val message: String) : BookOrbitOidcStart()
}

sealed class BookOrbitOidcCallback {
    data class Success(val serverUrl: String, val username: String, val source: BookSource) : BookOrbitOidcCallback()
    data object NoPending : BookOrbitOidcCallback()
    data class Failed(val message: String) : BookOrbitOidcCallback()
}

@Singleton
class BookOrbitOidcFlow @Inject constructor(
    @RefreshClient private val clientProvider: Provider<OkHttpClient>,
    private val prefs: PreferencesManager,
    private val vault: CredentialVault,
) {
    private class Pending(
        val source: BookSource,
        val serverUrl: String,
        val verifier: String,
        val state: String,
        val nonce: String,
        val redirectUri: String,
        val headers: Map<String, String>,
    )

    private val pending = AtomicReference<Pending?>()

    private val client get() = clientProvider.get()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }

    suspend fun start(
        normalizedServerUrl: String, headers: Map<String, String>, source: BookSource = BookSource.BOOKORBIT,
    ): BookOrbitOidcStart = withContext(Dispatchers.IO) {
        pending.set(null)
        runCatching {
            val native = source == BookSource.ENVE_LIBRARY
            val (provider, state) = if (native) {
                EnveLibraryAuthApi(client).startOidc(normalizedServerUrl, headers)
            } else {
                val provider = publicProvider(normalizedServerUrl, headers)
                provider to oidcState(normalizedServerUrl, provider.slug, headers)
            }
            val verifier = generateVerifier()
            val nonce = generateState() + generateState()
            val redirectUri = if (native) OAuthRedirectUris.ENVE_LIBRARY else OAuthRedirectUris.BOOKORBIT
            val authUrl = authorizationUrl(
                endpoint = state.authorizationEndpoint,
                provider = provider,
                redirectUri = redirectUri,
                challenge = challenge(verifier),
                state = state.state,
                nonce = nonce,
            )
            pending.set(Pending(
                source = source,
                serverUrl = normalizedServerUrl,
                verifier = verifier,
                state = state.state,
                nonce = nonce,
                redirectUri = redirectUri,
                headers = headers.toMap(),
            ))
            BookOrbitOidcStart.Ready(authUrl = authUrl, serverUrl = normalizedServerUrl)
        }.getOrElse { e ->
            if (e is CancellationException) throw e
            BookOrbitOidcStart.Failed((e as? IOException)?.message ?: "Could not start ${source.displayName} sign-in.")
        }
    }

    suspend fun completeCallback(uri: Uri, expectedUsername: String? = null): BookOrbitOidcCallback = withContext(Dispatchers.IO) {
        val p = pending.get() ?: return@withContext BookOrbitOidcCallback.NoPending
        val native = p.source == BookSource.ENVE_LIBRARY
        val attempt = LoginAttemptScope.get()
        if (native && (attempt?.source != p.source || attempt.serverUrl.trimEnd('/') != p.serverUrl.trimEnd('/') ||
                attempt.headers != p.headers)
        ) return@withContext BookOrbitOidcCallback.NoPending
        if (uri.toString().substringBefore('?') != p.redirectUri || uri.fragment != null ||
            uri.getQueryParameters("state").singleOrNull() != p.state
        ) return@withContext BookOrbitOidcCallback.Failed("Invalid sign-in callback. Try again.")
        if (!pending.compareAndSet(p, null)) return@withContext BookOrbitOidcCallback.NoPending
        val code = uri.getQueryParameters("code").singleOrNull()
        if (uri.getQueryParameters("error").isNotEmpty() || code.isNullOrBlank()) {
            return@withContext BookOrbitOidcCallback.Failed("Sign-in did not complete. Try again.")
        }

        runCatching {
            val token = if (native) {
                val (tokens, username) = EnveLibraryAuthApi(client).exchangeOidc(
                    p.serverUrl, p.headers, code, p.verifier, p.nonce, p.state, expectedUsername,
                )
                TokenResult(tokens.accessToken, tokens.refreshToken, username)
            } else exchangeCode(p, code)
            prefs.saveAuth(token.accessToken, token.refreshToken)
            BookOrbitOidcCallback.Success(serverUrl = p.serverUrl, username = token.username, source = p.source)
        }.getOrElse { e ->
            if (e is CancellationException) throw e
            BookOrbitOidcCallback.Failed((e as? IOException)?.message ?: "${p.source.displayName} sign-in failed.")
        }
    }

    suspend fun persistTokensForConnection(connectionId: String, username: String) {
        val accessToken = prefs.accessToken.first()
        val refreshToken = prefs.refreshToken.first()
        if (!accessToken.isNullOrBlank()) {
            vault.put(CredentialVault.accessTokenKey(connectionId), accessToken)
        }
        if (!refreshToken.isNullOrBlank()) {
            vault.put(CredentialVault.refreshTokenKey(connectionId), refreshToken)
        }
        if (username.isNotBlank()) {
            vault.put(CredentialVault.usernameKey(connectionId), username)
        }
    }

    fun cancel() {
        pending.set(null)
    }

    private fun publicProvider(serverUrl: String, headers: Map<String, String>): BookOrbitOidcProviderDto {
        val url = "$serverUrl/api/v1/app-settings/oidc/providers/public"
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .applyHeaders(headers)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("Failed to fetch BookOrbit SSO providers: HTTP ${response.code}")
            val providers = json.decodeFromString<List<BookOrbitOidcProviderDto>>(response.body?.string().orEmpty())
            return providers.firstOrNull { it.enabled }
                ?: error("No enabled BookOrbit SSO providers were found.")
        }
    }

    private fun oidcState(serverUrl: String, slug: String, headers: Map<String, String>): BookOrbitOidcStateDto {
        val encodedSlug = Uri.encode(slug)
        val request = Request.Builder()
            .url("$serverUrl/api/v1/auth/oidc/$encodedSlug/state")
            .post("".toRequestBody(null))
            .header("Accept", "application/json")
            .applyHeaders(headers)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("Failed to start BookOrbit SSO login: HTTP ${response.code}")
            return json.decodeFromString(response.body?.string().orEmpty())
        }
    }

    private fun authorizationUrl(
        endpoint: String,
        provider: BookOrbitOidcProviderDto,
        redirectUri: String,
        challenge: String,
        state: String,
        nonce: String,
    ): String {
        val base = endpoint.toHttpUrlOrNull()?.takeIf {
            it.username.isEmpty() && it.password.isEmpty() && it.fragment == null
        } ?: throw IOException("Invalid sign-in provider address.")
        return base.newBuilder()
            .setQueryParameter("response_type", "code")
            .setQueryParameter("client_id", provider.clientId)
            .setQueryParameter("redirect_uri", redirectUri)
            .setQueryParameter("scope", provider.scopes)
            .setQueryParameter("code_challenge", challenge)
            .setQueryParameter("code_challenge_method", "S256")
            .setQueryParameter("state", state)
            .setQueryParameter("nonce", nonce)
            .build()
            .toString()
    }

    private fun exchangeCode(pending: Pending, code: String): TokenResult {
        val body = json.encodeToString(
            BookOrbitOidcCallbackRequest(
                code = code,
                codeVerifier = pending.verifier,
                redirectUri = pending.redirectUri,
                nonce = pending.nonce,
                state = pending.state,
            )
        )
        val request = Request.Builder()
            .url("${pending.serverUrl}/api/v1/auth/oidc/callback")
            .post(body.toRequestBody("application/json".toMediaType()))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .applyHeaders(pending.headers)
            .build()
        client.newCall(request).execute().use { response ->
            val rawBody = response.body?.string().orEmpty()
            if (!response.isSuccessful) error(rawBody.ifBlank { "BookOrbit SSO callback failed: HTTP ${response.code}" })
            val token = json.decodeFromString<BookOrbitOidcTokenDto>(rawBody)
            val refreshToken = BookOrbitAuthCookies.refreshToken(response.headers)
            return TokenResult(token.accessToken, refreshToken, token.user.username)
        }
    }

    private fun Request.Builder.applyHeaders(headers: Map<String, String>): Request.Builder = apply {
        headers.forEach { (key, value) -> header(key, value) }
    }

    private fun generateVerifier(): String {
        val bytes = ByteArray(64)
        random.nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }

    private fun challenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }

    private fun generateState(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }

    private class TokenResult(
        val accessToken: String,
        val refreshToken: String?,
        val username: String,
    )

    private companion object {
        val random = SecureRandom()
    }
}
