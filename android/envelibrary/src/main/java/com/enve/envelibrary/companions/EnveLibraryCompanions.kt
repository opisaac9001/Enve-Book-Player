package com.enve.envelibrary.companions

import com.enve.envelibrary.EnveLibraryEndpoints
import com.enve.envelibrary.api.EnveLibraryApi
import com.enve.envelibrary.dto.EnveCompanionsDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject
import javax.inject.Singleton

internal const val ENVE_COMPANION_LIMIT = 50
internal const val ENVE_COMPANION_MAX_BYTES = 256L * 1024 * 1024
private const val TITLE_LIMIT = 200
private const val VERSION_LIMIT = 64
private const val PDF_HEADER_WINDOW = 1024
private val PDF_MAGIC = "%PDF-".toByteArray(Charsets.US_ASCII)

data class EnveCompanion(val bookId: Int, val fileId: Int, val title: String, val version: String)

enum class EnveCompanionError { DENIED, MISSING, TOO_LARGE, NOT_PDF, FAILED }

class EnveCompanionException(val error: EnveCompanionError) : IOException("Enve Library companion: $error")

@Singleton
class EnveLibraryCompanions @Inject constructor(
    private val api: EnveLibraryApi,
    private val endpoints: EnveLibraryEndpoints,
) {
    suspend fun list(connectionId: String, bookId: String): List<EnveCompanion> {
        val id = bookId.toIntOrNull()?.takeIf { it > 0 } ?: return emptyList()
        requireConnection(connectionId)
        val response = api.companions(id)
        when (val failure = enveCompanionFailure(response.code())) {
            null -> Unit
            EnveCompanionError.MISSING -> return emptyList()
            else -> throw EnveCompanionException(failure)
        }
        return enveCompanions(response.body() ?: EnveCompanionsDto())
    }

    suspend fun download(connectionId: String, companion: EnveCompanion, target: File) {
        requireConnection(connectionId)
        val response = api.bookFileContent(companion.bookId, companion.fileId)
        enveCompanionFailure(response.code())?.let { failure ->
            response.errorBody()?.close()
            throw EnveCompanionException(failure)
        }
        val body = response.body() ?: throw EnveCompanionException(EnveCompanionError.FAILED)
        withContext(Dispatchers.IO) {
            body.use { writeEnveCompanionPdf(it.contentLength(), it.byteStream(), target) }
        }
    }

    private fun requireConnection(connectionId: String) {
        if (endpoints.currentConnection()?.id != connectionId) throw EnveCompanionException(EnveCompanionError.FAILED)
    }
}

internal fun enveCompanionFailure(code: Int): EnveCompanionError? = when (code) {
    in 200..299 -> null
    401, 403 -> EnveCompanionError.DENIED
    404, 410 -> EnveCompanionError.MISSING
    else -> EnveCompanionError.FAILED
}

internal fun enveCompanions(dto: EnveCompanionsDto): List<EnveCompanion> = dto.items.asSequence()
    .filter { it.bookId > 0 && it.fileId > 0 }
    .mapNotNull { item ->
        val title = item.title.cleaned(TITLE_LIMIT) ?: return@mapNotNull null
        val version = item.version.cleaned(VERSION_LIMIT) ?: return@mapNotNull null
        EnveCompanion(item.bookId, item.fileId, title, version)
    }
    .distinctBy { it.bookId to it.fileId }
    .take(ENVE_COMPANION_LIMIT)
    .toList()

private fun String.cleaned(limit: Int): String? =
    filterNot(Char::isISOControl).trim().take(limit).takeIf(String::isNotEmpty)

internal fun writeEnveCompanionPdf(
    declaredLength: Long,
    input: InputStream,
    target: File,
    maxBytes: Long = ENVE_COMPANION_MAX_BYTES,
) {
    if (declaredLength > maxBytes) throw EnveCompanionException(EnveCompanionError.TOO_LARGE)
    val parent = checkNotNull(target.parentFile)
    if (!parent.isDirectory && !parent.mkdirs()) throw IOException("Can't create ${parent.name}")
    val partial = File(parent, "${target.name}.part")
    try {
        val header = ByteArray(PDF_HEADER_WINDOW)
        var headerSize = 0
        var total = 0L
        partial.outputStream().use { output ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) throw EnveCompanionException(EnveCompanionError.TOO_LARGE)
                if (headerSize < header.size) {
                    val copied = minOf(read, header.size - headerSize)
                    buffer.copyInto(header, headerSize, 0, copied)
                    headerSize += copied
                }
                output.write(buffer, 0, read)
            }
        }
        if (!header.copyOf(headerSize).containsPdfMagic()) throw EnveCompanionException(EnveCompanionError.NOT_PDF)
        Files.move(partial.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    } catch (e: Throwable) {
        partial.delete()
        throw e
    }
}

private fun ByteArray.containsPdfMagic(): Boolean =
    (0..size - PDF_MAGIC.size).any { start -> PDF_MAGIC.indices.all { this[start + it] == PDF_MAGIC[it] } }
