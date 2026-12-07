package com.enve.engine.library

import com.enve.core.data.model.Book
import kotlinx.coroutines.flow.Flow

data class GrimmoryUploadServer(val id: String, val name: String)
data class GrimmoryUploadPath(val id: String, val name: String)
data class GrimmoryUploadLibrary(val id: String, val name: String, val paths: List<GrimmoryUploadPath>)

class GrimmoryUploadException(message: String) : Exception(message)

interface GrimmoryUploadFacade {
    fun servers(book: Book): Flow<List<GrimmoryUploadServer>>
    suspend fun libraries(connectionId: String): List<GrimmoryUploadLibrary>
    suspend fun upload(book: Book, connectionId: String, libraryId: String, pathId: String, onProgress: (Float) -> Unit)
}
