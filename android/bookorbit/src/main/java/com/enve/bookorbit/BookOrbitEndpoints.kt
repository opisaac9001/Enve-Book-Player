package com.enve.bookorbit

import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.local.PreferencesManager
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.remote.ConnectionScope
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class BookOrbitEndpoints @Inject constructor(
    private val prefs: PreferencesManager,
    private val connectionRegistry: ConnectionRegistry,
) {
    fun currentConnection(): ProviderConnection? {
        val connections = connectionRegistry.getConnectionsSync()
        ConnectionScope.getConnectionId()?.let { scopedId ->
            return connections.firstOrNull { it.id == scopedId && it.source.usesLibraryApi }
        }
        prefs.getActiveConnectionIdSync()?.let { activeId ->
            connections.firstOrNull { it.id == activeId && it.source.usesLibraryApi }?.let { return it }
        }
        return connections.firstOrNull { it.source.usesLibraryApi }
    }

    fun apiBaseUrl(): String = "${serverUrl().trimEnd('/')}/api/v1"

    fun coverUrl(bookId: Int): String = "${apiBaseUrl()}/books/$bookId/cover"

    private fun serverUrl(): String {
        currentConnection()?.serverUrl?.let { return it }
        error("No library server URL configured")
    }
}
