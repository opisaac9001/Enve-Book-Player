package com.enve.hearth.library

import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.provider.CatalogImportIssue
import com.enve.core.data.provider.CatalogImportReport
import com.enve.core.data.provider.catalogImportConnectionKey
import com.enve.engine.library.LibrarySyncOutcome

internal enum class SourceAction { RETRY, SIGN_IN }

internal data class SourceAttention(
    val connectionId: String?,
    val name: String,
    val message: String,
    val action: SourceAction,
)

internal fun sourceAttention(
    connections: List<ProviderConnection>,
    issues: Map<String, List<CatalogImportReport>>,
): List<SourceAttention> = connections.filter { it.enabled }.mapNotNull { connection ->
    val reports = issues[connection.id].orEmpty()
    val name = connection.name.ifBlank { connection.source.displayName }
    val rejected = connection.needsReauth || reports.any { report -> report.failures.any { it.httpStatus == 401 } }
    val action = if (rejected) SourceAction.SIGN_IN else SourceAction.RETRY
    when {
        reports.isNotEmpty() -> SourceAttention(connection.id, name, libraryImportIssueMessage(reports.reduce(CatalogImportReport::merge)), action)
        connection.needsReauth -> SourceAttention(connection.id, name, "This source needs you to sign in again.", action)
        else -> null
    }
}

internal fun homeSourceAttention(
    connections: List<ProviderConnection>,
    issues: List<CatalogImportIssue>,
    refreshError: String?,
): List<SourceAttention> {
    val keys = connections.associate { catalogImportConnectionKey(it.id) to it.id }
    val bySource = issues.filter { it.connectionKey in keys }.groupBy({ keys.getValue(it.connectionKey) }, { it.report })
    val unmatched = issues.filterNot { it.connectionKey in keys }.map { it.report }
    val general = when {
        unmatched.isNotEmpty() -> libraryImportIssueMessage(unmatched.reduce(CatalogImportReport::merge))
        refreshError != null && issues.isEmpty() -> libraryRefreshErrorMessage(refreshError)
        else -> null
    }
    return sourceAttention(connections, bySource) +
        listOfNotNull(general?.let { SourceAttention(null, "Library refresh", it, SourceAction.RETRY) })
}

internal data class SyncStatusLine(val text: String, val failed: Boolean)

internal fun homeSyncStatus(outcome: LibrarySyncOutcome?, syncedAgo: String?): SyncStatusLine? = when {
    outcome != null && outcome.failedSources.isNotEmpty() ->
        SyncStatusLine("Couldn't sync ${outcome.failedSources.joinToString()}", failed = true)
    syncedAgo != null -> SyncStatusLine("Synced $syncedAgo", failed = false)
    else -> null
}

internal fun settingsSyncStatus(outcome: LibrarySyncOutcome?, refreshError: String?): SyncStatusLine {
    val counts = outcome?.let { "${it.pulled} pulled, ${it.pushed} pushed" }
    return when {
        refreshError != null -> SyncStatusLine("Library refresh failed. ${libraryRefreshErrorMessage(refreshError)}", failed = true)
        outcome == null -> SyncStatusLine("Sync result unknown. No sync has run since Enve opened.", failed = false)
        !outcome.attempted -> SyncStatusLine("Server sync is off for this profile.", failed = false)
        outcome.failedSources.isNotEmpty() ->
            SyncStatusLine("Couldn't sync ${outcome.failedSources.joinToString()}. $counts.", failed = true)
        else -> SyncStatusLine("Last sync finished: $counts.", failed = false)
    }
}
