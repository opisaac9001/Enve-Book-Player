package com.enve.hearth.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.engine.backup.SettingsExportResult
import com.enve.engine.backup.SettingsImportInspection
import com.enve.engine.backup.SettingsImportPreview
import com.enve.engine.backup.SettingsImportRejection
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.HearthToggleRow
import com.enve.hearth.design.LocalMantelInset
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton
import com.enve.hearth.shell.profileViewModel
import java.text.DateFormat
import java.util.Date

@Composable
fun SettingsBackupScreen(
    onBack: () -> Unit,
    importOnly: Boolean = false,
    vm: SettingsBackupViewModel = profileViewModel(),
) {
    val palette = Hearth.palette
    val state by vm.state.collectAsStateWithLifecycle()

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let { vm.export(it.toString()) }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.inspect(it.toString()) }
    }

    state.preview?.let { preview ->
        ImportPreviewDialog(preview, applying = state.applying, onConfirm = vm::confirmImport, onDismiss = vm::dismissPreview)
    }
    if (vm.transfer != null) WebDavDialogs(vm)

    Column(Modifier.fillMaxSize().background(palette.bg)) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(Hearth.Spacing.S),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.AutoMirrored.Outlined.ArrowBack, "Back", tint = palette.text,
                modifier = Modifier.clip(CircleShape).clickable(onClick = onBack)
                    .padding(Hearth.Spacing.S).size(26.dp),
            )
            Spacer(Modifier.size(Hearth.Spacing.S))
            Column {
                Overline("This profile")
                Text(if (importOnly) "Import from backup" else "Backup & transfer", style = HearthText.ScreenTitle, color = palette.text, modifier = Modifier.semantics { heading() })
            }
        }

        LazyColumn(
            contentPadding = PaddingValues(
                start = Hearth.Spacing.XL, end = Hearth.Spacing.XL,
                top = Hearth.Spacing.S, bottom = LocalMantelInset.current + Hearth.Spacing.XL,
            ),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XXL),
        ) {
            vm.transfer?.let { transfer ->
                item { Card { SettingsDeviceTransfer(transfer, importOnly) } }
                item { Card { WebDavBackupSection(vm) } }
                if (!importOnly) item { Card { WebDavActivitySection(vm) } }
            }
            if (!importOnly) {
                item {
                    Card {
                        Overline("Export")
                        Spacer(Modifier.size(Hearth.Spacing.M))
                        Text(
                            "Save this profile's appearance, playback, reading, and home screen settings to a JSON file.",
                            style = HearthText.Body,
                            color = palette.textSecondary,
                        )
                        Spacer(Modifier.size(Hearth.Spacing.L))
                        ActionButton(
                            if (state.exporting) "Saving…" else "Export settings",
                            enabled = !state.busy,
                            onClick = { exportLauncher.launch("Enve Settings.json") },
                        )
                        state.exportResult?.let { result ->
                            StatusText(
                                when (result) {
                                    is SettingsExportResult.Exported -> "Saved ${result.settingCount} settings."
                                    SettingsExportResult.Failed -> "Couldn't save the file. Choose another location and try again."
                                },
                                error = result == SettingsExportResult.Failed,
                            )
                        }
                    }
                }
            }
            item {
                Card {
                    Overline("Import")
                    Spacer(Modifier.size(Hearth.Spacing.M))
                    Text(
                        "Restore settings from an Enve for Android settings backup. You'll see every change before anything is applied. Settings the file doesn't include stay as they are.",
                        style = HearthText.Body,
                        color = palette.textSecondary,
                    )
                    Spacer(Modifier.size(Hearth.Spacing.L))
                    ActionButton(
                        if (state.inspecting) "Checking file…" else "Choose backup file",
                        enabled = !state.busy,
                        onClick = { importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                    )
                    if (state.inspecting) {
                        Spacer(Modifier.size(Hearth.Spacing.M))
                        QuietButton("Cancel", onClick = vm::cancelInspection)
                    }
                    state.rejection?.let { StatusText(it.message(), error = true) }
                    state.importedCount?.let { StatusText("Imported $it ${if (it == 1) "setting" else "settings"}.", error = false) }
                    if (state.importFailed) {
                        StatusText("Couldn't save every setting. Some may not have changed. Try importing again.", error = true)
                    }
                }
            }
            item {
                Text(
                    "The settings-only JSON file contains Android preferences. Use an encrypted backup or QR transfer to move supported settings and sources between platforms.",
                    style = HearthText.Caption,
                    color = palette.textTertiary,
                )
            }
        }
    }
}

