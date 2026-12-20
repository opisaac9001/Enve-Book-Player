package com.enve.app.data.opds

import com.enve.app.data.repository.isSameOpdsOrigin
import com.enve.app.data.sync.DeviceIdentity
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.remote.ConnectionScope
import com.enve.core.data.sync.SyncSnapshot
import com.enve.core.reader.EpubBridgeCheckpointCodec
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

data class CalibreProgressTarget(val connectionId: String, val reference: CalibreBookReference)

@Singleton
class CalibreProgressService @Inject constructor(
    private val client: CalibreProgressClient,
    private val bookCache: BookCacheDao,
    private val connectionRegistry: ConnectionRegistry,
    private val deviceIdentity: DeviceIdentity,
) {

    suspend fun target(book: Book): CalibreProgressTarget? {
        if (book.source != BookSource.OPDS || book.mediaType != AppMediaType.EBOOK || !book.opdsProgressionUrl.isNullOrBlank()) return null
        val connectionId = ConnectionScope.getConnectionId() ?: book.connectionId ?: return null
        if (book.connectionId != null && book.connectionId != connectionId) return null
        val connection = connectionRegistry.connections.first()
            .firstOrNull { it.id == connectionId && it.enabled && it.calibreProgressEnabled }
            ?: return null
        val cached = bookCache.getByIdAndConnection(book.id, connectionId)
        if (!cached?.opdsProgressionUrl.isNullOrBlank()) return null
        val acquisitionUrl = book.opdsAcquisitionUrl ?: cached?.opdsAcquisitionUrl ?: return null
        if (!isSameOpdsOrigin(connection.serverUrl, acquisitionUrl)) return null
        val reference = calibreBookReference(acquisitionUrl) ?: return null
        if (!reference.supportsLocators || !(book.primaryFileType ?: cached?.primaryFileType).equals(reference.format, true)) return null
        return CalibreProgressTarget(connectionId, reference)
    }

    suspend fun fetch(target: CalibreProgressTarget): SyncSnapshot? =
        when (val response = scoped(target) { client.fetch(target.reference) }) {
            is CalibreProgressResponse.Position -> response.position?.toSnapshot(target.reference)
            else -> null
        }

    suspend fun push(
        target: CalibreProgressTarget,
        percentage: Float,
        locatorJson: String?,
    ): OpdsProgressionPushResult {
        if (!target.reference.supportsLocators || !percentage.isFinite() || percentage !in 0f..1f) return OpdsProgressionPushResult.Skipped
        val calibreCfi = calibreCfiFromEpubCfi(EpubBridgeCheckpointCodec.cfi(locatorJson))
            ?: return OpdsProgressionPushResult.Skipped
        val response = scoped(target) {
            client.update(
                reference = target.reference,
                device = deviceLabel(),
                calibreCfi = calibreCfi,
                positionFraction = percentage,
            )
        }
        return when (response) {
            CalibreProgressResponse.Saved -> OpdsProgressionPushResult.Written
            CalibreProgressResponse.Unauthorized -> OpdsProgressionPushResult.Failed("unauthorized")
            is CalibreProgressResponse.Failure -> OpdsProgressionPushResult.Failed("HTTP ${response.status}")
            is CalibreProgressResponse.Position -> OpdsProgressionPushResult.Failed("unexpected response")
        }
    }

    private suspend fun <T> scoped(target: CalibreProgressTarget, block: suspend () -> T): T =
        withContext(ConnectionScope.asContextElement(target.connectionId)) { block() }

    private fun deviceLabel(): String = "${deviceIdentity.deviceName} ${deviceIdentity.deviceId.take(DEVICE_SUFFIX_LENGTH)}"

    private companion object {
        const val DEVICE_SUFFIX_LENGTH = 6
    }
}
