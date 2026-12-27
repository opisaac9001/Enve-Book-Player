package com.enve.app.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowCircleUp
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.app.data.librarian.BookIntelligenceScope
import com.enve.app.data.librarian.LibrarianEngineAvailability
import com.enve.app.data.librarian.LibrarianEnginePreference
import com.enve.app.data.librarian.LibrarianEngineStatus
import com.enve.app.data.librarian.LibrarianMessage
import com.enve.app.data.librarian.LibrarianMessageRole
import com.enve.app.data.librarian.LibrarianReadingCitation
import com.enve.app.data.librarian.RecommendedLibrarianModel
import com.enve.app.viewmodel.EnveLibrarianUiState
import com.enve.app.viewmodel.PreviousBookSummaryChoice
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton
import com.enve.hearth.design.hearthDisplay
import com.enve.hearth.design.hearthUI
import kotlinx.coroutines.delay

@Composable
fun EnveLibrarianScreen(
    state: EnveLibrarianUiState,
    onBack: () -> Unit,
    onScopeChange: (BookIntelligenceScope) -> Unit,
    onPrepareContext: () -> Unit,
    onRefreshContextStatus: () -> Unit,
    onRefreshEngineStatus: () -> Unit,
    onEngineChange: (LibrarianEnginePreference) -> Unit,
    onDownloadGeminiNano: () -> Unit,
    onDownloadRecommendedModel: () -> Unit,
    onCancelModelDownload: () -> Unit,
    onImportLocalModel: (Uri) -> Unit,
    onRemoveLocalModel: () -> Unit,
    onRemoteServerUrlChange: (String) -> Unit,
    onRemoteServerModelChange: (String) -> Unit,
    onRemoteServerApiKeyChange: (String) -> Unit,
    onTestRemoteServer: () -> Unit,
    onSaveRemoteServerSettings: () -> Unit,
    onSend: (String) -> Unit,
    onCatchUp: () -> Unit,
    onChoosePreviousBookSummary: () -> Unit,
    onSelectPreviousBookSummary: (PreviousBookSummaryChoice) -> Unit,
    onDismissPreviousBookChoices: () -> Unit,
    onClearConversation: () -> Unit,
    onDismissAlert: () -> Unit,
    onPreviewCitation: (LibrarianReadingCitation) -> Unit,
    onConfirmRemoteConsent: () -> Unit,
    onDismissRemoteConsent: () -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val listState = rememberLazyListState()
    var draft by rememberSaveable { mutableStateOf("") }
    var submittedDraft by rememberSaveable { mutableStateOf<String?>(null) }
    var lastVisibleMessage by rememberSaveable { mutableStateOf<String?>(null) }
    var menuExpanded by remember { mutableStateOf(false) }
    var showGuide by rememberSaveable { mutableStateOf(false) }
    if (showGuide) state.story?.let { story ->
        com.enve.app.ui.screens.reader.StoryCompanionSheet(story, state.selectedName) { showGuide = false }
    }
    var showModelSettings by rememberSaveable { mutableStateOf(false) }
    var showGeminiTerms by remember { mutableStateOf(false) }
    var showRecommendedModelTerms by remember { mutableStateOf(false) }
    val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportLocalModel(uri)
    }

    val canAsk = !state.isSending && !state.isPreparingContext && !state.isLoadingPreviousBookChoices
    val canSend = draft.isNotBlank() && !state.isSending && !state.isPreparingContext
    val suppressAnimations = Hearth.reduceMotion || eink.suppressAnimations

    LaunchedEffect(Unit) { onRefreshEngineStatus() }
    LaunchedEffect(state.isPreparingContext) {
        while (state.isPreparingContext) {
            onRefreshContextStatus()
            delay(500)
        }
    }
    LaunchedEffect(state.messages.lastOrNull()?.id) {
        val latest = state.messages.lastOrNull()
        if (latest != null && latest.id != lastVisibleMessage) {
            if (state.messages.lastOrNull { it.role == LibrarianMessageRole.USER }?.text == submittedDraft) {
                if (draft.trim() == submittedDraft) draft = ""
                submittedDraft = null
            }
            lastVisibleMessage = latest.id
            if (suppressAnimations) {
                listState.scrollToItem(state.messages.lastIndex + if (state.hiddenHistory) 1 else 0)
            } else {
                listState.animateScrollToItem(state.messages.lastIndex + if (state.hiddenHistory) 1 else 0)
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(palette.bgElevated)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        LibrarianHeader(
            title = state.book?.title.orEmpty(),
            onOpenModelSettings = { showModelSettings = true },
            onAskPreviousBook = onChoosePreviousBookSummary,
            onClearConversation = onClearConversation,
            onBack = onBack,
            menuExpanded = menuExpanded,
            onMenuExpandedChange = { menuExpanded = it },
        )

        LibrarianStatusPanel(state, onPrepareContext)

        Column(
            Modifier.padding(bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    BookIntelligenceScope.BOOK_SO_FAR,
                    BookIntelligenceScope.CURRENT_CHAPTER_SO_FAR,
                    BookIntelligenceScope.RECENT_PAGES,
                    BookIntelligenceScope.PREVIOUS_CHAPTER,
                ).forEach { scope ->
                    LibrarianChip(
                        label = scope.title,
                        selected = state.selectedScope == scope,
                        onClick = { onScopeChange(scope) },
                    )
                }
            }
            Text(
                "The Librarian reads only up to where you are.",
                style = hearthUI(11.sp),
                color = palette.textTertiary,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
        }

        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            state.selectedName?.let { name ->
                LibrarianChip("Who is $name?", selected = false, onClick = { onSend("Who is $name?") }, enabled = canAsk)
            }
            LibrarianChip("Story Guide", selected = false, onClick = { showGuide = true }, enabled = state.story != null)
            LibrarianChip("Catch me up", selected = false, onClick = onCatchUp, enabled = canAsk)
            listOf("Who was involved?", "Important details", "Open threads").forEach { prompt ->
                LibrarianChip(prompt, selected = false, onClick = { onSend(prompt) }, enabled = canAsk)
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 16.dp),
        ) {
            if (state.hiddenHistory) item {
                Text("Later conversations are hidden until you reach them.", style = HearthText.Caption, color = palette.textSecondary)
            }
            if (state.messages.isEmpty()) {
                item { LibrarianEmptyState(onOpenModelSettings = { showModelSettings = true }) }
            }
            items(state.messages, key = { it.id }) { message ->
                LibrarianMessageRow(message, onPreviewCitation)
            }
            if (state.isSending) {
                item {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (!eink.active) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = palette.ember,
                            )
                        }
                        Text(
                            state.sendStatusText ?: "Thinking",
                            style = hearthUI(12.sp),
                            color = palette.textTertiary,
                        )
                    }
                }
            }
        }

        LibrarianComposer(
            draft = draft,
            fieldEnabled = !state.isSending && !state.isPreparingContext,
            canSend = canSend,
            usesApiServer = state.selectedEngine == LibrarianEnginePreference.REMOTE_SERVER ||
                (state.selectedEngine == LibrarianEnginePreference.AUTOMATIC &&
                    state.engineStatuses.any { it.preference == LibrarianEnginePreference.REMOTE_SERVER && it.isUsable }),
            onDraftChange = {
                draft = it
                submittedDraft = null
            },
            onSend = {
                submittedDraft = draft.trim()
                onSend(draft.trim())
            },
        )
    }

    state.consentEndpoint?.let { endpoint ->
        AlertDialog(
            onDismissRequest = onDismissRemoteConsent,
            title = { Text("Share passages with your AI server?", style = hearthDisplay(20.sp), color = palette.text) },
            text = {
                Text(
                    "The Librarian will send your question and relevant book excerpts to $endpoint. " +
                        "Allow this server for this conversation?",
                    style = hearthUI(15.sp), color = palette.textSecondary,
                )
            },
            confirmButton = {
                TextButton(onClick = onConfirmRemoteConsent) { Text("Allow and send", color = palette.ember) }
            },
            dismissButton = {
                TextButton(onClick = onDismissRemoteConsent) { Text("Cancel", color = palette.textSecondary) }
            },
            containerColor = palette.bgElevated,
            shape = librarianDialogShape(),
        )
    }

    val alert = state.alertMessage
    if (alert != null) {
        AlertDialog(
            onDismissRequest = onDismissAlert,
            confirmButton = {
                TextButton(onClick = onDismissAlert) { Text("All right", color = palette.ember) }
            },
            title = { Text("The Librarian", style = hearthDisplay(18.sp, FontWeight.SemiBold), color = palette.text) },
            text = { Text(alert, style = hearthUI(14.sp), color = palette.textSecondary) },
            containerColor = palette.bgElevated,
            shape = librarianDialogShape(),
        )
    }

    if (showModelSettings) {
        val dismissModelSettings = {
            onSaveRemoteServerSettings()
            showModelSettings = false
        }
        AlertDialog(
            onDismissRequest = dismissModelSettings,
            confirmButton = {
                TextButton(onClick = dismissModelSettings) { Text("Done", color = palette.ember) }
            },
            title = { Text("Model settings", style = hearthDisplay(18.sp, FontWeight.SemiBold), color = palette.text) },
            text = {
                LibrarianEnginePanel(
                    selected = state.selectedEngine,
                    statuses = state.engineStatuses,
                    recommendedModel = state.recommendedModel,
                    busy = state.isDownloadingGemini || state.isDownloadingRecommendedModel || state.isImportingModel || state.isRemovingModel,
                    modelDownloadProgress = state.recommendedModelDownloadProgress,
                    remoteServerUrl = state.remoteServerUrl,
                    remoteServerModel = state.remoteServerModel,
                    remoteServerApiKey = state.remoteServerApiKey,
                    remoteServerHasStoredKey = state.remoteServerHasStoredKey,
                    remoteServerModels = state.remoteServerModels,
                    isTestingRemoteServer = state.isTestingRemoteServer,
                    onRemoteServerUrlChange = onRemoteServerUrlChange,
                    onRemoteServerModelChange = onRemoteServerModelChange,
                    onRemoteServerApiKeyChange = onRemoteServerApiKeyChange,
                    onTestRemoteServer = onTestRemoteServer,
                    onEngineChange = onEngineChange,
                    onDownloadGeminiNano = { showGeminiTerms = true },
                    onDownloadRecommendedModel = { showRecommendedModelTerms = true },
                    onCancelModelDownload = onCancelModelDownload,
                    onImportLocalModel = {
                        modelPicker.launch(arrayOf("application/octet-stream", "application/x-litertlm", "*/*"))
                    },
                    onRemoveLocalModel = onRemoveLocalModel,
                )
            },
            containerColor = palette.bgElevated,
            shape = librarianDialogShape(),
        )
    }

    if (showGeminiTerms) {
        AlertDialog(
            onDismissRequest = { showGeminiTerms = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        showGeminiTerms = false
                        onDownloadGeminiNano()
                    },
                ) {
                    Text("Download", color = palette.ember)
                }
            },
            dismissButton = {
                TextButton(onClick = { showGeminiTerms = false }) {
                    Text("Cancel", color = palette.textSecondary)
                }
            },
            title = { Text("Download Gemini Nano?", style = hearthDisplay(18.sp, FontWeight.SemiBold), color = palette.text) },
            text = {
                Text(
                    "Gemini Nano is downloaded and managed on-device by Google ML Kit. Google Play services may check for model updates and send performance or utilization information under Google's terms. Enve does not receive that telemetry. See the Privacy Policy and About → Open-source licenses for details.",
                    style = hearthUI(14.sp),
                    color = palette.textSecondary,
                )
            },
            containerColor = palette.bgElevated,
            shape = librarianDialogShape(),
        )
    }

    if (showRecommendedModelTerms) {
        AlertDialog(
            onDismissRequest = { showRecommendedModelTerms = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRecommendedModelTerms = false
                        onDownloadRecommendedModel()
                    },
                ) {
                    Text("Download", color = palette.ember)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRecommendedModelTerms = false }) {
                    Text("Cancel", color = palette.textSecondary)
                }
            },
            title = { Text("Download Qwen3 0.6B?", style = hearthDisplay(18.sp, FontWeight.SemiBold), color = palette.text) },
            text = {
                Text(
                    "This 586 MB on-device model is provided by the LiteRT community and Qwen under the Apache 2.0 license. " +
                        "Enve verifies its exact revision and SHA-256 digest before installing it. The full license is available in About → Open-source licenses.",
                    style = hearthUI(14.sp),
                    color = palette.textSecondary,
                )
            },
            containerColor = palette.bgElevated,
            shape = librarianDialogShape(),
        )
    }

    if (state.previousBookChoices.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = onDismissPreviousBookChoices,
            confirmButton = {
                TextButton(onClick = onDismissPreviousBookChoices) { Text("Cancel", color = palette.ember) }
            },
            title = { Text("A previous book", style = hearthDisplay(18.sp, FontWeight.SemiBold), color = palette.text) },
            text = {
                PreviousBookPicker(
                    choices = state.previousBookChoices,
                    onSelect = onSelectPreviousBookSummary,
                )
            },
            containerColor = palette.bgElevated,
            shape = librarianDialogShape(),
        )
    }
}

