package com.enve.app.webimport

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.Response

internal class WebStoryPageCache(private val root: File, source: String) {
    private val folder = File(root, key(source))
    private var available: Long? = null

    suspend fun clear() = withContext(Dispatchers.IO) { folder.deleteRecursively() }

    fun load(url: HttpUrl, maxBytes: Long): ByteArray? {
        if (!eligible(url)) return null
        val file = File(folder, key(url.toString()))
        if (!file.isFile) return null
        if (!fresh(file) || file.length() !in 1..maxBytes) {
            file.delete()
            return null
        }
        return try {
            file.readBytes()
        } catch (_: IOException) {
            null
        }
    }

    fun save(url: HttpUrl, response: Response, bytes: ByteArray) {
        if (!eligible(url) || response.code != 200 || response.request.url != url) return
        val request = response.networkResponse?.request ?: response.request
        if (request.header("Authorization") != null || request.header("Cookie") != null ||
            response.header("Set-Cookie") != null || response.cacheControl.isPrivate ||
            response.cacheControl.noStore || response.cacheControl.noCache ||
            response.headers.values("Vary").any { header ->
                header.split(',').any { it.trim().lowercase() in setOf("*", "cookie", "authorization") }
            }
        ) return
        val capacity = available ?: prune(root).also { available = it }
        if (bytes.isEmpty() || bytes.size > capacity) return
        if (!folder.isDirectory && !folder.mkdirs()) return
        val file = File(folder, key(url.toString()))
        try {
            val temp = File.createTempFile("page", ".tmp", folder)
            try {
                temp.writeBytes(bytes)
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                available = capacity - bytes.size
            } finally {
                temp.delete()
            }
        } catch (_: IOException) {
            return
        }
    }

    companion object {
        private const val LIFETIME_MS = 60 * 60 * 1000L
        private const val MAX_BYTES = 64L * 1024 * 1024

        fun profileDirectory(workRoot: File, queueFile: File): File =
            File(workRoot, "pages-" + key(queueFile.absolutePath))

        fun eligible(url: HttpUrl): Boolean {
            if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null) return false
            if (WebStoryUrls.royalRoadFictionId(url) != null) return url.query == null
            return try {
                ForumReaderSource.route(url, strictQuery = true) != null
            } catch (_: WebStoryImportException) {
                false
            }
        }

        fun prune(root: File): Long {
            var remaining = MAX_BYTES
            root.walkBottomUp().forEach { file ->
                if (file.isFile) {
                    if (fresh(file)) remaining -= file.length() else file.delete()
                } else if (file != root && file.isDirectory) {
                    file.delete()
                }
            }
            return remaining
        }

        private fun fresh(file: File) = System.currentTimeMillis() - file.lastModified() in 0 until LIFETIME_MS

        private fun key(input: String): String =
            MessageDigest.getInstance("SHA-256").digest(input.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
