package com.enve.app.webimport

import android.content.ClipData
import android.content.ClipboardManager
import android.net.ConnectivityManager
import android.os.PersistableBundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.HearthToggleRow
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton
import com.enve.hearth.design.ScreenHeader
import com.enve.hearth.listeningposition.ListeningPositionCameraScanner
import com.enve.hearth.listeningposition.ListeningPositionQRCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

private sealed interface NearbyState {
    data object Menu : NearbyState
    data object Loading : NearbyState
    data class Choose(val archive: StoryArchive, val selected: Set<String>) : NearbyState
    data class Sharing(val offer: StoryNearbyOffer, val title: String) : NearbyState
    data object Scan : NearbyState
    data class Receiving(val receiver: StoryNearbyReceiver, val failed: String?) : NearbyState
    data class Review(val data: ByteArray, val summary: String) : NearbyState
    data class Finished(val message: String) : NearbyState
}

@Composable
internal fun StoryNearbyScreen(transfer: StoryTransfer, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val palette = Hearth.palette
    var state by remember { mutableStateOf<NearbyState>(NearbyState.Menu) }
    var job by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableStateOf(0L to 0L) }
    var error by remember { mutableStateOf<String?>(null) }
    var notesPrompt by remember { mutableStateOf<StoryArchive?>(null) }

    fun stop() {
        job?.cancel()
        job = null
        (state as? NearbyState.Sharing)?.offer?.close()
    }

    fun leave() {
        stop()
        onBack()
    }

    DisposableEffect(Unit) { onDispose { stop() } }
    BackHandler(onBack = ::leave)

    fun failure(e: Exception) = when (e) {
        is IllegalArgumentException, is IllegalStateException, is IOException -> e.message ?: "Something went wrong."
        else -> "Something went wrong."
    }

    fun launchTask(block: suspend () -> Unit) {
        job?.cancel()
        error = null
        job = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = failure(e)
            }
        }
    }

    fun share(archive: StoryArchive, includeNotes: Boolean) {
        val books = if (includeNotes) archive.books else archive.books.map { book ->
            book.copy(marks = book.marks.filter { it.kind != "note" && it.note.isEmpty() })
        }
        val outgoing = archive.copy(books = books, rules = emptyList(), deletions = emptyList())
        val title = if (books.size == 1) books.single().title else "${books.size} stories"
        launchTask {
            state = NearbyState.Loading
            val offer = withContext(Dispatchers.IO) {
                val plaintext = StoryArchiveCodec.encode(outgoing)
                val network = context.getSystemService(ConnectivityManager::class.java)
                val address = StoryNearbyWire.localAddress(
                    network.getLinkProperties(network.activeNetwork)?.linkAddresses.orEmpty().map { it.address },
                ) ?: throw IOException("Connect both devices to the same Wi-Fi network.")
                StoryNearbyOffer(address, plaintext)
            }
            try {
                progress = 0L to 0L
                state = NearbyState.Sharing(offer, title)
                offer.await { sent, total -> progress = sent to total }
                state = NearbyState.Finished("Sent $title.")
            } catch (e: Exception) {
                if (e !is CancellationException) state = NearbyState.Menu
                throw e
            } finally {
                offer.close()
            }
        }
    }

    fun receive(receiver: StoryNearbyReceiver) {
        state = NearbyState.Receiving(receiver, null)
        progress = 0L to 0L
        job?.cancel()
        error = null
        job = scope.launch {
            try {
                val data = receiver.receive { received, total -> progress = received to total }
                val summary = withContext(Dispatchers.Default) { StoryTransfer.preview(data) }
                state = NearbyState.Review(data, summary)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = NearbyState.Receiving(receiver, failure(e))
            }
        }
    }

    fun scanned(text: String) {
        if (state != NearbyState.Scan) return
        try {
            receive(StoryNearbyReceiver(StoryNearbyWire.parse(text)))
        } catch (e: IllegalArgumentException) {
            error = e.message
        }
    }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && state == NearbyState.Scan) scope.launch {
            val found = try {
                ListeningPositionQRCode.messages(context, uri).firstOrNull { it.startsWith("enve-stories:") }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (found == null) error = "No story library code was found in that image." else scanned(found)
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(palette.bg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(bottom = Hearth.Spacing.XL),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.L),
    ) {
        ScreenHeader(
            title = "Share nearby",
            overline = "Story library",
            trailing = { QuietButton(text = "Done", onClick = ::leave) },
        )
        Column(
            Modifier.padding(horizontal = Hearth.Spacing.XL),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
        ) {
            when (val current = state) {
                NearbyState.Menu -> {
                    Text(
                        "Send stories directly to another device on the same Wi-Fi network. The other device scans a code and reviews the stories before anything is added.",
                        style = HearthText.Caption,
                        color = palette.textSecondary,
                    )
                    EmberButton(text = "Send stories", onClick = {
                        launchTask {
                            state = NearbyState.Loading
                            val archive = StoryArchiveCodec.decode(transfer.export())
                            check(archive.books.isNotEmpty()) { "Add a story before sharing." }
                            state = NearbyState.Choose(archive, emptySet())
                        }
                    })
                    QuietButton(text = "Receive stories", onClick = { error = null; state = NearbyState.Scan })
                }
                NearbyState.Loading -> Text(
                    "Preparing…",
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                is NearbyState.Choose -> {
                    Overline("Choose stories", Modifier.semantics { heading() })
                    val all = current.archive.books.map { it.id }.toSet()
                    QuietButton(
                        text = if (current.selected == all) "Clear selection" else "Select all",
                        onClick = { state = current.copy(selected = if (current.selected == all) emptySet() else all) },
                    )
                    current.archive.books.forEach { book ->
                        HearthToggleRow(label = book.title, checked = book.id in current.selected) { on ->
                            state = current.copy(selected = if (on) current.selected + book.id else current.selected - book.id)
                        }
                    }
                    EmberButton(
                        text = if (current.selected.isEmpty()) "Choose at least one story" else "Share ${current.selected.size} " + if (current.selected.size == 1) "story" else "stories",
                        onClick = {
                            if (current.selected.isEmpty()) return@EmberButton
                            val chosen = current.archive.copy(books = current.archive.books.filter { it.id in current.selected })
                            val hasNotes = chosen.books.any { book -> book.marks.any { it.kind == "note" || it.note.isNotEmpty() } }
                            if (hasNotes) notesPrompt = chosen else share(chosen, includeNotes = false)
                        },
                    )
                    QuietButton(text = "Cancel", onClick = { state = NearbyState.Menu })
                }
                is NearbyState.Sharing -> {
                    Overline("Scan on the other device", Modifier.semantics { heading() })
                    val bitmap = remember(current.offer) { ListeningPositionQRCode.image(current.offer.code).asImageBitmap() }
                    Image(
                        bitmap,
                        contentDescription = "Story library code for ${current.title}",
                        modifier = Modifier.size(260.dp).align(Alignment.CenterHorizontally),
                    )
                    Text(
                        "Open Share nearby on the other device and choose Receive stories. This code works on this Wi-Fi network for 3 minutes.",
                        style = HearthText.Caption,
                        color = palette.textSecondary,
                    )
                    QuietButton(text = "Copy code", onClick = {
                        val clip = ClipData.newPlainText("Story library code", current.offer.code).apply {
                            description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                        }
                        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                    })
                    Progress(progress, "Sending")
                    QuietButton(text = "Stop sharing", onClick = { stop(); state = NearbyState.Menu })
                }
                NearbyState.Scan -> {
                    Overline("Scan the code", Modifier.semantics { heading() })
                    ListeningPositionCameraScanner(onScan = ::scanned)
                    QuietButton(text = "Choose image", onClick = { imagePicker.launch("image/*") })
                    QuietButton(text = "Paste code", onClick = {
                        val text = context.getSystemService(ClipboardManager::class.java).primaryClip
                            ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
                        if (text == null) error = "The clipboard is empty." else scanned(text)
                    })
                    QuietButton(text = "Cancel", onClick = { state = NearbyState.Menu })
                }
                is NearbyState.Receiving -> {
                    Overline("Receiving", Modifier.semantics { heading() })
                    Progress(progress, "Receiving")
                    current.failed?.let {
                        Text(it, style = HearthText.Body, color = palette.text, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                        EmberButton(text = "Try again", onClick = { receive(current.receiver) })
                    }
                    QuietButton(text = "Cancel", onClick = {
                        stop()
                        current.receiver.reset()
                        state = NearbyState.Menu
                    })
                }
                is NearbyState.Review -> {
                    Overline("Review", Modifier.semantics { heading() })
                    Text(current.summary, style = HearthText.Body, color = palette.text)
                    Text(
                        "These stories will be added to or merged with this profile's library. Existing reading positions, bookmarks and notes are kept and merged.",
                        style = HearthText.Caption,
                        color = palette.textSecondary,
                    )
                    EmberButton(text = "Add to library", onClick = {
                        launchTask {
                            state = NearbyState.Loading
                            val result = try {
                                transfer.restore(current.data)
                            } catch (e: Exception) {
                                state = current
                                throw e
                            }
                            state = NearbyState.Finished(result)
                        }
                    })
                    QuietButton(text = "Discard", onClick = { state = NearbyState.Menu })
                }
                is NearbyState.Finished -> {
                    Text(current.message, style = HearthText.Body, color = palette.text, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    EmberButton(text = "Done", onClick = ::leave)
                }
            }
            error?.let {
                Text(it, style = HearthText.Body, color = palette.statusError, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive })
            }
        }
    }

    notesPrompt?.let { pending ->
        AlertDialog(
            onDismissRequest = { notesPrompt = null },
            title = { Text("Include notes?") },
            text = { Text("Include your notes? Choosing Without notes also skips bookmarks and highlights with a note attached.") },
            confirmButton = {
                TextButton(onClick = {
                    notesPrompt = null
                    share(pending, includeNotes = true)
                }) { Text("Include notes") }
            },
            dismissButton = {
                TextButton(onClick = {
                    notesPrompt = null
                    share(pending, includeNotes = false)
                }) { Text("Without notes") }
            },
        )
    }
}

@Composable
private fun Progress(progress: Pair<Long, Long>, label: String) {
    val (done, total) = progress
    if (total <= 0L) {
        Text("Waiting for the other device…", style = HearthText.Caption, color = Hearth.palette.textSecondary)
        return
    }
    val fraction = done.toFloat() / total
    LinearProgressIndicator(
        progress = { fraction },
        modifier = Modifier.fillMaxWidth(),
        color = Hearth.palette.ember,
        trackColor = Hearth.palette.bgSunken,
    )
    Text(
        "$label ${(fraction * 100).toInt()}%",
        style = HearthText.Caption,
        color = Hearth.palette.textSecondary,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}
