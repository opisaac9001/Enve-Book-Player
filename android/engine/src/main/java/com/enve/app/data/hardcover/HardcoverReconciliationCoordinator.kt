package com.enve.app.data.hardcover

import com.enve.core.data.model.Book
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

private const val AUTOMATIC_INTERVAL_MS = 15 * 60_000L
private const val HISTORY_BATCH = 25

@Singleton
class HardcoverReconciliationCoordinator @Inject constructor(
    private val service: HardcoverService,
    private val sync: HardcoverSyncService,
    private val links: HardcoverSyncStore,
    private val bridge: HardcoverLibraryBridge,
    private val store: HardcoverReconciliationStore,
    private val insights: HardcoverInsightsStore,
    private val notifier: HardcoverInsightsNotifier,
) {
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow(
        HardcoverReconciliationState(),
    )
    val state: StateFlow<HardcoverReconciliationState> = mutableState.asStateFlow()

    @Volatile private var lastAutomaticAt = 0L
    @Volatile private var historyAccount: String? = null

    suspend fun refreshAccount() {
        val account = service.activeAccountKey()
        if (account == historyAccount && mutableState.value.accountKey == account) return
        val history = account?.let { withContext(Dispatchers.IO) { store.history(it) } }.orEmpty()
        if (service.activeAccountKey() != account) return
        lastAutomaticAt = 0L
        historyAccount = account
        mutableState.update {
            if (it.accountKey == account) it.copy(history = history)
            else HardcoverReconciliationState(
                accountKey = account,
                history = history,
                settings = account?.let(store::settings) ?: HardcoverReconciliationSettings(),
                rejected = account?.let(store::rejected).orEmpty(),
            )
        }
    }

    fun updateSettings(transform: (HardcoverReconciliationSettings) -> HardcoverReconciliationSettings) {
        val updated = transform(mutableState.value.settings).let {
            if (it.automaticScan) it else it.copy(automaticApply = false)
        }
        val account = service.activeAccountKey() ?: return
        if (mutableState.value.accountKey != account) return
        store.saveSettings(account, updated)
        mutableState.update { it.copy(settings = updated) }
    }

    fun clearMessages() {
        mutableState.update { it.copy(error = null, message = null) }
    }

    suspend fun scan() {
        exclusive(HardcoverReconciliationPhase.SCANNING) { account -> scanLocked(account) }
    }

    suspend fun foreground(force: Boolean) {
        refreshAccount()
        val settings = mutableState.value.settings
        if (!settings.automaticScan || service.activeAccountKey() == null) return
        val now = System.currentTimeMillis()
        if (!force && now - lastAutomaticAt < AUTOMATIC_INTERVAL_MS) return
        exclusive(HardcoverReconciliationPhase.SCANNING, quiet = true) { account ->
            lastAutomaticAt = now
            val scan = scanLocked(account)
            val current = mutableState.value.settings
            if (current.automaticScan && current.automaticApply) {
                val selections = hardcoverAutomaticSelections(scan.rows)
                if (selections.isNotEmpty()) {
                    mutableState.update { it.copy(phase = HardcoverReconciliationPhase.APPLYING) }
                    applyLocked(account, selections, automatic = true, fresh = false)
                }
            }
        }
    }

    suspend fun apply(selections: List<HardcoverChangeSelection>) {
        if (selections.isEmpty()) return
        exclusive(HardcoverReconciliationPhase.APPLYING) { account ->
            applyLocked(account, selections, automatic = false, fresh = false)
        }
    }

    suspend fun retry(record: HardcoverReconciliationRecord) {
        if (!record.retryable) return
        val field = HardcoverReconciliationField.of(record.field) ?: return
        val direction = HardcoverTransferDirection.of(record.direction) ?: return
        exclusive(HardcoverReconciliationPhase.APPLYING) { account ->
            if (currentScan(account) == null) scanLocked(account)
            val selection = HardcoverChangeSelection(record.key, record.remoteId, record.title, field, direction, null, null)
            val results = applyLocked(account, listOf(selection), automatic = false, fresh = true)
            if (results.any { it.outcome == HardcoverRecordOutcome.APPLIED }) {
                remember(account, listOf(record.copy(resolved = true)))
            }
        }
    }

    suspend fun undo(record: HardcoverReconciliationRecord) {
        if (!record.undoable) return
        val field = HardcoverReconciliationField.of(record.field) ?: return
        val direction = HardcoverTransferDirection.of(record.direction) ?: return
        val before = record.before ?: return
        exclusive(HardcoverReconciliationPhase.APPLYING) { account ->
            val session = session(account)
            val book = bridge.books().firstOrNull { it.hardcoverLocalKey() == record.key }
                ?: throw HardcoverException("${record.title} is no longer in your Enve library.")
            val remote = service.transferBook(session = session, id = record.remoteId)
                ?: throw HardcoverException("${record.title} is no longer on Hardcover.")
            guard(account)
            val local = bridge.snapshot(book)
            val current = if (direction == HardcoverTransferDirection.IMPORT) local.value(field) else remote.value(field)
            if (!field.same(current, record.after)) {
                throw HardcoverException("${record.title} changed after this update, so it wasn't undone.")
            }
            write(account, session, book, local, remote, field, direction, before)
            val undo = record.copy(
                id = UUID.randomUUID().toString(),
                at = System.currentTimeMillis(),
                before = record.after,
                after = before,
                outcome = HardcoverRecordOutcome.UNDONE,
                message = null,
                automatic = false,
                resolved = true,
            )
            remember(account, listOf(record.copy(resolved = true), undo))
            mutableState.update { it.copy(message = "Undid ${field.label.lowercase()} for ${record.title}.") }
        }
    }

    suspend fun approve(key: String, remoteId: Int) {
        exclusive(null) { account -> link(account, mapOf(key to remoteId)) }
    }

    suspend fun approveConfident() {
        exclusive(null) { account ->
            val scan = currentScan(account) ?: return@exclusive
            val confident = scan.rows.filter { it.state == HardcoverMatchState.CONFIDENT }
                .associate { it.key to checkNotNull(it.candidate.remoteId) }
            link(account, confident)
        }
    }

    suspend fun reject(key: String, remoteId: Int?) {
        exclusive(null) { account ->
            val rejected = withContext(Dispatchers.IO) { store.reject(account, hardcoverRejection(key, remoteId)) }
            guard(account)
            val linked = links.match(key)?.hardcoverBookId
            if (linked != null && (remoteId == null || linked == remoteId)) sync.unlink(key)
            mutableState.update { it.copy(rejected = rejected) }
            rebuild(account)
        }
    }

    suspend fun restore(token: String) {
        exclusive(null) { account ->
            val rejected = withContext(Dispatchers.IO) { store.restore(account, token) }
            mutableState.update { it.copy(rejected = rejected) }
            rebuild(account)
        }
    }

    private suspend fun link(account: String, pairs: Map<String, Int>) {
        val scan = currentScan(account) ?: return
        var linked = 0
        pairs.forEach { (key, remoteId) ->
            val row = scan.rowsByKey[key] ?: return@forEach
            val remote = scan.remoteById[remoteId] ?: return@forEach
            val token = hardcoverRejection(key, remoteId)
            if (token in mutableState.value.rejected) {
                val rejected = withContext(Dispatchers.IO) { store.restore(account, token) }
                mutableState.update { it.copy(rejected = rejected) }
            }
            guard(account)
            sync.confirmMatch(row.book, HardcoverBookResult(remote.id, remote.title, remote.author, remote.cover, null))
            linked++
        }
        rebuild(account)
        mutableState.update { it.copy(message = if (linked == 1) "Linked 1 book." else "Linked $linked books.") }
    }

    private suspend fun scanLocked(account: String): HardcoverReconciliationScan {
        val session = session(account)
        mutableState.update { it.copy(progress = "Reading your Enve library") }
        val books = bridge.books()
        guard(account)
        mutableState.update { it.copy(progress = "Reading your Hardcover library") }
        val remote = service.transferBooks(session = session)
        guard(account)
        mutableState.update { it.copy(progress = "Comparing ${books.size} books") }
        val scan = withContext(Dispatchers.Default) {
            build(account, books, books.map(bridge::snapshot), remote, System.currentTimeMillis())
        }
        guard(account)
        val preferences = insights.settings(account)
        val previous = insights.snapshot(account)
        val available = scan.candidates.mapNotNull { it.remoteId }.toSet()
        val freshIds = if (previous.scannedAt > 0) available - previous.available else emptySet()
        val history = withContext(Dispatchers.Default) { HardcoverInsights.history(remote, preferences) }
        val notes = if (preferences.importReviews) HardcoverInsights.notes(remote, previous.notes, scan.scannedAt) else previous.notes
        guard(account)
        insights.saveSnapshot(account, previous.copy(
            scannedAt = scan.scannedAt, available = available, newlyAvailable = freshIds, history = history, notes = notes,
        ))
        guard(account)
        if (preferences.notifyAvailable && previous.scannedAt != 0L) {
            val fresh = remote.filter { item ->
                item.id in freshIds && (item.status == 1 || item.lists.isNotEmpty())
            }
            notifier.notifyAvailable(fresh.map { it.title })
        }
        mutableState.update { it.copy(scan = scan, progress = null) }
        return scan
    }

    suspend fun refreshPlan() = mutex.withLock {
        val account = service.activeAccountKey() ?: return@withLock
        val scan = currentScan(account) ?: return@withLock
        val rebuilt = withContext(Dispatchers.Default) {
            build(account, scan.books, scan.snapshots, scan.remote, scan.scannedAt)
        }
        if (account == service.activeAccountKey()) {
            mutableState.update { if (it.scan === scan) it.copy(scan = rebuilt) else it }
        }
    }

    private suspend fun rebuild(account: String) {
        val scan = currentScan(account) ?: return
        val rebuilt = withContext(Dispatchers.Default) {
            build(account, scan.books, scan.snapshots, scan.remote, scan.scannedAt)
        }
        guard(account)
        mutableState.update { it.copy(scan = rebuilt) }
    }

    private fun build(
        account: String,
        books: List<Book>,
        snapshots: List<HardcoverLibrarySnapshot>,
        remote: List<HardcoverTransferBook>,
        scannedAt: Long,
    ): HardcoverReconciliationScan {
        val saved = links.matches.value.mapValues { it.value.hardcoverBookId }
        val rejected = mutableState.value.rejected
        val candidates = HardcoverComparison.matches(
            books = books,
            snapshots = snapshots,
            remote = remote,
            saved = saved,
            rejected = rejected,
        )
        val rows = hardcoverReconciliationRows(
            books, snapshots, candidates, remote.associateBy { it.id }, saved, rejected,
            mutableState.value.settings, ::changes,
        )
        return HardcoverReconciliationScan(
            accountKey = account,
            scannedAt = scannedAt,
            books = books,
            snapshots = snapshots,
            remote = remote,
            candidates = candidates,
            rows = rows,
            summary = hardcoverReconciliationSummary(rows, remote),
        )
    }

    private fun changes(local: HardcoverLibrarySnapshot, remote: HardcoverTransferBook, policy: String): List<HardcoverChange> =
        HardcoverComparison.changes(local = local, remote = remote, policy = policy)

    private suspend fun applyLocked(
        account: String,
        selections: List<HardcoverChangeSelection>,
        automatic: Boolean,
        fresh: Boolean,
    ): List<HardcoverReconciliationRecord> {
        val scan = currentScan(account) ?: throw HardcoverException("Scan your libraries before applying changes.")
        val session = session(account)
        val books = bridge.books().associateBy { it.hardcoverLocalKey() }
        guard(account)
        val pending = selections.distinctBy { it.key to it.field }
        val remoteCache = HashMap<Int, HardcoverTransferBook?>()
        val results = mutableListOf<HardcoverReconciliationRecord>()
        val unsaved = mutableListOf<HardcoverReconciliationRecord>()
        val applied = mutableSetOf<Pair<String, HardcoverReconciliationField>>()
        try {
            pending.forEachIndexed { index, selection ->
                mutableState.update { it.copy(progress = "Applying ${index + 1} of ${pending.size}") }
                val record = applyOne(account, session, scan, books, remoteCache, selection, automatic, fresh)
                if (record.outcome == HardcoverRecordOutcome.APPLIED) applied += selection.key to selection.field
                results += record
                unsaved += record
                if (unsaved.size >= HISTORY_BATCH) {
                    remember(account, unsaved.toList())
                    unsaved.clear()
                }
            }
        } finally {
            if (unsaved.isNotEmpty()) withContext(NonCancellable) { remember(account, unsaved.toList()) }
        }
        guard(account)
        mutableState.update { state ->
            state.copy(
                scan = state.scan?.takeIf { it.accountKey == account }?.withoutApplied(applied),
                progress = null,
                message = applyMessage(results, automatic),
            )
        }
        return results
    }

    private suspend fun applyOne(
        account: String,
        session: HardcoverSession,
        scan: HardcoverReconciliationScan,
        books: Map<String, Book>,
        remoteCache: MutableMap<Int, HardcoverTransferBook?>,
        selection: HardcoverChangeSelection,
        automatic: Boolean,
        fresh: Boolean,
    ): HardcoverReconciliationRecord {
        fun record(outcome: HardcoverRecordOutcome, message: String?, before: Double? = null, after: Double? = null) =
            HardcoverReconciliationRecord(
                id = UUID.randomUUID().toString(),
                at = System.currentTimeMillis(),
                key = selection.key,
                title = selection.title,
                remoteId = selection.remoteId,
                field = selection.field.key,
                direction = selection.direction.key,
                before = before,
                after = after,
                outcome = outcome,
                message = message,
                automatic = automatic,
            )
        val book = books[selection.key] ?: return record(HardcoverRecordOutcome.SKIPPED, "No longer in your Enve library.")
        val row = scan.rowsByKey[selection.key]
        if (row == null || links.match(selection.key)?.hardcoverBookId != selection.remoteId) {
            return record(HardcoverRecordOutcome.SKIPPED, "The Hardcover link changed. Scan again to review.")
        }
        return try {
            val remote = remoteCache.getOrPut(selection.remoteId) { service.transferBook(session = session, id = selection.remoteId) }
                ?: return record(HardcoverRecordOutcome.SKIPPED, "No longer on Hardcover.")
            guard(account)
            val local = bridge.snapshot(book)
            val group = formatGroup(scan, row)
            val item = hardcoverReconciliationItems(local, remote, mutableState.value.settings, group, ::changes)
                .firstOrNull { it.field == selection.field }
                ?: return record(HardcoverRecordOutcome.SKIPPED, "Already in sync.")
            if (!fresh && (!item.field.same(item.local, selection.local) || !item.field.same(item.remote, selection.remote))) {
                return record(HardcoverRecordOutcome.SKIPPED, "Changed since the scan. Scan again to review.")
            }
            item.note(selection.direction)?.let { return record(HardcoverRecordOutcome.SKIPPED, it) }
            if (automatic && !item.automaticSafe) return record(HardcoverRecordOutcome.SKIPPED, "Needs your review.")
            val (before, after) = if (selection.direction == HardcoverTransferDirection.IMPORT) item.local to item.remote
            else item.remote to item.local
            val value = after ?: return record(HardcoverRecordOutcome.SKIPPED, "Nothing to copy.")
            write(account, session, book, local, remote, selection.field, selection.direction, value)
            remoteCache.remove(selection.remoteId)
            record(HardcoverRecordOutcome.APPLIED, null, before, value)
        } catch (e: CancellationException) {
            throw e
        } catch (e: HardcoverAccountChangedException) {
            throw e
        } catch (e: Exception) {
            record(HardcoverRecordOutcome.FAILED, e.message ?: "Hardcover didn't accept the change.")
        }
    }

    private suspend fun write(
        account: String,
        session: HardcoverSession,
        book: Book,
        local: HardcoverLibrarySnapshot,
        remote: HardcoverTransferBook,
        field: HardcoverReconciliationField,
        direction: HardcoverTransferDirection,
        value: Double,
    ) {
        guard(account)
        when (direction) {
            HardcoverTransferDirection.IMPORT -> bridge.apply(book = book, expected = local, field = field.key, value = value)
            HardcoverTransferDirection.EXPORT -> when (field) {
                HardcoverReconciliationField.STATUS ->
                    service.transferStatus(session = session, id = remote.id, status = value.roundToInt())
                HardcoverReconciliationField.RATING ->
                    service.transferRating(session = session, userBookId = checkNotNull(remote.userBookId), rating = value)
                HardcoverReconciliationField.PROGRESS ->
                    service.transferProgress(session = session, id = remote.id, editionId = checkNotNull(remote.editionId), progress = value)
            }
        }
        guard(account)
    }

    private fun formatGroup(scan: HardcoverReconciliationScan, row: HardcoverReconciliationRow): HardcoverFormatGroup {
        val remoteId = row.candidate.remoteId ?: return HardcoverFormatGroup()
        val members = scan.rows.filter {
            it.candidate.remoteId == remoteId &&
                (it.state == HardcoverMatchState.LINKED || it.state == HardcoverMatchState.CONFIDENT)
        }
        if (members.size <= 1) return HardcoverFormatGroup()
        val conflicting = HardcoverReconciliationField.entries.filterTo(mutableSetOf()) { field ->
            val values = members.mapNotNull { it.snapshot.value(field) }
            values.any { !field.same(it, values.first()) }
        }
        return HardcoverFormatGroup(members.size, members.first().key == row.key, conflicting)
    }

    private fun applyMessage(results: List<HardcoverReconciliationRecord>, automatic: Boolean): String {
        val applied = results.count { it.outcome == HardcoverRecordOutcome.APPLIED }
        val failed = results.count { it.outcome == HardcoverRecordOutcome.FAILED }
        val skipped = results.count { it.outcome == HardcoverRecordOutcome.SKIPPED }
        return listOfNotNull(
            (if (automatic) "Filled $applied missing values" else "Applied $applied changes"),
            failed.takeIf { it > 0 }?.let { "$it failed" },
            skipped.takeIf { it > 0 }?.let { "$it skipped" },
        ).joinToString(" • ")
    }

    private suspend fun remember(account: String, records: List<HardcoverReconciliationRecord>) {
        val history = withContext(Dispatchers.IO) { store.record(account, records) }
        mutableState.update { if (it.accountKey == account) it.copy(history = history) else it }
    }

    private fun currentScan(account: String): HardcoverReconciliationScan? =
        mutableState.value.scan?.takeIf { it.accountKey == account }

    private suspend fun session(account: String): HardcoverSession {
        val session = service.currentSession()
        if (session == null || session.accountKey != account) throw HardcoverAccountChangedException()
        guard(account)
        return session
    }

    private suspend fun guard(account: String) {
        currentCoroutineContext().ensureActive()
        if (service.activeAccountKey() != account) throw HardcoverAccountChangedException()
    }

    private suspend fun exclusive(
        phase: HardcoverReconciliationPhase?,
        quiet: Boolean = false,
        block: suspend (String) -> Unit,
    ) {
        if (!mutex.tryLock()) {
            if (!quiet) mutableState.update { it.copy(message = "Hardcover comparison is already working.") }
            return
        }
        try {
            refreshAccount()
            val account = service.activeAccountKey()
            if (account == null) {
                if (!quiet) mutableState.update { it.copy(error = "Connect Hardcover to compare libraries.") }
                return
            }
            mutableState.update {
                it.copy(phase = phase ?: it.phase, error = null, message = if (quiet) it.message else null)
            }
            block(account)
        } catch (e: CancellationException) {
            throw e
        } catch (_: HardcoverAccountChangedException) {
            mutableState.update { it.copy(scan = null, error = "The Hardcover account changed. Scan again.") }
            refreshAccount()
        } catch (e: Exception) {
            mutableState.update { it.copy(error = e.message ?: "Couldn't compare with Hardcover.") }
        } finally {
            mutableState.update { it.copy(phase = HardcoverReconciliationPhase.IDLE, progress = null) }
            mutex.unlock()
        }
    }
}
