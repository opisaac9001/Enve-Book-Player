package com.enve.app.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min

@OptIn(UnstableApi::class)
internal class SpeakerRelay(
    private val factory: DataSource.Factory,
    private val host: String,
) : Closeable {
    private val allowedHost: Inet4Address = requireRendererIpv4(host)
    private val random = SecureRandom()
    private val stateLock = Any()
    private val closed = AtomicBoolean(false)
    private val audioSlot = AtomicReference<SpeakerRelayEntry?>(null)
    private val artworkSlot = AtomicReference<SpeakerRelayEntry?>(null)
    private val activeSources = ConcurrentHashMap.newKeySet<SpeakerRelaySource>()

    @Volatile private var sessionToken: String = ""
    private var boundIp: String? = null
    private var server: SpeakerRelayServer? = null

    fun start() {
        synchronized(stateLock) {
            check(!closed.get()) { "SpeakerRelay is closed" }
            if (server != null) return
            val localIp = resolveRouteIpv4(allowedHost).hostAddress
                ?: throw IOException("No local IPv4 route to renderer")
            val token = generateOpaqueToken(random)
            sessionToken = token
            val relayServer = SpeakerRelayServer(
                boundIp = localIp,
                allowedHost = allowedHost,
                sessionTokenProvider = { sessionToken },
                slotLookup = ::lookupEntry,
                isClosed = { closed.get() },
                sourceAcquirer = ::acquireSource,
            )
            try {
                relayServer.start(SOCKET_READ_TIMEOUT_MS, true)
            } catch (e: IOException) {
                sessionToken = ""
                runCatching { relayServer.stop() }
                throw e
            }
            boundIp = localIp
            server = relayServer
        }
    }

    fun register(
        uri: Uri,
        mime: String,
        artwork: Boolean = false,
        dataSource: DataSource.Factory = factory,
    ): String {
        val normalizedMime = normalizeRelayMime(mime, artwork)
        val extension = extensionForMime(normalizedMime, artwork)
        val entry = SpeakerRelayEntry(
            factory = dataSource,
            token = generateOpaqueToken(random),
            extension = extension,
            uri = uri,
            mime = normalizedMime,
            artwork = artwork,
        )
        val (ip, port, session) = synchronized(stateLock) {
            check(!closed.get()) { "SpeakerRelay is closed" }
            val currentServer = server ?: throw IllegalStateException("SpeakerRelay is not started")
            val currentIp = boundIp ?: throw IllegalStateException("SpeakerRelay is not started")
            if (artwork) {
                artworkSlot.set(entry)
            } else {
                audioSlot.set(entry)
            }
            Triple(currentIp, currentServer.listeningPort, sessionToken)
        }
        return "http://$ip:$port/$session/${entry.fileSegment}"
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val serverToStop = synchronized(stateLock) {
            audioSlot.set(null)
            artworkSlot.set(null)
            sessionToken = ""
            boundIp = null
            server.also { server = null }
        }
        closeActiveSources()
        serverToStop?.let { runCatching { it.stop() } }
        closeActiveSources()
    }

    private fun lookupEntry(fileSegment: String): SpeakerRelayEntry? {
        val audio = audioSlot.get()
        if (audio != null && constantTimeEquals(audio.fileSegment, fileSegment)) return audio
        val artwork = artworkSlot.get()
        if (artwork != null && constantTimeEquals(artwork.fileSegment, fileSegment)) return artwork
        return null
    }

    private fun acquireSource(entry: SpeakerRelayEntry): SpeakerRelaySource? {
        if (closed.get()) return null
        val source = SpeakerRelaySource(entry.factory.createDataSource()) { activeSources.remove(it) }
        activeSources.add(source)
        if (closed.get()) {
            source.close()
            return null
        }
        return source
    }

    private fun closeActiveSources() {
        val snapshot = activeSources.toList()
        for (source in snapshot) {
            source.close()
        }
        activeSources.clear()
    }

    companion object {
        private const val SOCKET_READ_TIMEOUT_MS = 15_000
    }
}

internal class SpeakerRelayEntry(
    val factory: DataSource.Factory,
    val token: String,
    val extension: String,
    val uri: Uri,
    val mime: String,
    val artwork: Boolean,
) {
    val fileSegment: String = "$token.$extension"

    @Volatile
    var knownLength: Long = C.LENGTH_UNSET.toLong()
}

