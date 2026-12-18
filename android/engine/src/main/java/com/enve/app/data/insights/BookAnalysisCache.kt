package com.enve.app.data.insights

import com.enve.core.data.model.Book
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class BookAnalysisCache(private val directory: File) {
    private fun entry(book: Book): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(insightBookKey(book).toByteArray())
        return File(directory, digest.joinToString("") { "%02x".format(it) } + ".analysis")
    }

    private fun signature(file: File, book: Book) = "1|"+file.length()+"|"+file.lastModified()+"|"+book.language.orEmpty()

    fun read(book: Book, file: File, includeWords: Boolean): BookAnalysis? {
        val cache = entry(book)
        if (!cache.isFile) return null
        return try {
            DataInputStream(cache.inputStream().buffered()).use { input ->
                if (input.readUTF() != signature(file, book)) return null
                val size = input.readInt()
                if (size < 1 || size > cache.length()) return null
                val bytes = ByteArray(size)
                input.readFully(bytes)
                val summary = Json.decodeFromString(BookAnalysis.serializer(), bytes.decodeToString())
                if (!includeWords) return summary
                GZIPInputStream(input).bufferedReader().use { reader ->
                    val words = Json.decodeFromString(WordIndex.serializer(), reader.readText())
                    summary.copy(counts = words.counts, forms = words.forms)
                }
            }
        } catch (_: IOException) {
            null
        } catch (_: SerializationException) {
            null
        }
    }

    suspend fun save(book: Book, file: File, result: BookAnalysis) {
        directory.mkdirs()
        val target = entry(book)
        val temp = File.createTempFile("pending", ".tmp", directory)
        try {
            DataOutputStream(temp.outputStream().buffered()).use { output ->
                output.writeUTF(signature(file, book))
                val summary = result.copy(counts = emptyMap(), forms = emptyMap())
                val bytes = Json.encodeToString(BookAnalysis.serializer(), summary).encodeToByteArray()
                output.writeInt(bytes.size)
                output.write(bytes)
                GZIPOutputStream(output).bufferedWriter().use {
                    it.write(Json.encodeToString(WordIndex.serializer(), WordIndex(result.counts, result.forms)))
                }
            }
            currentCoroutineContext().ensureActive()
            if (!temp.renameTo(target)) throw IOException("Could not save analysis")
        } finally {
            temp.delete()
        }
    }

    fun bytes() = directory.listFiles().orEmpty().sumOf { it.length() }

    fun clear() {
        for (file in directory.listFiles().orEmpty()) {
            if (file.extension == "analysis" && !file.delete() && file.exists()) throw IOException("Could not clear analysis")
        }
    }

    @kotlinx.serialization.Serializable
    private data class WordIndex(val counts: Map<String, Int>, val forms: Map<String, List<String>>)
}
