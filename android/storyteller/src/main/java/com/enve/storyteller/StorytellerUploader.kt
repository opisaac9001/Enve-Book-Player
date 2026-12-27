package com.enve.storyteller

import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.remote.ConnectionScope
import com.enve.storyteller.api.StorytellerApi
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okio.BufferedSink
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.Body
import retrofit2.http.HTTP
import retrofit2.http.Header
import retrofit2.http.Headers
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Url

private interface StorytellerTusApi {
    @HTTP(method = "OPTIONS")
    suspend fun options(@Url path: String): Response<Unit>

    @Headers("Tus-Resumable: 1.0.0")
    @POST
    suspend fun create(
        @Url path: String,
        @Header("Upload-Length") size: Long,
        @Header("Upload-Metadata") metadata: String,
        @Body empty: RequestBody,
    ): Response<Unit>

    @Headers("Tus-Resumable: 1.0.0")
    @PATCH
    suspend fun append(@Url path: String, @Header("Upload-Offset") offset: Long, @Body chunk: RequestBody): Response<Unit>
}

private class UploadChunk(private val bytes: ByteArray, private val count: Int) : RequestBody() {
    override fun contentType() = if (count == 0) null else "application/offset+octet-stream".toMediaType()
    override fun contentLength() = count.toLong()
    override fun isOneShot() = true
    override fun writeTo(sink: BufferedSink) { sink.write(bytes, 0, count) }
}

class StorytellerUploader @Inject constructor(
    private val registry: ConnectionRegistry,
    private val client: OkHttpClient,
    private val retrofit: Retrofit,
) {
    suspend fun uploadAssets(
        connectionId: String,
        assets: List<StorytellerUploadAsset>,
        replacing: String? = null,
        expectedAccount: String? = null,
        progress: (Double) -> Unit = {},
    ): String = scoped(connectionId) { http ->
        val files = assets.toList()
        val plan = StorytellerUploadPlan(files, replacing)
        val access = http.create(StorytellerApi::class.java).access()
        val allowed = if (replacing == null) access.permissions.bookCreate else access.permissions.bookUpdate
        if (!allowed || expectedAccount != null && expectedAccount != access.userId) throw StorytellerUploadError(DENIED)
        val tus = http.create(StorytellerTusApi::class.java)
        val options = tus.options(plan.path).checked()
        if (options.headers()["Tus-Version"]?.split(',')?.none { it.trim() == "1.0.0" } != false) {
            throw StorytellerUploadError(UNSUPPORTED)
        }
        val maxSize = options.headers()["Tus-Max-Size"]?.toLongOrNull()
        if (maxSize != null && files.any { it.size > maxSize }) {
            throw StorytellerUploadError("One of the selected files exceeds the server upload limit.")
        }
        files.forEach { StorytellerUploadValidation.check(it) }
        val buffer = ByteArray(2 * 1024 * 1024)
        var completed = 0L
        progress(0.0)
        for (file in files) {
            currentCoroutineContext().ensureActive()
            file.open().use { stream ->
                val creation = tus.create(plan.path, file.size, plan.metadata(file), UploadChunk(buffer, 0)).checked()
                if (creation.code() != 201) throw StorytellerUploadError(UNSUPPORTED)
                val resource = plan.resource(creation.headers()["Location"], creation.raw().request.url.toUri())
                var offset = 0L
                while (offset < file.size) {
                    currentCoroutineContext().ensureActive()
                    val count = minOf(file.size - offset, buffer.size.toLong()).toInt()
                    runInterruptible { fillChunk(stream, buffer, count, offset + count == file.size) }
                    val result = tus.append(resource, offset, UploadChunk(buffer, count)).checked()
                    if (result.code() != 204 || result.headers()["Upload-Offset"]?.toLongOrNull() != offset + count) {
                        throw StorytellerUploadError("Storyteller did not confirm the uploaded bytes. Check the book before retrying.")
                    }
                    offset += count
                    completed += count
                    progress(completed.toDouble() / plan.total)
                }
            }
        }
        plan.bookId
    }

    private suspend fun <T> scoped(connectionId: String, action: suspend (Retrofit) -> T): T =
        withContext(Dispatchers.IO + ConnectionScope.asContextElement(connectionId)) {
            try {
                val connection = registry.connections.first().firstOrNull {
                    it.id == connectionId && it.enabled && it.source == BookSource.STORYTELLER && !it.needsReauth
                } ?: throw StorytellerUploadError("This Storyteller source is unavailable.")
                val pool = ConnectionPool()
                try {
                    action(pinnedClient(connection, pool))
                } finally {
                    pool.evictAll()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: StorytellerUploadError) {
                throw error
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                throw StorytellerUploadError("Could not complete the transfer. Check the files and Storyteller before retrying.")
            }
        }

    private fun pinnedClient(connection: ProviderConnection, pool: ConnectionPool): Retrofit {
        val expected = connection.serverUrl.toHttpUrlOrNull() ?: throw StorytellerUploadError("Invalid Storyteller URL.")
        val pinned = client.newBuilder().connectionPool(pool)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .authenticator(okhttp3.Authenticator.NONE)
            .readTimeout(5, TimeUnit.MINUTES)
            .addInterceptor { chain ->
                val actual = chain.request().url
                if (expected.scheme != actual.scheme || expected.host != actual.host || expected.port != actual.port ||
                    !actual.encodedPath.startsWith(expected.encodedPath.trimEnd('/') + "/api/v2/")
                ) throw IOException("Storyteller source changed")
                chain.proceed(chain.request())
            }.build()
        return retrofit.newBuilder().client(pinned).build()
    }

    private fun <T> Response<T>.checked(): Response<T> {
        if (isSuccessful) return this
        errorBody()?.close()
        throw StorytellerUploadError(
            when (code()) {
                401, 403 -> DENIED
                404, 405, 412, 501 -> UNSUPPORTED
                413 -> "The server refused the upload size."
                else -> "Storyteller rejected the transfer (HTTP ${code()}). Check the book before retrying."
            },
        )
    }

    companion object {
        private const val DENIED = "Storyteller has not granted permission for this upload."
        private const val UNSUPPORTED = "This Storyteller server does not support the requested upload."

        internal fun fillChunk(stream: InputStream, buffer: ByteArray, count: Int, last: Boolean) {
            var position = 0
            while (position < count) {
                val read = stream.read(buffer, position, count - position)
                if (read <= 0) throw StorytellerUploadError("The selected file ended early.")
                position += read
            }
            if (last && stream.read() != -1) throw StorytellerUploadError("The selected file changed during upload.")
        }
    }
}
