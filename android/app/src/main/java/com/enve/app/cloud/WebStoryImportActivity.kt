package com.enve.app.cloud

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import com.enve.app.ui.screens.readerIntentForBook
import com.enve.app.ui.screens.EbookReaderActivity
import org.json.JSONObject
import com.enve.core.data.local.toBook
import com.enve.core.data.model.BookSource
import kotlinx.coroutines.launch
import com.enve.app.data.fileimport.CompletedFileImporter
import com.enve.app.profiles.ProfileActivityBinding
import com.enve.app.profiles.ProfileLifecycleRegistry
import com.enve.app.profiles.ProfileSwitchCoordinator
import com.enve.app.viewmodel.ThemeViewModel
import com.enve.app.webimport.StorySyncFolder
import com.enve.app.webimport.StoryTransfer
import com.enve.app.webimport.TextStoryAppendService
import com.enve.app.webimport.WebStoryImportScreen
import com.enve.app.webimport.WebStoryProfileUpdates
import com.enve.app.webimport.WebStoryUpdateService
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import javax.inject.Inject

@AndroidEntryPoint
class WebStoryImportActivity : ComponentActivity() {
    @Inject lateinit var profileCoordinator: ProfileSwitchCoordinator
    @Inject lateinit var profileLifecycle: ProfileLifecycleRegistry
    private lateinit var profileBinding: ProfileActivityBinding
    private lateinit var importer: CompletedFileImporter
    private lateinit var updates: WebStoryUpdateService
    private lateinit var appendService: TextStoryAppendService
    private lateinit var transfer: StoryTransfer
    private lateinit var syncFolder: StorySyncFolder

    private val themeViewModel: ThemeViewModel by viewModels { profileBinding.factory }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        profileBinding = ProfileActivityBinding.attach(this, profileCoordinator, profileLifecycle)
            ?: run { finish(); return }
        val component = profileBinding.runtime.component
        importer = component.completedFileImporter()
        updates = WebStoryProfileUpdates.service(component) { profileBinding.retired }
        appendService = TextStoryAppendService(component.comicStorage(), component.storageLocations(), updates) { id, file ->
            check(!profileBinding.retired) { "This profile is no longer open." }
            importer.replaceEbook(id, file)
        }
        transfer = StoryTransfer(component) { profileBinding.retired }
        syncFolder = StorySyncFolder(applicationContext, profileBinding.runtime.profileId)
        enableEdgeToEdge()

        setContent {
            ImportActivityTheme(themeViewModel, component.preferencesFacade()) {
                WebStoryImportScreen(
                    onBack = { finish() },
                    onImport = { file ->
                        check(!profileBinding.retired) { "This profile is no longer open." }
                        importer.importFile(file).id
                    },
                    updates = updates,
                    onOpenBook = { id, href ->
                        lifecycleScope.launch {
                            val book = component.bookCacheDao().getByIdAndConnection(id, null)?.toBook()
                            if (!profileBinding.retired && book?.source == BookSource.LOCAL) {
                                val reader = readerIntentForBook(book)
                                if (href != null) {
                                    val locator = JSONObject()
                                        .put("href", "OEBPS/$href")
                                        .put("type", "application/xhtml+xml")
                                        .put("locations", JSONObject().put("progression", 0.0))
                                    reader.putExtra(EbookReaderActivity.EXTRA_STORY_CHAPTER, locator.toString())
                                }
                                startActivity(reader)
                            }
                        }
                    },
                    appendService = appendService,
                    transfer = transfer,
                    syncFolder = syncFolder,
                    queueFile = File(component.storageLocations().filesDirectory, QUEUE_FILE),
                    openUpdates = intent.getBooleanExtra(EXTRA_OPEN_UPDATES, false),
                )
            }
        }
    }

    companion object {
        private const val EXTRA_OPEN_UPDATES = "enve.web_import.open_updates"
        private const val QUEUE_FILE = "web-story-queue.json"

        fun createIntent(context: Context, openUpdates: Boolean = false): Intent =
            Intent(context, WebStoryImportActivity::class.java).apply {
                ProfileActivityBinding.capture(context, this)
                putExtra(EXTRA_OPEN_UPDATES, openUpdates)
            }
    }
}