@Composable
private fun WebDavBackupSection(vm: SettingsBackupViewModel) {
    val palette = Hearth.palette
    val destinations by vm.webDavDestinations.collectAsStateWithLifecycle()
    val status by vm.webDavStatus.collectAsStateWithLifecycle()
    val state by vm.webDav.collectAsStateWithLifecycle()
    var selected by remember(status.destinationId) { mutableStateOf(status.destinationId) }
    var automatic by remember(status.automatic) { mutableStateOf(status.automatic) }
    var passphrase by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }

    Overline("WebDAV backup")
    Spacer(Modifier.size(Hearth.Spacing.M))
    Text(
        "Save this profile's settings, library sources, and reading integrations to your WebDAV source as an encrypted file. Sign-ins and tokens are never included. Each backup is a new dated file for this device, so earlier backups aren't overwritten.",
        style = HearthText.Body,
        color = palette.textSecondary,
    )
    Spacer(Modifier.size(Hearth.Spacing.L))
    if (destinations.isEmpty()) {
        Text("Add a WebDAV source to back up there.", style = HearthText.Caption, color = palette.textTertiary)
        return
    }
    destinations.forEach { destination ->
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                selected = selected == destination.connectionId,
                role = Role.RadioButton,
                onClick = { selected = destination.connectionId },
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(
                selected = selected == destination.connectionId,
                onClick = null,
                colors = RadioButtonDefaults.colors(selectedColor = palette.ember, unselectedColor = palette.textSecondary),
            )
            Spacer(Modifier.size(Hearth.Spacing.S))
            Text(destination.name, style = HearthText.Body, color = palette.text)
        }
    }
    BackupPassphrase(passphrase, if (status.hasPassphrase) "New passphrase (optional)" else "Backup passphrase") { passphrase = it }
    BackupPassphrase(confirmation, "Confirm passphrase") { confirmation = it }
    Text(
        "Use at least 12 characters. It's kept in this device's secure keystore and is needed to restore a backup on another device.",
        style = HearthText.Caption,
        color = palette.textTertiary,
        modifier = Modifier.padding(top = Hearth.Spacing.S),
    )
    HearthToggleRow("Back up automatically once a day on Wi-Fi", automatic) { automatic = it }
    val passphraseReady = if (passphrase.isEmpty()) status.hasPassphrase && confirmation.isEmpty()
        else passphrase.length >= 12 && passphrase == confirmation
    Spacer(Modifier.size(Hearth.Spacing.M))
    ActionButton("Save WebDAV backup", enabled = !state.busy && selected != null && passphraseReady) {
        val destination = selected ?: return@ActionButton
        vm.configureWebDav(destination, passphrase.ifEmpty { null }, automatic)
        passphrase = ""
        confirmation = ""
    }
    if (status.configured) {
        Spacer(Modifier.size(Hearth.Spacing.M))
        QuietButton("Back up now", onClick = { if (!state.busy) vm.backUpToWebDavNow() })
        QuietButton("Restore from WebDAV", onClick = { if (!state.busy) vm.loadWebDavBackups() })
        QuietButton("Turn off WebDAV backup", onClick = { if (!state.busy) vm.forgetWebDav() })
    }
    status.lastBackupAtMillis?.let {
        Text(
            "Last backup ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it))}",
            style = HearthText.Caption,
            color = palette.textSecondary,
            modifier = Modifier.padding(top = Hearth.Spacing.M),
        )
    }
    if (status.lastAttemptFailed) StatusText("The last WebDAV backup didn't finish.", error = true)
    if (state.busy) StatusText("Working…", error = false)
    state.message?.let { StatusText(it, error = state.failed) }
}

@Composable
private fun WebDavDialogs(vm: SettingsBackupViewModel) {
    val palette = Hearth.palette
    val state by vm.webDav.collectAsStateWithLifecycle()
    state.backups?.let { backups ->
        AlertDialog(
            onDismissRequest = vm::dismissWebDavBackups,
            title = { Text("Choose a backup", color = palette.text) },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    backups.forEach { backup ->
                        Column(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { vm.openWebDavBackup(backup.name) }
                                .padding(vertical = Hearth.Spacing.S),
                        ) {
                            Text(
                                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(backup.createdAtMillis)),
                                style = HearthText.Label,
                                color = palette.text,
                            )
                            Text(backup.name, style = HearthText.Caption, color = palette.textSecondary)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = vm::dismissWebDavBackups) { Text("Cancel", color = palette.textSecondary) } },
            containerColor = palette.bgElevated,
        )
    }
    state.review?.let { review ->
        ReviewDialog(review, applying = state.busy, onDismiss = vm::dismissWebDavReview, onRestore = vm::restoreWebDavBackup)
    }
}

