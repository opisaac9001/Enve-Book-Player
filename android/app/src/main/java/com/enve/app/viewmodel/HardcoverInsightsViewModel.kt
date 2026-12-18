package com.enve.app.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.enve.app.data.hardcover.HardcoverCandidate
import com.enve.app.data.hardcover.HardcoverFriendRating
import com.enve.app.data.hardcover.HardcoverGoalRecord
import com.enve.app.data.hardcover.HardcoverHistoryEntry
import com.enve.app.data.hardcover.HardcoverInsights
import com.enve.app.data.hardcover.HardcoverInsightsNotifier
import com.enve.app.data.hardcover.HardcoverInsightsReport
import com.enve.app.data.hardcover.HardcoverInsightsSettings
import com.enve.app.data.hardcover.HardcoverInsightsSnapshot
import com.enve.app.data.hardcover.HardcoverInsightsSocial
import com.enve.app.data.hardcover.HardcoverInsightsStore
import com.enve.app.data.hardcover.HardcoverPrivateNote
import com.enve.app.data.hardcover.HardcoverService
import com.enve.app.data.hardcover.HardcoverTransferBook
import com.enve.app.data.hardcover.hardcoverLocalKey
import com.enve.core.data.model.Book
import com.enve.engine.playback.PlaybackFacade
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject

data class HardcoverReviewPublish(
    val remoteId: Int,
    val title: String,
    val text: String,
    val remoteReview: String? = null,
    val conflict: Boolean = false,
    val working: Boolean = false,
)

data class HardcoverInsightsState(
    val connected: Boolean = false,
    val loading: Boolean = true,
    val offline: Boolean = false,
    val scannedAt: Long = 0L,
    val settings: HardcoverInsightsSettings = HardcoverInsightsSettings(),
    val report: HardcoverInsightsReport = HardcoverInsightsReport(),
    val notes: Map<Int, HardcoverPrivateNote> = emptyMap(),
    val reviews: Map<Int, String> = emptyMap(),
    val titles: Map<Int, String> = emptyMap(),
    val canNotify: Boolean = false,
    val publish: HardcoverReviewPublish? = null,
    val message: String? = null,
)

private data class HardcoverInsightsInput(
    val remote: List<HardcoverTransferBook>,
    val books: List<Book>,
    val matches: List<HardcoverCandidate>,
)

private data class HardcoverSocialData(
    val goals: List<HardcoverGoalRecord>?,
    val friendRatings: List<HardcoverFriendRating>?,
)

