package com.enve.app.webimport

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

@Serializable
internal data class StoryIdentity(
    val portableId: String,
    val bookId: String,
    val chapters: Map<String, String>,
    val digest: String,
    val modified: Long,
    val source: String? = null,
)

internal class StoryIdentityStore(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun all(): List<StoryIdentity> = withContext(Dispatchers.IO) { read() }

    suspend fun save(identities: List<StoryIdentity>) = withContext(Dispatchers.IO) {
        val clean = identities.reversed().distinctBy { it.portableId }.distinctBy { it.bookId }.reversed()
        if (clean == read()) return@withContext
        val directory = checkNotNull(file.parentFile)
        check(directory.isDirectory || directory.mkdirs())
        val staged = File(directory, "${file.name}.tmp")
        FileOutputStream(staged).use { output ->
            output.write(json.encodeToString(IdentityFile.serializer(), IdentityFile(identities = clean)).toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        Files.move(staged.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun read(): List<StoryIdentity> {
        if (!file.isFile || file.length() > MAX_FILE_BYTES) return emptyList()
        return try {
            json.decodeFromString(IdentityFile.serializer(), file.readText()).identities
        } catch (_: SerializationException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        } catch (_: IOException) {
            emptyList()
        }
    }

    @Serializable
    private data class IdentityFile(val version: Int = 1, val identities: List<StoryIdentity>)

    private companion object {
        const val MAX_FILE_BYTES = 16L * 1024 * 1024
    }
}
