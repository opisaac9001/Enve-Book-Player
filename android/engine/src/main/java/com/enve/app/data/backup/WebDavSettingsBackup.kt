package com.enve.app.data.backup

import com.enve.app.data.repository.hrefsFromListing
import com.enve.app.data.repository.webDavPropfindBody
import com.enve.core.data.remote.ConnectionScope
import com.enve.engine.backup.WebDavBackupFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.inject.Inject

class WebDavSettingsBackup @Inject constructor(client: OkHttpClient) {
    private val client = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .cache(null)
        .build()

    suspend fun upload(connectionId: String, serverUrl: String, name: String, bytes: ByteArray) = call(connectionId) {
        require(backupFileName.matches(name) && bytes.size <= SettingsTransferWire.maxBytes)
        val folder = backupFolder(serverUrl)
        execute(folder, Request.Builder().url(folder).method("MKCOL", null).build()).use {
            if (!it.isSuccessful && it.code != 405) throw IOException("WebDAV folder unavailable (${it.code})")
        }
        val target = folder.newBuilder().addPathSegment(name).build()
        val request = Request.Builder().url(target)
            .header("If-None-Match", "*")
            .put(bytes.toRequestBody("application/json".toMediaType()))
            .build()
        execute(folder, request).use {
            if (!it.isSuccessful) throw IOException("WebDAV upload failed (${it.code})")
        }
    }

    suspend fun list(connectionId: String, serverUrl: String): List<WebDavBackupFile> = call(connectionId) {
        val folder = backupFolder(serverUrl)
        val request = Request.Builder().url(folder).header("Depth", "1").method("PROPFIND", webDavPropfindBody()).build()
        execute(folder, request).use { response ->
            if (response.code == 404) return@call emptyList()
            if (!response.isSuccessful) throw IOException("WebDAV listing failed (${response.code})")
            listedBackups(folder, hrefsFromListing(folder.toString(), readBounded(response).decodeToString()))
        }
    }

    suspend fun download(connectionId: String, serverUrl: String, name: String): ByteArray = call(connectionId) {
        require(backupFileName.matches(name))
        val folder = backupFolder(serverUrl)
        execute(folder, Request.Builder().url(folder.newBuilder().addPathSegment(name).build()).get().build()).use {
            if (!it.isSuccessful) throw IOException("WebDAV download failed (${it.code})")
            readBounded(it)
        }
    }

    private suspend fun <T> call(connectionId: String, block: suspend () -> T): T =
        withContext(Dispatchers.IO + ConnectionScope.asContextElement(connectionId)) { block() }

    private fun execute(origin: HttpUrl, request: Request): Response {
        require(sameOrigin(origin, request.url))
        val response = client.newCall(request).execute()
        if (!sameOrigin(origin, response.request.url) || response.isRedirect) {
            response.close()
            throw IOException("WebDAV backup refused a redirect")
        }
        return response
    }

    private fun readBounded(response: Response): ByteArray {
        val body = response.body ?: throw IOException("Empty WebDAV response")
        val output = ByteArrayOutputStream()
        body.byteStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (output.size() + count > SettingsTransferWire.maxBytes) throw IOException("WebDAV response too large")
                output.write(buffer, 0, count)
            }
        }
        return output.toByteArray()
    }

    companion object {
        private const val FOLDER = "Enve Backups"
        private val stamp = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HHmmss'Z'")
        internal val backupFileName = Regex("""Enve-Backup_([A-Za-z0-9-]{1,65})_(\d{4}-\d{2}-\d{2}T\d{6}Z)\.json""")

        internal fun backupFolder(serverUrl: String): HttpUrl {
            val base = serverUrl.trim().toHttpUrl()
            require(base.username.isEmpty() && base.password.isEmpty())
            return base.newBuilder().query(null).fragment(null).addPathSegment(FOLDER).addPathSegment("").build()
        }

        internal fun fileName(deviceId: String, atMillis: Long): String {
            require(deviceId.matches(Regex("[a-z0-9]{1,32}")))
            return "Enve-Backup_Android-${deviceId}_${stamp.format(LocalDateTime.ofInstant(Instant.ofEpochMilli(atMillis), ZoneOffset.UTC))}.json"
        }

        internal fun createdAt(name: String): Long? = backupFileName.matchEntire(name)?.let {
            runCatching { LocalDateTime.parse(it.groupValues[2], stamp).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()
        }

        internal fun sameOrigin(a: HttpUrl, b: HttpUrl): Boolean = a.scheme == b.scheme && a.host == b.host && a.port == b.port

        internal fun listedBackups(folder: HttpUrl, hrefs: List<String>): List<WebDavBackupFile> = hrefs
            .mapNotNull { runCatching { it.toHttpUrl() }.getOrNull() }
            .filter { sameOrigin(folder, it) }
            .filter { it.pathSegments.dropLast(1) == folder.pathSegments.dropLast(1) }
            .mapNotNull { url -> url.pathSegments.last().let { name -> createdAt(name)?.let { WebDavBackupFile(name, it) } } }
            .distinctBy { it.name }
            .sortedByDescending { it.createdAtMillis }

        internal fun isDue(automatic: Boolean, onWifi: Boolean, lastAttemptDay: String?, today: String): Boolean =
            automatic && onWifi && lastAttemptDay != today
    }
}