@Composable
private fun WebDavActivitySection(vm: SettingsBackupViewModel) {
    val palette = Hearth.palette
    val enabled by vm.webDavActivitySync.collectAsStateWithLifecycle()
    val state by vm.webDav.collectAsStateWithLifecycle()
    Overline("WebDAV reading activity")
    Spacer(Modifier.size(Hearth.Spacing.M))
    Text(
        "Saves progress, bookmarks, highlights and notes beside your WebDAV books. Anyone with access to that folder can read them.",
        style = HearthText.Body,
        color = palette.textSecondary,
    )
    HearthToggleRow("Sync WebDAV reading activity", enabled) { if (!state.busy) vm.setWebDavActivitySync(it) }
}

@Composable
private fun BackupPassphrase(value: String, label: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value,
        onChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth().padding(top = Hearth.Spacing.S),
    )
}

@Composable
private fun ActionButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    EmberButton(
        text,
        onClick = { if (enabled) onClick() },
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f)
            .semantics { if (!enabled) disabled() },
    )
}

@Composable
private fun StatusText(text: String, error: Boolean) {
    val palette = Hearth.palette
    Text(
        text,
        style = HearthText.Caption,
        color = if (error) palette.statusError else palette.statusOK,
        modifier = Modifier.padding(top = Hearth.Spacing.M).semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun ImportPreviewDialog(
    preview: SettingsImportPreview,
    applying: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = Hearth.palette
    val canImport = preview.changes.isNotEmpty() && !applying
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = canImport) {
                Text(if (applying) "Importing…" else "Import", color = if (canImport) palette.ember else palette.textTertiary)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !applying) { Text("Cancel", color = palette.textSecondary) }
        },
        title = {
            Text(
                if (preview.changes.isEmpty()) "Nothing to change" else "Import ${preview.changes.size} ${if (preview.changes.size == 1) "change" else "changes"}?",
                color = palette.text,
            )
        },
        text = {
            Column(
                Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
            ) {
                preview.exportedAtMillis?.let {
                    Text(
                        "Backup from ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it))}",
                        style = HearthText.Caption,
                        color = palette.textSecondary,
                    )
                }
                preview.changes.forEach { change ->
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(Hearth.Radius.Inner)).background(palette.bgSunken)
                            .padding(horizontal = Hearth.Spacing.M, vertical = Hearth.Spacing.S),
                    ) {
                        Text(change.label, style = HearthText.Label, color = palette.text)
                        Text("${change.current} → ${change.incoming}", style = HearthText.Caption, color = palette.textSecondary)
                    }
                }
                val notes = buildList {
                    if (preview.unchangedCount > 0) add("${preview.unchangedCount} already match")
                    if (preview.ignoredKeys.isNotEmpty()) add("${preview.ignoredKeys.size} unrecognised skipped")
                }
                if (notes.isNotEmpty()) {
                    Text(notes.joinToString(" · "), style = HearthText.Caption, color = palette.textTertiary)
                }
            }
        },
        containerColor = palette.bgElevated,
    )
}

@Composable
private fun Card(content: @Composable ColumnScope.() -> Unit) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Card)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(palette.bgElevated)
            .border(1.dp, palette.hairline, shape).padding(Hearth.Spacing.L),
        content = content,
    )
}

private fun SettingsImportInspection.Rejected.message(): String = when (reason) {
    SettingsImportRejection.UNREADABLE -> "Couldn't open that file. Choose it again."
    SettingsImportRejection.TOO_LARGE -> "That file is too large to be a settings backup."
    SettingsImportRejection.NOT_JSON -> "That file isn't an Enve settings backup."
    SettingsImportRejection.NOT_ANDROID_SETTINGS ->
        "This isn't an Enve for Android settings backup. Backups from Enve on iPhone or iPad can't be imported here."
    SettingsImportRejection.NEWER_VERSION -> "This backup was made by a newer version of Enve. Update the app and try again."
    SettingsImportRejection.INVALID_VALUES ->
        "This backup has invalid values (${invalidFields.joinToString(", ")}). Nothing was changed."
}
