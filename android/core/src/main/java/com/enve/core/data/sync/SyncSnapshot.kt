package com.enve.core.data.sync

data class SyncSnapshot(
    val percentage: Float,
    val positionMs: Long? = null,
    val locatorJson: String? = null,
    val epubCfi: String? = null,
    val href: String? = null,
    val source: String,

    val updatedAt: Long? = null,

    val finished: Boolean = false,
    val isReset: Boolean = false,
)

open class SupersededAudioProgress(
    val progress: SyncSnapshot,
) : IllegalStateException("The server has a newer listening position")

class AdoptedRemoteAudioProgress(progress: SyncSnapshot) : SupersededAudioProgress(progress)

class UnresolvedAudioProgressConflict : IllegalStateException("Choose which listening position to keep")

class SupersededReadingProgress(
    val providerFileId: String,
    val progress: SyncSnapshot?,
) : IllegalStateException("The server has a newer reading position")
