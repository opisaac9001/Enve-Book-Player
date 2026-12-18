package com.enve.app.webimport

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton
import com.enve.hearth.design.ScreenHeader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

private enum class LibraryTool(val label: String, val subtitle: String, val icon: ImageVector) {
    NEARBY("Share by QR code", "Send or receive stories on the same Wi-Fi", Icons.Filled.QrCode2),
    MANAGE("Manage stories", "Combine, split, clean up and free space", Icons.AutoMirrored.Filled.LibraryBooks),
    INDEX("Story index", "Names, places and terms you've read", Icons.AutoMirrored.Filled.MenuBook),
    NOTEBOOK("Notebook", "Search and export highlights and notes", Icons.Filled.Bookmarks),
    SYNC("Sync review", "Conflicts and items removed by sync", Icons.Filled.Sync),
}

private sealed interface PendingConfirm {
    data class Restore(val data: ByteArray, val summary: String) : PendingConfirm
    data class Connect(val tree: Uri) : PendingConfirm
}

@Composable
internal fun StoryTransferScreen(
    transfer: StoryTransfer,
    folder: StorySyncFolder,
    onBack: () -> Unit,
) {
    var tool by remember(transfer) { mutableStateOf<LibraryTool?>(null) }
    val closeTool: () -> Unit = { tool = null }
    when (tool) {
        LibraryTool.NEARBY -> return StoryNearbyScreen(transfer, closeTool)
        LibraryTool.MANAGE -> return StoryManagementScreen(transfer, folder, closeTool)
        LibraryTool.INDEX -> return StoryIndexScreen(transfer, closeTool)
        LibraryTool.NOTEBOOK -> return StoryNotebookScreen(transfer, closeTool)
        LibraryTool.SYNC -> return StorySyncReviewScreen(transfer, closeTool)
        null -> Unit
    }
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    val palette = Hearth.palette
    val syncFolder by folder.folder.collectAsStateWithLifecycle()
    val syncStatus by folder.status.collectAsStateWithLifecycle(initialValue = StorySyncFolder.Status("", false))
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<PendingConfirm?>(null) }

    LifecycleStartEffect(folder, syncStatus.pending) {
        val retry = if (syncStatus.pending) scope.launch { folder.drain(transfer, initialDelay = 30_000L) } else null
        onStopOrDispose { retry?.cancel() }
    }

    fun run(block: suspend () -> String) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            message = try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.message ?: "Something went wrong."
            } finally {
                busy = false
            }
        }
    }

    val restorePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        run {
            val data = withContext(Dispatchers.IO) {
                checkNotNull(resolver.openInputStream(uri)) { "Couldn't open that file." }.use { it.readLimited(STORY_FILE_LIMIT) }
            }
            confirm = PendingConfirm.Restore(data, StoryTransfer.preview(data))
            ""
        }
    }
    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        run {
            val data = transfer.export()
            withContext(Dispatchers.IO) {
                checkNotNull(resolver.openOutputStream(uri, "wt")) { "Couldn't write that file." }.use { it.write(data) }
            }
            "Library exported."
        }
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let { confirm = PendingConfirm.Connect(it) }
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
            title = "Story library",
            overline = "Web story",
            trailing = { QuietButton(text = "Done", onClick = onBack) },
        )
        Column(
            Modifier.padding(horizontal = Hearth.Spacing.XL),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
        ) {
            Overline("Share", Modifier.semantics { heading() })
            ToolGroup(listOf(LibraryTool.NEARBY), enabled = !busy) { tool = it }
            Overline("Library tools", Modifier.semantics { heading() })
            ToolGroup(LibraryTool.entries - LibraryTool.NEARBY, enabled = !busy) { tool = it }
            Overline("Backup", Modifier.semantics { heading() })
            Text(
                "Save your imported stories, including bookmarks, highlights and notes, as a plain JSON file. " +
                    "Restore accepts files from Enve or Still Reader.",
                style = HearthText.Caption,
                color = palette.textSecondary,
            )
            EmberButton(text = "Export library", onClick = { exportPicker.launch("enve-stories-${LocalDate.now()}.json") })
            QuietButton(text = "Restore library", onClick = { restorePicker.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) })

            Overline("Folder sync", Modifier.semantics { heading() })
            Text(
                "Sync keeps stories, reading positions and annotations matched across your devices through a cloud folder you choose. " +
                    "Use a dedicated private folder. Files are plain text and readable by anyone with access to that folder. " +
                    "Enve syncs when you open the app and sends reading changes separately from the story text.",
                style = HearthText.Caption,
                color = palette.textSecondary,
            )
            if (syncFolder == null) {
                EmberButton(text = "Choose sync folder", onClick = { folderPicker.launch(null) })
            } else {
                EmberButton(text = "Sync now", onClick = { run { folder.sync(transfer) } })
                QuietButton(text = "Disconnect folder", onClick = { if (!busy) folder.disconnect() })
                Text(
                    if (syncStatus.pending) "1 sync pending. Changes are saved on this device. " + syncStatus.message
                    else syncStatus.message.ifBlank { "Not synced yet" },
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            if (busy) Text(
                "Working…",
                style = HearthText.Caption,
                color = palette.textSecondary,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            message?.takeIf { it.isNotEmpty() }?.let {
                Text(it, style = HearthText.Body, color = palette.text, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
    }

    when (val pending = confirm) {
        is PendingConfirm.Restore -> AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Restore library?") },
            text = { Text("${pending.summary}\n\nStories in this file will be added to or merged with this profile's library.") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    run { transfer.restore(pending.data) }
                }) { Text("Restore") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
        is PendingConfirm.Connect -> AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Turn on folder sync?") },
            text = {
                Text(
                    "Enve will import stories and annotations from this folder and upload this profile's stories to it now and each time the app opens. " +
                        "Only choose a folder you control.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    run {
                        withContext(Dispatchers.IO) { folder.connect(pending.tree) }
                        folder.sync(transfer)
                    }
                }) { Text("Connect") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
        null -> Unit
    }
}

@Composable
private fun ToolGroup(tools: List<LibraryTool>, enabled: Boolean, onOpen: (LibraryTool) -> Unit) {
    val palette = Hearth.palette
    val shape = importCardShape()
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(palette.bgElevated)
            .border(if (Hearth.eink.active || palette.decorated) 1.5.dp else 1.dp, palette.outline, shape),
    ) {
        tools.forEachIndexed { index, entry ->
            if (index > 0) HorizontalDivider(Modifier.padding(start = 68.dp), color = palette.hairline)
            val primary = entry == LibraryTool.NEARBY
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .clickable(enabled = enabled, role = Role.Button, onClick = { onOpen(entry) })
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(if (primary && !Hearth.eink.active) palette.ember else palette.bgSunken),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        entry.icon,
                        contentDescription = null,
                        tint = if (primary && !Hearth.eink.active) palette.readableOnEmber else palette.text,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(entry.label, style = HearthText.Body.copy(fontWeight = FontWeight.SemiBold), color = palette.text)
                    Text(entry.subtitle, style = HearthText.Caption, color = palette.textSecondary)
                }
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = palette.textSecondary,
                )
            }
        }
    }
}
