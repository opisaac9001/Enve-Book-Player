package com.enve.app.playback

import androidx.media3.common.C
import java.io.EOFException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertEquals
import org.junit.Test

class SiloStreamLoaderTest {
    @Test fun transientFailuresBackOffOnlyDuringTheOutageWindow() {
        assertEquals(500L, siloRetryDelay(IOException(SocketTimeoutException()), null, 1, 0))
        assertEquals(8000L, siloRetryDelay(UnknownHostException(), null, 10, 30_000))
        assertEquals(100L, siloRetryDelay(EOFException(), null, 10, 89_900))
        assertEquals(C.TIME_UNSET, siloRetryDelay(EOFException(), null, 11, 90_000))
        for (status in listOf(408, 429, 500, 502, 503, 504)) {
            assertEquals(1000L, siloRetryDelay(IOException(), status, 2, 1_000))
        }
    }

    @Test fun permanentFailuresDoNotLoop() {
        for (status in listOf(400, 401, 403, 404, 410, 416)) {
            assertEquals(C.TIME_UNSET, siloRetryDelay(IOException(), status, 1, 0))
        }
        assertEquals(C.TIME_UNSET, siloRetryDelay(SSLHandshakeException("bad certificate"), null, 1, 0))
        assertEquals(C.TIME_UNSET, siloRetryDelay(IOException(), null, 1, 0))
    }
}
