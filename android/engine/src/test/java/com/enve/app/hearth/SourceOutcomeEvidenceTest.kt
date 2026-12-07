package com.enve.app.hearth

import com.enve.app.data.sync.ServerStatusSyncResult
import com.enve.core.data.model.BookSource
import com.enve.core.data.provider.CatalogFailure
import com.enve.core.data.provider.CatalogFailureKind
import com.enve.core.data.provider.CatalogImportIssue
import com.enve.core.data.provider.CatalogImportReport
import com.enve.core.data.provider.CatalogImportStage
import com.enve.core.data.provider.catalogImportConnectionKey
import com.enve.core.data.provider.catalogImportScopeKey
import com.enve.engine.library.LibrarySyncOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceOutcomeEvidenceTest {
    private val report = CatalogImportReport(
        source = BookSource.KOMGA,
        failures = listOf(CatalogFailure(CatalogFailureKind.HTTP, CatalogImportStage.BOOKS, httpStatus = 503)),
    )

    @Test
    fun `catalog issues are grouped under their exact connection`() {
        val issues = listOf(
            issue("komga-a", "library-1"),
            issue("komga-a", "library-2"),
            issue("removed", "library-1"),
        )

        val grouped = catalogIssuesByConnection(issues, listOf("komga-a", "komga-b"))

        assertEquals(setOf("komga-a"), grouped.keys)
        assertEquals(listOf(report, report), grouped.getValue("komga-a"))
    }

    @Test
    fun `refresh counts as verified only without a catalog error or failed sync source`() {
        val clean = ServerStatusSyncResult(attemptedStrategyCount = 3, pulledItemCount = 1, pushedItemCount = 0, failedStrategies = emptyList())

        assertTrue(refreshVerified(refreshError = null, sync = clean))
        assertFalse(refreshVerified(refreshError = "Library import failed", sync = clean))
        assertFalse(refreshVerified(refreshError = null, sync = clean.copy(failedStrategies = listOf("Komga"))))
    }

    @Test
    fun `sync outcome keeps failures and marks a skipped sync as not attempted`() {
        val failed = ServerStatusSyncResult(attemptedStrategyCount = 2, pulledItemCount = 4, pushedItemCount = 1, failedStrategies = listOf("Komga"))
        val skipped = ServerStatusSyncResult(0, 0, 0, emptyList())

        assertEquals(LibrarySyncOutcome(attempted = true, pulled = 4, pushed = 1, failedSources = listOf("Komga")), failed.toLibrarySyncOutcome())
        assertFalse(skipped.toLibrarySyncOutcome().attempted)
    }

    private fun issue(connectionId: String, libraryId: String) = CatalogImportIssue(
        connectionKey = catalogImportConnectionKey(connectionId),
        scopeKey = catalogImportScopeKey(connectionId, libraryId),
        report = report,
    )
}
