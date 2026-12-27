package com.enve.app.webimport

import com.enve.app.webimport.WebStoryImportException.Reason
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Authenticator
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

internal data class WebStoryLimits(
    val maxPageBytes: Long = 6L * 1024 * 1024,
    val maxDownloadBytes: Long = 200L * 1024 * 1024,
    val maxTotalBytes: Long = 320L * 1024 * 1024,
    val maxResponses: Int = 2_200,
    val maxRedirects: Int = 5,
    val maxIndexPages: Int = 50,
    val maxChapters: Int = 2_000,
    val maxEpubBytes: Long = 256L * 1024 * 1024,
)

internal class WebFetchBudget(private val limits: WebStoryLimits) {
    private var responses = 0
    private var bytes = 0L

    fun countResponse() {
        if (++responses > limits.maxResponses) throw WebStoryImportException(Reason.STORY_TOO_LARGE)
    }

    fun countBytes(count: Int) {
        bytes += count
        if (bytes > limits.maxTotalBytes) throw WebStoryImportException(Reason.STORY_TOO_LARGE)
    }
}

internal sealed interface WebFetched {
    val url: HttpUrl

    class Html(override val url: HttpUrl, val document: Document) : WebFetched
    class Feed(override val url: HttpUrl, val xml: String) : WebFetched
    class Text(override val url: HttpUrl, val text: String) : WebFetched
    class Ebook(override val url: HttpUrl, val file: File, val format: WebStoryFileFormat) : WebFetched
}

internal sealed interface WebFeedFetch {
    data object NotModified : WebFeedFetch
    class Body(val url: HttpUrl, val xml: String, val etag: String?) : WebFeedFetch
}

internal class WebImage(val format: WebStoryImageFormat, val bytes: ByteArray)

