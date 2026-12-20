package com.enve.app.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException
import java.net.URI
import java.util.IdentityHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min

@OptIn(UnstableApi::class)
class SpeakerRelayTest {
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .followRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    @After
    fun tearDown() {
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }

    @Test
    fun spedUpAudioServesDecodedSamplesAfterASeek() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val factory = DefaultDataSource.Factory(context)
        val uri = Uri.parse("asset:///ambient/ambient-rainfall.mp3")
        val wav = SpeakerWav(factory, uri, 1.5f)
        val duration = wav.durationMs()
        assertTrue(duration > 10_000)
        SpeakerRelay(factory, "127.0.0.1").use { relay ->
            relay.start()
            val url = relay.register(uri, "audio/wav", dataSource = DataSource.Factory { wav.open(5_000, duration) })
            val start = SPEAKER_WAV_HEADER_SIZE + SPEAKER_WAV_BYTE_RATE
            val request = Request.Builder().url(url).header("Range", "bytes=$start-${start + 8191}").build()
            client.newCall(request).execute().use { response ->
                assertEquals(206, response.code)
                val samples = checkNotNull(response.body).bytes()
                assertEquals(8192, samples.size)
                assertTrue(samples.any { it != 0.toByte() })
            }
        }
    }

    @Test
    fun ipv4ValidationAndPeerMatching() {
        assertEquals("192.168.1.42", requireRendererIpv4("192.168.1.42").hostAddress)
        assertEquals("127.0.0.1", requireRendererIpv4(" 127.0.0.1 ").hostAddress)

        val invalidHosts = listOf(
            "",
            "   ",
            "speaker.local",
            "::1",
            "0.0.0.0",
            "224.0.0.1",
            "255.255.255.255",
            "010.0.0.1",
            "192.168.1.256",
            "192.168.1",
            "192.168.1.1:1400",
        )
        for (invalid in invalidHosts) {
            try {
                requireRendererIpv4(invalid)
                fail("Expected IllegalArgumentException for $invalid")
            } catch (_: IllegalArgumentException) {
            }
        }

        val allowed = requireRendererIpv4("192.168.1.50")
        assertTrue(isAllowedPeer("192.168.1.50", allowed))
        assertTrue(isAllowedPeer("::ffff:192.168.1.50", allowed))
        assertTrue(isAllowedPeer("/192.168.1.50", allowed))
        assertFalse(isAllowedPeer("192.168.1.51", allowed))
        assertFalse(isAllowedPeer("127.0.0.1", allowed))
        assertFalse(isAllowedPeer(null, allowed))
        assertFalse(isAllowedPeer("", allowed))
        assertFalse(isAllowedPeer("::1", allowed))
    }

    @Test
    fun mimeNormalizationExtensionAndDlnaHeaders() {
        assertEquals("audio/mp4", normalizeRelayMime("Audio/MP4; codecs=mp4a.40.2", artwork = false))
        assertEquals("m4a", extensionForMime("audio/mp4; codecs=mp4a.40.2", artwork = false))
        assertEquals("mp3", extensionForMime("audio/mpeg", artwork = false))
        assertEquals("m4b", extensionForMime("audio/x-m4b", artwork = false))
        assertEquals("flac", extensionForMime("audio/flac", artwork = false))
        assertEquals("ogg", extensionForMime("audio/ogg", artwork = false))
        assertEquals("opus", extensionForMime("audio/opus", artwork = false))
        assertEquals("jpg", extensionForMime("image/jpeg", artwork = true))
        assertEquals("png", extensionForMime("image/png", artwork = true))
        assertEquals("webp", extensionForMime("image/webp", artwork = true))

        assertEquals("application/octet-stream", normalizeRelayMime("audio/mpeg\r\nX-Injected: 1", artwork = false))
        assertEquals("image/jpeg", normalizeRelayMime("  ", artwork = true))
        assertEquals("bin", extensionForMime("application/octet-stream", artwork = false))

        assertEquals("Streaming", dlnaTransferMode(artwork = false))
        assertEquals("Interactive", dlnaTransferMode(artwork = true))
        assertEquals(
            "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000",
            dlnaContentFeatures(artwork = false, seekable = true),
        )
        assertEquals(
            "DLNA.ORG_OP=00;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01500000000000000000000000000000",
            dlnaContentFeatures(artwork = false, seekable = false),
        )
        assertEquals(
            "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=00D00000000000000000000000000000",
            dlnaContentFeatures(artwork = true, seekable = true),
        )
    }

    @Test
    fun extractTotalLengthHandlesHeadersAndLocalSources() {
        assertEquals(
            4096L,
            extractTotalLength(
                openedLength = 100L,
                responseHeaders = mapOf("Content-Range" to listOf("bytes 0-99/4096")),
                isPartialRequest = true,
            ),
        )
        assertEquals(
            2048L,
            extractTotalLength(
                openedLength = C.LENGTH_UNSET.toLong(),
                responseHeaders = mapOf("content-length" to listOf("2048")),
                isPartialRequest = false,
            ),
        )
        assertEquals(
            0L,
            extractTotalLength(
                openedLength = 0L,
                responseHeaders = emptyMap(),
                isPartialRequest = false,
            ),
        )
        assertEquals(
            C.LENGTH_UNSET.toLong(),
            extractTotalLength(
                openedLength = 0L,
                responseHeaders = mapOf("Server" to listOf("test")),
                isPartialRequest = false,
            ),
        )
    }

    @Test
    fun lifecycleValidationGuards() {
        val factory = RecordingDataSourceFactory()
        val uri = Uri.parse("https://private.example/secret-book.m4b?token=supersecret")

        val relay = SpeakerRelay(factory, "127.0.0.1")
        try {
            relay.register(uri, "audio/mp4")
            fail("Expected IllegalStateException before start")
        } catch (_: IllegalStateException) {
        }

        relay.start()
        relay.start()
        val url = relay.register(uri, "audio/mp4")
        assertTrue(url.startsWith("http://127.0.0.1:"))

        relay.close()
        relay.close()

        try {
            relay.register(uri, "audio/mp4")
            fail("Expected IllegalStateException after close")
        } catch (_: IllegalStateException) {
        }
        try {
            relay.start()
            fail("Expected IllegalStateException on start after close")
        } catch (_: IllegalStateException) {
        }
    }

    @Test
    fun opaqueUrlExtensionSlotReplacementAndNoSourceLeakage() {
        val audio1 = ByteArray(512) { (it and 0xFF).toByte() }
        val audio2 = ByteArray(256) { ((it * 3) and 0xFF).toByte() }
        val art1 = ByteArray(128) { ((it * 7) and 0xFF).toByte() }
        val art2 = ByteArray(64) { ((it * 11) and 0xFF).toByte() }

        val audioUri1 = Uri.parse("https://private-nas.lan/secret-folder/book1.m4b?token=abc123")
        val audioUri2 = Uri.parse("https://private-nas.lan/secret-folder/book2.mp3?token=def456")
        val artUri1 = Uri.parse("https://private-nas.lan/covers/cover1.jpg?token=ghi789")
        val artUri2 = Uri.parse("https://private-nas.lan/covers/cover2.png?token=jkl012")

        val factory = RecordingDataSourceFactory().apply {
            put(audioUri1, audio1)
            put(audioUri2, audio2)
            put(artUri1, art1)
            put(artUri2, art2)
        }

        SpeakerRelay(factory, "127.0.0.1").use { relay ->
            relay.start()
            val audioUrl1 = relay.register(audioUri1, "audio/mp4; codecs=mp4a.40.2")
            val artUrl1 = relay.register(artUri1, "image/jpeg", artwork = true)

            val parsedAudio1 = URI.create(audioUrl1)
            val audioParts1 = parsedAudio1.path.trim('/').split('/')
            assertEquals("http", parsedAudio1.scheme)
            assertEquals("127.0.0.1", parsedAudio1.host)
            assertTrue(parsedAudio1.port > 0)
            assertNull(parsedAudio1.query)
            assertEquals(2, audioParts1.size)
            assertEquals(32, audioParts1[0].length)
            assertTrue(audioParts1[1].matches(Regex("^[0-9a-f]{32}\\.m4a$")))
            assertFalse(audioUrl1.contains("private-nas"))
            assertFalse(audioUrl1.contains("secret-folder"))
            assertFalse(audioUrl1.contains("book1"))
            assertFalse(audioUrl1.contains("token"))

            val parsedArt1 = URI.create(artUrl1)
            val artParts1 = parsedArt1.path.trim('/').split('/')
            assertEquals(audioParts1[0], artParts1[0])
            assertTrue(artParts1[1].matches(Regex("^[0-9a-f]{32}\\.jpg$")))
            assertNotEquals(audioParts1[1], artParts1[1])

            get(audioUrl1).use { response ->
                assertEquals(200, response.code)
                assertEquals("audio/mp4", response.header("Content-Type"))
                assertEquals("512", response.header("Content-Length"))
                assertEquals("bytes", response.header("Accept-Ranges"))
                assertEquals("Streaming", response.header("transferMode.dlna.org"))
                assertEquals(
                    "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000",
                    response.header("contentFeatures.dlna.org"),
                )
                assertEquals("no-store", response.header("Cache-Control"))
                assertArrayEquals(audio1, response.body?.bytes())
            }

            get(artUrl1).use { response ->
                assertEquals(200, response.code)
                assertEquals("image/jpeg", response.header("Content-Type"))
                assertEquals("128", response.header("Content-Length"))
                assertEquals("Interactive", response.header("transferMode.dlna.org"))
                assertEquals(
                    "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=00D00000000000000000000000000000",
                    response.header("contentFeatures.dlna.org"),
                )
                assertArrayEquals(art1, response.body?.bytes())
            }

            val audioUrl2 = relay.register(audioUri2, "audio/mpeg")
            assertTrue(URI.create(audioUrl2).path.endsWith(".mp3"))

            get(audioUrl1).use { response ->
                assertEquals(404, response.code)
            }
            get(audioUrl2).use { response ->
                assertEquals(200, response.code)
                assertEquals("audio/mpeg", response.header("Content-Type"))
                assertArrayEquals(audio2, response.body?.bytes())
            }
            get(artUrl1).use { response ->
                assertEquals(200, response.code)
                assertArrayEquals(art1, response.body?.bytes())
            }

            val artUrl2 = relay.register(artUri2, "image/png", artwork = true)
            assertTrue(URI.create(artUrl2).path.endsWith(".png"))

            get(artUrl1).use { response ->
                assertEquals(404, response.code)
            }
            get(artUrl2).use { response ->
                assertEquals(200, response.code)
                assertEquals("image/png", response.header("Content-Type"))
                assertArrayEquals(art2, response.body?.bytes())
            }
            get(audioUrl2).use { response ->
                assertEquals(200, response.code)
                assertArrayEquals(audio2, response.body?.bytes())
            }
        }

        assertEquals(0, factory.openSourceCount())
    }

    @Test
    fun headGetRangeSeekAndUnsatisfiableRanges() {
        val payload = ByteArray(1000) { ((it * 13 + 7) and 0xFF).toByte() }
        val uri = Uri.parse("https://example.invalid/audiobook.mp3")
        val factory = RecordingDataSourceFactory().apply {
            put(uri, payload)
        }

        SpeakerRelay(factory, "127.0.0.1").use { relay ->
            relay.start()
            val url = relay.register(uri, "audio/mpeg")

            head(url).use { response ->
                assertEquals(200, response.code)
                assertEquals("audio/mpeg", response.header("Content-Type"))
                assertEquals("1000", response.header("Content-Length"))
                assertEquals("bytes", response.header("Accept-Ranges"))
                assertEquals("Streaming", response.header("transferMode.dlna.org"))
                assertEquals(0, response.body?.bytes()?.size ?: 0)
            }

            head(url, range = "bytes=100-199").use { response ->
                assertEquals(206, response.code)
                assertEquals("100", response.header("Content-Length"))
                assertEquals("bytes 100-199/1000", response.header("Content-Range"))
                assertEquals(0, response.body?.bytes()?.size ?: 0)
            }

            get(url, range = "bytes=100-249").use { response ->
                assertEquals(206, response.code)
                assertEquals("150", response.header("Content-Length"))
                assertEquals("bytes 100-249/1000", response.header("Content-Range"))
                assertEquals("bytes", response.header("Accept-Ranges"))
                assertArrayEquals(payload.copyOfRange(100, 250), response.body?.bytes())
            }

            get(url, range = "bytes=900-").use { response ->
                assertEquals(206, response.code)
                assertEquals("100", response.header("Content-Length"))
                assertEquals("bytes 900-999/1000", response.header("Content-Range"))
                assertArrayEquals(payload.copyOfRange(900, 1000), response.body?.bytes())
            }

            get(url, range = "bytes=-64").use { response ->
                assertEquals(206, response.code)
                assertEquals("64", response.header("Content-Length"))
                assertEquals("bytes 936-999/1000", response.header("Content-Range"))
                assertArrayEquals(payload.copyOfRange(936, 1000), response.body?.bytes())
            }

            get(url, range = "bytes=950-5000").use { response ->
                assertEquals(206, response.code)
                assertEquals("50", response.header("Content-Length"))
                assertEquals("bytes 950-999/1000", response.header("Content-Range"))
                assertArrayEquals(payload.copyOfRange(950, 1000), response.body?.bytes())
            }

            get(url, range = "bytes=1000-1500").use { response ->
                assertEquals(416, response.code)
                assertEquals("bytes */1000", response.header("Content-Range"))
                assertEquals("bytes", response.header("Accept-Ranges"))
            }
        }

        assertEquals(0, factory.openSourceCount())
    }

    @Test
    fun headFallsBackToGetWhenUpstreamRejectsHead() {
        val payload = ByteArray(320) { it.toByte() }
        val uri = Uri.parse("https://example.invalid/no-head.flac")
        val factory = RecordingDataSourceFactory(rejectHead = true).apply {
            put(uri, payload)
        }

        SpeakerRelay(factory, "127.0.0.1").use { relay ->
            relay.start()
            val url = relay.register(uri, "audio/flac")

            head(url).use { response ->
                assertEquals(200, response.code)
                assertEquals("320", response.header("Content-Length"))
                assertEquals("audio/flac", response.header("Content-Type"))
            }

            get(url, range = "bytes=10-19").use { response ->
                assertEquals(206, response.code)
                assertEquals("10", response.header("Content-Length"))
                assertEquals("bytes 10-19/320", response.header("Content-Range"))
                assertArrayEquals(payload.copyOfRange(10, 20), response.body?.bytes())
            }
        }

        assertEquals(0, factory.openSourceCount())
    }

    @Test
    fun unknownLengthStreamServesChunkedAndNonSeekableDlna() {
        val payload = ByteArray(300) { ((it * 5) and 0xFF).toByte() }
        val uri = Uri.parse("https://example.invalid/live-transcode.mp3")
        val factory = RecordingDataSourceFactory(reportUnknownLength = true).apply {
            put(uri, payload)
        }

        SpeakerRelay(factory, "127.0.0.1").use { relay ->
            relay.start()
            val url = relay.register(uri, "audio/mpeg")

            get(url).use { response ->
                assertEquals(200, response.code)
                assertEquals("none", response.header("Accept-Ranges"))
                assertEquals(
                    "DLNA.ORG_OP=00;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01500000000000000000000000000000",
                    response.header("contentFeatures.dlna.org"),
                )
                assertArrayEquals(payload, response.body?.bytes())
            }
        }

        assertEquals(0, factory.openSourceCount())
    }

    @Test
    fun rejectsUnsupportedMethodsInvalidTokensAndErrorDetailsStayGeneric() {
        val missingUri = Uri.parse("file:///data/user/0/com.enve.app/files/private.m4b")
        val failingUri = Uri.parse("https://secret-host.internal/stream?token=xyz")
        val factory = RecordingDataSourceFactory().apply {
            putFailure(missingUri, FileNotFoundException("/data/user/0/com.enve.app/files/private.m4b"))
            putFailure(failingUri, IOException("failed connecting to secret-host.internal?token=xyz"))
        }

        SpeakerRelay(factory, "127.0.0.1").use { relay ->
            relay.start()
            val missingUrl = relay.register(missingUri, "audio/mp4")

            val postRequest = Request.Builder()
                .url(missingUrl)
                .post("x".toRequestBody("text/plain".toMediaType()))
                .build()
            client.newCall(postRequest).execute().use { response ->
                assertEquals(405, response.code)
                assertEquals("GET, HEAD", response.header("Allow"))
            }

            val parsed = URI.create(missingUrl)
            val segments = parsed.path.trim('/').split('/')
            val badSessionUrl = "http://${parsed.host}:${parsed.port}/00000000000000000000000000000000/${segments[1]}"
            get(badSessionUrl).use { response ->
                assertEquals(403, response.code)
            }

            val extraPathUrl = "$missingUrl/extra"
            get(extraPathUrl).use { response ->
                assertEquals(403, response.code)
            }

            get(missingUrl).use { response ->
                assertEquals(404, response.code)
                val body = response.body?.string().orEmpty()
                assertFalse(body.contains("private.m4b"))
                assertFalse(body.contains("/data/user"))
            }

            val failingUrl = relay.register(failingUri, "audio/mpeg")
            get(failingUrl).use { response ->
                assertEquals(502, response.code)
                val body = response.body?.string().orEmpty()
                assertEquals("Bad Gateway", body)
                assertFalse(body.contains("secret-host"))
                assertFalse(body.contains("token"))
            }
        }

        assertEquals(0, factory.openSourceCount())
    }

    @Test
    fun rejectsRequestsFromNonMatchingHostEvenWithSpoofedHeaders() {
        val acquireCalls = AtomicInteger(0)
        val uri = Uri.parse("https://example.invalid/book.mp3")
        val entry = SpeakerRelayEntry(
            factory = RecordingDataSourceFactory(),
            token = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            extension = "mp3",
            uri = uri,
            mime = "audio/mpeg",
            artwork = false,
        )
        val session = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        val server = SpeakerRelayServer(
            boundIp = "127.0.0.1",
            allowedHost = requireRendererIpv4("192.168.1.50"),
            sessionTokenProvider = { session },
            slotLookup = { segment -> if (segment == entry.fileSegment) entry else null },
            isClosed = { false },
            sourceAcquirer = {
                acquireCalls.incrementAndGet()
                null
            },
        )
        server.start(5_000, true)
        try {
            val url = "http://127.0.0.1:${server.listeningPort}/$session/${entry.fileSegment}"
            val request = Request.Builder()
                .url(url)
                .header("Remote-Addr", "192.168.1.50")
                .header("Http-Client-Ip", "192.168.1.50")
                .header("X-Forwarded-For", "192.168.1.50")
                .build()
            client.newCall(request).execute().use { response ->
                assertEquals(403, response.code)
            }
            assertEquals(0, acquireCalls.get())
        } finally {
            server.stop()
        }
    }

    @Test
    fun closeTerminatesActiveStreamingSources() {
        val firstChunkRead = CountDownLatch(1)
        val sourceClosed = CountDownLatch(1)
        val blockingSource = BlockingDataSource(
            firstChunk = ByteArray(16 * 1024) { 0x2A },
            totalLength = 1024L * 1024L,
            onFirstChunkServed = { firstChunkRead.countDown() },
            onClosed = { sourceClosed.countDown() },
        )
        val uri = Uri.parse("https://example.invalid/long-book.m4b")
        val relay = SpeakerRelay(DataSource.Factory { blockingSource }, "127.0.0.1")
        relay.start()
        val url = relay.register(uri, "audio/mp4")

        val readerDone = CountDownLatch(1)
        val readerThread = Thread {
            try {
                get(url).use { response ->
                    val input = response.body?.byteStream() ?: return@use
                    val buffer = ByteArray(4096)
                    while (input.read(buffer) != -1) {
                        continue
                    }
                }
            } catch (_: Exception) {
            } finally {
                readerDone.countDown()
            }
        }
        readerThread.isDaemon = true
        readerThread.start()

        assertTrue(firstChunkRead.await(5, TimeUnit.SECONDS))
        relay.close()

        assertTrue(sourceClosed.await(5, TimeUnit.SECONDS))
        assertTrue(readerDone.await(5, TimeUnit.SECONDS))
        assertTrue(blockingSource.isClosed())
    }

    private fun get(url: String, range: String? = null) = client.newCall(
        Request.Builder()
            .url(url)
            .apply { if (range != null) header("Range", range) }
            .build(),
    ).execute()

    private fun head(url: String, range: String? = null) = client.newCall(
        Request.Builder()
            .url(url)
            .head()
            .apply { if (range != null) header("Range", range) }
            .build(),
    ).execute()

    private class RecordingDataSourceFactory(
        private val rejectHead: Boolean = false,
        private val reportUnknownLength: Boolean = false,
    ) : DataSource.Factory {
        private val payloads = IdentityHashMap<Uri, ByteArray>()
        private val failures = IdentityHashMap<Uri, Exception>()
        private val created = CopyOnWriteArrayList<MemoryDataSource>()

        fun put(uri: Uri, bytes: ByteArray) {
            payloads[uri] = bytes
        }

        fun putFailure(uri: Uri, error: Exception) {
            failures[uri] = error
        }

        fun openSourceCount(): Int = created.count { it.isOpen }

        override fun createDataSource(): DataSource =
            MemoryDataSource(
                payloads = payloads,
                failures = failures,
                rejectHead = rejectHead,
                reportUnknownLength = reportUnknownLength,
            ).also { created.add(it) }
    }

    private class MemoryDataSource(
        private val payloads: IdentityHashMap<Uri, ByteArray>,
        private val failures: IdentityHashMap<Uri, Exception>,
        private val rejectHead: Boolean,
        private val reportUnknownLength: Boolean,
    ) : DataSource {
        private var currentUri: Uri? = null
        private var data: ByteArray = ByteArray(0)
        private var position: Int = 0
        private var remaining: Int = 0

        @Volatile
        var isOpen: Boolean = false
            private set

        override fun addTransferListener(transferListener: TransferListener) = Unit

        override fun open(dataSpec: DataSpec): Long {
            failures[dataSpec.uri]?.let { throw it }
            if (rejectHead && dataSpec.httpMethod == DataSpec.HTTP_METHOD_HEAD) {
                throw HttpDataSource.InvalidResponseCodeException(
                    405,
                    "Method Not Allowed",
                    null,
                    emptyMap(),
                    dataSpec,
                    ByteArray(0),
                )
            }
            val bytes = payloads[dataSpec.uri] ?: throw FileNotFoundException("Missing test URI")
            currentUri = dataSpec.uri
            data = bytes
            val start = dataSpec.position.toInt()
            if (start < 0 || start > bytes.size) {
                throw IOException("Invalid position")
            }
            position = start
            val available = bytes.size - start
            remaining = if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
                available
            } else {
                min(available.toLong(), dataSpec.length).toInt()
            }
            isOpen = true
            return if (reportUnknownLength) C.LENGTH_UNSET.toLong() else remaining.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (remaining <= 0) return C.RESULT_END_OF_INPUT
            val count = min(length, remaining)
            System.arraycopy(data, position, buffer, offset, count)
            position += count
            remaining -= count
            return count
        }

        override fun getUri(): Uri? = currentUri

        override fun close() {
            isOpen = false
        }
    }

    private class BlockingDataSource(
        private val firstChunk: ByteArray,
        private val totalLength: Long,
        private val onFirstChunkServed: () -> Unit,
        private val onClosed: () -> Unit,
    ) : DataSource {
        private var currentUri: Uri? = null
        private var servedFirstChunk = false
        private val closedFlag = AtomicBoolean(false)
        private val closeLatch = CountDownLatch(1)

        fun isClosed(): Boolean = closedFlag.get()

        override fun addTransferListener(transferListener: TransferListener) = Unit

        override fun open(dataSpec: DataSpec): Long {
            currentUri = dataSpec.uri
            return totalLength
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (!servedFirstChunk) {
                servedFirstChunk = true
                val count = min(length, firstChunk.size)
                System.arraycopy(firstChunk, 0, buffer, offset, count)
                onFirstChunkServed()
                return count
            }
            try {
                closeLatch.await(10, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
            }
            throw IOException("Stream closed")
        }

        override fun getUri(): Uri? = currentUri

        override fun close() {
            if (closedFlag.compareAndSet(false, true)) {
                closeLatch.countDown()
                onClosed()
            }
        }
    }
}
