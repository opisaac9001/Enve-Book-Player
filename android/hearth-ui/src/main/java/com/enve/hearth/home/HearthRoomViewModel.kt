package com.enve.hearth.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.enve.core.data.local.ReadingGoalStore
import com.enve.core.data.model.AnnotationKind
import com.enve.core.data.model.AnnotationMedia
import com.enve.core.data.model.Book
import com.enve.core.data.model.HistorySession
import com.enve.core.data.model.ReaderAnnotation
import com.enve.engine.annotations.AnnotationsFacade
import com.enve.engine.library.LibraryFacade
import com.enve.engine.playback.PlaybackFacade
import com.enve.engine.playback.PlaybackQueueItem
import com.enve.engine.room.HearthRoomFacade
import com.enve.engine.room.HearthRoomSettings
import com.enve.engine.room.RoomAccount
import com.enve.engine.room.RoomAccountLink
import com.enve.engine.room.RoomAccountResult
import com.enve.engine.room.RoomDesign
import com.enve.engine.room.RoomDevice
import com.enve.engine.room.RoomFocus
import com.enve.engine.room.RoomPassage
import com.enve.hearth.journal.JournalActivityPolicy
import com.enve.hearth.journal.ReadingGoalPolicy
import com.enve.hearth.journal.ReadingHistory
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject

internal data class RoomDraft(
    val enabled: Boolean,
    val design: RoomDesign,
    val device: RoomDevice,
    val accountId: String?,
)

internal data class RoomConflict(
    val connectionId: String,
    val revision: Int,
    val mine: RoomDesign,
    val theirs: RoomDesign,
    val applying: Boolean,
)

internal data class RoomSyncState(
    val busy: Boolean = false,
    val message: String? = null,
    val conflict: RoomConflict? = null,
)

internal data class RoomFramedPassage(val book: Book, val annotation: ReaderAnnotation)

internal data class RoomFocusView(
    val phase: RoomFocusPhase = RoomFocusPhase.IDLE,
    val minutes: Int = RoomFocus.DEFAULT_MINUTES,
    val remainingMs: Long = RoomFocus.DEFAULT_MINUTES * 60_000L,
    val creditedSeconds: Long = 0L,
)

