package com.enve.app.webimport

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.InetAddress
import com.enve.hearth.listeningposition.ListeningPositionQRCode
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StoryNearbyInteropTest {
    @Test fun exchangeMultiChunkArchive() = runBlocking<Unit> {
        val directory = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "story-transfer-test")
        val input = File(directory, "nearby-in")
        val address = InetAddress.getByName("127.0.0.1")
        val sample = ByteArray(610_003) { (it * 31 + 7).toByte() }
        withTimeout(55_000) {
            if (input.isFile) {
                val image = File(directory, "offer.png").readBytes()
                val code = StoryNearbyWire.parse(ListeningPositionQRCode.decode(image).single())
                val peer = StoryNearbyWire.Pairing(address, input.readText().trim().toInt(), code.key)
                val data = StoryNearbyReceiver(peer).receive { _, _ -> }
                val expected = File(directory, "ios.json").readBytes()
                assertArrayEquals(expected + ByteArray(sample.size - expected.size) { 32 }, data)
                check(StoryArchiveCodec.decode(data).books.single { it.id == "royalroad:42" }.marks.size == 4)
                StoryNearbyOffer(address, File(directory, "android.json").readBytes()).use { offer ->
                    val reply = StoryNearbyWire.Pairing(InetAddress.getByName("192.168.1.21"), offer.pairing.port, offer.pairing.key)
                    File(directory, "reply.png").outputStream().use {
                        check(ListeningPositionQRCode.image(reply.code).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                    }
                    File(directory, "nearby-out").writeText(reply.port.toString())
                    offer.await { _, _ -> }
                }
            } else {
                StoryNearbyOffer(address, sample).use { offer ->
                    val server = async { offer.await { _, _ -> } }
                    assertArrayEquals(sample, StoryNearbyReceiver(offer.pairing).receive { _, _ -> })
                    server.await()
                }
            }
        }
    }
}
