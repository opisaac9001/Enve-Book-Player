package com.enve.app.hearth

import com.enve.app.auth.MtlsManager
import com.enve.app.data.repository.AggregatorRepository
import com.enve.app.data.repository.CatalogImportStore
import com.enve.app.data.repository.LibraryCacheRepository
import com.enve.app.data.sync.PendingProgressReplay
import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.local.PendingProgressPush
import com.enve.core.data.local.PendingProgressPushDao
import com.enve.core.data.local.ProfileServerSyncStore
import com.enve.core.auth.CredentialVault
import com.enve.core.data.local.PreferencesManager
import com.enve.core.data.model.Library
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.provider.CatalogImportIssue
import com.enve.core.data.provider.CatalogImportReport
import com.enve.core.data.provider.ProviderAdapter
import com.enve.core.data.provider.RemoteCatalogBrowsingProvider
import com.enve.core.data.sync.SyncCapabilityFlag
import com.enve.core.data.provider.catalogImportConnectionKey
import com.enve.core.data.remote.ConnectionScope
import com.enve.core.data.util.runSuspendCatching
import com.enve.engine.sources.SourcesFacade
import com.enve.engine.sources.SourceProgressEvidence
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SourcesFacadeImpl @Inject constructor(
    private val registry: ConnectionRegistry,
    private val vault: CredentialVault,
    private val cache: LibraryCacheRepository,
    private val aggregator: AggregatorRepository,
    private val prefs: PreferencesManager,
    private val mtlsManager: MtlsManager,
    private val providers: Set<@JvmSuppressWildcards ProviderAdapter>,
    catalogImports: CatalogImportStore,
    private val pendingProgress: PendingProgressPushDao,
    private val progressReplay: PendingProgressReplay,
    private val serverSync: ProfileServerSyncStore,
) : SourcesFacade {
    override val connections: Flow<List<ProviderConnection>> = registry.connections

    override val catalogIssues: Flow<Map<String, List<CatalogImportReport>>> =
        combine(catalogImports.issues, registry.connections) { issues, connections ->
            catalogIssuesByConnection(issues, connections.filter { it.enabled }.map { it.id })
        }

    override val progressEvidence: Flow<Map<String, SourceProgressEvidence>> =
        combine(pendingProgress.observeAll(), registry.connections, serverSync.enabled) { pending, connections, enabled ->
            val byConnection = pending.groupBy(PendingProgressPush::connectionKey)
            connections.filter(ProviderConnection::enabled).associate { connection ->
                val entries = byConnection[connection.id].orEmpty().filter { it.source == connection.source.name }
                val failed = entries.count { it.lastError != null }
                val supported = providers.firstOrNull { it.source == connection.source }
                    ?.syncCapability?.supports(SyncCapabilityFlag.PUSH_PROGRESS)
                connection.id to SourceProgressEvidence(entries.size - failed, failed, enabled, supported)
            }
        }

    override suspend fun librariesForSelection(id: String): Result<List<Library>> =
        aggregator.getLibraries(setOf(id), forSelection = true)

    override suspend fun finishLibrarySelection(id: String, libraryIds: Set<String>?) {
        val source = registry.connections.first().firstOrNull { it.id == id } ?: return
        val selected = libraryIds?.mapTo(mutableSetOf()) { it.removePrefix("$id::") }
        if (!source.awaitingLibrarySelection && selected == source.selectedLibraryIds) return
        registry.upsert(source.copy(selectedLibraryIds = selected, awaitingLibrarySelection = false))
        if (source.awaitingLibrarySelection) {
            cache.ingestConnectionsInBackground(listOf(id))
        } else if (source.enabled) {
            cache.invalidateAndRefresh(listOf(id))
        }
    }

    override suspend fun retryProgress(id: String) {
        val source = registry.connections.first().firstOrNull { it.id == id && it.enabled }?.source ?: return
        for (entry in pendingProgress.getAll().filter { it.connectionKey == id && it.source == source.name }) {
            progressReplay.replay(entry)
        }
    }

    override suspend fun bookCountsByConnection(connections: List<ProviderConnection>): Map<String, Int> = buildMap {
        for (connection in connections.filter { it.enabled }) {
            val provider = providers.firstOrNull { it.source == connection.source } as? RemoteCatalogBrowsingProvider ?: continue
            val count = runSuspendCatching {
                withContext(ConnectionScope.asContextElement(connection.id)) { provider.fetchRemoteCatalogBookCount() }
            }.getOrNull()
            if (count != null) put(connection.id, count)
        }
    }

    override suspend fun update(connection: ProviderConnection) {
        val normalized = connection.copy(serverUrl = connection.serverUrl.trim().trimEnd('/'))
        val previous = registry.connections.first().firstOrNull { it.id == normalized.id }
        registry.upsert(normalized)
        if (previous != null && previous.serverUrl.trim().trimEnd('/') != normalized.serverUrl && normalized.enabled) {
            val addresses = normalized.serverAddresses
            if (addresses != null && previous.serverUrl in addresses && normalized.serverUrl in addresses &&
                previous.username == normalized.username
            ) {
                aggregator.invalidateCaches()
                aggregator.clearHomeSnapshotCache()
            } else {
                cache.invalidateAndRefresh(listOf(normalized.id))
            }
        }
    }

    override suspend fun setEnabled(id: String, enabled: Boolean) {
        registry.setEnabled(id, enabled)
        aggregator.clearHomeSnapshotCache()
        if (enabled) cache.ingestConnectionsInBackground(listOf(id))
    }

    override suspend fun remove(id: String) {
        registry.connections.first().firstOrNull { it.id == id }?.let { connection ->
            val adapter = providers.firstOrNull { it.source == connection.source }
            runSuspendCatching { adapter?.revokeSession(connection) }
        }
        vault.remove(CredentialVault.accessTokenKey(id))
        vault.remove(CredentialVault.refreshTokenKey(id))
        vault.remove(CredentialVault.passwordKey(id))
        vault.remove(CredentialVault.usernameKey(id))
        vault.remove(CredentialVault.serviceClientIdKey(id))
        vault.remove(CredentialVault.serviceClientSecretKey(id))
        vault.remove(CredentialVault.kosyncUsernameKeyForConnection(id))
        vault.remove(CredentialVault.kosyncPasswordKeyForConnection(id))
        mtlsManager.clearCert(id)
        cache.clearForConnection(id)
        aggregator.invalidateCaches()
        aggregator.clearHomeSnapshotCache()
        registry.remove(id)
        if (prefs.activeConnectionId.first() == id) prefs.clearActiveConnectionId()
        if (registry.connections.first().isEmpty()) prefs.clearAuth()
    }
}

internal fun catalogIssuesByConnection(
    issues: List<CatalogImportIssue>,
    connectionIds: List<String>,
): Map<String, List<CatalogImportReport>> = connectionIds.mapNotNull { id ->
    val key = catalogImportConnectionKey(id)
    issues.filter { it.connectionKey == key }.map { it.report }.takeIf { it.isNotEmpty() }?.let { id to it }
}.toMap()
