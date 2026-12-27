// AGENT-LOCKED
package com.enve.audiobookshelf.auth

import com.enve.core.auth.CredentialVault
import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.local.PreferencesManager
import com.enve.core.data.model.ConnectionAuthMode
import com.enve.core.data.remote.TokenRefreshContext
import com.enve.core.data.remote.TokenRefreshStrategy
import com.enve.core.data.remote.auth.applyConnectionAuthHeaders
import com.enve.core.data.remote.auth.hasCloudflareAccess
import com.enve.core.data.remote.dto.AbsLoginRequest
import com.enve.core.data.remote.dto.AbsLoginResponse
import com.enve.core.di.RefreshClient
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import javax.inject.Inject

class AbsTokenRefreshStrategy @Inject constructor(
    private val preferencesManager: PreferencesManager,
    private val vault: CredentialVault,
    private val connectionRegistry: ConnectionRegistry,
    @RefreshClient private val refreshClientProvider: javax.inject.Provider<OkHttpClient>,
) : TokenRefreshStrategy {

    private val refreshClient get() = refreshClientProvider.get()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override fun refresh(context: TokenRefreshContext): String? {
        val connection = context.connection
        if (connection?.needsReauth == true) return null
        val base = context.serverUrl.trimEnd('/')
        try {
            val refresh = context.refreshToken
            if (!refresh.isNullOrBlank()) {
                val request = Request.Builder()
                    .url("$base/auth/refresh")
                    .post("".toRequestBody(null))
                    .header("x-refresh-token", refresh)
                exchange(context, request, refresh)?.let { return it }
            }

            val mode = connection?.authMode ?: ConnectionAuthMode.AUTO
            val username = context.username?.takeIf { it.isNotBlank() }
                ?: connection?.username?.takeUnless { it == "token-user" }
            val password = context.password
            if ((mode == ConnectionAuthMode.AUTO || mode == ConnectionAuthMode.USERNAME_PASSWORD) &&
                !username.isNullOrBlank() && !password.isNullOrBlank()
            ) {
                val body = json.encodeToString(AbsLoginRequest.serializer(), AbsLoginRequest(username, password))
                val request = Request.Builder()
                    .url("$base/login")
                    .post(body.toRequestBody("application/json".toMediaType()))
                exchange(context, request, null)?.let { return it }
            }
        } catch (_: IOException) {
            return null
        } catch (_: SerializationException) {
            return null
        }

        if (connection != null && (context.rejectedAccessToken != null || connection.hasCloudflareAccess()) &&
            stillCurrent(context)
        ) {
            runBlocking { connectionRegistry.upsert(connection.copy(needsReauth = true)) }
        }
        return null
    }

    private fun stillCurrent(context: TokenRefreshContext): Boolean {
        val connection = context.connection ?: return true
        val rejected = context.rejectedAccessToken
        if (rejected != null && vault.get(CredentialVault.accessTokenKey(connection.id)) != rejected) return false
        return connectionRegistry.getConnectionsSync().contains(connection)
    }

    private fun exchange(context: TokenRefreshContext, builder: Request.Builder, previousRefresh: String?): String? {
        val request = builder
            .header("Accept", "application/json")
            .header("x-return-tokens", "true")
            .applyConnectionAuthHeaders(context.connection)
            .build()
        val auth = refreshClient.newCall(request).execute().use { response ->
            if (response.code == 401 || response.code == 403) return null
            if (!response.isSuccessful) throw IOException("Audiobookshelf authentication HTTP ${response.code}")
            json.decodeFromString<AbsLoginResponse>(response.body?.string().orEmpty())
        }
        if (!stillCurrent(context)) throw IOException("Audiobookshelf account changed during sign-in")
        val token = auth.sessionAccessToken ?: throw IOException("Missing Audiobookshelf access token")
        if (token == context.rejectedAccessToken) return null
        val refresh = auth.sessionRefreshToken ?: previousRefresh
        val id = context.connectionId
        if (id == null) {
            runBlocking { preferencesManager.saveAuth(token, refresh) }
        } else {
            vault.put(CredentialVault.accessTokenKey(id), token)
            vault.put(CredentialVault.refreshTokenKey(id), refresh)
        }
        return token
    }
}