@Composable
private fun librarianDialogShape(): Shape =
    if (Hearth.eink.sharpCorners) RectangleShape else RoundedCornerShape(Hearth.Radius.Card)

@Composable
private fun LibrarianHeader(
    title: String,
    onOpenModelSettings: () -> Unit,
    onAskPreviousBook: () -> Unit,
    onClearConversation: () -> Unit,
    onBack: () -> Unit,
    menuExpanded: Boolean,
    onMenuExpandedChange: (Boolean) -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
            .padding(top = 24.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val spineShape = if (eink.sharpCorners) RectangleShape else RoundedCornerShape(Hearth.Radius.Cover)
        Box(
            Modifier.size(width = 42.dp, height = 54.dp)
                .background(if (eink.active) palette.bg else palette.ember, spineShape)
                .border(1.dp, if (eink.active) palette.text else palette.outline, spineShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Default.AutoStories, contentDescription = null,
                tint = if (eink.active) palette.text else palette.readableOnEmber)
        }
        Column(
            Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Overline("Enve Librarian", color = palette.ember)
            Text(
                title,
                style = hearthDisplay(17.sp, FontWeight.SemiBold),
                color = palette.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box {
            val shape = if (eink.sharpCorners) RectangleShape else CircleShape
            Box(
                Modifier
                    .size(44.dp)
                    .clip(shape)
                    .background(palette.bg)
                    .border(1.dp, palette.hairline, shape)
                    .clickable { onMenuExpandedChange(true) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Default.MoreHoriz,
                    contentDescription = "Conversation options",
                    tint = palette.text,
                    modifier = Modifier.size(20.dp),
                )
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { onMenuExpandedChange(false) },
                containerColor = palette.bgElevated,
            ) {
                DropdownMenuItem(
                    text = { Text("Model settings", style = HearthText.Label, color = palette.text) },
                    onClick = {
                        onMenuExpandedChange(false)
                        onOpenModelSettings()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Ask about a previous book", style = HearthText.Label, color = palette.text) },
                    onClick = {
                        onMenuExpandedChange(false)
                        onAskPreviousBook()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Clear the conversation", style = HearthText.Label, color = palette.statusError) },
                    onClick = {
                        onMenuExpandedChange(false)
                        onClearConversation()
                    },
                )
            }
        }
        Icon(
            Icons.Default.Close,
            contentDescription = "Close the Librarian",
            tint = palette.textSecondary,
            modifier = Modifier
                .clip(if (eink.sharpCorners) RectangleShape else CircleShape)
                .clickable(onClick = onBack)
                .padding(8.dp)
                .size(24.dp),
        )
    }
}

@Composable
private fun LibrarianStatusPanel(
    state: EnveLibrarianUiState,
    onPrepareContext: () -> Unit,
) {
    val palette = Hearth.palette
    if (state.isPreparingContext) {
        LibrarianCard(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp)) {
            Text(
                state.contextStatusText ?: "Reading the book's text",
                style = hearthUI(13.sp, FontWeight.Medium),
                color = palette.textSecondary,
            )
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { state.contextProgress.toFloat().coerceIn(0f, 1f) },
                color = palette.ember,
                trackColor = palette.hairline,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    } else if (state.contextStatusText != null) {
        LibrarianCard(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(
                    Icons.Default.AutoStories,
                    contentDescription = null,
                    tint = palette.ember,
                    modifier = Modifier.size(18.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        "The book's text is needed first",
                        style = hearthUI(14.sp, FontWeight.SemiBold),
                        color = palette.text,
                    )
                    Text(
                        state.contextStatusText,
                        style = hearthUI(12.sp),
                        color = palette.textSecondary,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            QuietButton("Prepare the book's text", onClick = onPrepareContext)
        }
    }
}

@Composable
private fun LibrarianCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = Hearth.palette
    val shape = if (Hearth.eink.sharpCorners) RectangleShape else RoundedCornerShape(14.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(palette.bg)
            .border(1.dp, palette.hairline, shape)
            .padding(16.dp),
        content = content,
    )
}

@Composable
private fun LibrarianChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = if (eink.sharpCorners) RectangleShape else RoundedCornerShape(50)
    val bg = if (selected && !eink.active) palette.ember else palette.bg
    val border = when {
        selected && eink.active -> BorderStroke(2.dp, palette.ember)
        selected -> null
        else -> BorderStroke(1.dp, palette.hairline)
    }
    val fg = when {
        selected && eink.active -> palette.ember
        selected -> palette.readableOnEmber
        else -> palette.textSecondary
    }
    Row(
        Modifier
            .alpha(if (enabled || eink.active) 1f else 0.4f)
            .clip(shape)
            .background(bg)
            .then(if (border != null) Modifier.border(border, shape) else Modifier)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = HearthText.Caption.copy(fontWeight = FontWeight.Medium), color = fg)
    }
}

@Composable
private fun LibrarianEmptyState(onOpenModelSettings: () -> Unit) {
    val palette = Hearth.palette
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 40.dp, start = 12.dp, end = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            Icons.Default.AutoStories,
            contentDescription = null,
            tint = palette.textTertiary,
            modifier = Modifier.size(28.dp),
        )
        Text(
            "Ask about the story so far.",
            style = hearthDisplay(19.sp),
            color = palette.textSecondary,
            textAlign = TextAlign.Center,
        )
        Text(
            "Try a recap, look up a name, or ask your own question.",
            style = hearthUI(12.sp),
            color = palette.textTertiary,
            textAlign = TextAlign.Center,
        )
        QuietButton("Set up Librarian", onClick = onOpenModelSettings)
    }
}

@Composable
private fun LibrarianMessageRow(message: LibrarianMessage, onPreviewCitation: (LibrarianReadingCitation) -> Unit) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val isUser = message.role == LibrarianMessageRole.USER
    val shape = if (eink.sharpCorners) RectangleShape else RoundedCornerShape(16.dp)

    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = if (isUser) 48.dp else 0.dp, end = if (isUser) 0.dp else 48.dp),
        contentAlignment = if (isUser) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        val bubble = when {
            isUser && eink.active -> Modifier
                .clip(shape)
                .background(palette.bg)
                .border(1.5.dp, palette.text, shape)
            isUser -> Modifier
                .clip(shape)
                .background(palette.ember)
            else -> Modifier
                .clip(shape)
                .background(palette.bg)
                .border(1.dp, palette.hairline, shape)
        }
        Column(
            bubble.padding(horizontal = 14.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (!isUser) {
                val meta = listOfNotNull(message.scope?.title, message.engineTitle).joinToString(" · ")
                if (meta.isNotBlank()) Overline(meta)
            }
            Text(
                message.text,
                style = if (isUser) hearthUI(15.sp) else hearthDisplay(15.sp, FontWeight.Normal),
                color = when {
                    isUser && eink.active -> palette.text
                    isUser -> palette.readableOnEmber
                    else -> palette.text
                },
                lineHeight = if (isUser) 20.sp else 21.sp,
            )
            if (message.citations.isNotEmpty()) {
                var expanded by rememberSaveable(message.id) { mutableStateOf(false) }
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(role = Role.Button) { expanded = !expanded }
                        .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(Icons.Default.AutoStories, contentDescription = null, tint = palette.ember, modifier = Modifier.size(18.dp))
                    val count = message.citations.size
                    Text(
                        if (count == 1) "1 source passage" else "$count source passages",
                        style = HearthText.Caption, color = palette.text,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        if (expanded) Icons.Default.ExpandMore else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null, tint = palette.textSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                if (expanded) {
                    message.citations.forEachIndexed { index, citation ->
                        Column(
                            Modifier.fillMaxWidth()
                                .clickable(role = Role.Button, onClickLabel = "Preview passage") { onPreviewCitation(citation) }
                                .heightIn(min = 48.dp)
                                .padding(vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Overline(listOfNotNull("Source ${index + 1}", citation.title).joinToString(" · "), color = palette.ember)
                            Text(citation.excerpt, style = hearthDisplay(15.sp, FontWeight.Normal), color = palette.textSecondary,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LibrarianComposer(
    draft: String,
    fieldEnabled: Boolean,
    canSend: Boolean,
    usesApiServer: Boolean,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
) {
    val palette = Hearth.palette
    val shape = if (Hearth.eink.sharpCorners) RectangleShape else RoundedCornerShape(14.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
            .padding(top = 8.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier
                    .weight(1f)
                    .clip(shape)
                    .background(palette.bg)
                    .border(1.dp, palette.hairline, shape)
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (draft.isEmpty()) {
                    Text("Ask the Librarian", style = hearthUI(15.sp), color = palette.textTertiary)
                }
                BasicTextField(
                    value = draft,
                    onValueChange = onDraftChange,
                    enabled = fieldEnabled,
                    maxLines = 4,
                    textStyle = hearthUI(15.sp).copy(color = palette.text),
                    cursorBrush = SolidColor(palette.ember),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Box(
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .clickable(enabled = canSend, onClick = onSend),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Default.ArrowCircleUp,
                    contentDescription = "Send question",
                    tint = if (canSend) palette.ember else palette.textTertiary,
                    modifier = Modifier.size(30.dp),
                )
            }
        }
        Text(
            if (usesApiServer) "Your AI server receives your question and selected passages."
            else "Questions and answers stay on this device.",
            style = hearthUI(11.sp),
            color = palette.textTertiary,
            textAlign = TextAlign.Center,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LibrarianEnginePanel(
    selected: LibrarianEnginePreference,
    statuses: List<LibrarianEngineStatus>,
    recommendedModel: RecommendedLibrarianModel?,
    busy: Boolean,
    modelDownloadProgress: Double?,
    remoteServerUrl: String,
    remoteServerModel: String,
    remoteServerApiKey: String,
    remoteServerHasStoredKey: Boolean,
    remoteServerModels: List<String>,
    isTestingRemoteServer: Boolean,
    onRemoteServerUrlChange: (String) -> Unit,
    onRemoteServerModelChange: (String) -> Unit,
    onRemoteServerApiKeyChange: (String) -> Unit,
    onTestRemoteServer: () -> Unit,
    onEngineChange: (LibrarianEnginePreference) -> Unit,
    onDownloadGeminiNano: () -> Unit,
    onDownloadRecommendedModel: () -> Unit,
    onCancelModelDownload: () -> Unit,
    onImportLocalModel: () -> Unit,
    onRemoveLocalModel: () -> Unit,
) {
    val palette = Hearth.palette
    val statusByPreference = statuses.associateBy { it.preference }
    val selectedStatus = statusByPreference[selected]
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Answer with", style = hearthUI(14.sp, FontWeight.SemiBold), color = palette.text)
                Text(
                    selectedStatus?.detail ?: "Checking availability",
                    style = hearthUI(12.sp),
                    color = palette.textSecondary,
                )
            }
            if (busy && !Hearth.eink.active) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = palette.ember,
                )
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LibrarianEnginePreference.entries.forEach { preference ->
                val status = statusByPreference[preference]
                LibrarianChip(
                    label = if (preference == LibrarianEnginePreference.REMOTE_SERVER) "API server" else status?.title ?: preference.title,
                    selected = selected == preference,
                    onClick = { onEngineChange(preference) },
                    enabled = !busy,
                )
            }
        }
        val geminiStatus = statusByPreference[LibrarianEnginePreference.GEMINI_NANO]
        val liteRtStatus = statusByPreference[LibrarianEnginePreference.LITERT_LM]
        if (selected == LibrarianEnginePreference.REMOTE_SERVER) {
            LibrarianSettingsField(
                value = remoteServerUrl,
                onValueChange = onRemoteServerUrlChange,
                label = "Server URL",
                placeholder = "https://api.example.com/v1",
            )
            LibrarianSettingsField(
                value = remoteServerModel,
                onValueChange = onRemoteServerModelChange,
                label = "Model ID",
                placeholder = "Enter a model ID or test the connection",
            )
            LibrarianSettingsField(
                value = remoteServerApiKey,
                onValueChange = onRemoteServerApiKeyChange,
                label = "API key",
                placeholder = if (remoteServerHasStoredKey) "Key saved. Type to replace" else "Optional for self-hosted servers",
                masked = true,
            )
            if (remoteServerModels.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    remoteServerModels.forEach { model ->
                        LibrarianChip(
                            label = model,
                            selected = model == remoteServerModel,
                            onClick = { onRemoteServerModelChange(model) },
                            enabled = !busy,
                        )
                    }
                }
            }
            LibrarianDialogButton(
                if (isTestingRemoteServer) "Testing connection…" else "Test connection",
                enabled = !isTestingRemoteServer,
                onClick = onTestRemoteServer,
            )
            Text(
                "Use an OpenAI-compatible hosted service with your own API key, or connect to a self-hosted server such as Ollama or LM Studio.",
                style = hearthUI(11.sp),
                color = palette.textSecondary,
            )
        }
        if (modelDownloadProgress != null) {
            LinearProgressIndicator(
                progress = { modelDownloadProgress.toFloat().coerceIn(0f, 1f) },
                color = palette.ember,
                trackColor = palette.hairline,
                modifier = Modifier.fillMaxWidth(),
            )
            LibrarianDialogButton("Cancel download", enabled = true, onClick = onCancelModelDownload)
        }
        if (selected == LibrarianEnginePreference.GEMINI_NANO && geminiStatus?.availability == LibrarianEngineAvailability.DOWNLOADABLE) {
            LibrarianDialogButton("Download Gemini Nano", enabled = !busy, onClick = onDownloadGeminiNano)
        }
        if (selected == LibrarianEnginePreference.LITERT_LM) {
            if (liteRtStatus?.availability == LibrarianEngineAvailability.MODEL_MISSING && recommendedModel != null) {
                LibrarianDialogButton("Download ${recommendedModel.title}", enabled = !busy, onClick = onDownloadRecommendedModel)
                Text(recommendedModel.detail, style = hearthUI(11.sp), color = palette.textSecondary)
            }
            if (liteRtStatus?.availability == LibrarianEngineAvailability.AVAILABLE) {
                LibrarianDialogButton("Remove the local model", enabled = !busy, onClick = onRemoveLocalModel)
            }
            LibrarianDialogButton(
                if (liteRtStatus?.availability == LibrarianEngineAvailability.AVAILABLE) "Replace the local model" else "Import a local model",
                enabled = !busy,
                onClick = onImportLocalModel,
            )
        }
    }
}

@Composable
private fun LibrarianSettingsField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    masked: Boolean = false,
) {
    val palette = Hearth.palette
    val shape = if (Hearth.eink.sharpCorners) RectangleShape else RoundedCornerShape(Hearth.Radius.Inner)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = HearthText.Caption, color = palette.textSecondary)
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = hearthUI(13.sp).copy(color = palette.text),
            cursorBrush = SolidColor(palette.ember),
            visualTransformation = if (masked) PasswordVisualTransformation() else VisualTransformation.None,
            modifier = Modifier.fillMaxWidth()
                .semantics { contentDescription = label }
                .clip(shape)
                .background(palette.bg)
                .border(1.dp, palette.hairline, shape)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            decorationBox = { field ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Text(placeholder, style = hearthUI(13.sp), color = palette.textSecondary)
                    field()
                }
            },
        )
    }
}

@Composable
private fun LibrarianDialogButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = if (eink.sharpCorners) RectangleShape else RoundedCornerShape(Hearth.Radius.Inner)
    Row(
        Modifier
            .fillMaxWidth()
            .alpha(if (enabled || eink.active) 1f else 0.4f)
            .clip(shape)
            .background(palette.bg)
            .border(1.dp, palette.hairline, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = HearthText.Label, color = palette.text)
    }
}

@Composable
private fun PreviousBookPicker(
    choices: List<PreviousBookSummaryChoice>,
    onSelect: (PreviousBookSummaryChoice) -> Unit,
) {
    val palette = Hearth.palette
    val shape = if (Hearth.eink.sharpCorners) RectangleShape else RoundedCornerShape(14.dp)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "Choose the earlier book the Librarian should summarize from its local text.",
            style = hearthUI(12.sp),
            color = palette.textSecondary,
        )
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 320.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(choices, key = { it.book.stableId }) { choice ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(palette.bg)
                        .border(1.dp, palette.hairline, shape)
                        .clickable { onSelect(choice) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            choice.title,
                            modifier = Modifier.weight(1f),
                            style = hearthUI(14.sp, FontWeight.SemiBold),
                            color = palette.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (choice.isSuggested) {
                            Overline("Suggested", color = palette.ember)
                        }
                    }
                    val detail = listOfNotNull(
                        choice.seriesNumber?.takeIf { it.isNotBlank() }?.let { "#$it" },
                        choice.author?.takeIf { it.isNotBlank() },
                    ).joinToString(" · ")
                    if (detail.isNotBlank()) {
                        Text(
                            detail,
                            style = hearthUI(12.sp),
                            color = palette.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
