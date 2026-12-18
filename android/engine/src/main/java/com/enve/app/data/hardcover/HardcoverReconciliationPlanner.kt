package com.enve.app.data.hardcover

import com.enve.core.data.model.Book
import kotlin.math.abs

internal const val HARDCOVER_HISTORY_LIMIT = 200
private const val STATUS_READ = 3
private const val COMPLETE = 0.995

internal typealias HardcoverChangeSource = (HardcoverLibrarySnapshot, HardcoverTransferBook, String) -> List<HardcoverChange>

internal data class HardcoverFormatGroup(
    val size: Int = 1,
    val leader: Boolean = true,
    val conflicting: Set<HardcoverReconciliationField> = emptySet(),
)

internal fun HardcoverReconciliationField.same(a: Double?, b: Double?): Boolean =
    if (a == null || b == null) a == b else abs(a - b) <= tolerance

internal fun HardcoverLibrarySnapshot.value(field: HardcoverReconciliationField): Double? = when (field) {
    HardcoverReconciliationField.STATUS -> status?.toDouble()
    HardcoverReconciliationField.RATING -> rating
    HardcoverReconciliationField.PROGRESS -> progress
}

internal fun HardcoverTransferBook.value(field: HardcoverReconciliationField): Double? = when (field) {
    HardcoverReconciliationField.STATUS -> status?.toDouble()
    HardcoverReconciliationField.RATING -> rating
    HardcoverReconciliationField.PROGRESS -> progress
}

internal fun hardcoverRejection(key: String, remoteId: Int?): String = "$key:${remoteId ?: "*"}"

internal fun hardcoverMatchState(
    candidate: HardcoverCandidate,
    saved: Map<String, Int>,
    rejected: Set<String>,
): HardcoverMatchState {
    val remoteId = candidate.remoteId
    return when {
        hardcoverRejection(candidate.key, null) in rejected -> HardcoverMatchState.REJECTED
        remoteId == null -> if (candidate.alternatives.isEmpty()) HardcoverMatchState.UNMATCHED else HardcoverMatchState.REVIEW
        saved[candidate.key] == remoteId -> HardcoverMatchState.LINKED
        candidate.confident -> HardcoverMatchState.CONFIDENT
        else -> HardcoverMatchState.REVIEW
    }
}

internal fun hardcoverReconciliationRows(
    books: List<Book>,
    snapshots: List<HardcoverLibrarySnapshot>,
    candidates: List<HardcoverCandidate>,
    remote: Map<Int, HardcoverTransferBook>,
    saved: Map<String, Int>,
    rejected: Set<String>,
    settings: HardcoverReconciliationSettings,
    changes: HardcoverChangeSource,
): List<HardcoverReconciliationRow> {
    val states = candidates.map { hardcoverMatchState(it, saved, rejected) }
    val members = candidates.indices
        .filter { states[it] == HardcoverMatchState.LINKED || states[it] == HardcoverMatchState.CONFIDENT }
        .groupBy { checkNotNull(candidates[it].remoteId) }
    val groups = HashMap<Int, HardcoverFormatGroup>(candidates.size)
    members.values.forEach { indices ->
        val conflicting = HardcoverReconciliationField.entries.filterTo(mutableSetOf()) { field ->
            val values = indices.mapNotNull { snapshots[it].value(field) }
            values.any { !field.same(it, values.first()) }
        }
        indices.forEachIndexed { position, index ->
            groups[index] = HardcoverFormatGroup(indices.size, position == 0, conflicting)
        }
    }
    return candidates.indices.map { index ->
        val candidate = candidates[index]
        val remoteBook = candidate.remoteId?.let(remote::get)
        val group = groups[index]
        HardcoverReconciliationRow(
            book = books[index],
            snapshot = snapshots[index],
            candidate = candidate,
            remote = remoteBook,
            state = states[index],
            items = if (group != null && remoteBook != null) {
                hardcoverReconciliationItems(snapshots[index], remoteBook, settings, group, changes)
            } else {
                emptyList()
            },
            formats = group?.size ?: 1,
        )
    }
}

