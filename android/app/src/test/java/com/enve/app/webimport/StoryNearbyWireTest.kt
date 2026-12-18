package com.enve.app.webimport

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.util.Base64
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class StoryNearbyWireTest {
    private val loopback = InetAddress.getLoopbackAddress()
    private fun payload(size: Int) = ByteArray(size) { (it * 31 + 7).toByte() }

    @Test
    fun aesGcmChunkVector() {
        val key = ByteArray(32) { it.toByte() }
        val nonce = ByteArray(12) { (0xA0 + it).toByte() }
        val digest = ByteArray(32) { (0x40 + it).toByte() }
        val plain = "enve".toByteArray()
        val wire = StoryNearbyWire.seal(key, nonce, digest, 4, 0, plain)
        assertEquals("a0a1a2a3a4a5a6a7a8a9aaab83760a4840b5d4fb8eb7b28e8e194977550843bd", wire.joinToString("") { "%02x".format(it) })
        assertArrayEquals(plain, StoryNearbyWire.open(key, wire, digest, 4, 0))
        try {
            StoryNearbyWire.open(key, wire, digest, 4, StoryNearbyWire.CHUNK.toLong())
            fail()
        } catch (_: javax.crypto.AEADBadTagException) {
        }
        val aad = StoryNearbyWire.aad(digest, 0x0102L, 0x0304L)
        assertArrayEquals(digest + byteArrayOf(0, 0, 0, 0, 0, 0, 1, 2) + byteArrayOf(0, 0, 0, 0, 0, 0, 3, 4), aad)
    }

    @Test
    fun parsesCodeFormat() {
        val key = ByteArray(32) { 9 }
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(key)
        val pairing = StoryNearbyWire.parse("enve-stories:1:192.168.1.20:4567:$encoded")
        assertEquals(4567, pairing.port)
        assertArrayEquals(key, pairing.key)
        assertEquals("enve-stories:1:192.168.1.20:4567:$encoded", pairing.code)
        for (bad in listOf("enve-stories:1:8.8.8.8:4567:$encoded", "enve-settings:1:192.168.1.20:4567:$encoded", "enve-stories:1:192.168.1.20:0:$encoded")) {
            try {
                StoryNearbyWire.parse(bad)
                fail(bad)
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun transfersOverLoopback() = runBlocking {
        val data = payload(StoryNearbyWire.CHUNK * 2 + 1234)
        val offer = StoryNearbyOffer(loopback, data)
        val sent = async { offer.await { _, _ -> } }
        val received = withTimeout(30_000) { StoryNearbyReceiver(offer.pairing).receive { _, _ -> } }
        sent.await()
        assertArrayEquals(data, received)
    }

    @Test
    fun rejectsWrongKeyThenServesAuthorizedPeer() = runBlocking {
        val data = payload(1000)
        val offer = StoryNearbyOffer(loopback, data)
        val sent = async { offer.await { _, _ -> } }
        val wrong = StoryNearbyWire.Pairing(loopback, offer.pairing.port, ByteArray(32))
        try {
            StoryNearbyReceiver(wrong).receive { _, _ -> }
            fail()
        } catch (_: IOException) {
        }
        val received = withTimeout(30_000) { StoryNearbyReceiver(offer.pairing).receive { _, _ -> } }
        sent.await()
        assertArrayEquals(data, received)
    }

    @Test
    fun resumesFromVerifiedChunk() = runBlocking {
        val data = payload(StoryNearbyWire.CHUNK * 3)
        val offer = StoryNearbyOffer(loopback, data)
        val sent = async { offer.await { _, _ -> } }
        val digest = StoryNearbyWire.sha256(data)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            Socket(loopback, offer.pairing.port).use { socket ->
                val input = DataInputStream(socket.getInputStream())
                val output = DataOutputStream(socket.getOutputStream())
                output.write(StoryNearbyWire.proof(offer.pairing.key, StoryNearbyWire.readExactly(input, 16)))
                assertEquals(data.size.toLong(), input.readLong())
                assertArrayEquals(digest, StoryNearbyWire.readExactly(input, 32))
                output.writeLong(StoryNearbyWire.CHUNK.toLong() * 2)
                val wire = StoryNearbyWire.readExactly(input, 12 + StoryNearbyWire.CHUNK + 16)
                val plain = StoryNearbyWire.open(offer.pairing.key, wire, digest, data.size.toLong(), StoryNearbyWire.CHUNK.toLong() * 2)
                assertArrayEquals(data.copyOfRange(StoryNearbyWire.CHUNK * 2, data.size), plain)
            }
        }
        var first = -1L
        val received = withTimeout(30_000) {
            StoryNearbyReceiver(offer.pairing).receive { done, _ -> if (first < 0) first = done }
        }
        sent.await()
        assertEquals(0L, first)
        assertArrayEquals(data, received)
        assertTrue(StoryNearbyWire.validOffset(0, 10) && !StoryNearbyWire.validOffset(1, 10))
    }
}
