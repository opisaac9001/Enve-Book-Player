package com.enve.bookorbit.sync

import com.enve.core.reader.EpubBridgeCheckpointCodec

internal enum class BookOrbitProgressDecision { NONE, PULL, PUSH, CONFLICT }

internal object BookOrbitProgressResolver {
    private const val ZERO_EPSILON = 0.001f
    private const val EQUAL_TOLERANCE = 0.005f
    private const val SKEW_MS = 1_000L

    fun resolve(
        localPercentage: Float,
        localUpdatedAt: Long?,
        remotePercentage: Float,
        remoteUpdatedAt: Long?,
        localLocator: String? = null,
        remoteLocator: String? = null,
    ): BookOrbitProgressDecision {
        val remoteNarration = EpubBridgeCheckpointCodec.narration(remoteLocator)
        val localNarration = EpubBridgeCheckpointCodec.narration(localLocator)
        if (localNarration != remoteNarration && localUpdatedAt != null && remoteUpdatedAt != null) {
            if (remoteUpdatedAt > localUpdatedAt) return BookOrbitProgressDecision.PULL
            if (localUpdatedAt > remoteUpdatedAt) return BookOrbitProgressDecision.PUSH
        }
        val localCfi = EpubBridgeCheckpointCodec.foliateCfi(localLocator)
        val remoteCfi = EpubBridgeCheckpointCodec.foliateCfi(remoteLocator)
        if (localCfi != null && remoteCfi == null && localUpdatedAt != null) return BookOrbitProgressDecision.PUSH
        if (localCfi != remoteCfi && localUpdatedAt != null && remoteUpdatedAt != null) {
            if (remoteCfi != null && remoteUpdatedAt > localUpdatedAt) return BookOrbitProgressDecision.PULL
            if (localCfi != null && localUpdatedAt > remoteUpdatedAt) return BookOrbitProgressDecision.PUSH
        }
        val local = localPercentage.coerceIn(0f, 1f)
        val remote = remotePercentage.coerceIn(0f, 1f)

        if (local <= ZERO_EPSILON && remote <= ZERO_EPSILON) return BookOrbitProgressDecision.NONE
        if (local <= ZERO_EPSILON) return BookOrbitProgressDecision.PULL
        if (remote <= ZERO_EPSILON) return BookOrbitProgressDecision.PUSH
        if (kotlin.math.abs(remote - local) < EQUAL_TOLERANCE) return BookOrbitProgressDecision.NONE

        if (remoteUpdatedAt == null && localUpdatedAt != null) return BookOrbitProgressDecision.PUSH
        if (localUpdatedAt == null || remoteUpdatedAt == null) {
            return if (remote > local) BookOrbitProgressDecision.PULL else BookOrbitProgressDecision.PUSH
        }

        val localIsNewer = localUpdatedAt > remoteUpdatedAt + SKEW_MS
        val remoteIsNewer = remoteUpdatedAt > localUpdatedAt + SKEW_MS
        if (remoteIsNewer && remote >= local) return BookOrbitProgressDecision.PULL
        if (localIsNewer && local >= remote) return BookOrbitProgressDecision.PUSH
        if (remoteIsNewer || localIsNewer) return BookOrbitProgressDecision.CONFLICT
        return if (remote > local) BookOrbitProgressDecision.PULL else BookOrbitProgressDecision.PUSH
    }
}
