package com.enve.app.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.enve.app.data.repository.GrimmoryRepository
import com.enve.app.data.sync.BookloreKoreaderSink
import com.enve.app.data.sync.PendingProgressReplay
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.local.PendingProgressPush
import com.enve.core.data.local.PendingProgressPushDao
import com.enve.core.data.local.PreferencesManager
import com.enve.core.data.local.ProfileServerSyncStore
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.util.runSuspendCatching
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ProviderSyncStatus(
    val connectionId: String,
    val name: String,
    val source: BookSource,
    val serverUrl: String,
    val lastSyncedAt: Long?,
    val isSyncing: Boolean = false,
    val error: String? = null,
)

data class PendingSyncStatus(
    val checkpoint: PendingProgressPush,
    val title: String,
    val destination: String,
)

data class SyncCenterState(
    val providers: List<ProviderSyncStatus> = emptyList(),
    val isSyncingAll: Boolean = false,
    val lastSyncTime: Long = 0L,
    val lastSyncResult: String? = null,
    val pendingCount: Int = 0,
    val pendingUpdates: List<PendingSyncStatus> = emptyList(),
    val serverSyncEnabled: Boolean = true,
    val isRecovering: Boolean = false,
    val autoSyncOnLaunch: Boolean = true,
    val syncOnCellular: Boolean = false,
    val error: String? = null,

    val koreaderSourceId: String? = null,
    val koreaderUsername: String = "",
    val koreaderPassword: String = "",
    val koreaderEnabled: Boolean = false,
    val koreaderTestResult: String? = null,
    val koreaderTesting: Boolean = false,
)