@OptIn(UnstableApi::class)
internal class SpeakerRelaySource(
    private val dataSource: DataSource,
    private val onRelease: (SpeakerRelaySource) -> Unit,
) : Closeable {
    private val closed = AtomicBoolean(false)

    val isClosed: Boolean
        get() = closed.get()

    val responseHeaders: Map<String, List<String>>
        get() = dataSource.responseHeaders

    fun open(spec: DataSpec): Long = dataSource.open(spec)

    fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        dataSource.read(buffer, offset, length)

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            dataSource.close()
        } catch (_: Exception) {
        } finally {
            onRelease(this)
        }
    }
}

@OptIn(UnstableApi::class)
internal class SpeakerRelayServer(
    boundIp: String,
    private val allowedHost: Inet4Address,
    private val sessionTokenProvider: () -> String,
    private val slotLookup: (String) -> SpeakerRelayEntry?,
    private val isClosed: () -> Boolean,
    private val sourceAcquirer: (SpeakerRelayEntry) -> SpeakerRelaySource?,
) : NanoHTTPD(boundIp, 0) {
    override fun serve(session: IHTTPSession): Response {
        if (!isAllowedPeer(session.remoteIpAddress, allowedHost)) {
            return textResponse(Response.Status.FORBIDDEN, "Forbidden")
        }
        if (isClosed()) {
            return textResponse(Response.Status.SERVICE_UNAVAILABLE, "Service Unavailable")
        }
        val method = session.method
        if (method != Method.GET && method != Method.HEAD) {
            return textResponse(Response.Status.METHOD_NOT_ALLOWED, "Method Not Allowed").apply {
                closeConnection(true)
                addHeader("Allow", "GET, HEAD")
            }
        }
        val rawUri = session.uri.orEmpty()
        if (!rawUri.startsWith('/')) {
            return textResponse(Response.Status.FORBIDDEN, "Forbidden")
        }
        val segments = rawUri.substring(1).split('/')
        if (segments.size != 2 || segments[0].isEmpty() || segments[1].isEmpty()) {
            return textResponse(Response.Status.FORBIDDEN, "Forbidden")
        }
        val expectedSession = sessionTokenProvider()
        if (expectedSession.isEmpty() || !constantTimeEquals(expectedSession, segments[0])) {
            return textResponse(Response.Status.FORBIDDEN, "Forbidden")
        }
        val entry = slotLookup(segments[1])
            ?: return textResponse(Response.Status.NOT_FOUND, "Not Found")
        return if (method == Method.HEAD) {
            serveHead(session, entry)
        } else {
            serveGet(session, entry)
        }
    }

    private fun serveHead(session: IHTTPSession, entry: SpeakerRelayEntry): Response {
        val totalLength = try {
            resolveEntryLength(entry)
        } catch (e: Exception) {
            return mapSourceFailure(e, entry.knownLength, entry.artwork)
        }
        if (totalLength == C.LENGTH_UNSET.toLong()) {
            return newChunkedResponse(
                Response.Status.OK,
                entry.mime,
                ByteArrayInputStream(ByteArray(0)),
            ).applyMediaHeaders(entry.artwork, seekable = false)
        }
        return when (val range = resolveHttpRange(session.headers["range"], totalLength)) {
            HttpRange.Full -> headerOnlyResponse(Response.Status.OK, entry.mime, totalLength)
                .applyMediaHeaders(entry.artwork, seekable = true)
            HttpRange.Unsatisfiable -> unsatisfiableResponse(totalLength, entry.artwork)
            is HttpRange.Partial -> {
                val contentLength = range.endInclusive - range.start + 1L
                headerOnlyResponse(Response.Status.PARTIAL_CONTENT, entry.mime, contentLength)
                    .applyMediaHeaders(entry.artwork, seekable = true)
                    .apply {
                        addHeader(
                            "Content-Range",
                            "bytes ${range.start}-${range.endInclusive}/$totalLength",
                        )
                    }
            }
        }
    }

    private fun serveGet(session: IHTTPSession, entry: SpeakerRelayEntry): Response {
        val rangeHeader = session.headers["range"]
        if (rangeHeader.isNullOrBlank() || !rangeHeader.startsWith("bytes=", ignoreCase = true)) {
            return serveFullGet(entry)
        }
        val totalLength = try {
            resolveEntryLength(entry)
        } catch (e: Exception) {
            return mapSourceFailure(e, entry.knownLength, entry.artwork)
        }
        if (totalLength == C.LENGTH_UNSET.toLong()) {
            return serveFullGet(entry)
        }
        return when (val range = resolveHttpRange(rangeHeader, totalLength)) {
            HttpRange.Full -> serveFullGet(entry)
            HttpRange.Unsatisfiable -> unsatisfiableResponse(totalLength, entry.artwork)
            is HttpRange.Partial -> servePartialGet(entry, range, totalLength)
        }
    }

    private fun serveFullGet(entry: SpeakerRelayEntry): Response {
        val source = sourceAcquirer(entry)
            ?: return textResponse(Response.Status.SERVICE_UNAVAILABLE, "Service Unavailable")
        return try {
            val spec = DataSpec.Builder()
                .setUri(entry.uri)
                .setPosition(0L)
                .setLength(C.LENGTH_UNSET.toLong())
                .build()
            val openedLength = source.open(spec)
            val detected = extractTotalLength(
                openedLength = openedLength,
                responseHeaders = source.responseHeaders,
                isPartialRequest = false,
            )
            val totalLength = when {
                detected >= 0L -> {
                    entry.knownLength = detected
                    detected
                }
                entry.knownLength >= 0L -> entry.knownLength
                else -> C.LENGTH_UNSET.toLong()
            }
            val stream = TrackedDataSourceStream(source, totalLength)
            if (totalLength >= 0L) {
                newFixedLengthResponse(Response.Status.OK, entry.mime, stream, totalLength)
                    .applyMediaHeaders(entry.artwork, seekable = true)
            } else {
                newChunkedResponse(Response.Status.OK, entry.mime, stream)
                    .applyMediaHeaders(entry.artwork, seekable = false)
            }
        } catch (e: Exception) {
            source.close()
            mapSourceFailure(e, entry.knownLength, entry.artwork)
        }
    }

    private fun servePartialGet(
        entry: SpeakerRelayEntry,
        range: HttpRange.Partial,
        totalLength: Long,
    ): Response {
        val requestedLength = range.endInclusive - range.start + 1L
        val source = sourceAcquirer(entry)
            ?: return textResponse(Response.Status.SERVICE_UNAVAILABLE, "Service Unavailable")
        return try {
            val spec = DataSpec.Builder()
                .setUri(entry.uri)
                .setPosition(range.start)
                .setLength(requestedLength)
                .build()
            val openedLength = source.open(spec)
            val contentLength = when {
                openedLength == C.LENGTH_UNSET.toLong() -> requestedLength
                openedLength == 0L -> {
                    source.close()
                    return unsatisfiableResponse(totalLength, entry.artwork)
                }
                openedLength < requestedLength -> openedLength
                else -> requestedLength
            }
            val endInclusive = range.start + contentLength - 1L
            val stream = TrackedDataSourceStream(source, contentLength)
            newFixedLengthResponse(
                Response.Status.PARTIAL_CONTENT,
                entry.mime,
                stream,
                contentLength,
            )
                .applyMediaHeaders(entry.artwork, seekable = true)
                .apply {
                    addHeader("Content-Range", "bytes ${range.start}-$endInclusive/$totalLength")
                }
        } catch (e: Exception) {
            source.close()
            mapSourceFailure(e, totalLength, entry.artwork)
        }
    }

    private fun resolveEntryLength(entry: SpeakerRelayEntry): Long {
        val cached = entry.knownLength
        if (cached >= 0L) return cached
        val headLength = probeWithSpec(
            entry,
            DataSpec.Builder()
                .setUri(entry.uri)
                .setHttpMethod(DataSpec.HTTP_METHOD_HEAD)
                .build(),
        )
        if (headLength != null && headLength >= 0L) {
            entry.knownLength = headLength
            return headLength
        }
        val getLength = probeWithSpecOrThrow(
            entry,
            DataSpec.Builder()
                .setUri(entry.uri)
                .setPosition(0L)
                .setLength(C.LENGTH_UNSET.toLong())
                .build(),
        )
        if (getLength >= 0L) {
            entry.knownLength = getLength
        }
        return getLength
    }

    private fun probeWithSpec(entry: SpeakerRelayEntry, spec: DataSpec): Long? {
        val source = sourceAcquirer(entry) ?: throw IOException("SpeakerRelay is closed")
        return try {
            val openedLength = source.open(spec)
            extractTotalLength(
                openedLength = openedLength,
                responseHeaders = source.responseHeaders,
                isPartialRequest = false,
            ).takeIf { it >= 0L }
        } catch (e: FileNotFoundException) {
            throw e
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            if (e.responseCode == 404 || e.responseCode == 410) throw e
            null
        } catch (_: Exception) {
            null
        } finally {
            source.close()
        }
    }

    private fun probeWithSpecOrThrow(entry: SpeakerRelayEntry, spec: DataSpec): Long {
        val source = sourceAcquirer(entry) ?: throw IOException("SpeakerRelay is closed")
        return try {
            val openedLength = source.open(spec)
            extractTotalLength(
                openedLength = openedLength,
                responseHeaders = source.responseHeaders,
                isPartialRequest = false,
            )
        } finally {
            source.close()
        }
    }

    private fun mapSourceFailure(e: Exception, knownLength: Long, artwork: Boolean): Response {
        if (isClosed()) {
            return textResponse(Response.Status.SERVICE_UNAVAILABLE, "Service Unavailable")
        }
        if (e is HttpDataSource.InvalidResponseCodeException) {
            return when (e.responseCode) {
                404, 410 -> textResponse(Response.Status.NOT_FOUND, "Not Found")
                416 -> unsatisfiableResponse(knownLength, artwork)
                else -> textResponse(BadGatewayStatus, "Bad Gateway")
            }
        }
        if (e is DataSourceException && e.reason == androidx.media3.common.PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE) {
            return unsatisfiableResponse(knownLength, artwork)
        }
        if (e is FileNotFoundException) {
            return textResponse(Response.Status.NOT_FOUND, "Not Found")
        }
        return textResponse(BadGatewayStatus, "Bad Gateway")
    }

    private fun headerOnlyResponse(
        status: Response.IStatus,
        mime: String,
        contentLength: Long,
    ): Response = newFixedLengthResponse(
        status,
        mime,
        ByteArrayInputStream(ByteArray(0)),
        contentLength,
    )

    private fun unsatisfiableResponse(totalLength: Long, artwork: Boolean): Response =
        textResponse(Response.Status.RANGE_NOT_SATISFIABLE, "")
            .applyMediaHeaders(artwork, seekable = totalLength >= 0L)
            .apply {
                val suffix = if (totalLength >= 0L) totalLength.toString() else "*"
                addHeader("Content-Range", "bytes */$suffix")
            }

    private fun Response.applyMediaHeaders(artwork: Boolean, seekable: Boolean): Response = apply {
        setGzipEncoding(false)
        addHeader("Accept-Ranges", if (seekable) "bytes" else "none")
        addHeader("transferMode.dlna.org", dlnaTransferMode(artwork))
        addHeader("contentFeatures.dlna.org", dlnaContentFeatures(artwork, seekable))
        addHeader("Cache-Control", "no-store")
    }

    private fun textResponse(status: Response.IStatus, body: String): Response =
        newFixedLengthResponse(status, "text/plain", body).apply {
            setGzipEncoding(false)
            addHeader("Cache-Control", "no-store")
        }
}

@OptIn(UnstableApi::class)
private class TrackedDataSourceStream(
    private val source: SpeakerRelaySource,
    private var remaining: Long,
) : InputStream() {
    private val singleByte = ByteArray(1)

    override fun read(): Int {
        val count = read(singleByte, 0, 1)
        return if (count == -1) -1 else singleByte[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (off < 0 || len < 0 || len > b.size - off) {
            throw IndexOutOfBoundsException()
        }
        if (len == 0) return 0
        if (source.isClosed) throw IOException("SpeakerRelay stream closed")
        if (remaining == 0L) return -1
        val toRead = if (remaining > 0L) min(len.toLong(), remaining).toInt() else len
        val read = try {
            source.read(b, off, toRead)
        } catch (_: Exception) {
            source.close()
            throw IOException("Speaker stream interrupted")
        }
        if (read == C.RESULT_END_OF_INPUT) return -1
        if (read > 0 && remaining > 0L) {
            remaining -= read
        }
        return read
    }

    override fun close() {
        source.close()
    }
}

private object BadGatewayStatus : NanoHTTPD.Response.IStatus {
    override fun getRequestStatus(): Int = 502
    override fun getDescription(): String = "502 Bad Gateway"
}
