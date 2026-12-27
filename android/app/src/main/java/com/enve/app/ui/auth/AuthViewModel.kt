// AGENT-LOCKED
package com.enve.app.ui.auth

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.enve.app.auth.MtlsManager
import com.enve.core.data.auth.PasswordLogin
import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.auth.CredentialVault
import com.enve.core.data.local.PreferencesManager
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ConnectionAuthMode
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.model.UrlScheme
import com.enve.core.data.provider.DetectedServer
import com.enve.core.data.provider.ServerProbe
import com.enve.core.data.provider.ServerProbeOutcome
import com.enve.core.data.remote.NetworkErrorMapper
import com.enve.app.data.repository.AggregatorRepository
import com.enve.audiobookshelf.AudiobookshelfRepository
import com.enve.bookorbit.auth.BookOrbitOidcFlow
import com.enve.app.data.repository.GrimmoryRepository
import com.enve.komga.KomgaRepository
import com.enve.plex.auth.PlexServer
import com.enve.silo.SiloRepository
import com.enve.silo.auth.SiloOidcCallback
import com.enve.silo.auth.SiloOidcFlow
import com.enve.silo.auth.SiloOidcStart
import com.enve.app.data.repository.LibraryCacheRepository
import com.enve.storyteller.StorytellerRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class QuickConnectUiState(
    val isProbing: Boolean = false,
    val error: String? = null,
    val result: DetectedServer? = null,
)

data class PlexServerChoice(val id: String, val name: String, val detail: String)

data class AuthState(
    val serverUrl: String = "",
    val username: String = "",
    val password: String = "",

    val activeSource: BookSource = BookSource.GRIMMORY,
    val activeServerUrl: String = "",
    val activeUsername: String = "",

    val selectedSource: BookSource = BookSource.GRIMMORY,
    val editingConnectionId: String? = null,
    val browserAuthUrl: String? = null,
    val browserAuthRequiredCookie: String? = null,
    val browserAuthRequiresOriginReturn: Boolean = false,
    val komgaOauthProvider: String = "",
    val pendingKomgaOauth: Boolean = false,
    val isLoading: Boolean = false,
    val isConnected: Boolean = false,
    val hasCompletedOnboarding: Boolean = false,
    val isInitialized: Boolean = false,
    val showDiscordAnnouncement: Boolean = false,
    val error: String? = null,
    val plexServers: List<PlexServerChoice> = emptyList(),
    val selectedPlexServerId: String? = null,
    val plexPolling: Boolean = false,
    val plexHomeUsers: List<com.enve.plex.auth.PlexHomeUser> = emptyList(),
    val plexHomeUsersLoading: Boolean = false,
    val plexHomeUsersError: String? = null,
    val plexCurrentUserId: Long? = null,
    val allConnections: List<ProviderConnection> = emptyList(),
    val activeConnectionId: String? = null,

    val urlScheme: UrlScheme = UrlScheme.HTTPS,
    val authMode: ConnectionAuthMode = ConnectionAuthMode.AUTO,
    val customHeaders: Map<String, String> = emptyMap(),
    val serviceClientId: String = "",
    val serviceClientSecret: String = "",
    val mtlsEnabled: Boolean = false,
    val mtlsCertBytes: ByteArray? = null,
    val mtlsCertPassword: String = "",
    val mtlsCertSubject: String? = null,
    val mtlsCertError: String? = null,

    val quickConnectCode: String = "",
    val quickConnectPolling: Boolean = false,
    val loginEpoch: Int = 0,
    val importMessage: String? = null,
    val cloudRootCandidates: List<String> = emptyList(),
    val selectedCloudRootPaths: List<String> = emptyList(),
    val pendingCloudRootConnectionId: String? = null,

    val isCheckingHealth: Boolean = false,
    val connectionHealth: Map<String, Boolean> = emptyMap(),
) {
    val effectiveHeaders: Map<String, String>
        get() {
            val merged = customHeaders.toMutableMap()
            if (serviceClientId.isNotBlank()) merged["CF-Access-Client-Id"] = serviceClientId
            if (serviceClientSecret.isNotBlank()) merged["CF-Access-Client-Secret"] = serviceClientSecret
            return merged
        }
}

