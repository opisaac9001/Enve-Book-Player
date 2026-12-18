package com.enve.core.data.sync

import com.enve.core.data.model.ProviderConnection

data class ProviderSyncResult(
    val pulled: Int,
    val pushed: Int,
    val failedBackends: List<String> = emptyList(),
) {
    companion object {
        val ZERO = ProviderSyncResult(pulled = 0, pushed = 0)
    }
}

interface ProviderSyncStrategy {

    val id: String

    val displayName: String

    suspend fun sync(force: Boolean, launchOptimized: Boolean): ProviderSyncResult

    suspend fun afterCatalogImport(connections: List<ProviderConnection>) = Unit
}
