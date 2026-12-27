package com.enve.app.webimport

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.enve.app.data.fileimport.WebStoryFollowKind
import com.enve.app.ui.webbrowser.WebStoryBrowser
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.HearthToggleRow
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton
import com.enve.hearth.design.ScreenHeader
import com.enve.hearth.design.hearthDisplay
import com.enve.hearth.design.hearthUI
import java.io.File

private enum class ImportMode(val label: String, val title: String) {
    LINK("Link", "Import from link"),
    QUEUE("Queue", "Import queue"),
    TEXT("Text", "Import text"),
    UPDATES("Updates", "Story updates"),
}

@Composable
internal fun WebStoryImportScreen(
    onBack: () -> Unit,
    onImport: suspend (File) -> String,
    updates: WebStoryUpdateService,
    onOpenBook: (String, String?) -> Unit,
    appendService: TextStoryAppendService,
    transfer: StoryTransfer,
    syncFolder: StorySyncFolder,
    queueFile: File,
    openUpdates: Boolean = false,
) {
    val application = LocalContext.current.applicationContext as Application
    val viewModel: WebStoryImportViewModel = viewModel(factory = WebStoryImportViewModel.factory(application, updates, queueFile))
    val textViewModel: TextStoryImportViewModel = viewModel()
    val updatesViewModel: WebStoryUpdatesViewModel = viewModel(factory = WebStoryUpdatesViewModel.factory(updates))
    val state by viewModel.state.collectAsStateWithLifecycle()
    val queueState by viewModel.queueState.collectAsStateWithLifecycle()
    val follows by updatesViewModel.follows.collectAsStateWithLifecycle()
    val currentOnImport by rememberUpdatedState(onImport)
    val commit = remember<suspend (File) -> String> { { file -> currentOnImport(file) } }
    var mode by rememberSaveable { mutableStateOf(if (openUpdates) ImportMode.UPDATES else ImportMode.LINK) }
    var input by rememberSaveable { mutableStateOf("") }
    var browserUrl by rememberSaveable { mutableStateOf<String?>(null) }
    var showLibrary by rememberSaveable { mutableStateOf(false) }

    if (showLibrary) {
        StoryTransferScreen(transfer, syncFolder, onBack = { showLibrary = false })
        return
    }

    browserUrl?.let { url ->
        WebStoryBrowser(
            initialUrl = url,
            onClose = { browserUrl = null },
            onCapture = { capturedUrl, html ->
                browserUrl = null
                viewModel.previewCaptured(capturedUrl, html)
            },
        )
        return
    }

    val palette = Hearth.palette
    Column(
        Modifier
            .fillMaxSize()
            .background(palette.bg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(bottom = Hearth.Spacing.XL),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.L),
    ) {
        ScreenHeader(
            title = mode.title,
            overline = "Web story",
            trailing = { CloseButton(onBack) },
        )
        Column(
            Modifier.padding(horizontal = Hearth.Spacing.XL),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.L),
        ) {
            val waiting = follows.sumOf { it.newChapters + it.pendingPosts.size }
            ModeChips(mode, waiting) { mode = it }
            when (mode) {
                ImportMode.LINK -> LinkContent(
                    updates = updates,
                    state = state,
                    input = input,
                    onInput = { input = it },
                    viewModel = viewModel,
                    onOpenBrowser = { browserUrl = it },
                    commit = commit,
                    onDone = onBack,
                    onEditPage = { page ->
                        textViewModel.editPage(page)
                        mode = ImportMode.TEXT
                    },
                    onQueue = { url ->
                        viewModel.enqueue(url)
                        viewModel.startOver()
                        mode = ImportMode.QUEUE
                    },
                )
                ImportMode.QUEUE -> {
                    var saveImages by rememberSaveable(queueFile) { mutableStateOf(false) }
                    if (!queueState.running && (queueState.pending > 0 || queueState.failed > 0)) {
                        OfflineImages(saveImages) { saveImages = it }
                    }
                    WebStoryQueueContent(
                        state = queueState,
                        onAdd = viewModel::enqueue,
                        onStart = {
                            viewModel.startQueue(commit, saveImages = saveImages)
                            saveImages = false
                        },
                        onPause = viewModel::pauseQueue,
                        onRetry = {
                            viewModel.retryQueue(commit, saveImages = saveImages)
                            saveImages = false
                        },
                        onRemove = viewModel::removeQueued,
                        onClearFinished = viewModel::clearFinishedQueue,
                    )
                }
                ImportMode.TEXT -> TextImportContent(textViewModel, commit, appendService, onDone = onBack)
                ImportMode.UPDATES -> WebStoryUpdatesContent(
                    viewModel = updatesViewModel,
                    onOpenBook = onOpenBook,
                    onSaveSeparately = { updatesViewModel.saveSeparately(it, commit) },
                )
            }
            QuietButton(text = "Story library", onClick = { showLibrary = true })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModeChips(mode: ImportMode, waiting: Int, onSelect: (ImportMode) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        ImportMode.entries.forEach { option ->
            val label = if (option == ImportMode.UPDATES && waiting > 0) "${option.label} · $waiting" else option.label
            HearthChip(label = label, selected = option == mode, onClick = { onSelect(option) })
        }
    }
}

@Composable
private fun LinkContent(
    updates: WebStoryUpdateService,
    state: WebStoryImportUiState,
    input: String,
    onInput: (String) -> Unit,
    viewModel: WebStoryImportViewModel,
    onOpenBrowser: (String) -> Unit,
    commit: suspend (File) -> String,
    onDone: () -> Unit,
    onEditPage: (WebStoryPreview.Page) -> Unit,
    onQueue: (String) -> Unit,
) {
    val palette = Hearth.palette
    val editable = state is WebStoryImportUiState.Entry || state is WebStoryImportUiState.Ready
    val validUrl = remember(input) { runCatching { WebStoryUrls.parseInput(input) }.getOrNull() }
    ImportTextField(
        label = "Web address",
        value = input,
        onValueChange = onInput,
        placeholder = "https://",
        enabled = editable,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onGo = { if (validUrl != null) viewModel.preview(input) }),
    )
    if (editable) {
        EntryActions(
            canUse = validUrl != null,
            onPreview = { viewModel.preview(input) },
            onOpenInBrowser = { validUrl?.let { onOpenBrowser(it.toString()) } },
        )
    }
    when (state) {
        is WebStoryImportUiState.Entry -> {
            state.error?.let { ImportErrorText(it) }
            Text(
                "Paste an article, ebook, Royal Road story, SpaceBattles or Sufficient Velocity reader link, " +
                    "or a public Archive of Our Own (AO3) work or chapter. AO3 works that require sign-in or age confirmation can’t be imported.",
                style = HearthText.Caption,
                color = palette.textSecondary,
            )
            WebStoryDiscoveryCard(onBrowse = onOpenBrowser)
        }
        WebStoryImportUiState.Loading -> WorkingContent("Reading the page", null, onCancel = viewModel::cancel)
        is WebStoryImportUiState.Ready -> {
            ReadyContent(state, updates) { scope, follow, range, saveImages ->
                viewModel.import(scope, follow, range, commit, saveImages = saveImages)
            }
            (state.preview as? WebStoryPreview.Page)?.let { page ->
                QuietButton("Edit before importing", onClick = { onEditPage(page) }, modifier = Modifier.fillMaxWidth())
            }
            if (state.preview !is WebStoryPreview.Download) {
                QuietButton(
                    if (state.preview is WebStoryPreview.Serial) "Queue whole story" else "Add to queue instead",
                    onClick = { onQueue(state.preview.metadata.sourceUrl.toString()) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        is WebStoryImportUiState.Importing -> WorkingContent(
            title = "Importing ${state.preview.metadata.title}",
            progress = state.progress,
            onCancel = viewModel::cancel,
        )
        is WebStoryImportUiState.Saving -> WorkingContent("Adding ${state.title} to the library", null, onCancel = null)
        is WebStoryImportUiState.Saved -> SavedContent(
            state = state,
            onDone = onDone,
            onImportAnother = {
                onInput("")
                viewModel.startOver()
            },
        )
    }
}

@Composable
private fun CloseButton(onBack: () -> Unit) {
    Icon(
        Icons.Default.Close,
        contentDescription = "Close web import",
        tint = Hearth.palette.textSecondary,
        modifier = Modifier
            .clip(if (Hearth.eink.sharpCorners) RectangleShape else CircleShape)
            .clickable(role = Role.Button, onClick = onBack)
            .padding(12.dp)
            .size(24.dp),
    )
}

@Composable
private fun EntryActions(canUse: Boolean, onPreview: () -> Unit, onOpenInBrowser: () -> Unit) {
    val dimmed = Modifier.alpha(if (canUse || Hearth.eink.active) 1f else 0.4f)
    EmberButton("Preview", onClick = { if (canUse) onPreview() }, modifier = dimmed.fillMaxWidth())
    QuietButton("Open in browser", onClick = { if (canUse) onOpenInBrowser() }, modifier = dimmed.fillMaxWidth())
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReadyContent(
    state: WebStoryImportUiState.Ready,
    updates: WebStoryUpdateService,
    onImport: (WebStoryScope, Boolean, IntRange?, Boolean) -> Unit,
) {
    val palette = Hearth.palette
    val preview = state.preview
    val serial = preview as? WebStoryPreview.Serial
    var scope by rememberSaveable(preview) {
        mutableStateOf(serial?.defaultScope ?: WebStoryScope.WHOLE_STORY)
    }
    var saveImages by rememberSaveable(preview) { mutableStateOf(false) }
    var choosing by rememberSaveable(preview) { mutableStateOf(false) }
    var from by rememberSaveable(preview) { mutableStateOf("1") }
    var to by rememberSaveable(preview) { mutableStateOf(serial?.chapters?.size?.toString().orEmpty()) }
    val chosen = serial?.takeIf { choosing }?.let { WebStoryChapterSelection.range(from, to, it.chapters.size) }
    val partial = chosen?.takeIf { WebStoryChapterSelection.isPartial(it, serial.chapters.size) }
    val followKind = when (preview) {
        is WebStoryPreview.Serial -> preview.series?.kind?.takeIf {
            if (choosing) chosen != null && partial == null else scope == WebStoryScope.WHOLE_STORY
        }
        is WebStoryPreview.Collected -> preview.series.kind
        is WebStoryPreview.Page -> preview.feedUrl?.let { WebStoryFollowKind.FEED }
        is WebStoryPreview.Download -> null
    }
    var follow by rememberSaveable(preview) { mutableStateOf(preview !is WebStoryPreview.Page || preview.fromFeed) }

    ImportCard {
        Overline(
            when (preview) {
                is WebStoryPreview.Serial -> {
                    val site = if (preview.series?.kind == WebStoryFollowKind.AO3) "AO3" else preview.metadata.sourceUrl.host
                    val count = preview.chapters.size
                    if (count == 1) "1 chapter · $site" else "$count chapters · $site"
                }
                is WebStoryPreview.Collected -> "${preview.chapters.size} threadmarks · ${preview.metadata.sourceUrl.host}"
                is WebStoryPreview.Download -> "${preview.format.extension.uppercase()} file · ${preview.metadata.sourceUrl.host}"
                is WebStoryPreview.Page -> preview.metadata.sourceUrl.host
            },
            color = palette.ember,
        )
        Text(
            preview.metadata.title,
            style = hearthDisplay(19.sp, FontWeight.SemiBold),
            color = palette.text,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        preview.metadata.author?.let {
            Text(it, style = hearthUI(13.sp), color = palette.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        preview.metadata.description?.let {
            Text(it, style = hearthUI(13.sp), color = palette.textSecondary, maxLines = 6, overflow = TextOverflow.Ellipsis)
        }
    }

    if (serial != null) {
        ImportCard {
            Overline("Import")
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
            ) {
                serial.scopes.forEach { option ->
                    HearthChip(
                        label = option.label(),
                        selected = !choosing && option == scope,
                        onClick = {
                            scope = option
                            choosing = false
                        },
                    )
                }
                if (serial.chapters.size > 1) {
                    HearthChip(label = "Choose chapters", selected = choosing, onClick = { choosing = true })
                }
            }
            if (choosing) {
                ChapterRangeFields(serial.chapters, from, to, onFrom = { from = it }, onTo = { to = it })
            } else {
                val indices = serial.indices(scope)
                Text(
                    if (indices.first == indices.last) {
                        serial.chapters[indices.first].title
                    } else {
                        "${serial.chapters[indices.first].title} → ${serial.chapters[indices.last].title}"
                    },
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    if (preview is WebStoryPreview.Serial && followKind == WebStoryFollowKind.ROYAL_ROAD) {
        FollowSavedStory(preview, updates)
    }
    if (followKind != null) {
        ImportCard {
            HearthToggleRow(
                label = if (followKind == WebStoryFollowKind.FEED) "Follow this site's feed" else "Follow for new chapters",
                checked = follow,
                onCheck = { follow = it },
            )
            Text(
                if (followKind == WebStoryFollowKind.FEED) {
                    "New posts are listed under Updates for review. You choose whether each one is added as a chapter or saved separately."
                } else {
                    "Enve checks for new chapters when you open the app and adds them to the end of this book. Earlier chapters, " +
                        "your place, bookmarks and highlights stay as they are."
                },
                style = HearthText.Caption,
                color = palette.textSecondary,
            )
        }
    }

    if (preview !is WebStoryPreview.Download) {
        OfflineImages(saveImages) { saveImages = it }
    }
    state.error?.let { ImportErrorText(it) }
    val label = when (preview) {
        is WebStoryPreview.Serial -> {
            val indices = if (choosing) chosen else preview.indices(scope)
            val count = indices?.let { it.last - it.first + 1 } ?: 0
            if (count == 1) "Import 1 chapter" else "Import $count chapters"
        }
        is WebStoryPreview.Collected -> if (preview.chapters.size == 1) "Import 1 chapter" else "Import ${preview.chapters.size} chapters"
        is WebStoryPreview.Download -> "Add file to library"
        is WebStoryPreview.Page -> "Import page"
    }
    val canImport = !choosing || chosen != null
    EmberButton(
        label,
        onClick = {
            when {
                !canImport -> Unit
                choosing -> onImport(WebStoryScope.WHOLE_STORY, follow && followKind != null, partial, saveImages)
                else -> onImport(scope, follow && followKind != null, null, saveImages)
            }
            if (canImport) saveImages = false
        },
        modifier = Modifier
            .alpha(if (canImport || Hearth.eink.active) 1f else 0.4f)
            .fillMaxWidth(),
    )
    if (serial != null) {
        Text(
            "A missing or blocked chapter stops the import.",
            style = HearthText.Caption,
            color = palette.textSecondary,
        )
    }
}

@Composable
internal fun OfflineImages(checked: Boolean, onCheck: (Boolean) -> Unit) {
    ImportCard {
        HearthToggleRow(label = "Save images offline", checked = checked, onCheck = onCheck)
        Text(
            "Download up to 24 public images from their original sites. Up to 24 MB per book.",
            style = HearthText.Caption,
            color = Hearth.palette.textSecondary,
        )
    }
}

private fun WebStoryScope.label() = when (this) {
    WebStoryScope.THIS_CHAPTER -> "This chapter"
    WebStoryScope.FROM_HERE -> "From here"
    WebStoryScope.WHOLE_STORY -> "Whole story"
}

@Composable
internal fun WorkingContent(title: String, progress: WebStoryImportProgress?, onCancel: (() -> Unit)?) {
    val palette = Hearth.palette
    ImportCard {
        Text(title, style = hearthUI(15.sp, FontWeight.SemiBold), color = palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
        progress?.let {
            Text("${it.completed} of ${it.total}", style = HearthText.Caption, color = palette.textSecondary)
        }
        when {
            progress != null && progress.total > 0 -> LinearProgressIndicator(
                progress = { progress.completed.toFloat() / progress.total },
                color = palette.ember,
                trackColor = palette.hairline,
                modifier = Modifier.fillMaxWidth(),
            )
            !Hearth.eink.suppressAnimations -> LinearProgressIndicator(
                color = palette.ember,
                trackColor = palette.hairline,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    onCancel?.let { QuietButton("Cancel", onClick = it, modifier = Modifier.fillMaxWidth()) }
}

@Composable
private fun SavedContent(state: WebStoryImportUiState.Saved, onDone: () -> Unit, onImportAnother: () -> Unit) {
    val palette = Hearth.palette
    ImportCard {
        Overline("Added to the library", color = palette.ember)
        Text(state.title, style = hearthDisplay(19.sp, FontWeight.SemiBold), color = palette.text)
        if (state.chapters > 0) {
            Text(
                if (state.chapters == 1) "1 chapter" else "${state.chapters} chapters",
                style = HearthText.Caption,
                color = palette.textSecondary,
            )
        }
        if (state.followed) Text("Following for updates", style = HearthText.Caption, color = palette.textSecondary)
        state.note?.let { ImportErrorText(it) }
    }
    EmberButton("Done", onClick = onDone, modifier = Modifier.fillMaxWidth())
    QuietButton("Import another", onClick = onImportAnother, modifier = Modifier.fillMaxWidth())
}