@HiltViewModel
class AuthViewModel @Inject constructor(
    private val repository: GrimmoryRepository,
    private val storytellerRepository: StorytellerRepository,
    private val prefs: PreferencesManager,
    private val connectionRegistry: ConnectionRegistry,
    private val vault: CredentialVault,
    private val mtlsManager: MtlsManager,
    private val libraryCacheRepository: LibraryCacheRepository,
    private val aggregatorRepository: AggregatorRepository,
    private val absRepository: AudiobookshelfRepository,
    private val komgaRepository: KomgaRepository,
    private val siloRepository: SiloRepository,
    private val jellyfinRepository: com.enve.app.data.repository.JellyfinRepository,
    private val plexPinAuth: com.enve.plex.auth.PlexPinAuthService,
    private val plexPinAuthFlow: com.enve.plex.auth.PlexPinAuthFlow,
    private val jellyfinQuickConnectFlow: com.enve.app.data.jellyfin.JellyfinQuickConnectFlow,
    private val grimmoryOidcFlow: com.enve.app.data.grimmory.auth.GrimmoryOidcFlow,
    private val absOidcFlow: com.enve.audiobookshelf.auth.AbsOidcFlow,
    private val komgaOAuthFlow: com.enve.komga.auth.KomgaOAuthFlow,
    private val bookOrbitOidcFlow: BookOrbitOidcFlow,
    private val siloOidcFlow: SiloOidcFlow,
    private val siloProfileLogin: com.enve.silo.auth.SiloProfileLogin,
    private val passwordLogins: Map<BookSource, @JvmSuppressWildcards PasswordLogin>,
    private val announcements: com.enve.core.data.local.DeviceAnnouncementStore,
) : ViewModel() {

    private val _state = MutableStateFlow(AuthState())
    val state: StateFlow<AuthState> = _state.asStateFlow()

    val siloProfiles = siloProfileLogin.state
    fun selectSiloProfile(choice: com.enve.silo.auth.SiloProfileChoice?) { siloProfileLogin.choose(choice) }

    private class PlexLogin(val ownerToken: String?, val servers: List<PlexServer>)

    private var plexLogin: PlexLogin? = null
    private var plexJob: Job? = null

    companion object {
        const val PLEX_APP_NAME = "Enve"
    }

    init {
        viewModelScope.launch {
            runCatching { migrateOldSingleServerToConnectionRegistry() }
            runCatching { flagExpiredCloudflareCookies() }
            launch { runCatching { refreshKomgaAdminFlags() } }
            launch { runCatching { refreshSiloAdminFlags() } }

            combine(
                flows = arrayOf(
                    prefs.serverUrl.distinctUntilChanged(),
                    prefs.username.distinctUntilChanged(),
                    prefs.activeBookSource.distinctUntilChanged(),
                    prefs.isConnected.distinctUntilChanged(),
                    prefs.hasCompletedOnboarding.distinctUntilChanged(),
                    connectionRegistry.connections.distinctUntilChanged(),
                    prefs.activeConnectionId.distinctUntilChanged(),
                )
            ) { values ->
                values.toList()
            }.collect { values ->
                val url = values[0] as String?
                val user = values[1] as String?
                val source = values[2] as BookSource
                val legacyConnected = values[3] as Boolean
                val onboardingCompleted = values[4] as Boolean
                @Suppress("UNCHECKED_CAST")
                val allConnections = values[5] as List<ProviderConnection>
                val activeConnId = values[6] as String?
                val showDiscordAnnouncement = announcements.shouldShowDiscord(prefs.lastAnnouncementSeen.first())
                _state.update {
                    it.copy(
                        activeSource = source,
                        activeServerUrl = url ?: "",
                        activeUsername = user ?: "",
                        isConnected = legacyConnected || allConnections.any { it.enabled },
                        hasCompletedOnboarding = onboardingCompleted,
                        isInitialized = true,
                        allConnections = allConnections,
                        activeConnectionId = activeConnId,
                        showDiscordAnnouncement = showDiscordAnnouncement,
                    )
                }
            }
        }
    }

    private suspend fun migrateOldSingleServerToConnectionRegistry() {
        if (prefs.migrationCompleted.first()) return

        val oldServerUrl = prefs.serverUrl.first()
        val oldAccessToken = vault.get(CredentialVault.KEY_ACCESS_TOKEN)

        if (oldServerUrl.isNullOrBlank() || oldAccessToken.isNullOrBlank()) {
            prefs.setMigrationCompleted()
            return
        }

        val oldUsername = prefs.username.first() ?: ""
        val oldSource = prefs.activeBookSource.first()
        val connectionId = "${oldSource.name}|${oldServerUrl.trimEnd('/')}|${oldUsername.ifBlank { "token-user" }}".lowercase()

        val connection = ProviderConnection(
            id = connectionId,
            source = oldSource,
            name = "${oldSource.displayName} (Migrated)",
            serverUrl = oldServerUrl.trimEnd('/'),
            username = oldUsername,
            enabled = true,
            createdAt = System.currentTimeMillis(),
            needsReauth = false,
        )

        connectionRegistry.upsert(connection)

        vault.put(CredentialVault.accessTokenKey(connectionId), oldAccessToken)
        if (oldUsername.isNotBlank()) {
            vault.put(CredentialVault.usernameKey(connectionId), oldUsername)
        }
        val oldRefreshToken = vault.get(CredentialVault.KEY_REFRESH_TOKEN)
        if (!oldRefreshToken.isNullOrBlank()) {
            vault.put(CredentialVault.refreshTokenKey(connectionId), oldRefreshToken)
        }
        val oldPassword = vault.get(CredentialVault.KEY_PASSWORD)
        if (!oldPassword.isNullOrBlank()) {
            vault.put(CredentialVault.passwordKey(connectionId), oldPassword)
        }

        prefs.setActiveConnectionId(connectionId)
        prefs.setMigrationCompleted()
    }

    fun updateServerUrl(url: String) {
        val explicitScheme = when {
            url.startsWith(UrlScheme.HTTP.prefix, ignoreCase = true) -> UrlScheme.HTTP
            url.startsWith(UrlScheme.HTTPS.prefix, ignoreCase = true) -> UrlScheme.HTTPS
            else -> null
        }
        _state.update {
            it.copy(
                serverUrl = url,
                urlScheme = explicitScheme ?: it.urlScheme,
                error = null,
            )
        }
    }

    fun updateUsername(username: String) {
        _state.update { it.copy(username = username, error = null) }
    }

    fun updatePassword(password: String) {
        _state.update { it.copy(password = password, error = null) }
    }

    fun setSelectedSource(source: BookSource) {
        if (_state.value.selectedSource == BookSource.PLEX && source != BookSource.PLEX) cancelPlexOAuth()
        val defaultUrl = defaultServerUrlFor(source)
        _state.update { it.copy(
            selectedSource = source,
            editingConnectionId = null,
            serverUrl = defaultUrl,
            username = "",
            password = "",
            urlScheme = UrlScheme.HTTPS,
            authMode = ConnectionAuthMode.AUTO,
            customHeaders = emptyMap(),
            serviceClientId = "",
            serviceClientSecret = "",
            mtlsEnabled = false,
            mtlsCertBytes = null,
            mtlsCertPassword = "",
            mtlsCertSubject = null,
            mtlsCertError = null,
            quickConnectCode = "",
            quickConnectPolling = false,
            cloudRootCandidates = emptyList(),
            selectedCloudRootPaths = emptyList(),
            pendingCloudRootConnectionId = null,
            error = null,
        ) }
    }

    fun prepareConnectionEdit(connectionId: String) {
        if (_state.value.selectedSource == BookSource.PLEX) cancelPlexOAuth()
        viewModelScope.launch {
            val connection = connectionRegistry.connections.first()
                .find { it.id == connectionId } ?: return@launch
            val savedPassword = vault.get(CredentialVault.passwordKey(connection.id))
                ?: vault.get(CredentialVault.accessTokenKey(connection.id))
                ?: ""
            _state.update {
                it.copy(
                    selectedSource = connection.source,
                    editingConnectionId = connection.id,
                    serverUrl = connection.serverUrl,
                    username = connection.username.takeUnless { value -> value == "token-user" }.orEmpty(),
                    password = savedPassword,
                    urlScheme = connection.urlScheme,
                    authMode = connection.authMode,
                    customHeaders = connection.customHeaders,
                    serviceClientId = connection.serviceClientId,
                    serviceClientSecret = connection.serviceClientSecret,
                    mtlsEnabled = connection.mtlsEnabled,
                    mtlsCertBytes = null,
                    mtlsCertPassword = "",
                    mtlsCertSubject = null,
                    mtlsCertError = null,
                    quickConnectCode = "",
                    quickConnectPolling = false,
                    cloudRootCandidates = connection.cloudRootPaths,
                    selectedCloudRootPaths = connection.cloudRootPaths,
                    pendingCloudRootConnectionId = null,
                    error = null,
                )
            }
        }
    }

    private fun defaultServerUrlFor(source: BookSource): String = when (source) {
        BookSource.TORBOX -> "https://api.torbox.app/v1/api"
        BookSource.PREMIUMIZE -> "https://www.premiumize.me/api"
        BookSource.REALDEBRID -> "https://api.real-debrid.com/rest/1.0"
        else -> ""
    }

    fun updateUrlScheme(scheme: UrlScheme) {
        val current = _state.value
        val rawUrl = current.serverUrl
        val stripped = rawUrl.removePrefix("http://").removePrefix("https://")
        val newUrl = if (stripped.isNotBlank()) "${scheme.prefix}$stripped" else rawUrl
        _state.update { it.copy(urlScheme = scheme, serverUrl = newUrl, error = null) }
    }

    fun updateAuthMode(mode: ConnectionAuthMode) {
        _state.update { it.copy(authMode = mode, error = null) }
    }

    private val _quickConnect = MutableStateFlow(QuickConnectUiState())
    val quickConnect: StateFlow<QuickConnectUiState> = _quickConnect.asStateFlow()

    fun quickConnect(rawUrl: String) {
        if (rawUrl.isBlank()) return
        viewModelScope.launch {
            _quickConnect.value = QuickConnectUiState(isProbing = true)
            _quickConnect.value = when (val outcome = ServerProbe.detect(rawUrl)) {
                is ServerProbeOutcome.Identified -> QuickConnectUiState(result = outcome.server)
                is ServerProbeOutcome.OidcIssuerOnly -> QuickConnectUiState(
                    error = "That looks like a sign-in page, not a library server. Enter your server's address instead.",
                )
                is ServerProbeOutcome.Unknown -> QuickConnectUiState(
                    error = "We couldn't recognize that server. Use Set up manually to choose it yourself.",
                )
                ServerProbeOutcome.Unreachable -> QuickConnectUiState(
                    error = "Couldn't reach that address. Check the URL and that you're on the same network as the server.",
                )
            }
        }
    }

    fun consumeQuickConnectResult() {
        _quickConnect.value = QuickConnectUiState()
    }

    fun updateCustomHeader(key: String, value: String) {
        if (key.isBlank()) return
        _state.update { it.copy(customHeaders = it.customHeaders + (key.trim() to value)) }
    }

    fun stagePendingLoginCookie(cookie: String) {
        stagePendingLoginHeaders(_state.value.customHeaders, cookie)
    }

    fun stagePendingLoginHeaders(headers: Map<String, String>, cookie: String? = null) {
        val staged = headers.filterKeys { !it.equals("Cookie", ignoreCase = true) }.toMutableMap()
        val resolvedCookie = cookie ?: headers.entries.firstOrNull { it.key.equals("Cookie", ignoreCase = true) }?.value
        if (!resolvedCookie.isNullOrBlank()) staged["Cookie"] = resolvedCookie
        _state.update { it.copy(customHeaders = staged) }
    }

    private fun clearPendingLoginContext() {
        viewModelScope.launch { prefs.clearPendingLoginContext() }
    }

    private fun loginContext(): kotlin.coroutines.CoroutineContext {
        val state = _state.value
        return com.enve.core.data.remote.LoginAttemptScope.asContextElement(
            com.enve.core.data.remote.LoginAttempt(
                normalizeUrl(state.serverUrl, state.urlScheme), state.selectedSource, state.effectiveHeaders.toMap(), state.username,
            ),
        )
    }

    fun removeCustomHeader(key: String) {
        _state.update { it.copy(customHeaders = it.customHeaders - key) }
    }

    fun updateServiceClientId(id: String) {
        _state.update { it.copy(serviceClientId = id) }
    }

    fun updateServiceClientSecret(secret: String) {
        _state.update { it.copy(serviceClientSecret = secret) }
    }

    fun updateMtlsEnabled(enabled: Boolean) {
        _state.update { it.copy(mtlsEnabled = enabled) }
    }

    fun updateMtlsCertPassword(password: String) {
        _state.update { it.copy(mtlsCertPassword = password, mtlsCertError = null) }
        val bytes = _state.value.mtlsCertBytes ?: return
        if (bytes.isNotEmpty()) validateStagedMtlsCert(bytes, password)
    }

    fun stageMtlsCert(certBytes: ByteArray) {
        val password = _state.value.mtlsCertPassword
        _state.update { it.copy(mtlsCertBytes = certBytes, mtlsCertError = null) }
        validateStagedMtlsCert(certBytes, password)
    }

    private fun validateStagedMtlsCert(certBytes: ByteArray, password: String) {
        runCatching {
            val subject = mtlsManager.validateOnly(certBytes, password)
            _state.update { it.copy(mtlsCertSubject = subject, mtlsCertError = null) }
        }.onFailure { e ->
            val msg = when {
                e.message?.contains("password") == true || e.message?.contains("mac") == true ->
                    "Incorrect certificate password"
                else -> "Invalid certificate file: ${e.message}"
            }
            _state.update { it.copy(mtlsCertSubject = null, mtlsCertError = msg) }
        }
    }

    fun clearStagedMtlsCert() {
        _state.update { it.copy(
            mtlsCertBytes = null,
            mtlsCertPassword = "",
            mtlsCertSubject = null,
            mtlsCertError = null,
        ) }
    }

    fun clearSavedMtlsCert(connectionId: String) {
        mtlsManager.clearCert(connectionId)
        _state.update { it.copy(mtlsCertSubject = null) }
    }

    fun login() {
        val current = _state.value
        val requiresCredentials = current.selectedSource != BookSource.OPDS
        if (current.serverUrl.isBlank() || (requiresCredentials && (current.username.isBlank() || current.password.isBlank()))) {
            _state.update { it.copy(error = "All fields are required") }
            return
        }

        val normalizedUrl = if (current.selectedSource == BookSource.SMB) {
            normalizeSmbUrl(current.serverUrl)
        } else {
            normalizeUrl(current.serverUrl, current.urlScheme)
        }
        val validationError = validateServerUrl(normalizedUrl)
        if (validationError != null) {
            _state.update { it.copy(error = validationError) }
            return
        }

        viewModelScope.launch(loginContext()) {
            _state.update { it.copy(isLoading = true, error = null, serverUrl = normalizedUrl) }
            val trimmedServerUrl = if (current.selectedSource == BookSource.OPDS) normalizedUrl else normalizedUrl.trimEnd('/')
            val previousSource = prefs.activeBookSource.first()
            val previousConnectionId = prefs.activeConnectionId.first()
            val previousServerUrl = prefs.serverUrl.first()
            val previousUsername = prefs.username.first()
            stagePendingLoginHeaders(current.effectiveHeaders)
            var siloConnectionId: String? = null
            val result = (if (current.selectedSource == BookSource.STORYTELLER) {
                storytellerRepository.login(
                    serverUrl = trimmedServerUrl,
                    username = current.username,
                    password = current.password,
                ).map { Unit }
            } else {
                prefs.setActiveBookSource(current.selectedSource)
                prefs.saveServerInfo(trimmedServerUrl, current.username)
                repository.invalidateListCaches()
                val handler = passwordLogins[current.selectedSource]
                if (handler == null) {
                    Result.failure(Exception("Login not supported for ${current.selectedSource.displayName}"))
                } else {
                    handler.login(trimmedServerUrl, current.username, current.password)
                }
            }).mapCatching {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (current.selectedSource == BookSource.SILO) {
                    val username = prefs.username.first().orEmpty()
                    siloConnectionId = siloProfileLogin.prepare(trimmedServerUrl, current.effectiveHeaders, current.editingConnectionId)
                    storePerConnectionCredentials(requireNotNull(siloConnectionId), username, current.password)
                }
            }
            result.onSuccess {
                val connState = current.copy(
                    serverUrl = normalizedUrl,
                    username = if (current.selectedSource == BookSource.SILO) prefs.username.first().orEmpty() else current.username,
                    editingConnectionId = siloConnectionId ?: current.editingConnectionId,
                )
                val connectionId = upsertConnectionForCurrentState(connState) { id ->
                    storePerConnectionCredentials(id, connState.username, current.password)
                }
                prefs.setActiveConnectionId(connectionId)
                _state.update {
                    it.copy(
                        isLoading = false,
                        isConnected = true,
                        password = "",
                        editingConnectionId = null,
                        activeConnectionId = connectionId,
                        loginEpoch = it.loginEpoch + 1,
                    )
                }
            }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (current.selectedSource != BookSource.STORYTELLER) {
                    prefs.setActiveBookSource(previousSource)
                    prefs.setActiveConnectionId(previousConnectionId)
                    prefs.saveServerInfo(previousServerUrl.orEmpty(), previousUsername.orEmpty())
                }
                clearPendingLoginContext()
                _state.update {
                    it.copy(
                        isLoading = false,
                        error = NetworkErrorMapper.mapForUser(e.message ?: "Login failed"),
                    )
                }
            }
        }
    }

    private fun normalizeUrl(url: String, scheme: UrlScheme? = null): String {
        var cleaned = url.filter { it >= ' ' }.trim()
        if (cleaned.isEmpty()) return ""

        val firstProtocolIndex = cleaned.indexOf("://")
        if (firstProtocolIndex != -1) {
            val secondProtocolIndex = cleaned.indexOf("://", firstProtocolIndex + 3)
            if (secondProtocolIndex != -1) {
                val secondStart = cleaned.lastIndexOf("http", secondProtocolIndex)
                if (secondStart > firstProtocolIndex) {
                    val beforeSecond = cleaned.substring(0, secondStart).trimEnd('/')
                    if (!beforeSecond.contains('.') && !beforeSecond.substringAfterLast("://").contains(':')) {
                        cleaned = cleaned.substring(secondStart).trim()
                    } else {
                        cleaned = beforeSecond.trim()
                    }
                }
            }
        }

        return if (scheme != null) {
            val stripped = cleaned.removePrefix("http://").removePrefix("https://")
            "${scheme.prefix}$stripped"
        } else if (!cleaned.contains("://")) {
            "${UrlScheme.HTTPS.prefix}$cleaned"
        } else {
            cleaned
        }
    }

    private fun normalizeSmbUrl(url: String): String {
        val cleaned = url.filter { it >= ' ' }.trim()
        if (cleaned.isEmpty()) return ""
        if (cleaned.startsWith("smb://", ignoreCase = true)) return cleaned
        if (cleaned.contains("://")) return cleaned
        return "smb://${cleaned.removePrefix("//")}"
    }

    fun loginWithToken(accessToken: String) {
        val current = _state.value
        if (current.selectedSource == BookSource.GRIMMORY) {
            _state.update {
                it.copy(error = "Grimmory access tokens expire. Sign in with your username and password or SSO so Enve can renew the connection.")
            }
            return
        }
        if (accessToken.isBlank()) {
            _state.update { it.copy(error = "Access token is required") }
            return
        }

        if (current.selectedSource == BookSource.PLEX) {
            startPlexLogin(accessToken.trim())
            return
        }

        val effectiveServerUrl = normalizeUrl(current.serverUrl).trim()
        viewModelScope.launch(loginContext()) {
            _state.update { it.copy(isLoading = true, error = null, serverUrl = effectiveServerUrl) }
            if (effectiveServerUrl.isBlank()) {
                _state.update { it.copy(isLoading = false, error = "Server URL is required") }
                return@launch
            }

            val validationError = validateServerUrl(effectiveServerUrl)
            if (validationError != null) {
                _state.update { it.copy(isLoading = false, error = validationError) }
                return@launch
            }

            _state.update { it.copy(serverUrl = effectiveServerUrl) }
            stagePendingLoginHeaders(current.effectiveHeaders)

            var siloConnectionId: String? = null
            val result = (if (current.selectedSource == BookSource.STORYTELLER) {
                storytellerRepository.loginWithToken(
                    serverUrl = effectiveServerUrl.trimEnd('/'),
                    username = current.username,
                    accessToken = accessToken,
                ).map { Unit }
            } else {
                repository.loginWithToken(
                    source = current.selectedSource,
                    serverUrl = effectiveServerUrl.trimEnd('/'),
                    username = current.username,
                    accessToken = accessToken,
                )
            }).mapCatching {
                if (current.selectedSource == BookSource.SILO) {
                    siloConnectionId = siloProfileLogin.prepare(effectiveServerUrl, current.effectiveHeaders, current.editingConnectionId)
                    vault.remove(CredentialVault.refreshTokenKey(requireNotNull(siloConnectionId)))
                    vault.remove(CredentialVault.passwordKey(requireNotNull(siloConnectionId)))
                    val username = vault.get("silo_profile_user_id_$siloConnectionId").orEmpty()
                    prefs.saveServerInfo(effectiveServerUrl, username)
                    storePerConnectionCredentials(requireNotNull(siloConnectionId), username, null)
                }
            }
            result.onSuccess {
                val connState = current.copy(
                    serverUrl = effectiveServerUrl,
                    selectedSource = current.selectedSource,
                    username = if (current.selectedSource == BookSource.SILO) prefs.username.first().orEmpty() else current.username,
                    editingConnectionId = siloConnectionId ?: current.editingConnectionId,
                )
                val connectionId = upsertConnectionForCurrentState(connState) { id ->
                    storePerConnectionCredentials(id, connState.username, null)
                }
                prefs.setActiveConnectionId(connectionId)
                if (current.selectedSource == BookSource.TORBOX) {
                    prepareCloudRootSelection(connectionId)
                    return@onSuccess
                }
                _state.update {
                    it.copy(
                        isLoading = false,
                        isConnected = true,
                        password = "",
                        editingConnectionId = null,
                        activeConnectionId = connectionId,
                        loginEpoch = it.loginEpoch + 1,
                    )
                }
            }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                clearPendingLoginContext()
                _state.update {
                    it.copy(
                        isLoading = false,
                        error = NetworkErrorMapper.mapForUser(e.message ?: "Token login failed"),
                    )
                }
            }
        }
    }

    private fun prepareCloudRootSelection(connectionId: String) {
        viewModelScope.launch {
            val result = repository.getTorBoxRootCandidates(connectionId)
            val roots = result.getOrNull().orEmpty()
            _state.update {
                it.copy(
                    isLoading = false,
                    isConnected = true,
                    password = "",
                    activeConnectionId = connectionId,
                    pendingCloudRootConnectionId = connectionId,
                    cloudRootCandidates = roots,
                    selectedCloudRootPaths = emptyList(),
                    error = result.exceptionOrNull()?.let { error ->
                        NetworkErrorMapper.mapForUser(error.message ?: "TorBox folders could not be loaded. Try again.")
                    },
                )
            }
        }
    }

    fun updateCloudRootSelection(path: String, selected: Boolean) {
        val normalized = path.trim().trim('/')
        if (normalized.isBlank()) return
        _state.update { state ->
            val current = state.selectedCloudRootPaths.toMutableList()
            if (selected) {
                if (normalized !in current) current += normalized
            } else {
                current.remove(normalized)
            }
            state.copy(selectedCloudRootPaths = current)
        }
    }

    fun saveCloudRootSelection(paths: List<String>) {
        val connectionId = _state.value.pendingCloudRootConnectionId ?: return
        viewModelScope.launch {
            val allCandidates = _state.value.cloudRootCandidates
                .map { it.trim().trim('/') }
                .filter { it.isNotBlank() }
                .toSet()
            val requested = paths.map { it.trim().trim('/') }
                .filter { it.isNotBlank() }
                .distinct()
            val selected = if (requested.isNotEmpty() && allCandidates.isNotEmpty() && requested.toSet() == allCandidates) {
                emptyList()
            } else {
                collapseCloudRootSelection(requested)
            }
            connectionRegistry.getConnectionsSync()
                .find { it.id == connectionId }
                ?.let { connection ->
                    connectionRegistry.upsert(connection.copy(cloudRootPaths = selected))
                }
            runCatching { libraryCacheRepository.clearForConnection(connectionId) }
            runCatching { aggregatorRepository.invalidateCaches() }
            runCatching { libraryCacheRepository.ingestConnectionsInBackground(listOf(connectionId)) }
            _state.update {
                it.copy(
                    isLoading = false,
                    editingConnectionId = null,
                    activeConnectionId = connectionId,
                    pendingCloudRootConnectionId = null,
                    cloudRootCandidates = emptyList(),
                    selectedCloudRootPaths = emptyList(),
                    loginEpoch = it.loginEpoch + 1,
                )
            }
        }
    }

    private fun collapseCloudRootSelection(paths: List<String>): List<String> {
        val sorted = paths.map { it.trim().trim('/') }
            .filter { it.isNotBlank() }
            .distinct()
            .sortedBy { it.count { ch -> ch == '/' } }
        return sorted.filter { candidate ->
            sorted.none { parent -> parent != candidate && candidate.startsWith("$parent/") }
        }
    }

    fun startOidcLogin() {
        val current = _state.value
        if (current.serverUrl.isBlank()) {
            _state.update { it.copy(error = "Server URL is required for OIDC / SSO") }
            return
        }

        viewModelScope.launch(loginContext()) {
            _state.update { it.copy(isLoading = true, error = null) }
            when (current.selectedSource) {
                BookSource.GRIMMORY -> {
                    val normalizedUrl = normalizeUrl(current.serverUrl, current.urlScheme)
                    val validationError = validateServerUrl(normalizedUrl)
                    if (validationError != null) {
                        _state.update { it.copy(isLoading = false, error = validationError) }
                        return@launch
                    }
                    stagePendingLoginHeaders(current.effectiveHeaders)

                    when (val result = grimmoryOidcFlow.start(normalizedUrl, current.effectiveHeaders)) {
                        is com.enve.app.data.grimmory.auth.GrimmoryOidcStart.Ready ->
                            _state.update {
                                it.copy(
                                    isLoading = false,
                                    serverUrl = result.normalizedServerUrl,
                                    browserAuthUrl = result.authUrl,
                                )
                            }
                        is com.enve.app.data.grimmory.auth.GrimmoryOidcStart.Failed ->
                            _state.update { it.copy(isLoading = false, error = result.message) }
                    }
                }

                BookSource.STORYTELLER -> {
                    val normalizedUrl = normalizeUrl(current.serverUrl, current.urlScheme)
                    val validationError = validateServerUrl(normalizedUrl)
                    if (validationError != null) {
                        _state.update { it.copy(isLoading = false, error = validationError) }
                    } else {
                        _state.update {
                            it.copy(
                                isLoading = false,
                                serverUrl = normalizedUrl,
                                browserAuthUrl = storytellerRepository.webLoginUrl(normalizedUrl),
                            )
                        }
                    }
                }

                BookSource.KOMGA -> {
                    val normalizedUrl = normalizeUrl(current.serverUrl, current.urlScheme)
                    val validationError = validateServerUrl(normalizedUrl)
                    if (validationError != null) {
                        _state.update { it.copy(isLoading = false, error = validationError) }
                        return@launch
                    }
                    val provider = current.komgaOauthProvider.trim()
                    if (provider.isBlank()) {
                        _state.update {
                            it.copy(
                                isLoading = false,
                                error = "Enter the OAuth provider name configured in Komga (e.g. \"authentik\", \"google\").",
                            )
                        }
                        return@launch
                    }
                    _state.update {
                        it.copy(
                            isLoading = false,
                            serverUrl = normalizedUrl,
                            komgaOauthProvider = provider,
                            pendingKomgaOauth = true,
                            browserAuthUrl = komgaOAuthFlow.authorizationUrl(normalizedUrl, provider),
                            browserAuthRequiredCookie = "SESSION",
                            browserAuthRequiresOriginReturn = true,
                        )
                    }
                }

                BookSource.AUDIOBOOKSHELF -> {
                    val normalizedUrl = normalizeUrl(current.serverUrl, current.urlScheme)
                    val validationError = validateServerUrl(normalizedUrl)
                    if (validationError != null) {
                        _state.update { it.copy(isLoading = false, error = validationError) }
                        return@launch
                    }

                    when (val result = absOidcFlow.start(normalizedUrl)) {
                        is com.enve.audiobookshelf.auth.AbsOidcStart.Ready ->
                            _state.update {
                                it.copy(
                                    isLoading = false,
                                    serverUrl = normalizedUrl,
                                    browserAuthUrl = result.idpAuthUrl,
                                )
                            }
                        is com.enve.audiobookshelf.auth.AbsOidcStart.Failed ->
                            _state.update { it.copy(isLoading = false, error = result.message) }
                    }
                }

                BookSource.ENVE_LIBRARY, BookSource.BOOKORBIT -> {
                    val normalizedUrl = normalizeUrl(current.serverUrl, current.urlScheme)
                    val validationError = validateServerUrl(normalizedUrl)
                    if (validationError != null) {
                        _state.update { it.copy(isLoading = false, error = validationError) }
                        return@launch
                    }
                    stagePendingLoginHeaders(current.effectiveHeaders)

                    when (val result = bookOrbitOidcFlow.start(normalizedUrl, current.effectiveHeaders, current.selectedSource)) {
                        is com.enve.bookorbit.auth.BookOrbitOidcStart.Ready ->
                            _state.update {
                                it.copy(
                                    isLoading = false,
                                    serverUrl = result.serverUrl,
                                    authMode = ConnectionAuthMode.SSO,
                                    browserAuthUrl = result.authUrl,
                                )
                            }
                        is com.enve.bookorbit.auth.BookOrbitOidcStart.Failed ->
                            _state.update { it.copy(isLoading = false, error = result.message) }
                    }
                }

                BookSource.SILO -> {
                    val normalizedUrl = normalizeUrl(current.serverUrl, current.urlScheme)
                    val validationError = validateServerUrl(normalizedUrl)
                    if (validationError != null) {
                        _state.update { it.copy(isLoading = false, error = validationError) }
                        return@launch
                    }
                    stagePendingLoginHeaders(current.effectiveHeaders)
                    when (val result = siloOidcFlow.start(normalizedUrl, current.effectiveHeaders)) {
                        is SiloOidcStart.Ready ->
                            _state.update {
                                it.copy(
                                    isLoading = false,
                                    serverUrl = result.serverUrl,
                                    authMode = ConnectionAuthMode.SSO,
                                    browserAuthUrl = result.authUrl,
                                )
                            }
                        is SiloOidcStart.Failed ->
                            _state.update { it.copy(isLoading = false, error = result.message) }
                    }
                }

                else -> {
                    _state.update {
                        it.copy(
                            isLoading = false,
                            error = "${current.selectedSource.displayName} OIDC/SSO requires provider token flow. Paste token below.",
                        )
                    }
                }
            }
        }
    }

    fun consumeBrowserAuthUrl() {
        _state.update {
            it.copy(
                browserAuthUrl = null,
                browserAuthRequiredCookie = null,
                browserAuthRequiresOriginReturn = false,
            )
        }
    }

    fun setKomgaOauthProvider(value: String) {
        _state.update { it.copy(komgaOauthProvider = value.trim()) }
    }

    fun completeKomgaOauth(cookieHeader: String) {
        val current = _state.value
        if (!current.pendingKomgaOauth) return
        viewModelScope.launch(loginContext()) {
            _state.update { it.copy(isLoading = true, error = null) }
            when (val result = komgaOAuthFlow.verifySession(current.serverUrl, cookieHeader)) {
                is com.enve.komga.auth.KomgaOAuthCompletion.Success -> {
                    val effectiveUsername = result.username.ifBlank { current.username }
                    val mergedHeaders = current.customHeaders.toMutableMap().apply {
                        put("Cookie", cookieHeader)
                    }
                    val connState = current.copy(
                        selectedSource = BookSource.KOMGA,
                        username = effectiveUsername,
                        customHeaders = mergedHeaders,
                    )
                    val connectionId = upsertConnectionForCurrentState(connState)
                    if (effectiveUsername.isNotBlank()) {
                        vault.put(CredentialVault.usernameKey(connectionId), effectiveUsername)
                    }
                    prefs.setActiveConnectionId(connectionId)
                    _state.update {
                        it.copy(
                            isLoading = false,
                            isConnected = true,
                            password = "",
                            username = effectiveUsername,
                            customHeaders = mergedHeaders,
                            pendingKomgaOauth = false,
                            browserAuthRequiresOriginReturn = false,
                            activeConnectionId = connectionId,
                            loginEpoch = it.loginEpoch + 1,
                        )
                    }
                }
                is com.enve.komga.auth.KomgaOAuthCompletion.Failed ->
                    _state.update {
                        it.copy(
                            isLoading = false,
                            pendingKomgaOauth = false,
                            browserAuthRequiresOriginReturn = false,
                            error = result.message,
                        )
                    }
            }
        }
    }

    fun cancelKomgaOauth() {
        _state.update {
            it.copy(
                pendingKomgaOauth = false,
                browserAuthRequiredCookie = null,
                browserAuthRequiresOriginReturn = false,
            )
        }
    }

    fun handleAuthCallbackUri(uri: Uri) {
        val source = _state.value.selectedSource
        val scheme = uri.scheme.orEmpty().lowercase()
        val host = uri.host.orEmpty().lowercase()
        val path = uri.path.orEmpty().lowercase()
        val isStorytellerCallback = scheme == "storyteller"
        val isAbsOauthCallback = scheme == "audiobookshelf" && host == "oauth"
        val isGrimmoryOauthCallback = scheme == "grimmory" || scheme == "booklore"
        val isBookOrbitOauthCallback = (scheme == "bookorbit" || scheme == "com.enve.library") &&
            host == "oauth2-callback" && path.isEmpty()
        val isSiloOauthCallback = scheme == "org.siloserver.silo" && host.isEmpty() && path == "/auth/callback"

        if (isSiloOauthCallback) {
            handleSiloOauthCallback(uri)
            return
        }

        if (isAbsOauthCallback) {
            handleAbsOauthCallback(uri)
            return
        }

        if (isGrimmoryOauthCallback) {
            handleGrimmoryOauthCallback(uri)
            return
        }

        if (isBookOrbitOauthCallback) {
            handleBookOrbitOauthCallback(uri)
            return
        }

        if (!isStorytellerCallback && host != "auth-callback" && !path.contains("auth-callback")) {
            return
        }

        val token = listOf("access_token", "token", "jwt")
            .mapNotNull { key -> uri.getQueryParameter(key)?.takeIf { it.isNotBlank() } }
            .firstOrNull()

        if (source == BookSource.PLEX && !isStorytellerCallback) {
            if (!token.isNullOrBlank()) startPlexLogin(token)
            return
        }

        val callbackServerUrl = listOf("server", "serverUrl", "baseUrl")
            .mapNotNull { key -> uri.getQueryParameter(key)?.takeIf { it.isNotBlank() } }
            .firstOrNull()

        if (!callbackServerUrl.isNullOrBlank()) {
            _state.update { it.copy(serverUrl = callbackServerUrl) }
        }
        if (isStorytellerCallback) {
            _state.update { it.copy(selectedSource = BookSource.STORYTELLER) }
        }

        if (!token.isNullOrBlank()) {
            viewModelScope.launch(loginContext()) {
                _state.update { it.copy(isLoading = true, error = null) }
                val loginResult = if (source == BookSource.STORYTELLER || isStorytellerCallback) {
                    storytellerRepository.exchangeAppToken(
                        serverUrl = _state.value.serverUrl.trimEnd('/'),
                        shortToken = token,
                    ).map { Unit }
                } else {
                    repository.loginWithToken(
                        source = source,
                        serverUrl = _state.value.serverUrl.trimEnd('/'),
                        username = _state.value.username,
                        accessToken = token,
                    )
                }

                loginResult.onSuccess {
                    val connState = _state.value.copy(
                        selectedSource = if (isStorytellerCallback) BookSource.STORYTELLER else source,
                        serverUrl = _state.value.serverUrl,
                    )
                    val connectionId = upsertConnectionForCurrentState(connState)
                    storePerConnectionCredentials(connectionId, _state.value.username, null)
                    prefs.setActiveConnectionId(connectionId)
                    _state.update { it.copy(isLoading = false, isConnected = true, password = "", activeConnectionId = connectionId, loginEpoch = it.loginEpoch + 1) }
                }.onFailure { e ->
                    _state.update { it.copy(isLoading = false, error = e.message ?: "Token login failed") }
                }
            }
            return
        }

        val code = uri.getQueryParameter("code")
        val stateParam = uri.getQueryParameter("state")
        if (code.isNullOrBlank() || stateParam.isNullOrBlank()) {
            _state.update { it.copy(error = "Authentication callback is missing code/state or token") }
            return
        }

        if (source != BookSource.GRIMMORY) {
            _state.update {
                it.copy(
                    error = "${source.displayName} callback received. Paste provider token if login did not complete automatically.",
                )
            }
            return
        }

        viewModelScope.launch(loginContext()) {
            _state.update { it.copy(isLoading = true, error = null) }
            val callbackServerUrl = _state.value.serverUrl.trim()
            repository.oidcCallback(
                serverUrl = callbackServerUrl,
                code = code,
                state = stateParam,
                headers = _state.value.effectiveHeaders,
            )
                .onSuccess { username ->
                    val connState = _state.value.copy(
                        selectedSource = BookSource.GRIMMORY,
                        username = username?.takeIf { it.isNotBlank() } ?: _state.value.username,
                        authMode = ConnectionAuthMode.SSO,
                    )
                    _state.update { connState }
                    val connectionId = upsertConnectionForCurrentState(connState)
                    storePerConnectionCredentials(connectionId, connState.username, null)
                    prefs.setActiveConnectionId(connectionId)
                    _state.update {
                        it.copy(
                            isLoading = false,
                            isConnected = true,
                            password = "",
                            activeConnectionId = connectionId,
                            loginEpoch = it.loginEpoch + 1,
                        )
                    }
                }
                .onFailure { e ->
                    _state.update { it.copy(isLoading = false, error = e.message ?: "OIDC callback failed") }
                }
        }
    }

    private fun handleGrimmoryOauthCallback(uri: Uri) {
        viewModelScope.launch(loginContext()) {
            _state.update { it.copy(isLoading = true, error = null) }
            when (val result = grimmoryOidcFlow.completeCallback(uri)) {
                is com.enve.app.data.grimmory.auth.GrimmoryOidcCallback.Success -> {
                    val username = result.username?.takeIf { it.isNotBlank() } ?: _state.value.username
                    val connState = _state.value.copy(
                        selectedSource = BookSource.GRIMMORY,
                        serverUrl = result.serverUrl,
                        username = username,
                        authMode = ConnectionAuthMode.SSO,
                    )
                    _state.update {
                        it.copy(
                            selectedSource = BookSource.GRIMMORY,
                            serverUrl = result.serverUrl,
                            username = username,
                            authMode = ConnectionAuthMode.SSO,
                        )
                    }
                    val connectionId = upsertConnectionForCurrentState(connState)
                    grimmoryOidcFlow.persistTokensForConnection(connectionId)
                    prefs.setActiveConnectionId(connectionId)
                    _state.update {
                        it.copy(
                            isLoading = false,
                            isConnected = true,
                            password = "",
                            activeConnectionId = connectionId,
                            loginEpoch = it.loginEpoch + 1,
                        )
                    }
                }
                is com.enve.app.data.grimmory.auth.GrimmoryOidcCallback.NoPending ->
                    _state.update { it.copy(isLoading = false, error = "Grimmory OIDC callback received without a pending login. Try again.") }
                is com.enve.app.data.grimmory.auth.GrimmoryOidcCallback.Failed ->
                    _state.update { it.copy(isLoading = false, error = result.message) }
            }
        }
    }

    private fun handleAbsOauthCallback(uri: Uri) {
        viewModelScope.launch(loginContext()) {
            _state.update { it.copy(isLoading = true, error = null) }
            val username = _state.value.username
            when (val result = absOidcFlow.completeCallback(uri, username)) {
                is com.enve.audiobookshelf.auth.AbsOidcCallback.Success -> {
                    val connState = _state.value.copy(
                        selectedSource = BookSource.AUDIOBOOKSHELF,
                        serverUrl = result.serverUrl,
                        username = result.username,
                        authMode = ConnectionAuthMode.SSO,
                    )
                    _state.update {
                        it.copy(
                            selectedSource = BookSource.AUDIOBOOKSHELF,
                            serverUrl = result.serverUrl,
                        )
                    }
                    val connectionId = upsertConnectionForCurrentState(connState) { id ->
                        storePerConnectionCredentials(id, result.username, null)
                        vault.remove(CredentialVault.passwordKey(id))
                    }
                    prefs.setActiveConnectionId(connectionId)
                    _state.update {
                        it.copy(
                            isLoading = false,
                            isConnected = true,
                            password = "",
                            username = result.username.ifBlank { it.username },
                            activeConnectionId = connectionId,
                            loginEpoch = it.loginEpoch + 1,
                        )
                    }
                }
                is com.enve.audiobookshelf.auth.AbsOidcCallback.NoPending ->
                    _state.update { it.copy(isLoading = false, error = "Audiobookshelf SSO callback received without a pending login. Try again.") }
                is com.enve.audiobookshelf.auth.AbsOidcCallback.Failed ->
                    _state.update { it.copy(isLoading = false, error = result.message) }
            }
        }
    }

    private fun handleBookOrbitOauthCallback(uri: Uri) {
        viewModelScope.launch(loginContext()) {
            _state.update { it.copy(isLoading = true, error = null) }
            val current = _state.value
            val editing = current.editingConnectionId?.let { id ->
                connectionRegistry.getConnectionsSync().firstOrNull { it.id == id }
            }
            when (val result = bookOrbitOidcFlow.completeCallback(uri, editing?.username)) {
                is com.enve.bookorbit.auth.BookOrbitOidcCallback.Success -> {
                    val connState = _state.value.copy(
                        selectedSource = result.source,
                        serverUrl = result.serverUrl,
                        username = result.username,
                        authMode = ConnectionAuthMode.SSO,
                    )
                    _state.update {
                        it.copy(
                            selectedSource = result.source,
                            serverUrl = result.serverUrl,
                            username = result.username,
                            authMode = ConnectionAuthMode.SSO,
                        )
                    }
                    val connectionId = upsertConnectionForCurrentState(connState) { id ->
                        if (result.source == BookSource.ENVE_LIBRARY) {
                            storePerConnectionCredentials(id, result.username, null)
                        } else bookOrbitOidcFlow.persistTokensForConnection(id, result.username)
                    }
                    prefs.setActiveBookSource(result.source)
                    prefs.saveServerInfo(result.serverUrl, result.username)
                    prefs.setActiveConnectionId(connectionId)
                    repository.invalidateListCaches()
                    _state.update {
                        it.copy(
                            isLoading = false,
                            isConnected = true,
                            password = "",
                            editingConnectionId = null,
                            activeConnectionId = connectionId,
                            loginEpoch = it.loginEpoch + 1,
                        )
                    }
                }
                is com.enve.bookorbit.auth.BookOrbitOidcCallback.NoPending ->
                    _state.update { it.copy(isLoading = false, error = "This sign-in has expired. Try again.") }
                is com.enve.bookorbit.auth.BookOrbitOidcCallback.Failed ->
                    _state.update { it.copy(isLoading = false, error = result.message) }
            }
        }
    }

    private fun handleSiloOauthCallback(uri: Uri) {
        viewModelScope.launch(loginContext()) {
            _state.update { it.copy(isLoading = true, error = null) }
            when (val result = siloOidcFlow.completeCallback(uri)) {
                is SiloOidcCallback.Success -> {
                    val connState = _state.value.copy(
                        selectedSource = BookSource.SILO,
                        serverUrl = result.serverUrl,
                        username = result.username,
                        authMode = ConnectionAuthMode.SSO,
                    )
                    _state.update { connState }
                    val selectedId = try {
                        siloProfileLogin.prepare(result.serverUrl, connState.effectiveHeaders, connState.editingConnectionId)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        _state.update { it.copy(isLoading = false, error = e.message ?: "Silo profile selection failed") }
                        return@launch
                    }
                    siloOidcFlow.persistTokensForConnection(selectedId, result.username)
                    val connectionId = upsertConnectionForCurrentState(connState.copy(editingConnectionId = selectedId))
                    prefs.setActiveBookSource(BookSource.SILO)
                    prefs.saveServerInfo(result.serverUrl, result.username)
                    prefs.setActiveConnectionId(connectionId)
                    _state.update {
                        it.copy(
                            isLoading = false,
                            isConnected = true,
                            password = "",
                            activeConnectionId = connectionId,
                            loginEpoch = it.loginEpoch + 1,
                        )
                    }
                }
                SiloOidcCallback.NoPending ->
                    _state.update { it.copy(isLoading = false, error = "Silo SSO callback received without a pending login. Try again.") }
                is SiloOidcCallback.Failed ->
                    _state.update { it.copy(isLoading = false, error = result.message) }
            }
        }
    }

    private fun validateServerUrl(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isBlank()) return "Server URL is required"
        val parsed = android.net.Uri.parse(trimmed)
        if (_state.value.selectedSource == BookSource.SMB) {
            return when {
                parsed.scheme != "smb" -> "SMB URL must use smb://"
                parsed.host.isNullOrBlank() -> "SMB URL must include a host"
                parsed.path.orEmpty().trim('/').isBlank() -> "SMB URL must include a share name"
                else -> null
            }
        }
        return when {
            parsed.scheme.isNullOrBlank() -> "Server URL must include http:// or https://"
            parsed.host.isNullOrBlank() -> "Server URL must include a valid host"
            parsed.scheme != "http" && parsed.scheme != "https" -> "Server URL must use http or https"
            else -> null
        }
    }

    fun logout() {
        viewModelScope.launch {
            cancelPlexOAuth()
            val onboardingCompleted = _state.value.hasCompletedOnboarding
            repository.logout()
            _state.update { AuthState(hasCompletedOnboarding = onboardingCompleted, isInitialized = true) }
        }
    }

    fun startPlexOAuth() = startPlexLogin(null)

    private fun startPlexLogin(accessToken: String?) {
        if (plexJob?.isActive == true || plexLogin != null) return
        plexJob = viewModelScope.launch {
            _state.update { it.copy(isLoading = true, error = null) }
            val token = accessToken ?: run {
                val session = plexPinAuthFlow.createSession(PLEX_APP_NAME).getOrElse {
                    _state.update { it.copy(isLoading = false, error = "Couldn’t start Plex sign-in. Try again.") }
                    return@launch
                }
                _state.update {
                    it.copy(isLoading = false, plexPolling = true, browserAuthUrl = session.browserAuthUrl)
                }
                plexPinAuthFlow.pollUntilAuthorized(session).getOrElse {
                    _state.update { it.copy(plexPolling = false, error = "Plex sign-in timed out. Try again.") }
                    return@launch
                }
            }
            _state.update { it.copy(plexPolling = false, isLoading = true, browserAuthUrl = null) }
            val servers = plexPinAuth.discoverServers(
                token, prefs.getOrCreatePlexClientIdentifier(), PLEX_APP_NAME,
            ).getOrElse {
                _state.update { it.copy(isLoading = false, error = "Couldn’t load Plex servers. Check your sign-in and connection.") }
                return@launch
            }
            if (servers.isEmpty()) {
                _state.update { it.copy(isLoading = false, error = "No Plex Media Servers are available to this account.") }
                return@launch
            }
            plexLogin = PlexLogin(token.takeIf { accessToken == null }, servers)
            val choices = servers.map { server ->
                val ownership = if (server.owned) "Your server" else "Shared with you"
                val detail = if (servers.count { it.name == server.name } > 1) {
                    "$ownership · ${server.machineIdentifier.takeLast(6)}"
                } else ownership
                PlexServerChoice(server.machineIdentifier, server.name, detail)
            }
            _state.update { it.copy(isLoading = false, plexServers = choices) }
        }
    }

    fun connectPlexServer(id: String, manualUrl: String?) {
        val login = plexLogin ?: return
        val server = login.servers.singleOrNull { it.machineIdentifier == id } ?: return
        if (plexJob?.isActive == true || _state.value.selectedSource != BookSource.PLEX) return
        plexJob = viewModelScope.launch {
            _state.update { it.copy(isLoading = true, selectedPlexServerId = id, error = null) }
            val resolved = plexPinAuth.resolveServer(
                server, prefs.getOrCreatePlexClientIdentifier(), PLEX_APP_NAME, manualUrl,
            ).getOrElse { failure ->
                _state.update { it.copy(isLoading = false, error = failure.message) }
                return@launch
            }
            val connection = _state.value.copy(
                serverUrl = resolved.url,
                urlScheme = if (resolved.url.startsWith("https://")) UrlScheme.HTTPS else UrlScheme.HTTP,
                username = server.name,
            )
            val activeId = upsertConnectionForCurrentState(connection) { connectionId ->
                vault.put(CredentialVault.usernameKey(connectionId), server.name)
                vault.put(CredentialVault.accessTokenKey(connectionId), resolved.accessToken)
            }
            login.ownerToken?.let { prefs.setPlexOwnerToken(it) }
            prefs.setActiveBookSource(BookSource.PLEX)
            prefs.saveServerInfo(resolved.url, server.name)
            prefs.saveAuth(resolved.accessToken, null)
            prefs.setActiveConnectionId(activeId)
            repository.invalidateListCaches()
            plexLogin = null
            _state.update {
                it.copy(
                    isLoading = false, isConnected = true, editingConnectionId = null, password = "",
                    activeConnectionId = activeId, activeSource = BookSource.PLEX,
                    serverUrl = resolved.url, username = server.name, urlScheme = connection.urlScheme,
                    plexServers = emptyList(), selectedPlexServerId = null, loginEpoch = it.loginEpoch + 1,
                )
            }
        }
    }

    fun cancelPlexOAuth() {
        plexJob?.cancel()
        plexJob = null
        plexLogin = null
        _state.update {
            it.copy(
                isLoading = false, plexPolling = false, browserAuthUrl = null,
                plexServers = emptyList(), selectedPlexServerId = null, error = null,
            )
        }
    }

    fun loadPlexHomeUsers() {
        viewModelScope.launch {
            _state.update { it.copy(plexHomeUsersLoading = true, plexHomeUsersError = null) }
            val owner = prefs.getPlexOwnerToken()
            if (owner.isNullOrBlank()) {
                _state.update { it.copy(plexHomeUsersLoading = false, plexHomeUsersError = "Sign in to Plex first.") }
                return@launch
            }
            val clientId = prefs.getOrCreatePlexClientIdentifier()
            val current = prefs.getPlexCurrentUserId()?.toLongOrNull()
            plexPinAuth.getHomeUsers(owner, clientId)
                .onSuccess { users ->
                    _state.update {
                        it.copy(
                            plexHomeUsers = users,
                            plexHomeUsersLoading = false,
                            plexCurrentUserId = current,
                        )
                    }
                }
                .onFailure { e ->
                    _state.update {
                        it.copy(
                            plexHomeUsersLoading = false,
                            plexHomeUsersError = e.message ?: "Couldn't load Plex users.",
                        )
                    }
                }
        }
    }

    fun switchPlexHomeUser(userId: Long, pin: String? = null) {
        viewModelScope.launch {
            _state.update { it.copy(plexHomeUsersLoading = true, plexHomeUsersError = null) }
            val owner = prefs.getPlexOwnerToken()
            if (owner.isNullOrBlank()) {
                _state.update { it.copy(plexHomeUsersLoading = false, plexHomeUsersError = "Owner token missing.") }
                return@launch
            }
            val clientId = prefs.getOrCreatePlexClientIdentifier()
            plexPinAuth.switchHomeUser(owner, clientId, userId, pin)
                .onSuccess { newToken ->
                    val plexConnections = connectionRegistry.getConnectionsSync()
                        .filter { it.source == BookSource.PLEX }
                    plexConnections.forEach { conn ->
                        vault.put(CredentialVault.accessTokenKey(conn.id), newToken)
                    }
                    prefs.setPlexCurrentUserId(userId.toString())
                    _state.update {
                        it.copy(
                            plexHomeUsersLoading = false,
                            plexCurrentUserId = userId,
                            loginEpoch = it.loginEpoch + 1,
                        )
                    }
                }
                .onFailure { e ->
                    _state.update {
                        it.copy(
                            plexHomeUsersLoading = false,
                            plexHomeUsersError = e.message ?: "Couldn't switch Plex user.",
                        )
                    }
                }
        }
    }

    fun clearPlexHomeUserError() {
        _state.update { it.copy(plexHomeUsersError = null) }
    }

    private var jellyfinPollJob: Job? = null

    fun startJellyfinQuickConnect() {
        val current = _state.value
        if (current.selectedSource != BookSource.JELLYFIN) {
            _state.update { it.copy(error = "Quick Connect is only available for Jellyfin") }
            return
        }
        val normalizedUrl = normalizeUrl(current.serverUrl, current.urlScheme)
        val validationError = validateServerUrl(normalizedUrl)
        if (validationError != null) {
            _state.update { it.copy(error = validationError) }
            return
        }

        jellyfinPollJob?.cancel()
        viewModelScope.launch {
            _state.update {
                it.copy(
                    isLoading = true,
                    error = null,
                    quickConnectCode = "",
                    quickConnectPolling = false,
                    serverUrl = normalizedUrl,
                )
            }

            if (jellyfinQuickConnectFlow.isEnabled(normalizedUrl) == false) {
                _state.update {
                    it.copy(
                        isLoading = false,
                        error = "Quick Connect is disabled on this Jellyfin server. Ask your admin to enable it in Dashboard → General.",
                    )
                }
                return@launch
            }

            val session = jellyfinQuickConnectFlow.initiate(normalizedUrl).getOrElse { e ->
                _state.update {
                    it.copy(
                        isLoading = false,
                        quickConnectCode = "",
                        quickConnectPolling = false,
                        error = e.message ?: "Failed to start Jellyfin Quick Connect",
                    )
                }
                return@launch
            }

            _state.update {
                it.copy(
                    isLoading = false,
                    quickConnectCode = session.code,
                    quickConnectPolling = true,
                )
            }

            jellyfinPollJob?.cancel()
            jellyfinPollJob = launch {
                jellyfinQuickConnectFlow.pollUntilApproved(normalizedUrl, session.secret).getOrElse { e ->
                    _state.update {
                        it.copy(
                            quickConnectPolling = false,
                            quickConnectCode = "",
                            error = e.message ?: "Quick Connect poll failed",
                        )
                    }
                    jellyfinPollJob = null
                    return@launch
                }

                finishJellyfinQuickConnect(normalizedUrl, session.secret)
                jellyfinPollJob = null
            }
        }
    }

    private suspend fun finishJellyfinQuickConnect(serverUrl: String, secret: String) {
        val auth = jellyfinQuickConnectFlow.authenticate(serverUrl, secret).getOrElse { e ->
            _state.update {
                it.copy(
                    quickConnectPolling = false,
                    quickConnectCode = "",
                    error = e.message ?: "Quick Connect authentication failed",
                )
            }
            return
        }

        repository.loginWithToken(
            source = BookSource.JELLYFIN,
            serverUrl = serverUrl,
            username = auth.username,
            accessToken = auth.accessToken,
        ).onSuccess {
            val connState = _state.value.copy(
                selectedSource = BookSource.JELLYFIN,
                serverUrl = serverUrl,
                username = auth.username,
            )
            val connectionId = upsertConnectionForCurrentState(connState)
            storePerConnectionCredentials(connectionId, auth.username, null)
            if (auth.username.isNotBlank()) {
                vault.put(CredentialVault.usernameKey(connectionId), auth.username)
            }
            prefs.setActiveConnectionId(connectionId)
            _state.update {
                it.copy(
                    quickConnectPolling = false,
                    quickConnectCode = "",
                    isConnected = true,
                    password = "",
                    username = auth.username.ifBlank { it.username },
                    activeConnectionId = connectionId,
                    loginEpoch = it.loginEpoch + 1,
                )
            }
        }.onFailure { e ->
            _state.update {
                it.copy(
                    quickConnectPolling = false,
                    quickConnectCode = "",
                    error = e.message ?: "Jellyfin login failed",
                )
            }
        }
    }

    fun cancelJellyfinQuickConnect() {
        jellyfinPollJob?.cancel()
        jellyfinPollJob = null
        _state.update {
            it.copy(quickConnectPolling = false, quickConnectCode = "", error = null)
        }
    }

    fun dismissDiscordAnnouncement() {
        viewModelScope.launch {
            announcements.dismissDiscord()
            _state.update { it.copy(showDiscordAnnouncement = false) }
        }
    }

    fun addLocalLibrary(uri: Uri, displayName: String) {
        viewModelScope.launch {
            val uriString = uri.toString()
            val name = displayName.ifBlank { "Local Folder" }
            val connectionId = "local|$uriString".lowercase()
            _state.update {
                it.copy(
                    isLoading = true,
                    error = null,
                    importMessage = "Indexing $name... This can take a while for large libraries.",
                )
            }

            try {
                prefs.setActiveBookSource(BookSource.LOCAL)
                prefs.saveServerInfo(uriString, "Local User")
                prefs.saveAuth("local-session", null)
                prefs.setActiveConnectionId(connectionId)

                connectionRegistry.upsert(
                    ProviderConnection(
                        id = connectionId,
                        source = BookSource.LOCAL,
                        name = name,
                        serverUrl = uriString,
                        username = "Local User",
                        enabled = true,
                        lastSyncedAt = 0L,
                        needsReauth = false,
                    )
                )

                libraryCacheRepository.invalidateAndRefresh(listOf(connectionId))
                val syncedAt = System.currentTimeMillis()
                connectionRegistry.setLastSynced(connectionId, syncedAt)
                prefs.setLastSyncTime(syncedAt)

                _state.update {
                    it.copy(
                        isLoading = false,
                        isConnected = true,
                        activeSource = BookSource.LOCAL,
                        activeServerUrl = uriString,
                        activeUsername = "Local User",
                        selectedSource = BookSource.LOCAL,
                        activeConnectionId = connectionId,
                        importMessage = null,
                        loginEpoch = it.loginEpoch + 1,
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isLoading = false,
                        importMessage = null,
                        error = NetworkErrorMapper.mapForUser(e.message),
                    )
                }
            }
        }
    }

    private suspend fun upsertConnectionForCurrentState(
        state: AuthState,
        storeCredentials: (suspend (String) -> Unit)? = null,
    ): String {
        val normalizedUrl = state.serverUrl.trim().trimEnd('/')
        val username = state.username.ifBlank { "token-user" }
        val existingConnectionId = state.editingConnectionId
        val allConnections = connectionRegistry.getConnectionsSync()
        val existingConnection = if (existingConnectionId != null) {
            allConnections.find { it.id == existingConnectionId }
        } else {
            allConnections.find {
                it.source == state.selectedSource && it.username == username &&
                    (it.serverUrl == normalizedUrl || it.serverAddresses?.contains(normalizedUrl) == true)
            }
        }
        val connectionId = existingConnection?.id ?: existingConnectionId
            ?: "${state.selectedSource.name}|$normalizedUrl|$username".lowercase()
        val registeredConnection = existingConnection ?: allConnections.find { it.id == connectionId }
        val sameAccount = registeredConnection?.let {
            it.source == state.selectedSource && it.username == username &&
                (it.serverUrl == normalizedUrl || it.serverAddresses?.contains(normalizedUrl) == true)
        } == true
        val awaitingLibrarySelection = if (sameAccount) {
            registeredConnection.awaitingLibrarySelection
        } else {
            state.selectedSource in setOf(
                BookSource.AUDIOBOOKSHELF, BookSource.BOOKORBIT, BookSource.ENVE_LIBRARY,
                BookSource.GRIMMORY, BookSource.STORYTELLER, BookSource.SILO,
                BookSource.JELLYFIN, BookSource.EMBY, BookSource.KOMGA, BookSource.KAVITA,
            ) && existingConnectionId == null
        }

        if (normalizedUrl.isBlank()) return connectionId
        if (existingConnection != null &&
            (existingConnection.source != state.selectedSource || existingConnection.username != username)
        ) {
            libraryCacheRepository.clearForConnection(connectionId)
        }
        val certBytes = state.mtlsCertBytes
        if (state.mtlsEnabled && certBytes != null && certBytes.isNotEmpty()) {
            runCatching {
                mtlsManager.validateAndStore(connectionId, certBytes, state.mtlsCertPassword)
            }
        }

        val canStoreBeforePublishing = registeredConnection == null || sameAccount
        if (canStoreBeforePublishing) storeCredentials?.invoke(connectionId)
        connectionRegistry.upsert(
            ProviderConnection(
                id = connectionId,
                source = state.selectedSource,
                name = buildConnectionName(state.selectedSource, normalizedUrl),
                serverUrl = normalizedUrl,
                username = username,
                enabled = true,
                createdAt = existingConnection?.createdAt ?: System.currentTimeMillis(),
                lastSyncedAt = System.currentTimeMillis(),
                needsReauth = false,
                authMode = state.authMode,
                urlScheme = state.urlScheme,
                customHeaders = state.customHeaders,
                serviceClientId = state.serviceClientId,
                serviceClientSecret = state.serviceClientSecret,
                mtlsEnabled = state.mtlsEnabled && mtlsManager.hasCert(connectionId),
                cloudRootPaths = existingConnection?.cloudRootPaths.orEmpty(),
                serverAddresses = registeredConnection?.serverAddresses?.takeIf { sameAccount },
                selectedLibraryIds = registeredConnection?.selectedLibraryIds?.takeIf { sameAccount },
                awaitingLibrarySelection = awaitingLibrarySelection,
            )
        )
        if (!canStoreBeforePublishing) storeCredentials?.invoke(connectionId)
        prefs.clearPendingLoginContext()

        if (state.selectedSource == BookSource.KOMGA) {
            viewModelScope.launch {
                runCatching {
                    val conn = connectionRegistry.connections.first().find { it.id == connectionId }
                    if (conn != null) refreshKomgaAdminFlagFor(conn)
                }
            }
        } else if (state.selectedSource == BookSource.SILO) {
            viewModelScope.launch {
                runCatching {
                    val conn = connectionRegistry.connections.first().find { it.id == connectionId }
                    if (conn != null) refreshSiloAdminFlagFor(conn)
                }
            }
        }
        if (!awaitingLibrarySelection) libraryCacheRepository.ingestConnectionsInBackground(listOf(connectionId))
        return connectionId
    }

    private fun buildConnectionName(source: BookSource, url: String): String {
        val host = runCatching { Uri.parse(url).host }.getOrNull().orEmpty().ifBlank { url }
        return "${source.displayName} ($host)"
    }

    private fun storePerConnectionCredentials(connectionId: String, username: String?, password: String?) {
        if (!username.isNullOrBlank()) {
            vault.put(CredentialVault.usernameKey(connectionId), username)
        }
        val attempt = com.enve.core.data.remote.LoginAttemptScope.get()
        val accessToken = if (attempt != null) attempt.accessToken else vault.get(CredentialVault.KEY_ACCESS_TOKEN)
        if (!accessToken.isNullOrBlank()) {
            vault.put(CredentialVault.accessTokenKey(connectionId), accessToken)
        }
        val refreshToken = if (attempt != null) attempt.refreshToken else vault.get(CredentialVault.KEY_REFRESH_TOKEN)
        if (!refreshToken.isNullOrBlank()) {
            vault.put(CredentialVault.refreshTokenKey(connectionId), refreshToken)
        } else if (attempt?.accessToken != null) {
            vault.remove(CredentialVault.refreshTokenKey(connectionId))
        }
        if (attempt?.source == BookSource.ENVE_LIBRARY) {
            vault.remove(CredentialVault.passwordKey(connectionId))
            return
        }
        if (!password.isNullOrBlank()) {
            vault.put(CredentialVault.passwordKey(connectionId), password)
        }
        val serverUrl = _state.value.serverUrl.trim().trimEnd('/')
        if (serverUrl.isNotBlank()) {
            vault.get(CredentialVault.kosyncUsernameKey(serverUrl))?.let {
                vault.put(CredentialVault.kosyncUsernameKeyForConnection(connectionId), it)
            }
            vault.get(CredentialVault.kosyncPasswordKey(serverUrl))?.let {
                vault.put(CredentialVault.kosyncPasswordKeyForConnection(connectionId), it)
            }
        }
    }

    fun listConnections(): Flow<List<ProviderConnection>> = connectionRegistry.connections

    fun checkAllConnectionsHealth() {
        if (_state.value.isCheckingHealth) return
        viewModelScope.launch {
            _state.update { it.copy(isCheckingHealth = true) }
            val result = runCatching { aggregatorRepository.checkAllConnectionsHealth() }
                .getOrElse { emptyMap() }
            _state.update { it.copy(isCheckingHealth = false, connectionHealth = result) }
        }
    }

    fun toggleConnection(connectionId: String, enabled: Boolean) {
        viewModelScope.launch {
            connectionRegistry.setEnabled(connectionId, enabled)
            if (!enabled) {
                runCatching { libraryCacheRepository.clearForConnection(connectionId) }
                runCatching { aggregatorRepository.invalidateCaches() }
                runCatching { aggregatorRepository.clearHomeSnapshotCache() }
            } else {
                runCatching { libraryCacheRepository.ingestConnectionsInBackground(listOf(connectionId)) }
            }
        }
    }

    fun switchActiveConnection(connectionId: String) {
        viewModelScope.launch {
            val connection = connectionRegistry.connections.first()
                .find { it.id == connectionId } ?: return@launch

            prefs.setActiveBookSource(connection.source)
            prefs.saveServerInfo(connection.serverUrl, connection.username)

            val accessToken = vault.get(CredentialVault.accessTokenKey(connectionId))
            val refreshToken = vault.get(CredentialVault.refreshTokenKey(connectionId))
            if (!accessToken.isNullOrBlank()) {
                prefs.saveAuth(accessToken, refreshToken)
            }
            val password = vault.get(CredentialVault.passwordKey(connectionId))
            if (!password.isNullOrBlank()) {
                vault.put(CredentialVault.KEY_PASSWORD, password)
            }

            prefs.setActiveConnectionId(connectionId)
            repository.invalidateListCaches()
        }
    }

    fun removeConnection(connectionId: String) {
        viewModelScope.launch {
            vault.remove(CredentialVault.accessTokenKey(connectionId))
            vault.remove(CredentialVault.refreshTokenKey(connectionId))
            vault.remove(CredentialVault.passwordKey(connectionId))
            vault.remove(CredentialVault.usernameKey(connectionId))
            vault.remove(CredentialVault.kosyncUsernameKeyForConnection(connectionId))
            vault.remove(CredentialVault.kosyncPasswordKeyForConnection(connectionId))
            mtlsManager.clearCert(connectionId)

            runCatching { libraryCacheRepository.clearForConnection(connectionId) }
            runCatching { aggregatorRepository.invalidateCaches() }
            runCatching { aggregatorRepository.clearHomeSnapshotCache() }

            connectionRegistry.remove(connectionId)

            if (prefs.activeConnectionId.first() == connectionId) {
                prefs.clearActiveConnectionId()
            }

            if (connectionRegistry.connections.first().isEmpty()) {
                prefs.clearAuth()
            }
        }
    }

    private suspend fun flagExpiredCloudflareCookies() {
        val nowSec = System.currentTimeMillis() / 1000L
        val expiryBufferSec = 60L
        val current = connectionRegistry.connections.first()
        current.forEach { conn ->
            if (conn.needsReauth) return@forEach
            val cookieHeader = conn.customHeaders["Cookie"] ?: conn.customHeaders["cookie"] ?: return@forEach
            val cfJwt = extractCfAuthorizationJwt(cookieHeader) ?: return@forEach
            val exp = decodeJwtExp(cfJwt)
            if (exp > 0L && nowSec >= (exp - expiryBufferSec)) {
                connectionRegistry.upsert(conn.copy(needsReauth = true))
            }
        }
    }

    private fun extractCfAuthorizationJwt(cookieHeader: String): String? {
        cookieHeader.split(';').forEach { part ->
            val trimmed = part.trim()
            val eq = trimmed.indexOf('=')
            if (eq > 0 && trimmed.substring(0, eq).equals("CF_Authorization", ignoreCase = true)) {
                return trimmed.substring(eq + 1).takeIf { it.isNotBlank() }
            }
        }
        return null
    }

    private fun decodeJwtExp(token: String): Long = try {
        val parts = token.split(".")
        if (parts.size != 3) {
            0L
        } else {
            var base64 = parts[1].replace('-', '+').replace('_', '/')
            base64 += "=".repeat((4 - base64.length % 4) % 4)
            val payload = String(java.util.Base64.getDecoder().decode(base64), Charsets.UTF_8)
            org.json.JSONObject(payload).optLong("exp", 0L)
        }
    } catch (_: Exception) {
        0L
    }

    private suspend fun refreshKomgaAdminFlags() {
        val current = connectionRegistry.connections.first()
            .filter { it.source == BookSource.KOMGA && it.enabled }
        current.forEach { conn -> refreshKomgaAdminFlagFor(conn) }
    }

    private suspend fun refreshKomgaAdminFlagFor(connection: ProviderConnection) {
        val resolved = withContext(
            com.enve.core.data.remote.ConnectionScope.asContextElement(connection.id)
        ) {
            komgaRepository.fetchCurrentUser()
        }
        resolved.onSuccess { user ->
            val nowAdmin = user.roles.any { it.equals("ADMIN", ignoreCase = true) }
            if (nowAdmin != connection.isAdmin) {
                connectionRegistry.upsert(connection.copy(isAdmin = nowAdmin))
            }
        }
    }

    private suspend fun refreshSiloAdminFlags() {
        val current = connectionRegistry.connections.first()
            .filter { it.source == BookSource.SILO && it.enabled }
        current.forEach { conn -> refreshSiloAdminFlagFor(conn) }
    }

    private suspend fun refreshSiloAdminFlagFor(connection: ProviderConnection) {
        val resolved = withContext(
            com.enve.core.data.remote.ConnectionScope.asContextElement(connection.id)
        ) {
            siloRepository.isCurrentUserAdmin()
        }
        resolved.onSuccess { nowAdmin ->
            if (nowAdmin != connection.isAdmin) {
                connectionRegistry.upsert(connection.copy(isAdmin = nowAdmin))
            }
        }
    }

    fun markConnectionNeedsReauth(connectionId: String) {
        viewModelScope.launch {
            val connection = connectionRegistry.connections.first()
                .find { it.id == connectionId } ?: return@launch
            connectionRegistry.upsert(connection.copy(needsReauth = true))
        }
    }

    fun clearReauthFlag(connectionId: String) {
        viewModelScope.launch {
            val connection = connectionRegistry.connections.first()
                .find { it.id == connectionId } ?: return@launch
            connectionRegistry.upsert(connection.copy(needsReauth = false))
        }
    }

    fun restoreCloudflareCookieForConnection(connectionId: String, cookie: String) {
        if (cookie.isBlank()) return
        viewModelScope.launch {
            val connection = connectionRegistry.connections.first()
                .find { it.id == connectionId } ?: return@launch
            val updatedHeaders = connection.customHeaders.toMutableMap().apply {
                put("Cookie", cookie)
            }
            connectionRegistry.upsert(
                connection.copy(customHeaders = updatedHeaders, needsReauth = false)
            )
        }
    }
}