internal class WebPageFetcher(
    private val client: OkHttpClient,
    private val limits: WebStoryLimits,
) {

    suspend fun fetchDocument(url: HttpUrl, budget: WebFetchBudget, origin: HttpUrl?): WebFetched.Html =
        fetch(url, budget, origin, downloadDir = null) as? WebFetched.Html
            ?: throw WebStoryImportException(Reason.UNSUPPORTED)

    suspend fun fetchEntry(url: HttpUrl, budget: WebFetchBudget, downloadDir: File): WebFetched =
        fetch(url, budget, origin = null, downloadDir = downloadDir)

    suspend fun fetchFeed(url: HttpUrl, budget: WebFetchBudget, origin: HttpUrl?, etag: String?): WebFeedFetch {
        val headers = buildMap {
            put("Accept", FEED_ACCEPT)
            etag?.let { put("If-None-Match", it) }
        }
        return follow(url, budget, origin, headers) { response ->
            if (response.code == 304 && etag != null) return@follow WebFeedFetch.NotModified
            ensureSuccess(response)
            val body = response.body ?: throw WebStoryImportException(Reason.FEED_UNREADABLE)
            val type = body.contentType()
            if (type != null && !type.isFeed()) throw WebStoryImportException(Reason.FEED_UNREADABLE)
            val text = readBounded(body, budget).toString(type?.charset() ?: Charsets.UTF_8)
            WebFeedFetch.Body(response.request.url, text, response.header("ETag")?.takeIf { it.length <= MAX_ETAG_LENGTH })
        }
    }

    suspend fun fetchImage(url: HttpUrl, budget: WebFetchBudget, maxBytes: Long): WebImage =
        follow(url, budget, origin = null, mapOf("Accept" to IMAGE_ACCEPT)) { response ->
            ensureSuccess(response)
            val body = response.body ?: throw WebStoryImportException(Reason.UNSUPPORTED)
            val output = ByteArrayOutputStream()
            copyBounded(body, output, maxBytes, budget)
            val bytes = output.toByteArray()
            val format = WebStoryImageFormat.detect(bytes.copyOf(minOf(bytes.size, WebStoryImageFormat.HEADER_LENGTH)))
                ?: throw WebStoryImportException(Reason.UNSUPPORTED)
            WebImage(format, bytes)
        }

    private suspend fun fetch(start: HttpUrl, budget: WebFetchBudget, origin: HttpUrl?, downloadDir: File?): WebFetched {
        if (origin != null && !WebStoryUrls.sameOrigin(origin, start)) throw WebStoryImportException(Reason.OFF_ORIGIN)
        val pages = coroutineContext[WebImportRun]?.pages?.takeIf {
            client.cookieJar === CookieJar.NO_COOKIES && client.authenticator === Authenticator.NONE &&
                client.interceptors.isEmpty() && client.networkInterceptors.isEmpty()
        }
        pages?.load(start, limits.maxPageBytes)?.let { bytes ->
            coroutineContext.ensureActive()
            budget.countResponse()
            budget.countBytes(bytes.size)
            return WebFetched.Html(start, Jsoup.parse(ByteArrayInputStream(bytes), null, start.toString()))
        }
        return follow(start, budget, origin, emptyMap()) { response ->
            ensureSuccess(response)
            read(response, budget, downloadDir, pages?.takeIf { response.request.url == start })
        }
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T : Any> follow(
        start: HttpUrl,
        budget: WebFetchBudget,
        origin: HttpUrl?,
        headers: Map<String, String>,
        handle: suspend (Response) -> T,
    ): T {
        var url = start
        var redirects = 0
        var retries = 0
        val run = coroutineContext[WebImportRun]?.takeIf { headers.isEmpty() }
        while (redirects <= limits.maxRedirects) {
            if (origin != null && !WebStoryUrls.sameOrigin(origin, url)) throw WebStoryImportException(Reason.OFF_ORIGIN)
            budget.countResponse()
            val outcome: Any = execute(url, headers) { response ->
                if (response.code == 429 && run != null && !response.header("cf-mitigated").equals("challenge", true)) {
                    run.retrySeconds(url, response.header("Retry-After"), retries++)
                        ?: throw WebStoryImportException(Reason.RATE_LIMITED)
                } else if (response.isRedirect) {
                    if (url.host == "archiveofourown.org") throw WebStoryImportException(Reason.ACCESS_DENIED)
                    response.header("Location")?.let { response.request.url.resolve(it) }
                        ?.let(WebStoryUrls::withoutFragment)
                        ?: throw WebStoryImportException(Reason.UNSUPPORTED)
                } else {
                    Handled(handle(response))
                }
            }
            when (outcome) {
                is Handled<*> -> return outcome.value as T
                is HttpUrl -> {
                    redirects++
                    url = outcome
                }
                is Int -> checkNotNull(run).pause(outcome)
            }
        }
        throw WebStoryImportException(Reason.SERVER_ERROR)
    }

    private class Handled<T>(val value: T)

    private suspend fun read(
        response: Response,
        budget: WebFetchBudget,
        downloadDir: File?,
        pages: WebStoryPageCache?,
    ): WebFetched {
        val body = response.body ?: throw WebStoryImportException(Reason.NO_CONTENT)
        val url = response.request.url
        val type = body.contentType()
        val format = WebStoryFileFormat.detect(type?.mediaTypeName(), url)
        return when {
            format != null && downloadDir != null -> WebFetched.Ebook(url, download(body, url, budget, downloadDir, format), format)
            type == null || type.isHtml() -> {
                val bytes = readBounded(body, budget)
                val charset = type?.charset()
                val document = Jsoup.parse(ByteArrayInputStream(bytes), charset?.name(), url.toString())
                if (charset == null || charset == Charsets.UTF_8) pages?.save(url, response, bytes)
                WebFetched.Html(url, document)
            }
            type.isFeed() && downloadDir != null ->
                WebFetched.Feed(url, readBounded(body, budget).toString(type.charset() ?: Charsets.UTF_8))
            type.type == "text" && type.subtype == "plain" && downloadDir != null ->
                WebFetched.Text(url, readBounded(body, budget).toString(type.charset() ?: Charsets.UTF_8))
            else -> throw WebStoryImportException(Reason.UNSUPPORTED)
        }
    }

    private suspend fun readBounded(body: ResponseBody, budget: WebFetchBudget): ByteArray {
        val output = ByteArrayOutputStream()
        copyBounded(body, output, limits.maxPageBytes, budget)
        return output.toByteArray()
    }

    private suspend fun download(
        body: ResponseBody,
        url: HttpUrl,
        budget: WebFetchBudget,
        directory: File,
        format: WebStoryFileFormat,
    ): File {
        directory.mkdirs()
        val baseName = url.pathSegments.lastOrNull().orEmpty()
            .substringBeforeLast('.')
            .replace(unsafeFileNameChars, "_")
            .trim('_', '.', ' ')
            .take(MAX_FILE_NAME_LENGTH)
            .ifEmpty { "book" }
        val file = File(directory, "$baseName.${format.extension}")
        try {
            FileOutputStream(file).use { copyBounded(body, it, limits.maxDownloadBytes, budget) }
            val header = ByteArray(format.headerLength)
            val read = file.inputStream().use { it.read(header) }
            if (read < header.size || !format.matches(header)) throw WebStoryImportException(Reason.UNSUPPORTED)
            return file
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
    }

    private suspend fun copyBounded(body: ResponseBody, output: OutputStream, limit: Long, budget: WebFetchBudget) {
        if (body.contentLength() > limit) throw WebStoryImportException(Reason.TOO_LARGE)
        val input = body.byteStream()
        val buffer = ByteArray(READ_CHUNK_BYTES)
        var total = 0L
        while (true) {
            coroutineContext.ensureActive()
            val count = input.read(buffer)
            if (count == -1) break
            total += count
            if (total > limit) throw WebStoryImportException(Reason.TOO_LARGE)
            budget.countBytes(count)
            output.write(buffer, 0, count)
        }
    }

    private suspend fun <T> execute(url: HttpUrl, headers: Map<String, String>, handle: suspend (Response) -> T): T = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", ACCEPT)
        headers.forEach { (name, value) -> request.header(name, value) }
        val call = client.newCall(request.build())
        val canceller = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            call.execute().use { handle(it) }
        } catch (e: IOException) {
            ensureActive()
            throw WebStoryImportException(Reason.NETWORK, cause = e)
        } finally {
            canceller.cancel()
        }
    }

    private fun ensureSuccess(response: Response) {
        if (response.isSuccessful) return
        val challenged = response.header("cf-mitigated").equals("challenge", ignoreCase = true) ||
            response.code in setOf(403, 503) && response.header("Server").orEmpty().contains("cloudflare", ignoreCase = true)
        val reason = when {
            challenged -> Reason.BROWSER_CHECK
            response.code == 401 || response.code == 403 -> Reason.ACCESS_DENIED
            response.code == 404 || response.code == 410 -> Reason.NOT_FOUND
            response.code == 429 -> Reason.RATE_LIMITED
            else -> Reason.SERVER_ERROR
        }
        throw WebStoryImportException(reason)
    }

    private fun MediaType.mediaTypeName() = "$type/$subtype".lowercase()

    private fun MediaType.isHtml() =
        type == "text" && subtype == "html" || type == "application" && subtype == "xhtml+xml"

    private fun MediaType.isFeed() =
        subtype in setOf("rss+xml", "atom+xml", "xml", "rdf+xml") && (type == "application" || type == "text")

    companion object {
        private const val READ_CHUNK_BYTES = 64 * 1024
        private const val MAX_ETAG_LENGTH = 256
        private const val FEED_ACCEPT = "application/rss+xml,application/atom+xml,application/xml;q=0.9,text/xml;q=0.8"
        private const val IMAGE_ACCEPT = "image/jpeg,image/png,image/webp,image/gif;q=0.8"
        private const val MAX_FILE_NAME_LENGTH = 80
        private val unsafeFileNameChars = Regex("[^A-Za-z0-9 ._-]")
        private const val USER_AGENT = "EnveBookPlayer (Android; web story import)"
        private const val ACCEPT = "text/html,application/xhtml+xml,text/plain;q=0.9,application/epub+zip;q=0.8,*/*;q=0.1"

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(120, TimeUnit.SECONDS)
            .build()
    }
}
