package com.enve.app.hearth

import com.enve.core.data.local.ProfileStorageLocations
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.remote.ConnectionScope
import com.enve.engine.companions.CompanionDocument
import com.enve.engine.companions.CompanionException
import com.enve.engine.companions.CompanionFacade
import com.enve.engine.companions.CompanionFailure
import com.enve.engine.companions.CompanionPdf
import com.enve.envelibrary.companions.EnveCompanion
import com.enve.envelibrary.companions.EnveCompanionError
import com.enve.envelibrary.companions.EnveCompanionException
import com.enve.envelibrary.companions.EnveLibraryCompanions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import javax.inject.Inject

class CompanionFacadeImpl @Inject constructor(
    private val companions: EnveLibraryCompanions,
    private val locations: ProfileStorageLocations,
) : CompanionFacade {
    override suspend fun companions(book: Book): List<CompanionPdf> {
        val connectionId = book.enveConnectionId() ?: return emptyList()
        return scoped(connectionId) { companions.list(connectionId, book.id) }
            .map { CompanionPdf(it.bookId, it.fileId, it.title, it.version) }
    }

    override suspend fun open(book: Book, companion: CompanionPdf): CompanionDocument {
        val connectionId = book.enveConnectionId() ?: throw CompanionException(CompanionFailure.MISSING)
        val directory = directory()
        withContext(Dispatchers.IO) { directory.listFiles()?.forEach(File::delete) }
        val target = File(directory, "${UUID.randomUUID()}.pdf")
        scoped(connectionId) {
            companions.download(
                connectionId,
                EnveCompanion(companion.bookId, companion.fileId, companion.title, companion.version),
                target,
            )
        }
        return CompanionDocument(companion, target.absolutePath)
    }

    override suspend fun close(document: CompanionDocument) {
        val file = File(document.path)
        if (file.parentFile == directory() && file.extension == "pdf") withContext(Dispatchers.IO) { file.delete() }
    }

    private fun directory() = File(locations.cacheDirectory, "companions")

    private fun Book.enveConnectionId(): String? =
        connectionId?.takeIf { source == BookSource.ENVE_LIBRARY && it.isNotBlank() }

    private suspend fun <T> scoped(connectionId: String, block: suspend () -> T): T = try {
        withContext(ConnectionScope.asContextElement(connectionId)) { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: EnveCompanionException) {
        throw CompanionException(e.error.toFailure())
    } catch (_: Exception) {
        throw CompanionException(CompanionFailure.FAILED)
    }

    private fun EnveCompanionError.toFailure() = when (this) {
        EnveCompanionError.DENIED -> CompanionFailure.DENIED
        EnveCompanionError.MISSING -> CompanionFailure.MISSING
        EnveCompanionError.TOO_LARGE -> CompanionFailure.TOO_LARGE
        EnveCompanionError.NOT_PDF -> CompanionFailure.NOT_PDF
        EnveCompanionError.FAILED -> CompanionFailure.FAILED
    }
}
