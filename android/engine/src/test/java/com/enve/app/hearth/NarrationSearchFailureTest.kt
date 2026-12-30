package com.enve.app.hearth

import com.enve.engine.library.NarrationSearchFailure
import com.enve.envelibrary.EnveSpokenSearchException
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Test

class NarrationSearchFailureTest {
    @Test
    fun mapsServerResponsesToUserFacingFailures() {
        assertEquals(NarrationSearchFailure.DENIED, narrationFailure(EnveSpokenSearchException(403)))
        assertEquals(NarrationSearchFailure.DENIED, narrationFailure(EnveSpokenSearchException(401)))
        assertEquals(NarrationSearchFailure.UNSUPPORTED, narrationFailure(EnveSpokenSearchException(404)))
        assertEquals(NarrationSearchFailure.UNAVAILABLE, narrationFailure(EnveSpokenSearchException(500)))
        assertEquals(NarrationSearchFailure.INVALID, narrationFailure(IllegalArgumentException()))
        assertEquals(NarrationSearchFailure.UNAVAILABLE, narrationFailure(IOException()))
    }
}
