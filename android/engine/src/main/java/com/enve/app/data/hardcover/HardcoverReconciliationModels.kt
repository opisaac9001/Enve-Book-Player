package com.enve.app.data.hardcover

import com.enve.core.data.model.Book
import kotlinx.serialization.Serializable

enum class HardcoverReconciliationField(val key: String, val label: String, internal val tolerance: Double) {
    STATUS("status", "Reading status", 0.01),
    RATING("rating", "Rating", 0.01),
    PROGRESS("progress", "Progress", 0.005);

    companion object {
        fun of(key: String): HardcoverReconciliationField? = entries.firstOrNull { it.key == key }
    }
}

enum class HardcoverReconciliationPolicy(val key: String, val label: String) {
    MISSING("missing", "Fill gaps only"),
    HARDCOVER("hardcover", "Prefer Hardcover"),
    LIBRARY("library", "Prefer Enve"),
    NEWEST("newest", "Newest wins"),
    ASK("ask", "Always ask");

    companion object {
        fun of(key: String?): HardcoverReconciliationPolicy? = entries.firstOrNull { it.key == key }
    }
}

enum class HardcoverTransferDirection(val key: String) {
    IMPORT("import"),
    EXPORT("export");

    companion object {
        fun of(key: String?): HardcoverTransferDirection? = entries.firstOrNull { it.key == key }
    }
}

@Serializable
data class HardcoverReconciliationSettings(
    val enabledFields: Set<String> = HardcoverReconciliationField.entries.mapTo(mutableSetOf()) { it.key },
    val policies: Map<String, String> = emptyMap(),
    val automaticScan: Boolean = false,
    val automaticApply: Boolean = false,
) {
    fun enabled(field: HardcoverReconciliationField): Boolean = field.key in enabledFields

    fun policy(field: HardcoverReconciliationField): HardcoverReconciliationPolicy =
        HardcoverReconciliationPolicy.of(policies[field.key]) ?: HardcoverReconciliationPolicy.MISSING
}

enum class HardcoverMatchState { LINKED, CONFIDENT, REVIEW, UNMATCHED, REJECTED }

data class HardcoverReconciliationItem(
    val field: HardcoverReconciliationField,
    val local: Double?,
    val remote: Double?,
    val suggested: HardcoverTransferDirection?,
    val importNote: String?,
    val exportNote: String?,
    val importWarning: String?,
    val exportWarning: String?,
) {
    fun allows(direction: HardcoverTransferDirection): Boolean = note(direction) == null

    fun note(direction: HardcoverTransferDirection): String? =
        if (direction == HardcoverTransferDirection.IMPORT) importNote else exportNote

    fun warning(direction: HardcoverTransferDirection): String? =
        if (direction == HardcoverTransferDirection.IMPORT) importWarning else exportWarning

    val needsDecision: Boolean get() = suggested == null || warning(suggested) != null

    val automaticSafe: Boolean
        get() = suggested != null && warning(suggested) == null && when (suggested) {
            HardcoverTransferDirection.IMPORT -> local == null && remote != null
            HardcoverTransferDirection.EXPORT -> remote == null && local != null
        }
}

data class HardcoverReconciliationRow(
    val book: Book,
    val snapshot: HardcoverLibrarySnapshot,
    val candidate: HardcoverCandidate,
    val remote: HardcoverTransferBook?,
    val state: HardcoverMatchState,
    val items: List<HardcoverReconciliationItem>,
    val formats: Int,
) {
    val key: String get() = candidate.key
}

data class HardcoverReconciliationSummary(
    val local: Int = 0,
    val remote: Int = 0,
    val linked: Int = 0,
    val confident: Int = 0,
    val review: Int = 0,
    val unmatched: Int = 0,
    val rejected: Int = 0,
    val hardcoverOnly: Int = 0,
    val duplicates: Int = 0,
    val imports: Int = 0,
    val exports: Int = 0,
    val decisions: Int = 0,
)

data class HardcoverReconciliationScan(
    val accountKey: String,
    val scannedAt: Long,
    val books: List<Book>,
    val snapshots: List<HardcoverLibrarySnapshot>,
    val remote: List<HardcoverTransferBook>,
    val candidates: List<HardcoverCandidate>,
    val rows: List<HardcoverReconciliationRow>,
    val summary: HardcoverReconciliationSummary,
) {
    val remoteById: Map<Int, HardcoverTransferBook> by lazy { remote.associateBy { it.id } }
    val rowsByKey: Map<String, HardcoverReconciliationRow> by lazy { rows.associateBy { it.key } }
}

data class HardcoverChangeSelection(
    val key: String,
    val remoteId: Int,
    val title: String,
    val field: HardcoverReconciliationField,
    val direction: HardcoverTransferDirection,
    val local: Double?,
    val remote: Double?,
)

@Serializable
enum class HardcoverRecordOutcome { APPLIED, FAILED, SKIPPED, UNDONE }

@Serializable
data class HardcoverReconciliationRecord(
    val id: String,
    val at: Long,
    val key: String,
    val title: String,
    val remoteId: Int,
    val field: String,
    val direction: String,
    val before: Double?,
    val after: Double?,
    val outcome: HardcoverRecordOutcome,
    val message: String? = null,
    val automatic: Boolean = false,
    val resolved: Boolean = false,
) {
    val undoable: Boolean
        get() = outcome == HardcoverRecordOutcome.APPLIED && !resolved && before != null && after != null &&
            HardcoverReconciliationField.of(this.field) != null && HardcoverTransferDirection.of(direction) != null

    val retryable: Boolean
        get() = outcome == HardcoverRecordOutcome.FAILED && !resolved &&
            HardcoverReconciliationField.of(this.field) != null && HardcoverTransferDirection.of(direction) != null
}

enum class HardcoverReconciliationPhase { IDLE, SCANNING, APPLYING }

data class HardcoverReconciliationState(
    val accountKey: String? = null,
    val settings: HardcoverReconciliationSettings = HardcoverReconciliationSettings(),
    val rejected: Set<String> = emptySet(),
    val scan: HardcoverReconciliationScan? = null,
    val history: List<HardcoverReconciliationRecord> = emptyList(),
    val phase: HardcoverReconciliationPhase = HardcoverReconciliationPhase.IDLE,
    val progress: String? = null,
    val error: String? = null,
    val message: String? = null,
)
