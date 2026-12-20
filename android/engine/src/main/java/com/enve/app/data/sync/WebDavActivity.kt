package com.enve.app.data.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

@Serializable
internal data class WebDavActivity(
    val version: Int,
    val media: String,
    val position: Position? = null,
    val marks: List<Mark>,
) {
    @Serializable
    data class Position(
        val updated: Long,
        val fraction: Double,
        val seconds: Double,
        val finished: Boolean,
        val locator: String? = null,
    )

    @Serializable
    data class Mark(
        val id: String,
        val kind: String,
        val updated: Long,
        val created: Long,
        val position: Double,
        val text: String,
        val note: String? = null,
        val locator: String? = null,
        val chapter: String? = null,
        val color: String? = null,
        val style: String? = null,
        val deleted: Boolean = false,
    )

    fun checked(): WebDavActivity {
        require(version == 1 && (media == "ebook" || media == "audio"))
        require(marks.size <= 10_000 && marks.distinctBy { it.id }.size == marks.size)
        position?.let { require(it.updated > 0 && it.fraction in 0.0..1.0 && it.seconds >= 0) }
        require(marks.all {
            it.id.length in 1..128 && it.created > 0 && it.updated > 0 && it.position >= 0 &&
                it.kind in setOf("bookmark", "highlight", "note") &&
                (if (media == "audio") it.kind == "bookmark" else it.position <= 1)
        })
        return this
    }

    fun merged(local: WebDavActivity): WebDavActivity {
        require(local.media == media)
        val combined = marks.associateByTo(mutableMapOf()) { it.id }
        for (item in local.marks) {
            val old = combined[item.id]
            if (old == null || item.updated > old.updated || (item.deleted && item.updated == old.updated)) {
                combined[item.id] = item
            }
        }
        return copy(
            position = local.position?.takeIf { it.updated > (position?.updated ?: 0) } ?: position,
            marks = combined.values.sortedBy { it.id },
        )
    }
}

internal fun activitySidecar(base: HttpUrl, book: HttpUrl): HttpUrl? {
    if (book.scheme != base.scheme || book.host != base.host || book.port != base.port ||
        book.username.isNotEmpty() || book.password.isNotEmpty() || book.query != null || book.fragment != null ||
        !book.encodedPath.startsWith(base.encodedPath.trimEnd('/') + "/") ||
        book.pathSegments.any { '/' in it || '\\' in it }
    ) return null
    val name = book.pathSegments.last().takeIf { it.isNotBlank() } ?: return null
    return book.newBuilder().setPathSegment(book.pathSegments.lastIndex, ".$name.enve.json").build()
}

internal class WebDavActivityTransport(client: OkHttpClient) {
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .callTimeout(12, TimeUnit.SECONDS).build()
    private val json = Json { encodeDefaults = true }
    private val limit = 4L * 1024 * 1024

    fun exchange(url: HttpUrl, local: WebDavActivity): WebDavActivity {
        local.checked()
        val request = Request.Builder().url(url).header("Accept", "application/json").header("Cache-Control", "no-cache").build()
        repeat(3) {
            val put = request.newBuilder()
            val merged = http.newCall(request).execute().use { response ->
                when (response.code) {
                    404 -> {
                        if (local.position == null && local.marks.isEmpty()) return local
                        put.header("If-None-Match", "*")
                        local
                    }
                    200 -> {
                        val source = requireNotNull(response.body).source()
                        require(!source.request(limit + 1))
                        val remote = json.decodeFromString<WebDavActivity>(source.readUtf8()).checked()
                        val combined = remote.merged(local)
                        if (remote == combined) return remote
                        val tag = response.header("ETag")?.takeIf { it.startsWith('"') && it.endsWith('"') }
                            ?: throw IOException("WebDAV activity requires a strong ETag for changes")
                        put.header("If-Match", tag)
                        combined
                    }
                    else -> throw IOException("WebDAV activity unavailable")
                }
            }
            val data = json.encodeToString(merged.checked()).encodeToByteArray()
            require(data.size <= limit)
            val upload = put.put(data.toRequestBody("application/json".toMediaType())).build()
            http.newCall(upload).execute().use { response ->
                if (response.isSuccessful) return merged
                if (response.code != 412) throw IOException("WebDAV write failed")
            }
        }
        throw IOException("WebDAV activity changed concurrently")
    }
}
