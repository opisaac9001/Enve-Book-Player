package com.enve.app.widgets

import android.content.Context
import android.graphics.Bitmap
import android.util.AtomicFile
import androidx.core.graphics.drawable.toBitmap
import androidx.glance.appwidget.updateAll
import coil.ImageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.enve.app.profiles.ActiveProfileRuntime
import com.enve.core.data.model.Book
import com.enve.engine.library.LibraryEditionLink
import com.enve.engine.playback.PlaybackQueueItem
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

internal class WidgetLibraryPublication(private val context: Context) {
    suspend fun clear() {
        WidgetLibraryStore.save(context, WidgetLibrarySnapshot())
        refresh()
    }

    suspend fun run(runtime: ActiveProfileRuntime) {
        val component = runtime.component
        val library = component.library()
        val playback = component.playback()
        val demand = widgetSnapshots(context, WidgetConfigStore.PREFS) { WidgetConfigStore.demand(context, runtime.profileId) }
        val catalog = combine(demand, library.continueBooks, playback.queue, library.editionLinks, library.allBooks) {
                wanted, continuing, queue, links, books -> CatalogInputs(wanted, continuing, queue, links, books)
        }
        val recent = component.lastOpenedBookStore().lastOpenedBookKey
        val live = combine(playback.nowPlaying, playback.transport, component.readAloud().state) { now, transport, narration ->
            liveAudio(now, transport, narration)
        }.distinctUntilChanged { old, new ->
            old.copy(positionMs = new.positionMs) == new && old.positionMs / 10_000 == new.positionMs / 10_000
        }
        val eink = component.einkFacade().state.map { it.active }.distinctUntilChanged()
        val covers = File(component.storageLocations().filesDirectory, "widget_covers")
        combine(catalog, live, eink, recent) { inputs, audio, einkActive, lastOpened ->
            val build = buildWidgetLibrary(inputs.demand, inputs.continuing, inputs.queue, inputs.links, inputs.books, audio, lastOpened)
            build.copy(snapshot = build.snapshot.copy(profileId = runtime.profileId, generation = runtime.generation, eink = einkActive))
        }.distinctUntilChanged().flowOn(Dispatchers.Default).collect { build ->
            val files = build.coverUrls.mapValues { (key, url) -> File(covers, "${sha256("$key\n$url")}.jpg") }
            val cached = build.snapshot.withArtwork(files.filterValues { it.isFile })
            WidgetLibraryStore.save(context, cached)
            refresh()
            val missing = files.filterValues { !it.isFile }
            if (missing.isNotEmpty()) {
                missing.forEach { (key, file) -> cacheWidgetArtwork(context, build.coverUrls.getValue(key), component.imageLoader(), file, 384) }
                WidgetLibraryStore.save(context, build.snapshot.withArtwork(files.filterValues { it.isFile }))
                refresh()
            }
            val keep = files.values.map { it.name }.toSet()
            withContext(Dispatchers.IO) {
                covers.listFiles()?.filter { it.name !in keep }?.forEach(File::delete)
            }
        }
    }

    private suspend fun refresh() {
        CoverWidget().updateAll(context)
        ShelfWidget().updateAll(context)
    }

    private fun WidgetLibrarySnapshot.withArtwork(files: Map<String, File>) = copy(
        entries = entries.mapValues { (key, entry) -> entry.copy(artworkPath = files[key]?.absolutePath) },
    )

    private data class CatalogInputs(
        val demand: WidgetDemand,
        val continuing: List<Book>,
        val queue: List<PlaybackQueueItem>,
        val links: List<LibraryEditionLink>,
        val books: List<Book>,
    )
}

internal suspend fun cacheWidgetArtwork(
    context: Context,
    url: String,
    imageLoader: ImageLoader,
    file: File,
    sizePx: Int,
): Boolean = withContext(Dispatchers.IO) {
    try {
        val result = imageLoader.execute(
            ImageRequest.Builder(context).data(url).size(sizePx).allowHardware(false).build(),
        ) as? SuccessResult ?: return@withContext false
        file.parentFile?.mkdirs()
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try {
            result.drawable.toBitmap().compress(Bitmap.CompressFormat.JPEG, 86, output)
            atomic.finishWrite(output)
        } catch (error: Exception) {
            atomic.failWrite(output)
            throw error
        }
        true
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        false
    }
}
