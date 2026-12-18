package com.enve.app.viewmodel

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.enve.app.data.reader.CopyChapter
import com.enve.app.data.reader.CopyTextException
import com.enve.app.data.reader.PublicationTextCopy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.readium.r2.shared.publication.Publication

data class ReaderCopyState(
    val showSheet: Boolean = false,
    val loading: Boolean = false,
    val allowed: Boolean = false,
    val chapters: List<CopyChapter> = emptyList(),
    val copying: Boolean = false,
    val error: String? = null,
)

internal class ReaderTextCopy(
    private val scope: CoroutineScope,
    private val context: Context,
    private val publication: suspend () -> Publication,
    private val onCopied: (String) -> Unit,
) {
    private val _state = MutableStateFlow(ReaderCopyState())
    val state: StateFlow<ReaderCopyState> = _state.asStateFlow()
    private var job: Job? = null

    fun open() {
        job?.cancel()
        _state.value = ReaderCopyState(showSheet = true, loading = true)
        job = scope.launch {
            try {
                val book = publication()
                val allowed = PublicationTextCopy.copyAvailable(book)
                val chapters = if (allowed) {
                    PublicationTextCopy.chapters(PublicationTextCopy.readingOrder(book), PublicationTextCopy.tableOfContents(book))
                } else {
                    emptyList()
                }
                _state.update { it.copy(loading = false, allowed = allowed, chapters = chapters) }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _state.update { it.copy(loading = false, error = "Enve couldn't read this book's text.") }
            }
        }
    }

    fun close() {
        job?.cancel()
        _state.value = ReaderCopyState()
    }

    fun copyBook() = copy(null)

    fun copyChapters(first: Int, last: Int) = copy(first to last)

    private fun copy(range: Pair<Int, Int>?) {
        if (_state.value.copying || !_state.value.allowed) return
        _state.update { it.copy(copying = true, error = null) }
        job = scope.launch {
            try {
                val book = publication()
                val sections = range?.let { (first, last) ->
                    PublicationTextCopy.sections(_state.value.chapters, first, last, book.readingOrder.size)
                } ?: book.readingOrder.indices
                val text = PublicationTextCopy.text(book, sections)
                if (!PublicationTextCopy.claim(book, text)) {
                    throw CopyTextException("This book's publisher doesn't allow copying this much text.")
                }
                val title = book.metadata.title ?: "Book text"
                val clipboard = context.getSystemService(ClipboardManager::class.java)
                try {
                    clipboard.setPrimaryClip(ClipData.newPlainText(title, text))
                } catch (_: RuntimeException) {
                    throw CopyTextException(PublicationTextCopy.tooLong())
                }
                _state.value = ReaderCopyState()
                onCopied(if (range == null) "Book text copied to clipboard." else "Selected chapters copied to clipboard.")
            } catch (error: CancellationException) {
                throw error
            } catch (error: CopyTextException) {
                _state.update { it.copy(copying = false, error = error.message) }
            } catch (_: IllegalArgumentException) {
                _state.update { it.copy(copying = false, error = "Choose a start chapter at or before the end chapter.") }
            } catch (_: Exception) {
                _state.update { it.copy(copying = false, error = "Enve couldn't copy this text. Try a smaller range.") }
            }
        }
    }
}
