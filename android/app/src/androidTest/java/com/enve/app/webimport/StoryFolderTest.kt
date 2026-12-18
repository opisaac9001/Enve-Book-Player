package com.enve.app.webimport

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.enve.app.data.local.ProfileSwitchLifetimeTest.SwitchTestContext
import com.enve.app.profiles.ProfileRuntimeRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class StoryFolderTest {
    @Test
    fun interruptedCheckpointResumesFromLatestLocalState() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val profile = UUID.randomUUID().toString()
        val directory = File(app.cacheDir, "story-folder-$profile").apply { mkdirs() }
        val provider = FolderProvider(directory)
        provider.attachInfo(app, ProviderInfo().apply {
            authority = AUTHORITY
            exported = true
            grantUriPermissions = true
            readPermission = Manifest.permission.MANAGE_DOCUMENTS
            writePermission = Manifest.permission.MANAGE_DOCUMENTS
        })
        val resolver = ContentResolver.wrap(provider)
        val folderContext = object : ContextWrapper(app) {
            override fun getContentResolver() = resolver
        }
        val prefs = app.getSharedPreferences("story_folder_sync_$profile", Context.MODE_PRIVATE)
        val context = SwitchTestContext(app)
        val runtimes = ProfileRuntimeRegistry(context)
        try {
            val transfer = StoryTransfer(runtimes.open(profile)) { false }
            val tree = DocumentsContract.buildTreeDocumentUri(AUTHORITY, "root")
            prefs.edit().putString("folder", tree.toString()).apply()
            val folder = StorySyncFolder(folderContext, profile)
            val book = PortableStory(
                "book:" + UUID.randomUUID(), "Hill", "Enve", listOf(StorySection("one", "One", "On the hill.", null, true)),
                null, emptyList(), emptyList(), 1L, null, null,
            )
            transfer.restore(StoryArchiveCodec.encode(StoryArchive("enve-stories", 1, "other", listOf(book), emptyList())))
            folder.sync(transfer)
            val full = directory.listFiles()!!.single().readBytes()
            folder.sync(transfer)
            val state = directory.listFiles()!!.single { it.name.startsWith("enve-state-") }
            val delayed = File(directory, "enve-state-" + UUID.randomUUID() + "-5.json")
            state.copyTo(delayed)
            assertTrue(runCatching { folder.sync(transfer) }.isFailure)
            val reopened = StorySyncFolder(folderContext, profile)
            assertTrue(reopened.status.first().pending)
            assertTrue(delayed.delete())
            transfer.setArchived(true, book.id)
            kotlinx.coroutines.withTimeout(10_000) { reopened.drain(transfer) }
            assertFalse(reopened.status.first().pending)
            assertEquals(2, directory.listFiles()!!.size)
            val update = directory.listFiles()!!.single { it.name.startsWith("enve-state-") }.readBytes()
            val restored = StoryArchiveCodec.decode(StoryCheckpoint.restore(update, full))
            assertEquals(true, restored.shelf[book.id]?.archived)
        } finally {
            runtimes.close(profile)
            context.clear()
            prefs.edit().clear().apply()
            directory.deleteRecursively()
        }
    }

    private class FolderProvider(val root: File) : DocumentsProvider() {
        override fun onCreate() = true
        override fun queryRoots(projection: Array<out String>?) = MatrixCursor(projection ?: emptyArray())
        override fun isChildDocument(parentDocumentId: String, documentId: String) = parentDocumentId == "root"

        override fun queryDocument(documentId: String, projection: Array<out String>?) =
            files(listOf(File(root, documentId)), projection)

        override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?) =
            files(root.listFiles().orEmpty().toList(), projection)

        private fun files(files: List<File>, columns: Array<out String>?) =
            MatrixCursor(columns ?: arrayOf(Document.COLUMN_DOCUMENT_ID)).apply {
                files.forEach { file ->
                    addRow(columnNames.map { if (it == Document.COLUMN_SIZE) file.length() else file.name })
                }
            }

        override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
            check(File(root, displayName).createNewFile())
            return displayName
        }

        override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?) =
            ParcelFileDescriptor.open(File(root, documentId), ParcelFileDescriptor.parseMode(mode))

        override fun renameDocument(documentId: String, displayName: String): String {
            check(File(root, documentId).renameTo(File(root, displayName)))
            return displayName
        }

        override fun deleteDocument(documentId: String) {
            check(File(root, documentId).delete())
        }
    }

    private companion object {
        const val AUTHORITY = "com.enve.test.storyfolder"
    }
}