private data class AccountCopy(val revision: Int, val design: RoomDesign?)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class HearthRoomViewModel @Inject constructor(
    private val room: HearthRoomFacade,
    delivery: com.enve.engine.delivery.RoomDeliveryFacade,
    private val library: LibraryFacade,
    private val playback: PlaybackFacade,
    private val annotations: AnnotationsFacade,
    goals: ReadingGoalStore,
) : ViewModel() {
    internal val deliveries = com.enve.hearth.detail.RoomDelivery(delivery, viewModelScope)
    private val zone = ZoneId.systemDefault()

    val settings: StateFlow<HearthRoomSettings?> =
        room.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val accounts: StateFlow<List<RoomAccount>> =
        room.accounts.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val queue: StateFlow<List<PlaybackQueueItem>> = playback.queue

    val queueLive: StateFlow<Boolean> = playback.transport.map { it.hasMedia }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    internal val days: StateFlow<Map<LocalDate, List<HistorySession>>> = library.historySessions
        .map { JournalActivityPolicy.dailySessions(it) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    internal val trophies: StateFlow<List<RoomTrophy>> = combine(
        library.allBooks,
        library.historySessions,
        goals.timeline,
        ReadingHistory.minuteTicks(),
    ) { books, sessions, timeline, nowMs ->
        val streak = if (timeline.goal.enabled) {
            ReadingGoalPolicy.progress(timeline.goal, sessions, nowMs, zone, timeline.changes, timeline.rules).streak
        } else {
            0
        }
        RoomTrophyPolicy.earned(books, sessions, streak, zone)
    }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    internal val passage: StateFlow<RoomFramedPassage?> = room.settings
        .map { it.passage }
        .distinctUntilChanged()
        .flatMapLatest { chosen ->
            if (chosen == null) flowOf(null)
            else library.bookByKeyFlow(chosen.bookKey).flatMapLatest { book ->
                if (book == null) flowOf(null)
                else annotations.annotationsForBook(book).map { entries ->
                    entries.firstOrNull { it.id == chosen.annotationId && displayable(it) }?.let { RoomFramedPassage(book, it) }
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private val _passageChoices = MutableStateFlow<List<RoomFramedPassage>?>(null)
    internal val passageChoices: StateFlow<List<RoomFramedPassage>?> = _passageChoices.asStateFlow()

    internal val focus: StateFlow<RoomFocusView> = room.settings
        .map { it.focus }
        .distinctUntilChanged()
        .flatMapLatest { timer ->
            combine(focusClock(timer), library.historySessions) { nowMs, sessions ->
                RoomFocusView(
                    phase = RoomFocusPolicy.phase(timer, nowMs),
                    minutes = timer.minutes,
                    remainingMs = RoomFocusPolicy.remainingMs(timer, nowMs),
                    creditedSeconds = RoomFocusPolicy.creditedSeconds(timer, sessions, nowMs),
                )
            }
        }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), RoomFocusView())

    private val _draft = MutableStateFlow<RoomDraft?>(null)
    internal val draft: StateFlow<RoomDraft?> = _draft.asStateFlow()

    private val _sync = MutableStateFlow(RoomSyncState())
    internal val sync: StateFlow<RoomSyncState> = _sync.asStateFlow()

    private val accountCopies = HashMap<String, AccountCopy>()
    private val resolvedAccounts = HashSet<String>()
    private var accountJob: Job? = null

    init {
        viewModelScope.launch {
            focus.collect { view ->
                if (view.phase == RoomFocusPhase.FINISHED && settings.value?.focus?.finished == false) {
                    val nowMs = System.currentTimeMillis()
                    room.update { it.copy(focus = RoomFocusPolicy.settle(it.focus, nowMs)) }
                }
            }
        }
    }

    fun cycleLighting() = edit { it.copy(device = it.device.copy(lighting = HearthRoomPolicy.nextLighting(it.device.lighting))) }

    fun playQueued(bookKey: String) = playback.playQueued(bookKey)

    fun moveQueued(bookKey: String, delta: Int) = playback.moveQueued(bookKey, delta)

    fun removeQueued(bookKey: String) = playback.removeQueued(bookKey)

    fun startFocus(minutes: Int) = edit { it.copy(focus = RoomFocusPolicy.start(minutes, System.currentTimeMillis())) }

    fun pauseFocus() = edit { it.copy(focus = RoomFocusPolicy.pause(it.focus, System.currentTimeMillis())) }

    fun resumeFocus() = edit { it.copy(focus = RoomFocusPolicy.resume(it.focus, System.currentTimeMillis())) }

    fun stopFocus() = edit { it.copy(focus = RoomFocusPolicy.stop(it.focus, System.currentTimeMillis())) }

    fun resetFocus() = edit { it.copy(focus = RoomFocusPolicy.reset(it.focus)) }

    fun selectTrophy(key: String?) = edit { it.copy(trophyKey = key) }

    internal fun framePassage(choice: RoomFramedPassage?) = edit {
        it.copy(passage = choice?.let { chosen -> RoomPassage(chosen.book.uniqueKey, chosen.annotation.id) })
    }

    fun loadPassageChoices() {
        viewModelScope.launch {
            val books = library.allBooks.first()
                .filter { it.lastReadTime > 0L }
                .sortedByDescending { it.lastReadTime }
                .take(PASSAGE_BOOK_LIMIT)
            _passageChoices.value = books.flatMap { book ->
                annotations.annotationsForBook(book).first().filter(::displayable).map { RoomFramedPassage(book, it) }
            }.sortedByDescending { it.annotation.createdAt }.take(PASSAGE_LIMIT)
        }
    }

    fun beginCustomizing() {
        val current = settings.value ?: return
        accountCopies.clear()
        resolvedAccounts.clear()
        _sync.value = RoomSyncState()
        _draft.value = RoomDraft(current.enabled, current.design, current.device, current.account?.connectionId)
        current.account?.let { checkAccount(it.connectionId, it.revision) }
    }

    internal fun editDraft(transform: (RoomDraft) -> RoomDraft) = _draft.update { it?.let(transform) }

    fun resetDraft() = editDraft { it.copy(design = HearthRoomPolicy.reset(it.design), device = RoomDevice()) }

    fun clearDecorations() = editDraft { it.copy(design = HearthRoomPolicy.clear(it.design)) }

    fun cancelCustomizing() {
        accountJob?.cancel()
        _draft.value = null
        _sync.value = RoomSyncState()
    }

    fun selectAccount(connectionId: String?) {
        accountJob?.cancel()
        _sync.value = RoomSyncState()
        editDraft { it.copy(accountId = connectionId) }
        if (connectionId != null) checkAccount(connectionId, knownRevision = null)
    }

    fun applyDraft() {
        val pending = _draft.value ?: return
        if (_sync.value.busy) return
        accountJob?.cancel()
        accountJob = viewModelScope.launch {
            _sync.value = RoomSyncState(busy = true)
            val accountId = pending.accountId
            room.update { stored ->
                stored.copy(
                    enabled = pending.enabled,
                    design = pending.design,
                    device = pending.device,
                    account = stored.account?.takeIf { it.connectionId == accountId },
                )
            }
            if (accountId == null) {
                finish()
                return@launch
            }
            val known = accountCopies[accountId] ?: when (val fetched = room.accountCopy(accountId)) {
                is RoomAccountResult.Copy -> AccountCopy(fetched.revision, fetched.design).also { accountCopies[accountId] = it }
                else -> {
                    _sync.value = RoomSyncState(message = "Saved on this device. ${failure(fetched)}")
                    return@launch
                }
            }
            if (known.design == pending.design) {
                link(accountId, known.revision)
                finish()
                return@launch
            }
            val linked = room.settings.first().account
            if (linked?.connectionId != accountId && known.design != null && accountId !in resolvedAccounts) {
                offer(accountId, known.revision, pending.design, known.design, applying = true)
                return@launch
            }
            when (val saved = room.saveAccountCopy(accountId, known.revision, pending.design)) {
                is RoomAccountResult.Copy -> {
                    accountCopies[accountId] = AccountCopy(saved.revision, saved.design ?: pending.design)
                    link(accountId, saved.revision)
                    finish()
                }
                is RoomAccountResult.Conflict -> {
                    accountCopies[accountId] = AccountCopy(saved.revision, saved.design)
                    val theirs = saved.design
                    if (theirs == null) {
                        _sync.value = RoomSyncState(message = "The account room changed. Apply again to retry.")
                    } else {
                        offer(accountId, saved.revision, pending.design, theirs, applying = true)
                    }
                }
                else -> _sync.value = RoomSyncState(message = "Saved on this device. ${failure(saved)}")
            }
        }
    }

    fun keepAccountCopy() {
        val conflict = _sync.value.conflict ?: return
        accountCopies[conflict.connectionId] = AccountCopy(conflict.revision, conflict.theirs)
        resolvedAccounts += conflict.connectionId
        editDraft { it.copy(design = conflict.theirs) }
        _sync.value = RoomSyncState()
        if (conflict.applying) applyDraft()
    }

    fun keepDeviceCopy() {
        val conflict = _sync.value.conflict ?: return
        val merged = conflict.mine.keepingAccountFields(conflict.theirs)
        accountCopies[conflict.connectionId] = AccountCopy(conflict.revision, conflict.theirs)
        resolvedAccounts += conflict.connectionId
        editDraft { it.copy(design = merged) }
        _sync.value = RoomSyncState()
        if (conflict.applying) applyDraft()
    }

    private fun checkAccount(connectionId: String, knownRevision: Int?) {
        accountJob = viewModelScope.launch {
            _sync.value = RoomSyncState(busy = true)
            when (val fetched = room.accountCopy(connectionId)) {
                is RoomAccountResult.Copy -> {
                    accountCopies[connectionId] = AccountCopy(fetched.revision, fetched.design)
                    val mine = _draft.value?.design
                    val theirs = fetched.design
                    if (mine != null && theirs != null && theirs != mine && fetched.revision != knownRevision) {
                        offer(connectionId, fetched.revision, mine, theirs, applying = false)
                    } else {
                        _sync.value = RoomSyncState()
                    }
                }
                else -> {
                    if (knownRevision == null) editDraft { it.copy(accountId = null) }
                    _sync.value = RoomSyncState(message = failure(fetched))
                }
            }
        }
    }

    private fun offer(connectionId: String, revision: Int, mine: RoomDesign, theirs: RoomDesign, applying: Boolean) {
        _sync.value = RoomSyncState(conflict = RoomConflict(connectionId, revision, mine, theirs, applying))
    }

    private suspend fun link(connectionId: String, revision: Int) {
        room.update { it.copy(account = RoomAccountLink(connectionId, revision)) }
    }

    private fun finish() {
        _draft.value = null
        _sync.value = RoomSyncState()
    }

    private fun failure(result: RoomAccountResult): String = when (result) {
        RoomAccountResult.Unsupported -> "This Enve Library server doesn't offer room sync yet."
        RoomAccountResult.Denied -> "Sign in to this Enve Library account again to sync your room."
        else -> "Couldn't reach your Enve Library account. Try again when you're online."
    }

    private fun edit(transform: (HearthRoomSettings) -> HearthRoomSettings) {
        viewModelScope.launch {
            try {
                room.update(transform)
            } catch (error: CancellationException) {
                throw error
            } catch (_: java.io.IOException) {
            }
        }
    }

    private fun focusClock(timer: RoomFocus): Flow<Long> = flow {
        emit(System.currentTimeMillis())
        while (timer.runningSinceMs != null && !timer.finished) {
            delay(FOCUS_TICK_MS)
            emit(System.currentTimeMillis())
        }
    }

    private fun displayable(annotation: ReaderAnnotation): Boolean =
        annotation.deletedAt == null && annotation.selectedText.isNotBlank() &&
            AnnotationMedia.parse(annotation.media) != AnnotationMedia.AUDIOBOOK &&
            AnnotationKind.parse(annotation.kind) != AnnotationKind.BOOKMARK

    private companion object {
        const val FOCUS_TICK_MS = 1_000L
        const val PASSAGE_BOOK_LIMIT = 24
        const val PASSAGE_LIMIT = 40
    }
}
