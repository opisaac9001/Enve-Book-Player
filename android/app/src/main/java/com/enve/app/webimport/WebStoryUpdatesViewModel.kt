package com.enve.app.webimport

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.enve.app.data.fileimport.WebStoryFeedPost
import com.enve.app.data.fileimport.WebStoryFollow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jsoup.Jsoup
import java.io.IOException

data class WebStoryReview(
    val bookId: String,
    val post: WebStoryFeedPost,
    val page: WebStoryPage? = null,
    val excerpt: String = "",
    val error: String? = null,
)

data class WebStoryHistoryView(
    val bookId: String,
    val title: String,
    val revisions: List<WebStoryChapterRevision> = emptyList(),
    val loading: Boolean = false,
)

internal class WebStoryUpdatesViewModel(private val updates: WebStoryUpdateService) : ViewModel() {

    val follows: StateFlow<List<WebStoryFollow>> = updates.follows
        .map { it.recentStories() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _busy = MutableStateFlow<Set<String>>(emptySet())
    val busy: StateFlow<Set<String>> = _busy.asStateFlow()

    private val _messages = MutableStateFlow<Map<String, String>>(emptyMap())
    val messages: StateFlow<Map<String, String>> = _messages.asStateFlow()

    private val _review = MutableStateFlow<WebStoryReview?>(null)
    val review: StateFlow<WebStoryReview?> = _review.asStateFlow()

    private val _editPreview = MutableStateFlow<WebStoryEditPreview?>(null)
    val editPreview: StateFlow<WebStoryEditPreview?> = _editPreview.asStateFlow()

    private val _history = MutableStateFlow<WebStoryHistoryView?>(null)
    val history: StateFlow<WebStoryHistoryView?> = _history.asStateFlow()

    val background: StateFlow<WebStoryBackgroundSettings?> = updates.background?.settings ?: MutableStateFlow<WebStoryBackgroundSettings?>(null)

    init {
        viewModelScope.launch { guarded(null) { updates.load() } }
        updates.background?.let { background -> viewModelScope.launch { guarded(null) { background.load() } } }
    }

    fun check(bookId: String, thorough: Boolean) = runCheck(bookId) { updates.checkNow(bookId, thorough) }

    fun previewEdits(bookId: String) = work(bookId) {
        _messages.update { it - bookId }
        when (val result = updates.previewEdits(bookId)) {
            WebStoryUpdateService.PreviewResult.Current -> _messages.update { it + (bookId to "No edits found.") }
            is WebStoryUpdateService.PreviewResult.Failed -> _messages.update { it + (bookId to result.message) }
            is WebStoryUpdateService.PreviewResult.Ready -> _editPreview.value = result.preview
        }
    }

    fun applyEdits() {
        val preview = _editPreview.value ?: return
        runCheck(preview.bookId) {
            updates.applyEdits(preview.token).also { _editPreview.value = null }
        }
    }

    fun discardEdits() {
        val preview = _editPreview.value ?: return
        _editPreview.value = null
        work(preview.bookId) { updates.discardEdits() }
    }

    fun openHistory(follow: WebStoryFollow) {
        _history.value = WebStoryHistoryView(follow.bookId, follow.title, loading = true)
        viewModelScope.launch {
            guarded(follow.bookId) {
                val revisions = updates.revisions(follow.bookId)
                if (_history.value?.bookId == follow.bookId) _history.value = WebStoryHistoryView(follow.bookId, follow.title, revisions)
            }
        }
    }

    fun closeHistory() {
        _history.value = null
    }

    fun setBackgroundChecks(enabled: Boolean) = updateBackground { it.copy(periodic = enabled) }

    fun setNotifications(enabled: Boolean) = updateBackground { it.copy(notify = enabled) }

    fun notificationsAllowed(): Boolean = updates.background?.notificationsAllowed() == true

    private fun updateBackground(transform: (WebStoryBackgroundSettings) -> WebStoryBackgroundSettings) {
        val background = updates.background ?: return
        work(BACKGROUND_KEY) { background.update(transform) }
    }

    fun hasBackup(bookId: String) = updates.hasBackup(bookId)

    fun restore(bookId: String) = runCheck(bookId) { updates.restoreBackup(bookId) }

    private fun runCheck(bookId: String, action: suspend () -> WebStoryUpdateService.CheckResult) = work(bookId) {
        _messages.update { it - bookId }
        val message = when (val result = action()) {
            WebStoryUpdateService.CheckResult.Current -> "Up to date."
            is WebStoryUpdateService.CheckResult.Updated -> when (result.added) {
                0 -> "Book updated."
                1 -> "1 new chapter added."
                else -> "${result.added} new chapters added."
            }
            is WebStoryUpdateService.CheckResult.Failed -> result.message
        }
        _messages.update { it + (bookId to message) }
    }

    fun setAutoCheck(bookId: String, enabled: Boolean) = work(bookId) { updates.setAutoCheck(bookId, enabled) }

    fun setFilter(bookId: String, filter: String) = work(bookId) { updates.setFilter(bookId, filter) }

    fun markSeen(bookId: String) = work(bookId) { updates.markSeen(bookId) }

    fun unfollow(bookId: String) = work(bookId) { updates.unfollow(bookId) }

    fun dismiss(bookId: String, post: WebStoryFeedPost) = work(bookId) {
        updates.dismiss(bookId, post.key)
        if (_review.value?.post?.key == post.key) _review.value = null
    }

    fun review(bookId: String, post: WebStoryFeedPost) {
        _review.value = WebStoryReview(bookId, post)
        viewModelScope.launch {
            val next = try {
                val preview = updates.review(post)
                WebStoryReview(bookId, post, preview.page, Jsoup.parse(preview.page.bodyXhtml).text().take(EXCERPT_LENGTH))
            } catch (e: CancellationException) {
                throw e
            } catch (e: WebStoryImportException) {
                WebStoryReview(bookId, post, error = e.displayMessage)
            }
            if (_review.value?.post?.key == post.key) _review.value = next
        }
    }

    fun closeReview() {
        _review.value = null
    }

    fun saveSeparately(review: WebStoryReview, commit: suspend (java.io.File) -> String) {
        val page = review.page ?: return
        work(review.bookId) {
            updates.saveSeparately(review.bookId, review.post, page, commit)
            _review.value = null
            _messages.update { it + (review.bookId to "Saved to your library.") }
        }
    }

    fun append(review: WebStoryReview) {
        val page = review.page ?: return
        work(review.bookId) {
            val message = when (val result = updates.append(review.bookId, review.post, page)) {
                is WebStoryUpdateService.CheckResult.Updated -> {
                    _review.value = null
                    "Added “${review.post.title}” as a new chapter."
                }
                is WebStoryUpdateService.CheckResult.Failed -> result.message
                WebStoryUpdateService.CheckResult.Current -> null
            }
            message?.let { text -> _messages.update { it + (review.bookId to text) } }
        }
    }

    private fun work(bookId: String, action: suspend () -> Unit) {
        if (bookId in _busy.value) return
        _busy.update { it + bookId }
        viewModelScope.launch {
            try {
                guarded(bookId, action)
            } finally {
                _busy.update { it - bookId }
            }
        }
    }

    private suspend fun guarded(bookId: String?, action: suspend () -> Unit) {
        try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: WebStoryImportException) {
            bookId?.let { id -> _messages.update { it + (id to e.displayMessage) } }
        } catch (_: IOException) {
            bookId?.let { id -> _messages.update { it + (id to SAVE_FAILED) } }
        } catch (e: IllegalStateException) {
            bookId?.let { id -> _messages.update { it + (id to (e.message ?: SAVE_FAILED)) } }
        }
    }

    companion object {
        const val BACKGROUND_KEY = "web-story-background"
        private const val EXCERPT_LENGTH = 600
        private const val SAVE_FAILED = "Enve couldn't save that change. Try again."

        fun factory(updates: WebStoryUpdateService): ViewModelProvider.Factory = viewModelFactory {
            initializer { WebStoryUpdatesViewModel(updates) }
        }
    }
}
