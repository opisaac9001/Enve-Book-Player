package com.enve.silo

import com.enve.silo.dto.SiloItemDetailDto
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SiloSeriesNumbersTest {
    private fun detail(id: String, series: String, entries: String, kind: String = "audiobook"): SiloItemDetailDto = runBlocking {
        val body = """{"content_id":"$id","type":"$kind","title":"T","$kind":{"series":{"name":"$series","entries":[$entries]}}}"""
        SiloFakeTransport { SiloReply(200, body) }.api.itemDetail("profile", id).siloBody("detail")
    }

    private val preview = """
        {"content_id":"a","series_index":"1"},
        {"content_id":"b","series_index":1.5},
        {"content_id":"c","series_index":"2.50"},
        {"content_id":"d","series_index":3.0},
        {"content_id":"e"},
        {"content_id":"f","series_index":null},
        {"content_id":"g","series_index":"later"}
    """

    @Test fun detailEntriesKeepStringAndNumericFractionsWithoutInferringPositions() {
        val numbers = SiloSeriesNumbers()
        numbers.record("account-1", detail("a", "Saga", preview))
        val found = listOf("a", "b", "c", "d", "e", "f", "g").map { numbers.number("account-1", "Saga", it) }
        assertEquals(listOf("1", "1.5", "2.5", "3", null, null, null), found)
    }

    @Test fun numbersAreIsolatedByConnectionAndSeriesAndMatchExactContentIds() {
        val numbers = SiloSeriesNumbers()
        numbers.record("account-1", detail("a", "Saga", preview))
        numbers.record("account-2", detail("b", "Saga", """{"content_id":"b","series_index":"7.25"}"""))
        assertEquals("1.5", numbers.number("account-1", "Saga", "b"))
        assertEquals("7.25", numbers.number("account-2", "Saga", "b"))
        assertNull(numbers.number("account-2", "Saga", "a"))
        assertNull(numbers.number("account-3", "Saga", "a"))
        assertNull(numbers.number("account-1", "Other Saga", "a"))
        assertNull(numbers.number("account-1", null, "a"))
        assertNull(numbers.number("account-1", "Saga", "A"))
        assertEquals("1", numbers.number("account-1", " Saga ", "a"))
    }

    @Test fun laterPreviewsMergeAndAnExplicitlyUnnumberedEntryClearsTheOldNumber() {
        val numbers = SiloSeriesNumbers()
        numbers.record("account-1", detail("a", "Saga", preview))
        numbers.record("account-1", detail("z", "Saga", """{"content_id":"z","series_index":"31"},{"content_id":"a"}""", kind = "ebook"))
        assertEquals("31", numbers.number("account-1", "Saga", "z"))
        assertEquals("1.5", numbers.number("account-1", "Saga", "b"))
        assertNull(numbers.number("account-1", "Saga", "a"))
    }

    @Test fun indexIsBoundedAndClearable() {
        val numbers = SiloSeriesNumbers(maxSeries = 2)
        numbers.record("account-1", detail("a", "One", """{"content_id":"a","series_index":1}"""))
        numbers.record("account-1", detail("b", "Two", """{"content_id":"b","series_index":2}"""))
        assertEquals("1", numbers.number("account-1", "One", "a"))
        numbers.record("account-1", detail("c", "Three", """{"content_id":"c","series_index":3}"""))
        assertNull(numbers.number("account-1", "Two", "b"))
        assertEquals("1", numbers.number("account-1", "One", "a"))
        numbers.clear()
        assertNull(numbers.number("account-1", "Three", "c"))
    }
}
