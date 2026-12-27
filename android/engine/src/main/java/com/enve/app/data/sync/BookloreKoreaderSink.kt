package com.enve.app.data.sync

import com.enve.core.auth.CredentialVault
import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.remote.ConnectionScope
import com.enve.core.data.sync.KOReaderHubConfig
import com.enve.core.data.sync.SyncSnapshot
import com.enve.core.reader.EpubBridgeCheckpointCodec
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Singleton
class BookloreKoreaderSink @Inject constructor(
    private val kosyncClient: KosyncClient,
    private val vault: CredentialVault,
    private val deviceIdentity: DeviceIdentity,
    private val connectionRegistry: ConnectionRegistry,
    private val serverSync: com.enve.core.data.local.ProfileServerSyncStore,
) {
    private data class SentPosition(val connectionId: String, val request: KosyncProgressRequest, val sentAt: Long)

    private val pushLock = Mutex()
    @Volatile private var lastSent: SentPosition? = null

    internal class Credentials(val username: String, val password: String)

    internal class Destination(
        val connectionId: String,
        val serverUrl: String,
        val credentials: Credentials,
        val file: File,
        val hash: String,
    ) {
        fun matches(config: KOReaderHubConfig): Boolean =
            config.baseUrl == "$serverUrl/api/koreader" && config.username == credentials.username &&
                config.passwordHash == md5Hash(credentials.password)
    }

    private fun connection(id: String?): ProviderConnection? {
        val sources = connectionRegistry.getConnectionsSync().filter { it.source == BookSource.GRIMMORY }
        val source = if (id.isNullOrBlank()) sources.singleOrNull() else sources.find { it.id == id }
        return source?.takeIf { it.enabled && it.serverUrl.isNotBlank() }
    }

    private fun credentials(source: ProviderConnection): Credentials? {
        val user = vault.get(CredentialVault.kosyncUsernameKeyForConnection(source.id))
        val password = vault.get(CredentialVault.kosyncPasswordKeyForConnection(source.id))
        if (user != null || password != null) {
            if (user.isNullOrBlank() || password.isNullOrEmpty()) return null
            return Credentials(user, password)
        }
        val url = source.serverUrl.trimEnd('/')
        if (connectionRegistry.getConnectionsSync().any { it.id != source.id && it.serverUrl.trimEnd('/') == url }) return null
        val legacyUser = vault.get(CredentialVault.kosyncUsernameKey(url))?.takeIf { it.isNotBlank() } ?: return null
        val legacyPassword = vault.get(CredentialVault.kosyncPasswordKey(url))?.takeIf { it.isNotEmpty() } ?: return null
        return Credentials(legacyUser, legacyPassword)
    }

    fun savedUsername(connectionId: String): String? = connection(connectionId)?.let(::credentials)?.username

    suspend fun verifyAndSave(connectionId: String, serverUrl: String, username: String, password: String): Boolean {
        val source = connection(connectionId)?.takeIf { it.serverUrl == serverUrl } ?: return false
        val secret = password.ifEmpty { credentials(source)?.takeIf { it.username == username }?.password ?: return false }
        if (username.isBlank() || kosyncClient.authenticate(serverUrl, username, secret).isFailure) return false
        if (connection(connectionId)?.serverUrl != serverUrl) return false
        vault.put(CredentialVault.kosyncUsernameKeyForConnection(connectionId), username)
        vault.put(CredentialVault.kosyncPasswordKeyForConnection(connectionId), secret)
        lastSent = null
        return true
    }

    fun clearCredentials(connectionId: String, serverUrl: String) {
        lastSent = null
        vault.remove(CredentialVault.kosyncUsernameKeyForConnection(connectionId))
        vault.remove(CredentialVault.kosyncPasswordKeyForConnection(connectionId))
        val sharedHost = connectionRegistry.getConnectionsSync()
            .any { it.id != connectionId && it.serverUrl.trimEnd('/') == serverUrl.trimEnd('/') }
        if (!sharedHost) {
            vault.remove(CredentialVault.kosyncUsernameKey(serverUrl))
            vault.remove(CredentialVault.kosyncPasswordKey(serverUrl))
        }
    }

    internal suspend fun destination(book: Book, file: File?): Destination? {
        if (!serverSync.isEnabled || book.source != BookSource.GRIMMORY || book.mediaType != AppMediaType.EBOOK || file == null) return null
        val source = connection(book.connectionId?.takeIf { it.isNotBlank() } ?: ConnectionScope.getConnectionId()) ?: return null
        val credentials = credentials(source) ?: return null
        val hash = withContext(Dispatchers.IO) { runCatching { PartialMd5.compute(file) }.getOrNull() } ?: return null
        return Destination(source.id, source.serverUrl.trimEnd('/'), credentials, file, hash)
    }

    internal suspend fun push(target: Destination, locatorJson: String?, percentage: Float): Result<Unit> {
        val syncStartedAt = System.currentTimeMillis()
        val positionData = locatorJson
            ?.let { withContext(Dispatchers.IO) { KOReaderHubXPointerConverter.xpointer(it, target.file) } }
            ?: return Result.failure(IllegalArgumentException("Missing KOReader position"))
        val request = KosyncProgressRequest(
            document = target.hash,
            positionData = positionData,
            percentage = percentage,
            device = deviceIdentity.deviceName,
            deviceId = deviceIdentity.deviceId,
        )
        return pushLock.withLock {
            if (!serverSync.accepts(syncStartedAt)) return@withLock Result.success(Unit)
            val previous = lastSent
            if (previous?.connectionId == target.connectionId && previous.request == request &&
                android.os.SystemClock.elapsedRealtime() - previous.sentAt < 3_000L
            ) return@withLock Result.success(Unit)
            kosyncClient.pushProgress(
                baseUrl = target.serverUrl,
                username = target.credentials.username,
                password = target.credentials.password,
                request = request,
            ).onSuccess {
                lastSent = SentPosition(target.connectionId, request, android.os.SystemClock.elapsedRealtime())
            }
        }
    }

    internal suspend fun pull(target: Destination): SyncSnapshot? {
        val syncStartedAt = System.currentTimeMillis()
        if (!serverSync.isEnabled) return null
        val response = kosyncClient.pullProgress(
            target.serverUrl, target.credentials.username, target.credentials.password, target.hash,
        ).getOrNull() ?: return null
        if (!response.document.isNullOrBlank() && response.document != target.hash) return null
        val pct = response.percentage?.coerceIn(0f, 1f) ?: return null
        if (pct <= 0f) return null

        val locatorJson = response.positionData?.let { pos ->
            withContext(Dispatchers.IO) { KOReaderHubXPointerConverter.locatorJson(pos, pct.toDouble(), target.file) }
                ?: pos.takeIf { it.startsWith("epubcfi(") }
        }

        if (!serverSync.accepts(syncStartedAt)) return null
        return SyncSnapshot(
            percentage = pct,
            locatorJson = locatorJson,
            epubCfi = EpubBridgeCheckpointCodec.cfi(locatorJson),
            href = EpubBridgeCheckpointCodec.href(locatorJson),
            source = response.device ?: "KOReader",
            updatedAt = response.timestamp?.takeIf { it > 0L }?.let { it * 1000L },
        )
    }
}
