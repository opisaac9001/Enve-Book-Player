package com.enve.app.webimport

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.jsoup.Jsoup
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

@Serializable
data class WebStoryChapterRevision(val href: String, val title: String, val savedAt: Long, val text: String)

internal class WebStoryHistory(private val directory: File, private val limits: Limits = Limits()) {

    data class Limits(val perChapter: Int = 5, val perBook: Int = 120, val maxChars: Long = 6_000_000)

    suspend fun revisions(bookId: String): List<WebStoryChapterRevision> = withContext(Dispatchers.IO) {
        file(bookId)?.let(::read).orEmpty()
    }

    suspend fun record(bookId: String, revisions: List<WebStoryChapterRevision>) {
        if (revisions.isEmpty()) return
        withContext(Dispatchers.IO) {
            val target = checkNotNull(file(bookId)) { SAVE_FAILED }
            check(directory.isDirectory || directory.mkdirs()) { SAVE_FAILED }
            val kept = retain(revisions + read(target), limits)
            val staging = File(directory, "${target.name}.tmp")
            FileOutputStream(staging).use { output ->
                output.write(json.encodeToString(serializer, kept).toByteArray())
                output.fd.sync()
            }
            Files.move(staging.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun read(file: File): List<WebStoryChapterRevision> {
        if (!file.isFile) return emptyList()
        return try {
            json.decodeFromString(serializer, file.readText())
        } catch (_: SerializationException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }

    private fun file(bookId: String): File? = bookId.takeIf(SAFE_ID::matches)?.let { File(directory, "$it.json") }

    companion object {
        private const val SAVE_FAILED = "Enve couldn't keep the earlier chapter text. Check the available storage and try again."
        private val SAFE_ID = Regex("[A-Za-z0-9_-]{1,255}")
        private val json = Json { ignoreUnknownKeys = true }
        private val serializer = ListSerializer(WebStoryChapterRevision.serializer())

        fun retain(revisions: List<WebStoryChapterRevision>, limits: Limits): List<WebStoryChapterRevision> {
            val perChapter = HashMap<String, MutableList<String>>()
            val kept = mutableListOf<WebStoryChapterRevision>()
            var chars = 0L
            for (revision in revisions.sortedByDescending { it.savedAt }) {
                if (kept.size >= limits.perBook) break
                val texts = perChapter.getOrPut(revision.href) { mutableListOf() }
                if (texts.size >= limits.perChapter || revision.text in texts || chars + revision.text.length > limits.maxChars) continue
                texts += revision.text
                chars += revision.text.length
                kept += revision
            }
            return kept
        }

        fun readable(xhtml: String): String {
            val body = Jsoup.parse(xhtml).body()
            return body.select("h1, h2, h3, h4, h5, h6, p, li, pre").eachText()
                .filter { it.isNotBlank() }
                .joinToString("\n\n")
                .ifEmpty { WebStoryRevision.normalize(body.text()) }
        }
    }
}
