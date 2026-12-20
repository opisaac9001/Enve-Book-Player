package com.enve.engine.backup

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

data class PortableBackupPreview(
    val changes: List<SettingsBackupChange>,
    val sources: List<PortableSourcePreview>,
    val integrations: List<PortableIntegrationPreview>,
)

data class PortableSourcePreview(
    val id: String,
    val name: String,
    val address: String,
    val needsSignIn: Boolean,
)

data class PortableIntegrationPreview(val id: String, val name: String, val needsSignIn: Boolean)

data class PortableRestoreResult(
    val settingsSaved: Boolean,
    val restoredSources: Int,
    val keptSources: Int,
    val signInsNeeded: Int,
    val integrationsRestored: Int,
    val integrationsToReconnect: List<String>,
)

interface SettingsTransferOffer : AutoCloseable {
    val code: String
    suspend fun awaitTransfer()
}

interface SettingsCodeOffer : SettingsTransferOffer {
    val awaitingApproval: StateFlow<Boolean>
    fun approve()
}

interface SettingsTransferReview {
    val preview: PortableBackupPreview
    suspend fun restore(settings: Boolean, sourceIds: Set<String>, integrationIds: Set<String>): PortableRestoreResult
}

data class WebDavBackupDestination(val connectionId: String, val name: String)

data class WebDavBackupStatus(
    val destinationId: String? = null,
    val automatic: Boolean = false,
    val hasPassphrase: Boolean = false,
    val lastBackupAtMillis: Long? = null,
    val lastAttemptFailed: Boolean = false,
) {
    val configured: Boolean get() = destinationId != null && hasPassphrase
}

data class WebDavBackupFile(val name: String, val createdAtMillis: Long)

interface SettingsTransferFacade {
    suspend fun send(includeSettings: Boolean, includeSources: Boolean, includeIntegrations: Boolean, includeSignIns: Boolean): SettingsTransferOffer
    suspend fun receive(code: String): SettingsTransferReview
    suspend fun sendCode(includeSettings: Boolean, includeSources: Boolean, includeIntegrations: Boolean, includeSignIns: Boolean): SettingsCodeOffer
    suspend fun receiveCode(code: String): SettingsTransferReview
    suspend fun exportFile(uri: String, includeSettings: Boolean, includeSources: Boolean, includeIntegrations: Boolean, includeSignIns: Boolean, passphrase: String)
    suspend fun importFile(uri: String, passphrase: String): SettingsTransferReview

    val webDavDestinations: Flow<List<WebDavBackupDestination>>
    val webDavBackupStatus: Flow<WebDavBackupStatus>
    val webDavActivitySync: Flow<Boolean>
    suspend fun configureWebDavBackup(connectionId: String, passphrase: String?, automatic: Boolean)
    suspend fun forgetWebDavBackup()
    suspend fun backUpToWebDavNow()
    suspend fun backUpToWebDavIfDue(): Boolean
    suspend fun webDavBackups(): List<WebDavBackupFile>
    suspend fun openWebDavBackup(name: String): SettingsTransferReview
    suspend fun setWebDavActivitySync(enabled: Boolean)
}
