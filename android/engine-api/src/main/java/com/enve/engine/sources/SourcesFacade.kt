package com.enve.engine.sources

import com.enve.core.data.model.Library
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.provider.CatalogImportReport
import kotlinx.coroutines.flow.Flow

data class SourceProgressEvidence(val waiting: Int, val failed: Int, val enabled: Boolean, val supported: Boolean?)

interface SourcesFacade {
    val connections: Flow<List<ProviderConnection>>
    val catalogIssues: Flow<Map<String, List<CatalogImportReport>>>
    val progressEvidence: Flow<Map<String, SourceProgressEvidence>>
    suspend fun librariesForSelection(id: String): Result<List<Library>>
    suspend fun finishLibrarySelection(id: String, libraryIds: Set<String>?)
    suspend fun retryProgress(id: String)
    suspend fun bookCountsByConnection(connections: List<ProviderConnection>): Map<String, Int>
    suspend fun update(connection: ProviderConnection)
    suspend fun setEnabled(id: String, enabled: Boolean)
    suspend fun remove(id: String)
}