internal fun hardcoverReconciliationItems(
    snapshot: HardcoverLibrarySnapshot,
    remote: HardcoverTransferBook,
    settings: HardcoverReconciliationSettings,
    group: HardcoverFormatGroup,
    changes: HardcoverChangeSource,
): List<HardcoverReconciliationItem> =
    HardcoverReconciliationField.entries
        .filter(settings::enabled)
        .groupBy(settings::policy)
        .flatMap { (policy, fields) ->
            val keys = fields.mapTo(mutableSetOf()) { it.key }
            changes(snapshot, remote, policy.key).filter { it.field in keys }
        }
        .mapNotNull { hardcoverReconciliationItem(it, snapshot, remote, group) }
        .distinctBy { it.field }
        .sortedBy { it.field.ordinal }

internal fun hardcoverReconciliationItem(
    change: HardcoverChange,
    snapshot: HardcoverLibrarySnapshot,
    remote: HardcoverTransferBook,
    group: HardcoverFormatGroup,
): HardcoverReconciliationItem? {
    val field = HardcoverReconciliationField.of(change.field) ?: return null
    if (field.same(change.local, change.remote)) return null
    val importNote = importNote(field, change, snapshot)
    val exportNote = exportNote(field, change, remote, group)
    val importWarning = change.warning ?: importWarning(field, change, remote)
    val exportWarning = change.warning ?: exportWarning(field, change)
    val suggested = HardcoverTransferDirection.of(change.suggested)?.takeIf {
        if (it == HardcoverTransferDirection.IMPORT) importNote == null else exportNote == null
    }
    return HardcoverReconciliationItem(field, change.local, change.remote, suggested, importNote, exportNote, importWarning, exportWarning)
}

private fun importNote(field: HardcoverReconciliationField, change: HardcoverChange, snapshot: HardcoverLibrarySnapshot): String? =
    when {
        change.remote == null -> "Hardcover has nothing to copy."
        field == HardcoverReconciliationField.STATUS && snapshot.protectedStatus ->
            "Enve protects this book’s active or existing reading state."
        field == HardcoverReconciliationField.STATUS && snapshot.writableStatuses?.contains(change.remote.toInt()) == false ->
            "This library can't store that reading status."
        field == HardcoverReconciliationField.RATING && hardcoverWholeRating(change.remote) == null ->
            "This library only accepts whole-star ratings."
        !change.canImport || !snapshot.can(field) -> "This library can't store ${field.label.lowercase()}."
        else -> null
    }

private fun exportNote(
    field: HardcoverReconciliationField,
    change: HardcoverChange,
    remote: HardcoverTransferBook,
    group: HardcoverFormatGroup,
): String? {
    val local = change.local
    return when {
        local == null -> "Enve has nothing to send."
        !change.canExport -> "Hardcover doesn't accept this change."
        field in group.conflicting -> "Your formats of this book disagree, so neither is sent."
        !group.leader -> "Sent with the other format of this book."
        field == HardcoverReconciliationField.RATING && remote.userBookId == null ->
            "Add this book to your Hardcover library first."
        field == HardcoverReconciliationField.PROGRESS && remote.editionId == null ->
            "Choose an edition on Hardcover first."
        field == HardcoverReconciliationField.PROGRESS && remote.finished() && local < COMPLETE ->
            "Finished on Hardcover. Start a re-read there; Enve never resets a completed read."
        else -> null
    }
}

private fun importWarning(field: HardcoverReconciliationField, change: HardcoverChange, remote: HardcoverTransferBook): String? {
    val local = change.local
    val value = change.remote ?: return null
    return when (field) {
        HardcoverReconciliationField.STATUS -> if (value.toInt() == STATUS_READ && local?.toInt() != STATUS_READ) {
            val date = remote.reads.mapNotNull { it.finished }.maxOrNull()
            if (date == null) "Enve records today as the finish date." else "Hardcover finished $date; Enve records today as the finish date."
        } else {
            null
        }
        HardcoverReconciliationField.PROGRESS -> if (local != null && value < local) "Lowers your Enve progress." else null
        HardcoverReconciliationField.RATING -> null
    }
}

private fun exportWarning(field: HardcoverReconciliationField, change: HardcoverChange): String? {
    val remote = change.remote
    val value = change.local ?: return null
    return when (field) {
        HardcoverReconciliationField.STATUS -> when {
            value.toInt() == STATUS_READ && remote?.toInt() != STATUS_READ -> "Hardcover records today as the finish date."
            remote?.toInt() == STATUS_READ -> "Moves a finished book to another shelf. Hardcover keeps its completed reads."
            else -> null
        }
        HardcoverReconciliationField.PROGRESS -> if (remote != null && value < remote) "Lowers your Hardcover progress." else null
        HardcoverReconciliationField.RATING -> null
    }
}

