package com.enve.app.ui.screens

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.app.data.librarian.LibrarianBookRef
import com.enve.app.data.librarian.LibrarianReadingAnchor
import com.enve.app.data.librarian.LibrarianReadingCitation
import com.enve.app.viewmodel.EnveLibrarianViewModel
import com.enve.core.data.model.BookSource
import com.enve.engine.theme.HearthPaletteStyle
import com.enve.engine.theme.HearthThemeMode
import com.enve.hearth.design.EmberAccent
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthEink
import com.enve.hearth.design.HearthTheme
import com.enve.hearth.design.parseHexColor
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.serialization.json.Json

@AndroidEntryPoint
class EbookLibrarianActivity : ComponentActivity() {
    @javax.inject.Inject lateinit var profileCoordinator: com.enve.app.profiles.ProfileSwitchCoordinator
    @javax.inject.Inject lateinit var profileLifecycle: com.enve.app.profiles.ProfileLifecycleRegistry
    private lateinit var profileBinding: com.enve.app.profiles.ProfileActivityBinding

    private val librarianViewModel: EnveLibrarianViewModel by viewModels { profileBinding.factory }
    private val hearthPreferences get() = profileBinding.runtime.component.preferencesFacade()

    companion object {
        private const val EXTRA_BOOK_ID = "bookId"
        private const val EXTRA_BOOK_SOURCE = "bookSource"
        private const val EXTRA_CONNECTION_ID = "connectionId"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_AUTHOR = "author"
        private const val EXTRA_BOOK_FORMAT = "bookFormat"
        private const val EXTRA_CURRENT_PROGRESS = "currentProgress"

        private const val EXTRA_READING_ANCHOR = "librarianReadingAnchor"
        const val EXTRA_SOURCE_LOCATOR = "librarianSourceLocator"

        fun createIntent(
            context: Context,
            bookId: String,
            bookSource: BookSource,
            connectionId: String?,
            title: String,
            author: String?,
            bookFormat: String?,
            currentProgress: Double,
            readingAnchor: LibrarianReadingAnchor? = null,
        ): Intent = Intent(context, EbookLibrarianActivity::class.java).apply {
            com.enve.app.profiles.ProfileActivityBinding.capture(context, this)
            putExtra(EXTRA_BOOK_ID, bookId)
            putExtra(EXTRA_BOOK_SOURCE, bookSource.name)
            if (connectionId != null) putExtra(EXTRA_CONNECTION_ID, connectionId)
            putExtra(EXTRA_TITLE, title)
            if (!author.isNullOrBlank()) putExtra(EXTRA_AUTHOR, author)
            if (!bookFormat.isNullOrBlank()) putExtra(EXTRA_BOOK_FORMAT, bookFormat)
            putExtra(EXTRA_CURRENT_PROGRESS, currentProgress)
            readingAnchor?.let { putExtra(EXTRA_READING_ANCHOR, Json.encodeToString(LibrarianReadingAnchor.serializer(), it)) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        profileBinding = com.enve.app.profiles.ProfileActivityBinding.attach(this, profileCoordinator, profileLifecycle) {
            Unit
        } ?: run { finish(); return }

        enableEdgeToEdge()

        val bookId = intent.getStringExtra(EXTRA_BOOK_ID) ?: run {
            finish()
            return
        }
        val source = intent.getStringExtra(EXTRA_BOOK_SOURCE)
            ?.let { runCatching { BookSource.valueOf(it) }.getOrNull() }
            ?: BookSource.GRIMMORY
        val book = LibrarianBookRef(
            bookId = bookId,
            sourceName = source.name,
            connectionId = intent.getStringExtra(EXTRA_CONNECTION_ID),
            title = intent.getStringExtra(EXTRA_TITLE).orEmpty(),
            author = intent.getStringExtra(EXTRA_AUTHOR),
            formatName = intent.getStringExtra(EXTRA_BOOK_FORMAT),
            currentProgress = intent.getDoubleExtra(EXTRA_CURRENT_PROGRESS, 0.0).coerceIn(0.0, 1.0),
        )
        val readingAnchor = intent.getStringExtra(EXTRA_READING_ANCHOR)?.let {
            Json.decodeFromString(LibrarianReadingAnchor.serializer(), it)
        }
        librarianViewModel.initialize(book, readingAnchor)

        setContent {
            val state by librarianViewModel.state.collectAsStateWithLifecycle()
            val mode by hearthPreferences.themeMode.collectAsStateWithLifecycle(initialValue = HearthThemeMode.SYSTEM)
            val oled by hearthPreferences.oledEnabled.collectAsStateWithLifecycle(initialValue = false)
            val accent by hearthPreferences.accentHex.collectAsStateWithLifecycle(initialValue = "")
            val scale by hearthPreferences.uiTextScale.collectAsStateWithLifecycle(initialValue = 1f)
            val paletteStyle by hearthPreferences.paletteStyle.collectAsStateWithLifecycle(initialValue = HearthPaletteStyle.PARCHMENT)
            val reduceMotion by hearthPreferences.reduceMotion.collectAsStateWithLifecycle(initialValue = false)
            val eink by profileBinding.runtime.component.einkFacade().state.collectAsStateWithLifecycle()
            HearthTheme(
                mode = mode,
                accent = parseHexColor(accent) ?: EmberAccent,
                oledEnabled = oled,
                paletteStyle = paletteStyle,
                uiTextScale = scale,
                reduceMotion = reduceMotion,
                eink = HearthEink(eink),
            ) {
                val lightBars = !Hearth.palette.isInk
                SideEffect {
                    WindowInsetsControllerCompat(window, window.decorView).apply {
                        isAppearanceLightStatusBars = lightBars
                        isAppearanceLightNavigationBars = lightBars
                    }
                }
                val chat = rememberSaveableStateHolder()
                var preview by remember { mutableStateOf<LibrarianReadingCitation?>(null) }
                val citation = preview
                if (citation == null || readingAnchor == null) chat.SaveableStateProvider("chat") {
                    EnveLibrarianScreen(
                        state = state,
                        onBack = { finish() },
                        onScopeChange = librarianViewModel::setScope,
                        onPrepareContext = librarianViewModel::prepareContext,
                        onRefreshContextStatus = librarianViewModel::refreshContextStatus,
                        onRefreshEngineStatus = librarianViewModel::refreshEngineStatus,
                        onEngineChange = librarianViewModel::setEngine,
                        onDownloadGeminiNano = librarianViewModel::downloadGeminiNano,
                        onDownloadRecommendedModel = librarianViewModel::downloadRecommendedModel,
                        onCancelModelDownload = librarianViewModel::cancelRecommendedModelDownload,
                        onImportLocalModel = librarianViewModel::importLiteRtModel,
                        onRemoveLocalModel = librarianViewModel::removeLiteRtModel,
                        onRemoteServerUrlChange = librarianViewModel::setRemoteServerUrl,
                        onRemoteServerModelChange = librarianViewModel::setRemoteServerModel,
                        onRemoteServerApiKeyChange = librarianViewModel::setRemoteServerApiKey,
                        onTestRemoteServer = librarianViewModel::testRemoteServer,
                        onSaveRemoteServerSettings = librarianViewModel::saveRemoteServerSettings,
                        onSend = librarianViewModel::send,
                        onCatchUp = librarianViewModel::sendCatchUp,
                        onChoosePreviousBookSummary = librarianViewModel::choosePreviousBookSummary,
                        onSelectPreviousBookSummary = librarianViewModel::summarizePreviousBook,
                        onDismissPreviousBookChoices = librarianViewModel::dismissPreviousBookChoices,
                        onClearConversation = librarianViewModel::clearConversation,
                        onDismissAlert = librarianViewModel::dismissAlert,
                        onPreviewCitation = { preview = it },
                        onConfirmRemoteConsent = librarianViewModel::confirmRemoteConsent,
                        onDismissRemoteConsent = librarianViewModel::dismissRemoteConsent,
                    )
                }
                if (citation != null) {
                    LibrarianPassageSheet(
                        citation = citation,
                        onDismiss = { preview = null },
                        onOpenInBook = if (readingAnchor == null) null else ({
                            setResult(RESULT_OK, Intent().putExtra(EXTRA_SOURCE_LOCATOR, citation.locatorJson))
                            finish()
                        }),
                    )
                }
            }
        }
    }
}
