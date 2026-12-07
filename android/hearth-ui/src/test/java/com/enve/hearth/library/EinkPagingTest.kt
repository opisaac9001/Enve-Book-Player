package com.enve.hearth.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EinkPagingTest {
    private fun rows(first: Int, count: Int, height: Int, offset: Int = 0) =
        (0 until count).map { EinkPageItem(first + it, offset + it * height, offset + (it + 1) * height) }

    @Test
    fun nextPageStartsAtTheFirstRowCutOffByTheViewport() {
        val viewport = EinkViewport(rows(first = 0, count = 6, height = 100), usableEnd = 450, total = 40)

        assertEquals(4, einkNextPageIndex(viewport))
    }

    @Test
    fun nextPageStartsAfterTheLastRowWhenEveryVisibleRowFits() {
        val viewport = EinkViewport(rows(first = 10, count = 4, height = 100), usableEnd = 400, total = 40)

        assertEquals(14, einkNextPageIndex(viewport))
    }

    @Test
    fun nextPageKeepsGridRowsTogether() {
        val items = listOf(
            EinkPageItem(0, 0, 200), EinkPageItem(1, 0, 200),
            EinkPageItem(2, 200, 400), EinkPageItem(3, 200, 400),
            EinkPageItem(4, 400, 600), EinkPageItem(5, 400, 600),
        )

        assertEquals(4, einkNextPageIndex(EinkViewport(items, usableEnd = 500, total = 30)))
    }

    @Test
    fun nextPageFallsBackToAPixelScrollAtTheEndOrForAnOversizedRow() {
        assertNull(einkNextPageIndex(EinkViewport(rows(first = 36, count = 4, height = 100), usableEnd = 400, total = 40)))
        assertNull(einkNextPageIndex(EinkViewport(listOf(EinkPageItem(3, -50, 900)), usableEnd = 400, total = 40)))
        assertNull(einkNextPageIndex(EinkViewport(emptyList(), usableEnd = 400, total = 0)))
    }

    @Test
    fun previousPageAlignsToTheFirstWholeRowAboveTheStartingRow() {
        val viewport = EinkViewport(rows(first = 5, count = 6, height = 100, offset = -50), usableEnd = 450, total = 40)

        assertEquals(6, einkPreviousAlignIndex(viewport, startIndex = 10))
    }

    @Test
    fun previousPageLeavesAnAlignedOrNonAdvancingPositionAlone() {
        assertNull(einkPreviousAlignIndex(EinkViewport(rows(first = 0, count = 5, height = 100), usableEnd = 450, total = 40), startIndex = 4))
        val oversized = EinkViewport(listOf(EinkPageItem(3, -500, 300), EinkPageItem(4, 300, 400)), usableEnd = 450, total = 40)
        assertNull(einkPreviousAlignIndex(oversized, startIndex = 4))
    }
}