@HiltViewModel
class HardcoverInsightsViewModel @Inject constructor(
    private val service: HardcoverService,
    private val social: HardcoverInsightsSocial,
    private val store: HardcoverInsightsStore,
    private val notifier: HardcoverInsightsNotifier,
    private val playback: PlaybackFacade,
) : ViewModel() {
    private val _state = MutableStateFlow(HardcoverInsightsState())
    val state: StateFlow<HardcoverInsightsState> = _state.asStateFlow()

    private val mutex = Mutex()
    private var input: HardcoverInsightsInput? = null
    private var scanJob: Job? = null
    private var activeAccount: String? = null

    private fun launchWithStorage(account: String, action: suspend () -> Unit): Job = viewModelScope.launch {
        try {
            action()
        } catch (failure: IOException) {
            if (activeAccount == account) {
                _state.update { it.copy(loading = false, message = failure.message ?: "Couldn’t save Hardcover data.") }
            }
        }
    }

    fun scan(remote: List<HardcoverTransferBook>, books: List<Book>, matches: List<HardcoverCandidate>) {
        val account = service.activeAccountKey()
        if (account != activeAccount) {
            activeAccount = account
            scanJob?.cancel()
            _state.value = HardcoverInsightsState()
        }
        input = HardcoverInsightsInput(remote, books, matches)
        refresh(fromScan = true)
    }

    fun updateSettings(transform: (HardcoverInsightsSettings) -> HardcoverInsightsSettings) {
        val account = activeAccount?.takeIf { it == service.activeAccountKey() } ?: return
        val settings = transform(_state.value.settings)
        _state.update { it.copy(settings = settings) }
        launchWithStorage(account) {
            store.saveSettings(account, settings)
            refresh(fromScan = false)
        }
    }

    fun saveNote(remoteId: Int, text: String) {
        val account = activeAccount?.takeIf { it == service.activeAccountKey() } ?: return
        launchWithStorage(account) {
            mutex.withLock {
                val snapshot = store.snapshot(account)
                val existing = snapshot.notes[remoteId]
                val notes = if (text.isBlank()) {
                    snapshot.notes - remoteId
                } else {
                    snapshot.notes + (remoteId to HardcoverPrivateNote(text.trim(), existing?.importedReview, System.currentTimeMillis()))
                }
                store.saveSnapshot(account, snapshot.copy(notes = notes))
                _state.update { it.copy(notes = notes) }
            }
        }
    }

    fun requestPublish(remoteId: Int) {
        val state = _state.value
        val note = state.notes[remoteId] ?: return
        _state.update {
            it.copy(publish = HardcoverReviewPublish(remoteId, state.titles[remoteId].orEmpty(), note.text, state.reviews[remoteId]))
        }
    }

    fun cancelPublish() {
        _state.update { it.copy(publish = null) }
    }

    fun confirmPublish() {
        val draft = _state.value.publish ?: return
        val account = activeAccount?.takeIf { it == service.activeAccountKey() } ?: return
        _state.update { it.copy(publish = draft.copy(working = true)) }
        launchWithStorage(account) {
            try {
                val session = service.currentSession()?.takeIf { it.accountKey == account }
                    ?: throw IllegalStateException("Reconnect the same Hardcover account to publish this review.")
                val fresh = service.transferBook(session, draft.remoteId)
                    ?: throw IllegalStateException("${draft.title} is no longer on Hardcover.")
                val userBookId = fresh.userBookId
                    ?: throw IllegalStateException("Add ${draft.title} to a Hardcover shelf before publishing a review.")
                val freshReview = fresh.review?.trim()?.takeIf { it.isNotEmpty() }
                val acknowledged = draft.remoteReview?.trim()?.takeIf { it.isNotEmpty() }
                if (freshReview != acknowledged && freshReview != draft.text) {
                    _state.update { it.copy(publish = draft.copy(remoteReview = freshReview, conflict = true, working = false)) }
                    return@launchWithStorage
                }
                service.transferReview(session, userBookId, draft.text)
                mutex.withLock {
                    val snapshot = store.snapshot(account)
                    val notes = snapshot.notes + (draft.remoteId to HardcoverPrivateNote(draft.text, draft.text, System.currentTimeMillis()))
                    store.saveSnapshot(account, snapshot.copy(notes = notes))
                    _state.update {
                        it.copy(
                            notes = notes,
                            reviews = it.reviews + (draft.remoteId to draft.text),
                            publish = null,
                            message = "Uploaded your note as a private Hardcover review of ${draft.title}",
                        )
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.update { it.copy(publish = null, message = error.message ?: "Couldn't publish the review.") }
            }
        }
    }

    fun keepRemoteReview(remoteId: Int) {
        val remote = _state.value.publish?.remoteReview ?: return
        saveNoteFromRemote(remoteId, remote)
        _state.update { it.copy(publish = null, reviews = it.reviews + (remoteId to remote)) }
    }

    fun open(book: Book) {
        playback.open(book)
    }

    fun refreshNotificationPermission() {
        _state.update { it.copy(canNotify = notifier.canNotify()) }
    }

    fun clearMessage() {
        _state.update { it.copy(message = null) }
    }

    private fun saveNoteFromRemote(remoteId: Int, review: String) {
        val account = activeAccount?.takeIf { it == service.activeAccountKey() } ?: return
        launchWithStorage(account) {
            mutex.withLock {
                val snapshot = store.snapshot(account)
                val notes = snapshot.notes + (remoteId to HardcoverPrivateNote(review, review, System.currentTimeMillis()))
                store.saveSnapshot(account, snapshot.copy(notes = notes))
                _state.update { it.copy(notes = notes) }
            }
        }
    }

    private suspend fun loadSocial(
        account: String,
        settings: HardcoverInsightsSettings,
        history: List<HardcoverHistoryEntry>,
        matches: List<HardcoverCandidate>,
        fromScan: Boolean,
    ): HardcoverSocialData? {
        val cached = store.snapshot(account)
        val needGoals = settings.importGoals && (fromScan || cached.goals == null)
        val needFriends = settings.friendPicks && (fromScan || cached.friendRatings == null)
        if (!needGoals && !needFriends) return null
        return try {
            val session = service.currentSession()?.takeIf { it.accountKey == account } ?: return null
            HardcoverSocialData(
                goals = if (needGoals) social.goals(session) else cached.goals,
                friendRatings = if (needFriends) {
                    social.friendRatings(session, HardcoverInsights.friendCandidates(history, matches))
                } else {
                    cached.friendRatings
                },
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            _state.update { it.copy(message = "Couldn't refresh Hardcover goals or friends' picks: ${error.message ?: "unknown error"}") }
            null
        }
    }

    private fun refresh(fromScan: Boolean) {
        val current = input ?: return
        val account = service.activeAccountKey()
        if (account == null || activeAccount != account) {
            _state.update { HardcoverInsightsState(connected = false, loading = false) }
            return
        }
        scanJob?.cancel()
        scanJob = launchWithStorage(account) {
            val settings = store.settings(account)
            val live = current.remote.isNotEmpty()
            val fresh = if (live) withContext(Dispatchers.Default) { HardcoverInsights.history(current.remote, settings) } else null
            val loaded = fresh?.let { loadSocial(account, settings, it, current.matches, fromScan) }
            mutex.withLock {
                if (account != service.activeAccountKey()) return@withLock
                val previous = store.snapshot(account)
                val now = System.currentTimeMillis()
                val goals = if (settings.importGoals) loaded?.goals ?: previous.goals else null
                val friendRatings = if (settings.friendPicks) loaded?.friendRatings ?: previous.friendRatings else null
                val result = withContext(Dispatchers.Default) {
                    val history = fresh ?: previous.history
                    val notes = if (live && settings.importReviews) HardcoverInsights.notes(current.remote, previous.notes, now) else previous.notes
                    val report = HardcoverInsights.report(
                        history = history,
                        books = current.books,
                        matches = current.matches,
                        settings = settings,
                        previousAvailable = (previous.available - previous.newlyAvailable).takeIf { previous.scannedAt > 0L },
                        localKey = Book::hardcoverLocalKey,
                        goals = goals.orEmpty(),
                        friendRatings = friendRatings.orEmpty(),
                    )
                    Triple(history, notes, report)
                }
                val (history, notes, report) = result
                val snapshot = if (live) {
                    HardcoverInsightsSnapshot(
                        scannedAt = if (fromScan) now else previous.scannedAt,
                        history = history,
                        newlyAvailable = previous.newlyAvailable,
                        available = if (fromScan) report.availableIds else previous.available,
                        notes = notes,
                        goals = goals,
                        friendRatings = friendRatings,
                    )
                } else {
                    previous.copy(notes = notes, goals = goals, friendRatings = friendRatings)
                }
                if (snapshot != previous) store.saveSnapshot(account, snapshot)
                if (account != service.activeAccountKey()) return@withLock
                _state.update {
                    it.copy(
                        connected = true,
                        loading = false,
                        offline = !live,
                        scannedAt = snapshot.scannedAt,
                        settings = settings,
                        report = report,
                        notes = notes,
                        reviews = if (live) current.remote.mapNotNull { book -> book.review?.let { book.id to it } }.toMap() else it.reviews,
                        titles = history.associate { entry -> entry.id to entry.title },
                        canNotify = notifier.canNotify(),
                    )
                }
            }
        }
    }
}