@HiltViewModel
class SyncCenterViewModel @Inject constructor(
    private val prefs: PreferencesManager,
    private val registry: ConnectionRegistry,
    private val recentlyPlayedSyncService: com.enve.app.data.sync.RecentlyPlayedSyncService,
    private val repository: GrimmoryRepository,
    private val koreaderSink: BookloreKoreaderSink,
    private val pendingProgress: PendingProgressPushDao,
    private val bookCache: BookCacheDao,
    private val pendingReplay: PendingProgressReplay,
    private val serverSync: ProfileServerSyncStore,
) : ViewModel() {

    private var verification: Job? = null
    private val _state = MutableStateFlow(SyncCenterState())
    val state: StateFlow<SyncCenterState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            registry.connections.collect { connections ->
                val statuses = buildProviderStatuses(connections)
                val current = _state.value
                val previous = current.providers.find { it.connectionId == current.koreaderSourceId }
                val sources = connections.filter { it.enabled && it.source == BookSource.GRIMMORY }
                val selected = sources.find { it.id == previous?.connectionId } ?: sources.firstOrNull()
                _state.update { it.copy(providers = statuses) }
                if (selected?.id != previous?.connectionId || selected?.serverUrl != previous?.serverUrl) {
                    loadKoreaderCredentials(selected?.id)
                }
            }
        }
        viewModelScope.launch {
            prefs.lastSyncTime.collect { lastSync ->
                _state.update { it.copy(lastSyncTime = lastSync) }
            }
        }
        viewModelScope.launch {
            prefs.autoSyncOnLaunch.collect { auto ->
                _state.update { it.copy(autoSyncOnLaunch = auto) }
            }
        }
        viewModelScope.launch {
            prefs.syncOnCellular.collect { cellular ->
                _state.update { it.copy(syncOnCellular = cellular) }
            }
        }

        viewModelScope.launch {
            combine(pendingProgress.observeAll(), registry.connections, serverSync.enabled) { entries, connections, enabled ->
                val rows = entries.map { entry ->
                    val book = bookCache.getByCacheKey("${entry.connectionKey.ifEmpty { entry.source }}:${entry.bookId}")
                    PendingSyncStatus(entry, book?.title ?: "Saved reading position",
                        connections.find { it.id == entry.connectionKey }?.name
                            ?: BookSource.entries.find { it.name == entry.source }?.displayName ?: "Unavailable server")
                }
                rows to enabled
            }.collect { (rows, enabled) ->
                _state.update { it.copy(pendingCount = rows.size, pendingUpdates = rows, serverSyncEnabled = enabled) }
            }
        }
    }

    private fun buildProviderStatuses(connections: List<ProviderConnection>): List<ProviderSyncStatus> {
        val statuses = connections.filter { it.enabled }.map { conn ->
            ProviderSyncStatus(
                connectionId = conn.id,
                name = if (conn.source == BookSource.GRIMMORY && conn.username.isNotBlank() &&
                    connections.any { it.id != conn.id && it.enabled && it.source == conn.source && it.name == conn.name }
                ) "${conn.name} (${conn.username})" else conn.name,
                source = conn.source,
                serverUrl = conn.serverUrl,
                lastSyncedAt = conn.lastSyncedAt,
            )
        }.toMutableList()

        if (statuses.isEmpty()) {
            val serverUrl = prefs.getServerUrlSync()
            val username = prefs.getUsernameSync()
            if (!serverUrl.isNullOrBlank()) {
                statuses.add(
                    ProviderSyncStatus(
                        connectionId = "grimmory-legacy",
                        name = "Grimmory${if (!username.isNullOrBlank()) " ($username)" else ""}",
                        source = BookSource.GRIMMORY,
                        serverUrl = serverUrl,
                        lastSyncedAt = null,
                    )
                )
            }
        }
        return statuses
    }

    fun syncNow() {
        viewModelScope.launch {
            _state.update { it.copy(isSyncingAll = true, error = null, lastSyncResult = null) }
            runSuspendCatching {
                repository.invalidateListCaches()
                val result = recentlyPlayedSyncService.sync(com.enve.app.data.sync.ServerStatusSyncTrigger.MANUAL_SYNC)
                val summary = "Synced ${result.mergedItemCount} item(s) (${result.pulledItemCount} pulled, ${result.pushedItemCount} pushed)"
                val error = when {
                    result.attemptedStrategyCount == 0 -> "Server sync is disabled."
                    result.hasFailures -> "Could not sync: ${result.failedStrategies.joinToString()}"
                    else -> null
                }
                if (error == null) prefs.setLastSyncTime(System.currentTimeMillis())
                _state.update { it.copy(lastSyncResult = summary, error = error) }
            }.onFailure {
                _state.update { it.copy(error = "Sync failed. Check your server connections and try again.") }
            }
            _state.update { it.copy(isSyncingAll = false) }
        }
    }

    fun retryPending(entry: PendingProgressPush) {
        if (_state.value.isRecovering || !serverSync.isEnabled) return
        _state.update { it.copy(isRecovering = true, error = null) }
        viewModelScope.launch {
            try {
                runSuspendCatching { pendingReplay.replay(only = entry) }
                    .onFailure { _state.update { it.copy(error = "Couldn't retry the update. Your position is still saved.") } }
            } finally {
                _state.update { it.copy(isRecovering = false) }
            }
        }
    }

    fun discardPending(entry: PendingProgressPush) {
        viewModelScope.launch {
            runSuspendCatching {
                val removed = pendingProgress.deleteIfUnchanged(entry.bookId, entry.source, entry.connectionKey,
                    entry.createdAt, entry.percentage, entry.mediaType, entry.isFinished)
                if (removed == 0) _state.update { it.copy(error = "This update changed. Review the latest position before discarding it.") }
            }.onFailure { _state.update { it.copy(error = "Couldn't discard the queued update.") } }
        }
    }

    fun setAutoSyncOnLaunch(enabled: Boolean) {
        viewModelScope.launch { prefs.setAutoSyncOnLaunch(enabled) }
    }

    fun setSyncOnCellular(enabled: Boolean) {
        viewModelScope.launch { prefs.setSyncOnCellular(enabled) }
    }

    fun selectKoreaderSource(id: String) {
        if (_state.value.koreaderSourceId != id) loadKoreaderCredentials(id)
    }

    private fun loadKoreaderCredentials(id: String?) {
        verification?.cancel()
        val username = id?.let(koreaderSink::savedUsername)
        _state.update {
            it.copy(
                koreaderSourceId = id,
                koreaderUsername = username.orEmpty(),
                koreaderPassword = "",
                koreaderEnabled = username != null,
                koreaderTesting = false,
                koreaderTestResult = null,
            )
        }
    }

    fun setKoreaderUsername(value: String) {
        _state.update { it.copy(koreaderUsername = value, koreaderTestResult = null) }
    }

    fun setKoreaderPassword(value: String) {
        _state.update { it.copy(koreaderPassword = value, koreaderTestResult = null) }
    }

    fun saveKoreaderCredentials() {
        val current = _state.value
        if (current.koreaderTesting) return
        val source = current.providers.find { it.connectionId == current.koreaderSourceId } ?: return
        val username = current.koreaderUsername.trim()
        val needsPassword = current.koreaderPassword.isEmpty() && username != koreaderSink.savedUsername(source.connectionId)
        if (username.isBlank() || needsPassword) {
            _state.update { it.copy(koreaderTestResult = "Enter your KOReader username and password.") }
            return
        }
        verification = viewModelScope.launch {
            _state.update { it.copy(koreaderTesting = true, koreaderTestResult = null) }
            val saved = runSuspendCatching {
                koreaderSink.verifyAndSave(source.connectionId, source.serverUrl, username, current.koreaderPassword)
            }.getOrDefault(false)
            _state.update {
                it.copy(
                    koreaderTesting = false,
                    koreaderUsername = username,
                    koreaderPassword = if (saved) "" else current.koreaderPassword,
                    koreaderEnabled = saved || current.koreaderEnabled,
                    koreaderTestResult = if (saved) "Verified and saved" else "Couldn’t verify with Grimmory. Nothing was changed.",
                )
            }
        }
    }

    fun clearKoreaderCredentials() {
        val current = _state.value
        val source = current.providers.find { it.connectionId == current.koreaderSourceId } ?: return
        verification?.cancel()
        koreaderSink.clearCredentials(source.connectionId, source.serverUrl)
        loadKoreaderCredentials(source.connectionId)
    }
}
