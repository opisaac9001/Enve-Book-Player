package com.enve.hearth.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.enve.engine.backup.SettingsTransferFacade
import com.enve.engine.backup.SettingsBackupFacade
import com.enve.engine.backup.SettingsExportResult
import com.enve.engine.backup.SettingsImportInspection
import com.enve.engine.backup.SettingsImportPreview
import com.enve.engine.backup.SettingsTransferReview
import com.enve.engine.backup.WebDavBackupDestination
import com.enve.engine.backup.WebDavBackupFile
import com.enve.engine.backup.WebDavBackupStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class WebDavBackupUiState(
    val busy: Boolean = false,
    val message: String? = null,
    val failed: Boolean = false,
    val backups: List<WebDavBackupFile>? = null,
    val review: SettingsTransferReview? = null,
)

data class SettingsBackupUiState(
    val exporting: Boolean = false,
    val inspecting: Boolean = false,
    val applying: Boolean = false,
    val exportResult: SettingsExportResult? = null,
    val rejection: SettingsImportInspection.Rejected? = null,
    val preview: SettingsImportPreview? = null,
    val importedCount: Int? = null,
    val importFailed: Boolean = false,
) {
    val busy: Boolean get() = exporting || inspecting || applying
}

@HiltViewModel
class SettingsBackupViewModel @Inject constructor(
    private val backup: SettingsBackupFacade,
    internal val transfer: SettingsTransferFacade? = null,
) : ViewModel() {

    private val mutableState = MutableStateFlow(SettingsBackupUiState())
    val state: StateFlow<SettingsBackupUiState> = mutableState.asStateFlow()

    private var inspection: Job? = null

    fun export(destinationUri: String) {
        if (mutableState.value.busy) return
        mutableState.update { SettingsBackupUiState(exporting = true) }
        viewModelScope.launch {
            try {
                val result = backup.export(destinationUri)
                mutableState.update { it.copy(exportResult = result) }
            } finally {
                mutableState.update { it.copy(exporting = false) }
            }
        }
    }

    fun inspect(sourceUri: String) {
        if (mutableState.value.busy) return
        mutableState.update { SettingsBackupUiState(inspecting = true) }
        inspection = viewModelScope.launch {
            try {
                when (val result = backup.inspect(sourceUri)) {
                    is SettingsImportInspection.Ready -> mutableState.update { it.copy(preview = result.preview) }
                    is SettingsImportInspection.Rejected -> mutableState.update { it.copy(rejection = result) }
                }
            } finally {
                mutableState.update { it.copy(inspecting = false) }
            }
        }
    }

    fun cancelInspection() {
        inspection?.cancel()
    }

    fun confirmImport() {
        val preview = mutableState.value.preview ?: return
        if (mutableState.value.applying || preview.changes.isEmpty()) return
        mutableState.update { it.copy(applying = true) }
        viewModelScope.launch {
            try {
                val applied = backup.apply(preview.backup)
                mutableState.update {
                    it.copy(
                        preview = null,
                        importedCount = preview.changes.size.takeIf { applied },
                        importFailed = !applied,
                    )
                }
            } finally {
                mutableState.update { it.copy(applying = false) }
            }
        }
    }

    fun dismissPreview() {
        if (mutableState.value.applying) return
        mutableState.update { it.copy(preview = null) }
    }

    val webDavDestinations: StateFlow<List<WebDavBackupDestination>> =
        (transfer?.webDavDestinations ?: emptyFlow()).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val webDavStatus: StateFlow<WebDavBackupStatus> =
        (transfer?.webDavBackupStatus ?: emptyFlow()).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), WebDavBackupStatus())
    val webDavActivitySync: StateFlow<Boolean> =
        (transfer?.webDavActivitySync ?: emptyFlow()).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private val mutableWebDav = MutableStateFlow(WebDavBackupUiState())
    val webDav: StateFlow<WebDavBackupUiState> = mutableWebDav.asStateFlow()

    fun configureWebDav(connectionId: String, passphrase: String?, automatic: Boolean) = webDavAction(
        "Couldn't save the WebDAV backup settings.",
    ) { facade ->
        facade.configureWebDavBackup(connectionId, passphrase, automatic)
        mutableWebDav.update { it.copy(message = "WebDAV backup settings saved.") }
    }

    fun forgetWebDav() = webDavAction("Couldn't turn off WebDAV backup.") { facade ->
        facade.forgetWebDavBackup()
        mutableWebDav.update { it.copy(message = "WebDAV backup is off. Existing backup files stay on the server.") }
    }

    fun backUpToWebDavNow() = webDavAction("Couldn't back up to WebDAV. Check the source and try again.") { facade ->
        facade.backUpToWebDavNow()
        mutableWebDav.update { it.copy(message = "Backed up to WebDAV.") }
    }

    fun loadWebDavBackups() = webDavAction("Couldn't list WebDAV backups.") { facade ->
        val backups = facade.webDavBackups()
        mutableWebDav.update { it.copy(backups = backups, message = "No backups found on WebDAV.".takeIf { backups.isEmpty() }) }
    }

    fun openWebDavBackup(name: String) = webDavAction("Couldn't open that backup. Check the passphrase and try again.") { facade ->
        mutableWebDav.update { it.copy(backups = null) }
        val review = facade.openWebDavBackup(name)
        mutableWebDav.update { it.copy(review = review) }
    }

    fun restoreWebDavBackup(settings: Boolean, sourceIds: Set<String>, integrationIds: Set<String>) {
        val review = mutableWebDav.value.review ?: return
        webDavAction("Couldn't finish restoring the backup. Reopen it to review the remaining changes.") {
            val result = review.restore(settings, sourceIds, integrationIds)
            mutableWebDav.update {
                it.copy(
                    review = null,
                    message = buildString {
                        append(if (result.settingsSaved) "Restore complete." else "Some settings couldn't be saved.")
                        if (result.restoredSources > 0) append(" Imported ${result.restoredSources} sources.")
                        if (result.keptSources > 0) append(" Kept ${result.keptSources} existing sources.")
                        if (result.integrationsRestored > 0) append(" Imported ${result.integrationsRestored} integrations.")
                        if (result.integrationsToReconnect.isNotEmpty()) append(" Sign in again for ${result.integrationsToReconnect.joinToString()}.")
                        if (result.signInsNeeded > 0) append(" Sign in again for ${result.signInsNeeded} sources.")
                    },
                )
            }
        }
    }

    fun dismissWebDavBackups() {
        mutableWebDav.update { it.copy(backups = null) }
    }

    fun dismissWebDavReview() {
        if (mutableWebDav.value.busy) return
        mutableWebDav.update { it.copy(review = null) }
    }

    fun setWebDavActivitySync(enabled: Boolean) = webDavAction("Couldn't change WebDAV reading activity sync.") { facade ->
        facade.setWebDavActivitySync(enabled)
    }

    private fun webDavAction(errorMessage: String, action: suspend (SettingsTransferFacade) -> Unit) {
        val facade = transfer ?: return
        if (mutableWebDav.value.busy) return
        mutableWebDav.update { it.copy(busy = true, message = null, failed = false) }
        viewModelScope.launch {
            try {
                action(facade)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableWebDav.update { it.copy(message = errorMessage, failed = true) }
            } finally {
                mutableWebDav.update { it.copy(busy = false) }
            }
        }
    }
}
