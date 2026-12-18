package com.enve.envelibrary

import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.local.PreferencesManager
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.remote.ConnectionScope
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class EnveLibraryEndpoints @Inject constructor(
    private val prefs: PreferencesManager,
    private val connectionRegistry: ConnectionRegistry,
) {
    fun currentConnection(): ProviderConnection? {
        val connections = connectionRegistry.getConnectionsSync()
        ConnectionScope.getConnectionId()?.let { scopedId ->
            return connections.firstOrNull { it.id == scopedId && it.source == BookSource.ENVE_LIBRARY }
        }
        prefs.getActiveConnectionIdSync()?.let { activeId ->
            connections.firstOrNull { it.id == activeId && it.source == BookSource.ENVE_LIBRARY }?.let { return it }
        }
        return connections.firstOrNull { it.source == BookSource.ENVE_LIBRARY }
    }

    fun apiBaseUrl(): String = "${serverUrl().trimEnd('/')}/api/v1"

    private fun serverUrl(): String {
        currentConnection()?.serverUrl?.let { return it }
        error("No Enve Library server configured")
    }
}
