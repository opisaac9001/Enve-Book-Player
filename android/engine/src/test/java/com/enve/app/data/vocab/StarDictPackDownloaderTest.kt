package com.enve.app.data.vocab

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class StarDictPackDownloaderTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private val downloader = StarDictPackDownloader(OkHttpClient.Builder().followRedirects(false).build())
    private val payload = ByteArray(200_000) { (it % 251).toByte() }
    private val payloadSha = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private suspend fun download(
        sha: String = payloadSha,
        maxBytes: Long = 1_000_000,
        progress: MutableList<Float> = mutableListOf(),
    ) = downloader.download(
        url = server.url("/pack.tar.gz").toString(),
        expectedSha256 = sha,
        maxBytes = maxBytes,
        approximateBytes = payload.size.toLong(),
        destination = temp.root.resolve("pack.tar.gz"),
        onProgress = { progress += it },
    )

    private fun assertInstallFails(block: suspend () -> Unit) {
        try {
            runBlocking { block() }
            fail("Expected InstallException")
        } catch (expected: InstalledDictionariesStore.InstallException) {
        }
    }

    @Test
    fun downloadsVerifiedArchiveAndReportsMonotonicProgress() = runBlocking<Unit> {
        server.enqueue(MockResponse().setBody(Buffer().write(payload)))
        val progress = mutableListOf<Float>()

        download(progress = progress)

        assertArrayEquals(payload, temp.root.resolve("pack.tar.gz").readBytes())
        assertEquals(1f, progress.last())
        assertEquals(progress.sorted(), progress)
        assertTrue(progress.all { it in 0f..1f })
    }

    @Test
    fun acceptsUppercaseExpectedHash() = runBlocking<Unit> {
        server.enqueue(MockResponse().setBody(Buffer().write(payload)))
        download(sha = payloadSha.uppercase())
    }

    @Test
    fun rejectsHashMismatch() {
        server.enqueue(MockResponse().setBody(Buffer().write(payload)))
        assertInstallFails { download(sha = "0".repeat(64)) }
    }

    @Test
    fun rejectsDeclaredLengthOverLimit() {
        server.enqueue(MockResponse().setBody(Buffer().write(payload)))
        assertInstallFails { download(maxBytes = 1_000) }
    }

    @Test
    fun rejectsStreamedBodyOverLimit() {
        server.enqueue(MockResponse().setChunkedBody(Buffer().write(payload), 8_192))
        assertInstallFails { download(maxBytes = 50_000) }
    }

    @Test
    fun rejectsHttpError() {
        server.enqueue(MockResponse().setResponseCode(404))
        assertInstallFails { download() }
    }

    @Test
    fun doesNotFollowRedirects() {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/other").toString()))
        assertInstallFails { download() }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun cancellationPropagatesAndStopsTransfer() = runBlocking<Unit> {
        server.enqueue(
            MockResponse()
                .setBody(Buffer().write(payload))
                .throttleBody(1_024, 1, TimeUnit.SECONDS),
        )
        val started = CompletableDeferred<Unit>()
        var completionCause: Throwable? = null
        val job = launch(Dispatchers.Default) {
            downloader.download(
                url = server.url("/pack.tar.gz").toString(),
                expectedSha256 = payloadSha,
                maxBytes = 1_000_000,
                approximateBytes = payload.size.toLong(),
                destination = temp.root.resolve("slow.tar.gz"),
                onProgress = { started.complete(Unit) },
            )
        }
        job.invokeOnCompletion { completionCause = it }
        withTimeout(10_000) { started.await() }
        job.cancel()
        withTimeout(5_000) { job.join() }
        assertTrue(completionCause is CancellationException)
    }
}
