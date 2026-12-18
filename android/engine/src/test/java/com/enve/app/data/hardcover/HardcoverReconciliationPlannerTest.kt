package com.enve.app.data.hardcover

import com.enve.core.data.model.Book
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HardcoverReconciliationPlannerTest {
    private val settings = HardcoverReconciliationSettings()

    private fun snapshot(
        status: Int? = null,
        rating: Double? = null,
        progress: Double? = null,
        protectedStatus: Boolean = false,
    ) = HardcoverLibrarySnapshot(
        status = status,
        rating = rating,
        progress = progress,
        hardcoverBookId = null,
        hardcoverSlug = null,
        updatedAt = null,
        protectedStatus = protectedStatus,
        canStatus = true,
        canRate = true,
        canProgress = true,
    )

    private fun remote(
        status: Int? = null,
        rating: Double? = null,
        progress: Double? = null,
        userBookId: Int? = 50,
        editionId: Int? = 70,
        reads: List<HardcoverTransferRead> = emptyList(),
    ) = HardcoverTransferBook(
        id = 9,
        title = "Remote",
        userBookId = userBookId,
        editionId = editionId,
        status = status,
        rating = rating,
        progress = progress,
        reads = reads,
    )

    private fun change(field: String, local: Double?, remote: Double?, suggested: String?, warning: String? = null) =
        HardcoverChange(
            field = field,
            local = local,
            remote = remote,
            canImport = true,
            canExport = true,
            suggested = suggested,
            warning = warning,
        )

    private fun candidate(key: String, remoteId: Int?, confident: Boolean = true, alternatives: List<Int> = emptyList()) =
        HardcoverCandidate(key = key, remoteId = remoteId, alternatives = alternatives, reason = "test", confident = confident)

    private fun item(change: HardcoverChange, local: HardcoverLibrarySnapshot, hc: HardcoverTransferBook) =
        checkNotNull(hardcoverReconciliationItem(change, local, hc, HardcoverFormatGroup()))

    @Test fun providerLimitsPreventAutomaticAndManualImports() {
        val local = snapshot().copy(writableStatuses = setOf(2, 3))
        val hc = remote(status = 4, rating = 3.5)
        for ((field, value) in listOf("status" to 4.0, "rating" to 3.5)) {
            val plan = item(change(field, null, value, "import"), local, hc)
            assertFalse(plan.allows(HardcoverTransferDirection.IMPORT))
            assertFalse(plan.automaticSafe)
        }
    }

    @Test fun conflictingFormatsNeverExportButStillImport() {
        val books = listOf(Book(id = "a", title = "Dune"), Book(id = "b", title = "Dune"))
        val snapshots = listOf(snapshot(rating = 4.0), snapshot(rating = 3.0))
        val candidates = listOf(candidate("a", 9), candidate("b", 9))
        val rows = hardcoverReconciliationRows(
            books, snapshots, candidates, mapOf(9 to remote(rating = 5.0)), mapOf("a" to 9, "b" to 9), emptySet(), settings,
        ) { local, _, _ -> listOf(change("rating", local.rating, 5.0, "export")) }

        rows.forEach { row ->
            val rating = row.items.single()
            assertEquals(2, row.formats)
            assertFalse(rating.allows(HardcoverTransferDirection.EXPORT))
            assertTrue(rating.allows(HardcoverTransferDirection.IMPORT))
            assertNull(rating.suggested)
        }
    }

    @Test fun agreeingFormatsExportOnlyOnce() {
        val books = listOf(Book(id = "a", title = "Dune"), Book(id = "b", title = "Dune"))
        val snapshots = listOf(snapshot(rating = 4.0), snapshot(rating = 4.0))
        val rows = hardcoverReconciliationRows(
            books, snapshots, listOf(candidate("a", 9), candidate("b", 9)), mapOf(9 to remote()),
            mapOf("a" to 9, "b" to 9), emptySet(), settings,
        ) { local, _, _ -> listOf(change("rating", local.rating, null, "export")) }

        assertTrue(rows[0].items.single().allows(HardcoverTransferDirection.EXPORT))
        assertFalse(rows[1].items.single().allows(HardcoverTransferDirection.EXPORT))
        assertEquals(1, hardcoverAutomaticSelections(rows).size)
    }

    @Test fun finishedHardcoverReadIsNeverReset() {
        val result = item(
            change("progress", 0.4, 1.0, "export"),
            snapshot(progress = 0.4),
            remote(status = 3, progress = 1.0, reads = listOf(HardcoverTransferRead(id = 1, started = "2025-01-01", finished = "2025-02-01"))),
        )
        assertFalse(result.allows(HardcoverTransferDirection.EXPORT))
        assertNull(result.suggested)
    }

    @Test fun activeRereadAllowsProgressExport() {
        val result = item(
            change("progress", 0.4, 0.2, "export"),
            snapshot(progress = 0.4),
            remote(status = 2, progress = 0.2, reads = listOf(
                HardcoverTransferRead(id = 2, started = "2026-01-01", finished = null),
                HardcoverTransferRead(id = 1, started = "2025-01-01", finished = "2025-02-01"),
            )),
        )
        assertTrue(result.allows(HardcoverTransferDirection.EXPORT))
        assertEquals(HardcoverTransferDirection.EXPORT, result.suggested)
    }

    @Test fun protectedStatusIsNotImported() {
        val result = item(change("status", 2.0, 3.0, "import"), snapshot(status = 2, protectedStatus = true), remote(status = 3))
        assertFalse(result.allows(HardcoverTransferDirection.IMPORT))
        assertNull(result.suggested)
    }

    @Test fun finishDateChangesRequireDecision() {
        val result = item(change("status", 3.0, null, "export"), snapshot(status = 3), remote())
        assertEquals(HardcoverTransferDirection.EXPORT, result.suggested)
        assertNotNull(result.exportWarning)
        assertTrue(result.needsDecision)
        assertFalse(result.automaticSafe)
    }

    @Test fun ratingExportNeedsHardcoverLibraryEntry() {
        val result = item(change("rating", 4.0, null, "export"), snapshot(rating = 4.0), remote(userBookId = null))
        assertFalse(result.allows(HardcoverTransferDirection.EXPORT))
    }

    @Test fun automaticSelectionsOnlyFillMissingValuesOnLinkedBooks() {
        val books = listOf(Book(id = "a", title = "One"), Book(id = "b", title = "Two"))
        val rows = hardcoverReconciliationRows(
            books, listOf(snapshot(rating = 4.0), snapshot(rating = 4.0)),
            listOf(candidate("a", 9), candidate("b", 10)),
            mapOf(9 to remote(), 10 to remote().copy(id = 10)),
            mapOf("a" to 9), emptySet(), settings,
        ) { _, _, _ ->
            listOf(change("rating", 4.0, null, "export"), change("progress", 0.5, 0.3, "export"))
        }
        val selections = hardcoverAutomaticSelections(rows)
        assertEquals(listOf("a" to HardcoverReconciliationField.RATING), selections.map { it.key to it.field })
        assertEquals(HardcoverMatchState.CONFIDENT, rows[1].state)
    }

    @Test fun permanentRejectionHidesChanges() {
        val rows = hardcoverReconciliationRows(
            listOf(Book(id = "a", title = "One")), listOf(snapshot(rating = 4.0)), listOf(candidate("a", 9)),
            mapOf(9 to remote()), emptyMap(), setOf(hardcoverRejection("a", null)), settings,
        ) { _, _, _ -> listOf(change("rating", 4.0, null, "export")) }
        assertEquals(HardcoverMatchState.REJECTED, rows.single().state)
        assertTrue(rows.single().items.isEmpty())
    }

    @Test fun disabledFieldsAreNotCompared() {
        val rows = hardcoverReconciliationRows(
            listOf(Book(id = "a", title = "One")), listOf(snapshot(rating = 4.0)), listOf(candidate("a", 9)),
            mapOf(9 to remote()), mapOf("a" to 9), emptySet(), settings.copy(enabledFields = setOf("status")),
        ) { _, _, _ -> listOf(change("rating", 4.0, null, "export")) }
        assertTrue(rows.single().items.isEmpty())
    }

    @Test fun historyKeepsNewestVersionAndLimit() {
        val base = (1..HARDCOVER_HISTORY_LIMIT).map {
            HardcoverReconciliationRecord("$it", it.toLong(), "k", "t", 9, "rating", "export", 1.0, 2.0, HardcoverRecordOutcome.APPLIED)
        }
        val update = base.last().copy(resolved = true)
        val extra = base.first().copy(id = "new", at = 10_000)
        val merged = hardcoverHistory(base, listOf(update, extra))
        assertEquals(HARDCOVER_HISTORY_LIMIT, merged.size)
        assertEquals("new", merged.first().id)
        assertTrue(merged.first { it.id == update.id }.resolved)
        assertFalse(merged.first { it.id == update.id }.undoable)
    }

    @Test fun undoRequiresBothValues() {
        val record = HardcoverReconciliationRecord("1", 1, "k", "t", 9, "rating", "import", null, 4.0, HardcoverRecordOutcome.APPLIED)
        assertFalse(record.undoable)
        assertTrue(record.copy(before = 3.0).undoable)
    }
}
