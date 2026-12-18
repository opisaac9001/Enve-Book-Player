package com.enve.hearth.journal

import androidx.lifecycle.ViewModel
import com.enve.engine.annotations.AnnotationsFacade
import com.enve.engine.library.LibraryFacade
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import java.time.ZoneId
import javax.inject.Inject

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@HiltViewModel
class RecapMomentsViewModel @Inject constructor(
    private val library: LibraryFacade,
    private val annotations: AnnotationsFacade,
) : ViewModel() {
    private val zone = ZoneId.systemDefault()

    internal fun moments(period: ReadingRecapPeriod): Flow<List<RecapMoment>> = library.historySessions
        .map { sessions ->
            ReadingRecapPolicy.lookupKeys(ReadingRecapPolicy.totals(sessions, period, System.currentTimeMillis(), zone))
                .take(BOOK_LIMIT)
        }
        .distinctUntilChanged()
        .mapLatest { keys ->
            val books = keys.mapNotNull { library.bookByKeyFlow(it).first() }
            val words = if (books.isEmpty()) emptyList() else annotations.savedWords.first()
            RecapMomentPolicy.select(
                period,
                zone,
                books.map { it to annotations.annotationsForBook(it).first() },
                books.map { it to RecapMomentPolicy.savedWordsFor(it, words) },
            )
        }
        .flowOn(Dispatchers.Default)

    private companion object {
        const val BOOK_LIMIT = 30
    }
}
