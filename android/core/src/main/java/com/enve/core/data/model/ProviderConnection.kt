package com.enve.core.data.model

import kotlinx.serialization.Serializable
import okio.ByteString.Companion.encodeUtf8

@Serializable
data class ProviderConnection(
    val id: String,
    val source: BookSource,
    val name: String,
    val serverUrl: String,
    val username: String,
    val enabled: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
    val lastSyncedAt: Long? = null,
    val needsReauth: Boolean = false,
    val authMode: ConnectionAuthMode = ConnectionAuthMode.AUTO,
    val urlScheme: UrlScheme = UrlScheme.HTTPS,
    val customHeaders: Map<String, String> = emptyMap(),
    val serviceClientId: String = "",
    val serviceClientSecret: String = "",
    val mtlsEnabled: Boolean = false,
    val cloudRootPaths: List<String> = emptyList(),

    val isAdmin: Boolean = false,
    private val calibreProgressAccount: String? = null,
    val serverAddresses: ServerAddresses? = null,
    val selectedLibraryIds: Set<String>? = null,
    val awaitingLibrarySelection: Boolean = false,
) {
    val catalogEnabled: Boolean get() = enabled && !awaitingLibrarySelection

    fun includesLibrary(id: String?): Boolean =
        selectedLibraryIds?.let { id != null && id.removePrefix("${this.id}::") in it } ?: true

    private val calibreAccount: String
        get() = "$id\n${serverUrl.trimEnd('/')}\n$username".encodeUtf8().sha256().hex()

    val calibreProgressEnabled: Boolean
        get() = source == BookSource.OPDS && username.isNotBlank() && calibreProgressAccount == calibreAccount

    fun withCalibreProgress(enabled: Boolean): ProviderConnection =
        copy(calibreProgressAccount = if (enabled && source == BookSource.OPDS && username.isNotBlank()) calibreAccount else null)
}
