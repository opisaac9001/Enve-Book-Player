package com.enve.app.widgets

import android.content.Context
import androidx.glance.appwidget.updateAll
import com.enve.core.data.model.AppMediaType
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import com.enve.app.profiles.ProfileLifecycleRegistry
import kotlinx.coroutines.cancelAndJoin
import com.enve.core.di.ApplicationScope
import com.enve.app.profiles.ProfileSwitchCoordinator
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Singleton
class BookWidgetPublisher @Inject constructor(
    @ApplicationContext private val context: Context,
    private val profiles: ProfileSwitchCoordinator,
    private val lifecycle: ProfileLifecycleRegistry,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val libraryPublication = WidgetLibraryPublication(context)
    private val journalPublication = WidgetJournalPublication(context)

    init {
        scope.launch {
            profiles.initialize()
            combine(profiles.activeRuntime, profiles.state) { active, state ->
                active?.takeUnless { state.locked || state.switching }
            }.distinctUntilChanged().collectLatest { runtime ->
                BookWidgetStore.save(context, BookWidgetSnapshot())
                BookPlayerWidget().updateAll(context)
                journalPublication.clear()
                libraryPublication.clear()
                if (runtime == null) return@collectLatest
                val component = runtime.component
                val playback = component.playback()
                val library = component.library()
                val readAloud = component.readAloud()
                val publishing = component.resources().scope.launch {
                    launch { libraryPublication.run(runtime) }
                    launch { journalPublication.run(runtime) }
                    val selection = combine(library.continueBooks, playback.queue, library.editionLinks, library.allBooks) {
                            continuing, queue, links, books -> selectWidgetBook(continuing, queue, links, books)
                    }
                    combine(selection, playback.nowPlaying, playback.transport, readAloud.state) { selected, now, transport, narration ->
                        val book = selected.book
                        val liveNarration = narration.matchesBook(book?.uniqueKey)
                        val live = book != null && now?.bookKey == book.uniqueKey &&
                            transport.bookId == book.id && transport.hasMedia
                        val progress = when {
                            book == null -> 0f
                            book.mediaType == AppMediaType.EBOOK || book.readAlongAvailable -> book.epubProgress ?: book.readProgress
                            live && transport.durationMs > 0 -> transport.progress
                            else -> book.progress
                        }
                        BookWidgetSnapshot(
                            profileId = runtime.profileId,
                            generation = runtime.generation,
                            coverIdentity = book?.coverUrl?.let(::sha256),
                            book = book?.copy(chapters = emptyList(), audioTracks = emptyList()),
                            readerBook = selected.readerBook?.copy(chapters = emptyList(), audioTracks = emptyList()),
                            isPlaying = if (liveNarration) narration.isPlaying else live && transport.isPlaying,
                            hasLiveAudio = live || liveNarration,
                            readAlongSessionId = narration.sessionId.takeIf { liveNarration },
                            progress = (progress.coerceIn(0f, 1f) * 1000).toInt() / 1000f,
                            fromQueue = selected.fromQueue, upNext = selected.upNext,
                        )
                    }.distinctUntilChanged().collectLatest { snapshot ->
                        val previous = BookWidgetStore.load(context)
                        val sameCover = snapshot.book?.uniqueKey == previous.book?.uniqueKey &&
                            snapshot.coverIdentity == previous.coverIdentity
                        val cached = previous.artworkPath?.takeIf { sameCover && File(it).isFile }
                        val state = snapshot.copy(artworkPath = cached)
                        BookWidgetStore.save(context, state)
                        BookPlayerWidget().updateAll(context)
                        snapshot.book?.coverUrl?.takeIf { cached == null }?.let { url ->
                            val file = File(component.storageLocations().filesDirectory, "widget_book_cover.jpg")
                            if (cacheWidgetArtwork(context, url, component.imageLoader(), file, 512)) {
                                BookWidgetStore.save(context, state.copy(artworkPath = file.absolutePath))
                                BookPlayerWidget().updateAll(context)
                            }
                        }
                    }
                }
                val registration = lifecycle.register(runtime.profileId) {
                    publishing.cancelAndJoin()
                    BookWidgetStore.save(context, BookWidgetSnapshot())
                    BookPlayerWidget().updateAll(context)
                    journalPublication.clear()
                    libraryPublication.clear()
                }
                try {
                    publishing.join()
                } finally {
                    withContext(NonCancellable) {
                        try {
                            publishing.cancelAndJoin()
                        } finally {
                            registration.close()
                        }
                    }
                }
            }
        }
    }
}
