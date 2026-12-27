package com.enve.app.data.sync

import android.content.Context
import android.util.Log
import com.enve.app.data.offline.ComicOfflineStorage
import com.enve.app.data.offline.offlineDownloadKey
import com.enve.app.document.EbookSourceFormat
import com.enve.app.document.ReaderCachedSource
import com.enve.core.auth.CredentialVault
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.DEFAULT_ADULT_PROFILE_ID
import com.enve.core.data.local.PreferencesManager
import com.enve.core.data.local.ProfileStorageLocations
import com.enve.core.data.local.toBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.sync.KOReaderBookLink
import com.enve.core.data.sync.KOReaderFileIdentity
import com.enve.core.data.sync.KOReaderHubConfig
import com.enve.core.data.sync.KOReaderProgress
import com.enve.core.data.sync.SyncSnapshot
import com.enve.core.data.util.runSuspendCatching
import com.enve.core.reader.EpubBridgeCheckpointCodec
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private const val TAG = "KOReaderHubService"

@Singleton
class KOReaderHubService @Inject constructor(
    private val client: KOReaderHubClient,
    private val grimmory: BookloreKoreaderSink,
    private val offlineStorage: ComicOfflineStorage,
    private val prefs: PreferencesManager,
    private val vault: CredentialVault,
    private val deviceIdentity: DeviceIdentity,
    private val bookCacheDao: BookCacheDao,
    @ApplicationContext private val context: Context,
    private val locations: ProfileStorageLocations = ProfileStorageLocations.forProfile(context, DEFAULT_ADULT_PROFILE_ID),
    private val serverSync: com.enve.core.data.local.ProfileServerSyncStore = com.enve.core.data.local.ProfileServerSyncStore(context, locations),
) {
    private val linksLock = Any()
    private var linksGeneration = 0L
    private val json = Json { ignoreUnknownKeys = true }

    val config: KOReaderHubConfig
        get() = KOReaderHubConfig(
            serverUrl = prefs.getKosyncHubServerUrlSync(),
            username = prefs.getKosyncHubUsernameSync(),
            passwordHash = vault.get(CredentialVault.KOSYNC_HUB_PASSWORD_HASH).orEmpty(),
            autoSyncEnabled = prefs.getKosyncHubAutoSyncSync(),
        )

    suspend fun updateConfig(
        serverUrl: String,
        username: String,
        plaintextPassword: String?,
        autoSync: Boolean,
    ) {
        prefs.setKosyncHubConfig(serverUrl.trim(), username.trim(), autoSync)
        if (!plaintextPassword.isNullOrEmpty()) {
            vault.put(CredentialVault.KOSYNC_HUB_PASSWORD_HASH, md5Hash(plaintextPassword))
        }
    }

    internal suspend fun restoreBackupConfig(serverUrl: String, username: String, passwordHash: String, autoSync: Boolean) {
        if (passwordHash.isNotEmpty()) vault.put(CredentialVault.KOSYNC_HUB_PASSWORD_HASH, passwordHash)
        prefs.setKosyncHubConfig(serverUrl, username, autoSync)
    }

    suspend fun clearConfig() {
        prefs.clearKosyncHubConfig()
        vault.remove(CredentialVault.KOSYNC_HUB_PASSWORD_HASH)
        synchronized(linksLock) {
            linksGeneration++
            vault.remove(CredentialVault.KOSYNC_HUB_LINKS_JSON)
        }
    }

    suspend fun authorize(): Result<Unit> {
        val c = config
        val base = c.baseUrl ?: return Result.failure(IllegalStateException("Not configured"))
        return client.authorize(base, c.username, c.passwordHash)
    }

    suspend fun register(serverUrl: String, username: String, plaintextPassword: String): Result<Unit> {
        val base = KOReaderHubConfig(serverUrl = serverUrl).baseUrl
            ?: return Result.failure(IllegalStateException("Invalid server URL"))
        return client.register(base, username, md5Hash(plaintextPassword))
    }

    suspend fun testAuth(serverUrl: String, username: String, plaintextPassword: String): Result<Unit> {
        val base = KOReaderHubConfig(serverUrl = serverUrl).baseUrl
            ?: return Result.failure(IllegalStateException("Invalid server URL"))
        return client.authorize(base, username, md5Hash(plaintextPassword))
    }

    private fun loadLinks(): MutableMap<String, KOReaderBookLink> = synchronized(linksLock) {
        val raw = vault.get(CredentialVault.KOSYNC_HUB_LINKS_JSON) ?: return@synchronized mutableMapOf()
        runCatching {
            json.decodeFromString(ListSerializer(KOReaderBookLink.serializer()), raw)
                .associateBy { it.bookStableId }
                .toMutableMap()
        }.getOrDefault(mutableMapOf())
    }

    private fun saveLinks(links: Map<String, KOReaderBookLink>) {
        val encoded = json.encodeToString(
            ListSerializer(KOReaderBookLink.serializer()), links.values.toList(),
        )
        vault.put(CredentialVault.KOSYNC_HUB_LINKS_JSON, encoded)
    }

    val links: List<KOReaderBookLink> get() = loadLinks().values.toList()

    fun link(for_: String): KOReaderBookLink? = loadLinks()[for_]

    fun link(
        book: Book,
        documentHash: String,
        isAutomatic: Boolean,
        fileIdentity: KOReaderFileIdentity? = null,
    ) {
        synchronized(linksLock) {
            val trimmed = documentHash.trim().lowercase()
            if (trimmed.length != 32 || !trimmed.all { it.isDigit() || it in 'a'..'f' }) return
            val links = loadLinks()
            links[book.uniqueKey] = repairedLink(
                previous = links[book.uniqueKey],
                bookStableId = book.uniqueKey,
                documentHash = trimmed,
                isAutomatic = isAutomatic,
                fileIdentity = fileIdentity,
            )
            saveLinks(links)
        }
    }

    fun linkFilename(book: Book, filename: String?) {
        synchronized(linksLock) {
            val trimmed = filename?.trim()?.takeIf { it.isNotEmpty() }
            val links = loadLinks()
            val existing = links[book.uniqueKey]
            when {
                existing != null -> {
                    if (existing.filename == trimmed) return
                    if (trimmed == null && existing.documentHash.isBlank()) links.remove(book.uniqueKey)
                    else links[book.uniqueKey] = existing.copy(filename = trimmed)
                }
                trimmed != null -> links[book.uniqueKey] = KOReaderBookLink(
                    bookStableId = book.uniqueKey,
                    isAutomatic = true,
                    filename = trimmed,
                )
                else -> return
            }
            saveLinks(links)
        }
    }

    fun unlink(bookStableId: String) {
        synchronized(linksLock) {
            val links = loadLinks()
            if (links.remove(bookStableId) != null) saveLinks(links)
        }
    }

    private fun updateLinkSyncStatus(bookStableId: String, percentage: Double) {
        synchronized(linksLock) {
            val links = loadLinks()
            val link = links[bookStableId] ?: return
            links[bookStableId] = link.copy(
                lastSyncedAt = System.currentTimeMillis(),
                lastSyncedPercentage = percentage,
            )
            saveLinks(links)
        }
    }

    private suspend fun ensureDocumentHash(book: Book, file: File?): String? {
        val (existing, generation) = synchronized(linksLock) { loadLinks()[book.uniqueKey] to linksGeneration }
        val pinned = existing?.documentHash?.takeIf { it.isNotBlank() }
        if (existing != null && !existing.isAutomatic) return pinned
        if (book.mediaType != AppMediaType.EBOOK) return pinned
        if (file == null) return pinned
        val identity = KOReaderFileIdentity.read(file) ?: return pinned
        if (pinned != null && existing.fileIdentity == identity) return pinned
        val hash = computePartialMd5(file) ?: return pinned
        if (KOReaderFileIdentity.read(file) != identity) return pinned

        return synchronized(linksLock) {
            val current = loadLinks()[book.uniqueKey]
            if (linksGeneration != generation || current != existing) {
                return@synchronized current?.documentHash?.takeIf { it.isNotBlank() }
            }
            link(book, hash, isAutomatic = true, fileIdentity = identity)
            hash
        }
    }

    fun suggestedFilename(book: Book): String? =
        loadLinks()[book.uniqueKey]?.filename ?: KOReaderDocumentId.filenameSuggestion(book)

    private suspend fun documentIdsFor(book: Book, file: File?): DocumentIds = DocumentIds(
        binaryHash = ensureDocumentHash(book, file),
        filenameHash = loadLinks()[book.uniqueKey]?.filename?.let(KOReaderDocumentId::fromFilename),
    )

    fun resolveEbookFile(book: Book): File? {
        val directory = ReaderCachedSource.directory(locations.cacheDirectory, book.source, book.connectionId)
        val fileId = EpubBridgeCheckpointCodec.decode(book.epubLocator)?.providerFileId
        val cached = ReaderCachedSource.find(directory, book.id, EbookSourceFormat.EPUB, fileId)
            ?: ReaderCachedSource.find(directory, book.id, EbookSourceFormat.KEPUB, fileId)
        if (cached != null) return cached
        return offlineStorage.getDownloadedFile(book.offlineDownloadKey)?.takeIf { it.isFile && it.length() > 0L }
    }

    suspend fun computePartialMd5(file: File): String? =
        withContext(Dispatchers.IO) { runCatching { PartialMd5.compute(file) }.getOrNull() }

    suspend fun pushIfConfigured(book: Book, percentage: Float, locatorJson: String?) {
        val syncStartedAt = System.currentTimeMillis()
        if (!serverSync.isEnabled) return
        if (book.mediaType != AppMediaType.EBOOK) return
        val c = config
        val useHub = c.isConfigured && c.autoSyncEnabled
        if (!useHub && book.source != BookSource.GRIMMORY) return
        val file = withContext(Dispatchers.IO) {
            resolveEbookFile(if (locatorJson == null) book else book.copy(epubLocator = locatorJson))
        }
        val sent = runSuspendCatching {
            val target = grimmory.destination(book, file) ?: return@runSuspendCatching null
            if (!serverSync.accepts(syncStartedAt)) return@runSuspendCatching null
            grimmory.push(target, locatorJson, percentage).getOrThrow()
            target
        }.getOrNull()
        if (!useHub || !serverSync.accepts(syncStartedAt)) return
        val base = c.baseUrl ?: return
        val document = documentIdsFor(book, file).pushTarget ?: return
        if (sent != null && sent.hash == document && sent.matches(c)) {
            updateLinkSyncStatus(book.uniqueKey, percentage.toDouble())
            return
        }

        val xpointer = if (locatorJson != null && file != null) {
            KOReaderHubXPointerConverter.xpointer(locatorJson, file)
        } else null
        val progressStr = xpointer ?: String.format(java.util.Locale.US, "%.6f", percentage)

        try {
            if (!serverSync.accepts(syncStartedAt)) return
            client.pushProgress(
                baseUrl = base,
                username = c.username,
                passwordHash = c.passwordHash,
                document = document,
                progress = progressStr,
                percentage = percentage.toDouble(),
                device = deviceIdentity.deviceName,
                deviceId = deviceIdentity.deviceId,
            ).onSuccess {
                updateLinkSyncStatus(book.uniqueKey, percentage.toDouble())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Progress push failed: ${e.javaClass.simpleName}")
        }
    }

    suspend fun snapshotsFor(book: Book): List<SyncSnapshot> {
        val syncStartedAt = System.currentTimeMillis()
        if (!serverSync.isEnabled || book.mediaType != AppMediaType.EBOOK) return emptyList()
        val c = config
        if (!c.isConfigured && book.source != BookSource.GRIMMORY) return emptyList()
        val file = withContext(Dispatchers.IO) { resolveEbookFile(book) }
        val target = runSuspendCatching { grimmory.destination(book, file) }.getOrNull()
        val source = target?.let { runSuspendCatching { grimmory.pull(it) }.getOrNull() }
        val alreadyRead = target?.takeIf { source != null && it.matches(c) }?.hash
        val hub = if (c.isConfigured) runSuspendCatching { snapshotFor(book, c, file, alreadyRead) }.getOrNull() else null
        return if (serverSync.accepts(syncStartedAt)) listOfNotNull(source, hub) else emptyList()
    }

    private suspend fun snapshotFor(book: Book, c: KOReaderHubConfig, file: File?, alreadyRead: String? = null): SyncSnapshot? {
        val syncStartedAt = System.currentTimeMillis()
        if (!serverSync.isEnabled) return null
        val base = c.baseUrl ?: return null
        val documents = documentIdsFor(book, file).pullTargets.filterNot { it == alreadyRead }
        if (documents.isEmpty()) return null

        val remote = selectRemoteRecord(
            documents.mapNotNull { document ->
                client.fetchProgress(base, c.username, c.passwordHash, document).getOrNull()
            },
        ) ?: return null
        val pct = remote.percentage.coerceIn(0.0, 1.0)
        if (pct <= 0.0) return null

        val locatorJson = if (remote.progress.isNotBlank() && file != null) {
            KOReaderHubXPointerConverter.locatorJson(remote.progress, pct, file)
        } else null

        if (!serverSync.accepts(syncStartedAt)) return null
        return SyncSnapshot(
            percentage = pct.toFloat(),
            locatorJson = locatorJson,
            epubCfi = EpubBridgeCheckpointCodec.cfi(locatorJson),
            href = EpubBridgeCheckpointCodec.href(locatorJson),
            source = remote.device.ifBlank { "KOReader" },
            updatedAt = remote.timestamp?.let { it * 1000L },
        )
    }

    suspend fun pullAllAndMerge(): Int {
        val syncStartedAt = System.currentTimeMillis()
        if (!serverSync.isEnabled) return 0
        val c = config
        if (!c.isConfigured) return 0
        val ebooks = bookCacheDao.observeAll().first()
            .filter { it.mediaType == AppMediaType.EBOOK.name }
            .map { it.toBook() }

        var applied = 0
        for (book in ebooks) {
            try {
                val snapshot = snapshotFor(book, c, resolveEbookFile(book)) ?: continue
                val local = book.epubProgress ?: 0f
                if (snapshot.percentage <= local + 0.005f) continue
                if (!serverSync.accepts(syncStartedAt)) return applied
                bookCacheDao.updateUnifiedProgress(
                    bookId = book.id,
                    connectionId = book.connectionId,
                    progress = snapshot.percentage,
                    currentTimeSec = -1L,
                    locatorJson = snapshot.locatorJson,
                    nowMs = System.currentTimeMillis(),
                )
                updateLinkSyncStatus(book.uniqueKey, snapshot.percentage.toDouble())
                applied++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Progress merge failed: ${e.javaClass.simpleName}")
            }
        }
        prefs.setKosyncHubLastSyncTime(System.currentTimeMillis())
        return applied
    }

    private data class DocumentIds(val binaryHash: String?, val filenameHash: String?) {
        val pushTarget: String? = filenameHash ?: binaryHash
        val pullTargets: List<String> = listOfNotNull(pushTarget, binaryHash).distinct()
    }

    companion object {
        const val MAX_HASH_HISTORY = 5

        fun selectRemoteRecord(records: List<KOReaderProgress>): KOReaderProgress? {
            val newest = records.mapNotNull { it.timestamp?.takeIf { ts -> ts > 0L } }.maxOrNull()
                ?: return records.firstOrNull()
            return records.first { it.timestamp == newest }
        }

        fun repairedLink(
            previous: KOReaderBookLink?,
            bookStableId: String,
            documentHash: String,
            isAutomatic: Boolean,
            fileIdentity: KOReaderFileIdentity?,
            filename: String? = previous?.filename,
        ): KOReaderBookLink {
            if (previous == null) {
                return KOReaderBookLink(
                    bookStableId = bookStableId,
                    documentHash = documentHash,
                    isAutomatic = isAutomatic,
                    fileIdentity = fileIdentity,
                    filename = filename,
                )
            }
            if (previous.documentHash == documentHash) {
                return previous.copy(
                    isAutomatic = isAutomatic,
                    fileIdentity = fileIdentity,
                    filename = filename,
                )
            }
            return KOReaderBookLink(
                bookStableId = bookStableId,
                documentHash = documentHash,
                isAutomatic = isAutomatic,
                fileIdentity = fileIdentity,
                filename = filename,
                previousHashes = (listOf(previous.documentHash) + previous.previousHashes)
                    .filter { it.isNotBlank() && it != documentHash }
                    .take(MAX_HASH_HISTORY),
            )
        }
    }
}
