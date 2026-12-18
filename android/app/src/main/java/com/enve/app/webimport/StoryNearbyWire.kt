package com.enve.app.webimport

import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

internal object StoryNearbyWire {
    const val CHUNK = 262_144
    const val WAIT_MS = 180_000L
    const val IDLE_MS = 15_000L
    private const val PREFIX = "enve-stories"
    val OK: ByteArray get() = "OK".toByteArray(Charsets.US_ASCII)
    private val random = SecureRandom()

    class Pairing(val host: InetAddress, val port: Int, val key: ByteArray) {
        val code: String
            get() = "$PREFIX:1:${host.hostAddress}:$port:" + Base64.getUrlEncoder().withoutPadding().encodeToString(key)
    }

    fun randomBytes(count: Int) = ByteArray(count).also(random::nextBytes)

    fun isPrivate(host: String): Boolean {
        val octets = host.split('.')
        if (octets.size != 4) return false
        val bytes = octets.map { part ->
            val n = part.toIntOrNull()
            if (n == null || n !in 0..255 || n.toString() != part) return false
            n
        }
        return bytes[0] == 10 || (bytes[0] == 172 && bytes[1] in 16..31) ||
            (bytes[0] == 192 && bytes[1] == 168) || (bytes[0] == 169 && bytes[1] == 254)
    }

    fun parse(code: String): Pairing {
        val trimmed = code.trim()
        require(trimmed.length <= 128) { INVALID_CODE }
        val parts = trimmed.split(':', limit = 6)
        require(parts.size == 5 && parts[0] == PREFIX && parts[1] == "1" && isPrivate(parts[2]) && parts[4].length == 43) { INVALID_CODE }
        val port = parts[3].toIntOrNull()
        require(port != null && port in 1..65535 && port.toString() == parts[3]) { INVALID_CODE }
        val key = try { Base64.getUrlDecoder().decode(parts[4]) } catch (_: IllegalArgumentException) { null }
        require(key != null && key.size == 32) { INVALID_CODE }
        return Pairing(InetAddress.getByName(parts[2]), port, key)
    }

    fun proof(key: ByteArray, challenge: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(challenge)
    }

    fun aad(digest: ByteArray, total: Long, start: Long): ByteArray =
        ByteBuffer.allocate(48).put(digest).putLong(total).putLong(start).array()

    fun seal(key: ByteArray, nonce: ByteArray, digest: ByteArray, total: Long, start: Long, plain: ByteArray, offset: Int = 0, length: Int = plain.size): ByteArray =
        nonce + crypt(Cipher.ENCRYPT_MODE, key, nonce, digest, total, start).doFinal(plain, offset, length)

    fun open(key: ByteArray, wire: ByteArray, digest: ByteArray, total: Long, start: Long): ByteArray =
        crypt(Cipher.DECRYPT_MODE, key, wire.copyOfRange(0, 12), digest, total, start).doFinal(wire, 12, wire.size - 12)

    private fun crypt(mode: Int, key: ByteArray, nonce: ByteArray, digest: ByteArray, total: Long, start: Long): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(aad(digest, total, start))
        }

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    fun validOffset(offset: Long, total: Long) = offset >= 0 && offset <= total && offset % CHUNK == 0L

    fun localAddress(candidates: List<InetAddress>): InetAddress? =
        candidates.firstOrNull { it is Inet4Address && isPrivate(it.hostAddress.orEmpty()) }

    fun readExactly(input: DataInputStream, count: Int): ByteArray = ByteArray(count).also(input::readFully)

    suspend fun <T> closing(resource: Closeable, block: () -> T): T = coroutineScope {
        val watcher = launch {
            try { awaitCancellation() } finally { resource.close() }
        }
        try {
            runInterruptible(Dispatchers.IO) { block() }
        } finally {
            watcher.cancel()
        }
    }

    const val INVALID_CODE = "That isn't an Enve story library code."
}

