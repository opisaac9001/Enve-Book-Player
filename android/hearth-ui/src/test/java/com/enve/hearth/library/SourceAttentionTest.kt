package com.enve.hearth.library

import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.provider.CatalogFailure
import com.enve.core.data.provider.CatalogFailureKind
import com.enve.core.data.provider.CatalogImportIssue
import com.enve.core.data.provider.CatalogImportReport
import com.enve.core.data.provider.CatalogImportStage
import com.enve.core.data.provider.catalogImportConnectionKey
import com.enve.core.data.provider.catalogImportScopeKey
import com.enve.engine.library.LibrarySyncOutcome
import com.enve.hearth.settings.SourceRowStatus
import com.enve.hearth.settings.sourceRowStatus
import com.enve.hearth.settings.sourceStatusMessage
import com.enve.hearth.settings.sourcesSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceAttentionTest {
    private val komga = connection("komga", BookSource.KOMGA, "Shelf")
    private val abs = connection("abs", BookSource.AUDIOBOOKSHELF, "Listening")
    private val network = CatalogImportReport(
        source = BookSource.KOMGA,
        failures = listOf(CatalogFailure(CatalogFailureKind.NETWORK, CatalogImportStage.BOOKS)),
    )
    private val rejected = CatalogImportReport(
        source = BookSource.AUDIOBOOKSHELF,
        failures = listOf(CatalogFailure(CatalogFailureKind.ACCESS_DENIED, CatalogImportStage.BOOKS, httpStatus = 401)),
    )

    @Test
    fun enabledSourceWithoutEvidenceIsNotReportedAsHealthyOrBroken() {
        assertTrue(sourceAttention(listOf(komga, abs), emptyMap()).isEmpty())
        assertEquals(SourceRowStatus.UNKNOWN, sourceRowStatus(komga, attention = null, serverBookCount = null))
        assertEquals(SourceRowStatus.RESPONDING, sourceRowStatus(komga, attention = null, serverBookCount = 12))
        assertTrue(sourceStatusMessage(attention = null, serverBookCount = null).startsWith("Status unknown"))
    }

    @Test
    fun importFailureOffersRetryAndRejectedCredentialsOfferSignIn() {
        val items = sourceAttention(listOf(komga, abs), mapOf("komga" to listOf(network), "abs" to listOf(rejected)))

        assertEquals(listOf("komga", "abs"), items.map { it.connectionId })
        assertEquals(listOf(SourceAction.RETRY, SourceAction.SIGN_IN), items.map { it.action })
        assertEquals("Shelf", items.first().name)
        assertTrue(items.first().message.contains("connection failed"))
        assertEquals(SourceRowStatus.IMPORT_INCOMPLETE, sourceRowStatus(komga, items[0], serverBookCount = 12))
        assertEquals(SourceRowStatus.NEEDS_SIGN_IN, sourceRowStatus(abs, items[1], serverBookCount = null))
    }

    @Test
    fun reauthFlagNeedsSignInWithoutAnImportReport() {
        val expired = komga.copy(needsReauth = true)

        val item = sourceAttention(listOf(expired), emptyMap()).single()

        assertEquals(SourceAction.SIGN_IN, item.action)
        assertEquals(SourceRowStatus.NEEDS_SIGN_IN, sourceRowStatus(expired, item, serverBookCount = null))
    }

    @Test
    fun disabledSourcesAreLeftOut() {
        val disabled = komga.copy(enabled = false)

        assertTrue(sourceAttention(listOf(disabled), mapOf("komga" to listOf(network))).isEmpty())
        assertEquals(SourceRowStatus.DISABLED, sourceRowStatus(disabled, attention = null, serverBookCount = null))
    }

    @Test
    fun homeMatchesIssuesToTheirExactConnection() {
        val issue = CatalogImportIssue(catalogImportConnectionKey("komga"), catalogImportScopeKey("komga", "lib"), network)

        val items = homeSourceAttention(listOf(komga, abs), listOf(issue), refreshError = "HTTP 500")

        assertEquals(listOf("komga"), items.map { it.connectionId })
    }

    @Test
    fun homeFallsBackToTheRefreshErrorWhenNoSourceReported() {
        val item = homeSourceAttention(listOf(komga), emptyList(), refreshError = "HTTP 502 Bad Gateway").single()

        assertNull(item.connectionId)
        assertEquals(SourceAction.RETRY, item.action)
        assertTrue(item.message.contains("502"))
        assertTrue(homeSourceAttention(listOf(komga), emptyList(), refreshError = null).isEmpty())
    }

    @Test
    fun homeKeepsIssuesThatMatchNoConnection() {
        val orphan = CatalogImportIssue(catalogImportConnectionKey(null), catalogImportScopeKey(null, null), network)

        val item = homeSourceAttention(emptyList(), listOf(orphan), refreshError = null).single()

        assertNull(item.connectionId)
        assertTrue(item.message.contains("connection failed"))
    }

    @Test
    fun failedSyncOutranksAnOlderSuccessTimestamp() {
        val failed = LibrarySyncOutcome(attempted = true, pulled = 2, pushed = 0, failedSources = listOf("Komga"))
        val clean = LibrarySyncOutcome(attempted = true, pulled = 2, pushed = 1, failedSources = emptyList())

        assertEquals(SyncStatusLine("Couldn't sync Komga", failed = true), homeSyncStatus(failed, "5m ago"))
        assertEquals(SyncStatusLine("Synced 5m ago", failed = false), homeSyncStatus(clean, "5m ago"))
        assertEquals(SyncStatusLine("Synced 5m ago", failed = false), homeSyncStatus(null, "5m ago"))
        assertNull(homeSyncStatus(clean, null))
    }

    @Test
    fun settingsSyncStatusReportsOnlyWhatWasObserved() {
        val clean = LibrarySyncOutcome(attempted = true, pulled = 3, pushed = 1, failedSources = emptyList())

        assertTrue(settingsSyncStatus(null, null).text.startsWith("Sync result unknown"))
        assertFalse(settingsSyncStatus(null, null).failed)
        assertEquals("Last sync finished: 3 pulled, 1 pushed.", settingsSyncStatus(clean, null).text)
        assertEquals("Server sync is off for this profile.", settingsSyncStatus(clean.copy(attempted = false), null).text)
        assertTrue(settingsSyncStatus(clean.copy(failedSources = listOf("Komga")), null).failed)
        assertTrue(settingsSyncStatus(clean, "HTTP 500").failed)
        assertTrue(settingsSyncStatus(clean, "HTTP 500").text.contains("500"))
    }

    @Test
    fun settingsSummaryCountsAttentionInsteadOfClaimingConnection() {
        assertEquals("No libraries connected", sourcesSummary(emptyList(), 0))
        assertEquals("2 sources enabled", sourcesSummary(listOf(komga, abs), 0))
        assertEquals("1 of 2 enabled", sourcesSummary(listOf(komga, abs.copy(enabled = false)), 0))
        assertEquals("2 sources · 1 needs attention", sourcesSummary(listOf(komga, abs), 1))
    }

    private fun connection(id: String, source: BookSource, name: String) =
        ProviderConnection(id = id, source = source, name = name, serverUrl = "https://example.invalid", username = "reader", createdAt = 0L)
}
