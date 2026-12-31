package com.enve.hearth.journal

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.enve.core.data.local.DailyPassagePreferences
import com.enve.core.data.local.DailyPassageSource
import com.enve.core.data.local.ReadingGoalStore
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.ReaderAnnotation
import com.enve.engine.annotations.AnnotationsFacade
import com.enve.engine.library.LibraryFacade
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject

data class JournalPassageState(
    val source: DailyPassageSource = DailyPassageSource.QUOTES,
    val day: LocalDate? = null,
    val passage: DailyPassage? = null,
    val dismissed: Boolean = false,
    val hasExclusions: Boolean = false,
)

object JournalPassageSources {
    const val BOOK_LIMIT = 80

    fun books(books: List<Book>): List<Book> = books.asSequence()
        .filter { it.mediaType != AppMediaType.PODCAST }
        .distinctBy(Book::uniqueKey)
        .sortedByDescending(Book::lastReadTime)
        .take(BOOK_LIMIT)
        .toList()

    fun entries(library: LibraryFacade, annotations: AnnotationsFacade): Flow<List<Pair<Book, List<ReaderAnnotation>>>> =
        library.allBooks
            .map(::books)
            .distinctUntilChanged { old, new -> old.map(Book::uniqueKey) == new.map(Book::uniqueKey) }
            .entriesFor(annotations)

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun Flow<List<Book>>.entriesFor(
        annotations: AnnotationsFacade,
    ): Flow<List<Pair<Book, List<ReaderAnnotation>>>> = flatMapLatest { books ->
        if (books.isEmpty()) {
            flowOf(emptyList<Pair<Book, List<ReaderAnnotation>>>())
        } else {
            combine(books.map { book -> annotations.annotationsForBook(book).map { book to it } }) { it.toList() }
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class JournalPassageViewModel @Inject constructor(
    private val library: LibraryFacade,
    private val annotations: AnnotationsFacade,
    private val goals: ReadingGoalStore,
) : ViewModel() {
    private val calendar = ReadingHistory.minuteTicks()
        .map { now -> ZoneId.systemDefault().let { zone -> zone to ReadingHistory.day(now, zone) } }
        .distinctUntilChanged()

    private val entries = goals.dailyPassage
        .map { it.source != DailyPassageSource.QUOTES }
        .distinctUntilChanged()
        .flatMapLatest { personal ->
            if (personal) JournalPassageSources.entries(library, annotations) else flowOf(emptyList<Pair<Book, List<ReaderAnnotation>>>())
        }

    val state: StateFlow<JournalPassageState> = combine(goals.dailyPassage, calendar, entries) { preferences, (zone, day), entries ->
        JournalPassageState(
            source = preferences.source,
            day = day,
            passage = DailyPassagePolicy.select(preferences, day, zone, entries),
            dismissed = preferences.dismissedOn(day),
            hasExclusions = preferences.excludedPassageIds.isNotEmpty() || preferences.excludedBookKeys.isNotEmpty(),
        )
    }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), JournalPassageState())

    suspend fun confirm(passage: DailyPassage): DailyPassage? {
        val preferences: DailyPassagePreferences = goals.dailyPassage.first()
        val book = library.bookByKeyFlow(passage.book.uniqueKey).first() ?: return null
        return DailyPassagePolicy.confirm(passage, preferences, book, annotations.annotationsForBook(book).first())
    }

    fun select(source: DailyPassageSource) {
        viewModelScope.launch { goals.saveDailyPassageSource(source) }
    }

    fun dismiss() {
        viewModelScope.launch { goals.dismissDailyPassage(state.value.day ?: LocalDate.now()) }
    }

    fun exclude(passage: DailyPassage) {
        viewModelScope.launch { goals.excludeDailyPassage(passage.id) }
    }

    fun excludeBook(passage: DailyPassage) {
        viewModelScope.launch { goals.excludeDailyPassageBook(passage.book.uniqueKey) }
    }

    fun restore() {
        viewModelScope.launch { goals.restoreDailyPassages() }
    }
}