internal class StoryNearbyOffer(
    address: InetAddress,
    private val plaintext: ByteArray,
    private val key: ByteArray = StoryNearbyWire.randomBytes(32),
) : Closeable {
    private val server = ServerSocket()
    private val total = plaintext.size.toLong()
    private val digest: ByteArray
    private val deadline = System.nanoTime() + StoryNearbyWire.WAIT_MS * 1_000_000
    @Volatile private var connection: Socket? = null
    @Volatile private var activity = System.nanoTime()
    val pairing: StoryNearbyWire.Pairing

    init {
        require(plaintext.isNotEmpty() && plaintext.size <= StoryArchiveCodec.LIMIT)
        require(key.size == 32)
        try {
            server.bind(InetSocketAddress(address, 0))
        } catch (e: IOException) {
            server.close()
            throw e
        }
        pairing = StoryNearbyWire.Pairing(address, server.localPort, key)
        digest = StoryNearbyWire.sha256(plaintext)
    }

    val code: String get() = pairing.code

    suspend fun await(progress: (Long, Long) -> Unit) = coroutineScope {
        val idle = launch {
            while (true) {
                delay(1_000)
                val socket = connection
                if (socket != null && System.nanoTime() - activity > StoryNearbyWire.IDLE_MS * 1_000_000) socket.close()
                if (socket == null && System.nanoTime() > deadline) server.close()
            }
        }
        try {
            StoryNearbyWire.closing(this@StoryNearbyOffer) { serve(progress) }
        } catch (e: IOException) {
            ensureActive()
            throw IOException(if (System.nanoTime() > deadline) "The code expired. Start sharing again." else "The transfer was interrupted.", e)
        } finally {
            idle.cancel()
            close()
        }
    }

    private fun serve(progress: (Long, Long) -> Unit) {
        while (true) {
            val remaining = (deadline - System.nanoTime()) / 1_000_000
            if (remaining <= 0) throw SocketTimeoutException()
            server.soTimeout = remaining.toInt().coerceAtLeast(1)
            val socket = server.accept()
            activity = System.nanoTime()
            connection = socket
            try {
                socket.use { if (session(it, progress)) return }
            } catch (_: IOException) {
                if (server.isClosed) throw IOException("Closed")
            } finally {
                connection = null
            }
        }
    }

    private fun session(socket: Socket, progress: (Long, Long) -> Unit): Boolean {
        socket.soTimeout = StoryNearbyWire.IDLE_MS.toInt()
        socket.tcpNoDelay = true
        val input = DataInputStream(socket.getInputStream())
        val output = DataOutputStream(socket.getOutputStream().buffered())
        val challenge = StoryNearbyWire.randomBytes(16)
        output.write(challenge)
        output.flush()
        val supplied = StoryNearbyWire.readExactly(input, 32)
        if (!MessageDigest.isEqual(supplied, StoryNearbyWire.proof(key, challenge))) return false
        activity = System.nanoTime()
        output.writeLong(total)
        output.write(digest)
        output.flush()
        val offset = input.readLong()
        if (!StoryNearbyWire.validOffset(offset, total)) return false
        var start = offset
        progress(start, total)
        while (start < total) {
            val length = minOf(StoryNearbyWire.CHUNK.toLong(), total - start).toInt()
            output.write(StoryNearbyWire.seal(key, StoryNearbyWire.randomBytes(12), digest, total, start, plaintext, start.toInt(), length))
            output.flush()
            start += length
            activity = System.nanoTime()
            progress(start, total)
        }
        val reply = StoryNearbyWire.readExactly(input, 2)
        return MessageDigest.isEqual(reply, StoryNearbyWire.OK)
    }

    override fun close() {
        server.close()
        connection?.close()
    }
}

internal class StoryNearbyReceiver(private val pairing: StoryNearbyWire.Pairing) {
    private var digest: ByteArray? = null
    private var buffer: ByteArray? = null
    private var received = 0L

    suspend fun receive(progress: (Long, Long) -> Unit): ByteArray {
        val socket = Socket()
        return socket.use { StoryNearbyWire.closing(it) { fetch(it, progress) } }
    }

    private fun fetch(socket: Socket, progress: (Long, Long) -> Unit): ByteArray {
        socket.connect(InetSocketAddress(pairing.host, pairing.port), 5_000)
        socket.soTimeout = StoryNearbyWire.IDLE_MS.toInt()
        socket.tcpNoDelay = true
        val input = DataInputStream(socket.getInputStream().buffered())
        val output = DataOutputStream(socket.getOutputStream())
        val challenge = StoryNearbyWire.readExactly(input, 16)
        output.write(StoryNearbyWire.proof(pairing.key, challenge))
        output.flush()
        val total = input.readLong()
        if (total !in 1..StoryArchiveCodec.LIMIT.toLong()) throw IOException("The library is too large to share.")
        val expected = StoryNearbyWire.readExactly(input, 32)
        val current = buffer
        if (current == null || current.size.toLong() != total || !MessageDigest.isEqual(digest, expected)) {
            digest = expected
            buffer = ByteArray(total.toInt())
            received = 0
        }
        val data = checkNotNull(buffer)
        output.writeLong(received)
        output.flush()
        progress(received, total)
        while (received < total) {
            val length = minOf(StoryNearbyWire.CHUNK.toLong(), total - received).toInt()
            val wire = StoryNearbyWire.readExactly(input, 12 + length + 16)
            val plain = try {
                StoryNearbyWire.open(pairing.key, wire, expected, total, received)
            } catch (e: java.security.GeneralSecurityException) {
                throw IOException("The transfer couldn't be verified.", e)
            }
            plain.copyInto(data, received.toInt())
            received += length
            progress(received, total)
        }
        if (!MessageDigest.isEqual(StoryNearbyWire.sha256(data), expected)) {
            reset()
            throw IOException("The transfer couldn't be verified.")
        }
        output.write(StoryNearbyWire.OK)
        output.flush()
        reset()
        return data
    }

    fun reset() {
        digest = null
        buffer = null
        received = 0
    }
}