private fun HardcoverLibrarySnapshot.can(field: HardcoverReconciliationField): Boolean = when (field) {
    HardcoverReconciliationField.STATUS -> canStatus
    HardcoverReconciliationField.RATING -> canRate
    HardcoverReconciliationField.PROGRESS -> canProgress
}

private fun HardcoverTransferBook.finished(): Boolean =
    status == STATUS_READ || (reads.isNotEmpty() && reads.none { it.finished == null })

internal fun hardcoverReconciliationSummary(
    rows: List<HardcoverReconciliationRow>,
    remote: List<HardcoverTransferBook>,
): HardcoverReconciliationSummary {
    val claimed = rows.filter { it.state != HardcoverMatchState.REJECTED }
        .flatMapTo(HashSet()) { listOfNotNull(it.candidate.remoteId) + it.candidate.alternatives }
    val actionable = rows.filter { it.state == HardcoverMatchState.LINKED }.flatMap { it.items }
    return HardcoverReconciliationSummary(
        local = rows.size,
        remote = remote.size,
        linked = rows.count { it.state == HardcoverMatchState.LINKED },
        confident = rows.count { it.state == HardcoverMatchState.CONFIDENT },
        review = rows.count { it.state == HardcoverMatchState.REVIEW },
        unmatched = rows.count { it.state == HardcoverMatchState.UNMATCHED },
        rejected = rows.count { it.state == HardcoverMatchState.REJECTED },
        hardcoverOnly = remote.count { it.id !in claimed },
        duplicates = rows.count { it.formats > 1 },
        imports = actionable.count { it.suggested == HardcoverTransferDirection.IMPORT && !it.needsDecision },
        exports = actionable.count { it.suggested == HardcoverTransferDirection.EXPORT && !it.needsDecision },
        decisions = actionable.count { it.needsDecision },
    )
}

internal fun HardcoverReconciliationRow.selection(
    item: HardcoverReconciliationItem,
    direction: HardcoverTransferDirection,
): HardcoverChangeSelection = HardcoverChangeSelection(
    key = key,
    remoteId = checkNotNull(candidate.remoteId),
    title = book.title,
    field = item.field,
    direction = direction,
    local = item.local,
    remote = item.remote,
)

internal fun hardcoverAutomaticSelections(rows: List<HardcoverReconciliationRow>): List<HardcoverChangeSelection> =
    rows.filter { it.state == HardcoverMatchState.LINKED }.flatMap { row ->
        row.items.filter { it.automaticSafe }.map { row.selection(it, checkNotNull(it.suggested)) }
    }

fun hardcoverSuggestedSelections(
    rows: List<HardcoverReconciliationRow>,
    fields: Set<HardcoverReconciliationField>,
): List<HardcoverChangeSelection> =
    rows.filter { it.state == HardcoverMatchState.LINKED }.flatMap { row ->
        row.items.filter { it.field in fields && !it.needsDecision }.map { row.selection(it, checkNotNull(it.suggested)) }
    }

fun hardcoverRowSelections(
    row: HardcoverReconciliationRow,
    directions: Map<HardcoverReconciliationField, HardcoverTransferDirection?>,
): List<HardcoverChangeSelection> {
    if (row.state != HardcoverMatchState.LINKED) return emptyList()
    return row.items.mapNotNull { item ->
        val direction = if (item.field in directions) directions[item.field] else item.suggested
        direction?.takeIf(item::allows)?.let { row.selection(item, it) }
    }
}

internal fun hardcoverHistory(
    existing: List<HardcoverReconciliationRecord>,
    updates: List<HardcoverReconciliationRecord>,
): List<HardcoverReconciliationRecord> =
    (updates + existing).distinctBy { it.id }.sortedByDescending { it.at }.take(HARDCOVER_HISTORY_LIMIT)

internal fun HardcoverReconciliationScan.withoutApplied(
    applied: Set<Pair<String, HardcoverReconciliationField>>,
): HardcoverReconciliationScan {
    if (applied.isEmpty()) return this
    val updated = rows.map { row ->
        if (applied.none { it.first == row.key }) row
        else row.copy(items = row.items.filterNot { (row.key to it.field) in applied })
    }
    return copy(rows = updated, summary = hardcoverReconciliationSummary(updated, remote))
}
