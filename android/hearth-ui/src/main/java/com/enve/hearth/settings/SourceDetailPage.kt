package com.enve.hearth.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Login
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.model.ServerAddresses
import com.enve.core.data.model.UrlScheme
import com.enve.engine.sources.SourceProgressEvidence
import com.enve.hearth.bookorbit.BookOrbitTool
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.LocalMantelInset
import com.enve.hearth.design.Overline
import com.enve.hearth.library.SourceAction
import com.enve.hearth.library.SourceAttention

@Composable
internal fun SourceDetailPage(
    connection: ProviderConnection,
    attention: SourceAttention?,
    serverBookCount: Int?,
    progress: SourceProgressEvidence?,
    retryingProgress: Boolean,
    onRetryProgress: () -> Unit,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onBack: () -> Unit,
    onSave: (ProviderConnection) -> Unit,
    onEnabled: (Boolean) -> Unit,
    onReauthenticate: () -> Unit,
    onDelete: () -> Unit,
    onBrowseCatalog: (() -> Unit)? = null,
    onOpenBookOrbitTool: ((BookOrbitTool) -> Unit)? = null,
    sources: com.enve.engine.sources.SourcesFacade? = null,
) {
    val palette = Hearth.palette
    var name by remember(connection.id) { mutableStateOf(connection.name) }
    var address by remember(connection.id, connection.serverUrl) { mutableStateOf(connection.serverUrl) }
    var username by remember(connection.id) { mutableStateOf(connection.username) }
    var enabled by remember(connection.id) { mutableStateOf(connection.enabled) }
    val sameAccount = address.trim() == connection.serverUrl && username.trim() == connection.username
    var syncCalibre by remember(connection.id, connection.calibreProgressEnabled, sameAccount) {
        mutableStateOf(sameAccount && connection.calibreProgressEnabled)
    }
    var showDeleteConfirmation by remember { mutableStateOf(false) }
    var showLibraryChoices by remember(connection.id) { mutableStateOf(false) }
    if (showLibraryChoices && sources != null) {
        SourceLibrarySelectionDialog(connection, sources) { showLibraryChoices = false }
    }

    Column(Modifier.fillMaxSize().background(palette.bg)) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(Hearth.Spacing.S),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.AutoMirrored.Outlined.ArrowBack,
                "Back",
                tint = palette.text,
                modifier = Modifier.clip(CircleShape).clickable(onClick = onBack).padding(Hearth.Spacing.S).size(26.dp),
            )
            Spacer(Modifier.size(Hearth.Spacing.S))
            Column {
                Overline("Connected source")
                Text(name.ifBlank { connection.source.name }, style = HearthText.ScreenTitle, color = palette.text)
            }
        }

        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Hearth.Spacing.XL)
                .padding(bottom = LocalMantelInset.current + Hearth.Spacing.XL),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.L),
        ) {
            if (connection.enabled) {
                SourceCard {
                    Overline("Catalog status")
                    Text(
                        sourceStatusMessage(attention, serverBookCount),
                        style = HearthText.Body,
                        color = when {
                            attention == null -> palette.textSecondary
                            attention.action == SourceAction.SIGN_IN -> palette.statusWarn
                            else -> palette.statusError
                        },
                        modifier = Modifier.testTag("source-catalog-status"),
                    )
                    if (attention?.action == SourceAction.SIGN_IN) {
                        OutlinedButton(onClick = onReauthenticate, modifier = Modifier.fillMaxWidth()) { Text("Sign in again") }
                    } else {
                        if (sources != null && ServerAddresses.supports(connection.source)) {
                            OutlinedButton(onClick = { showLibraryChoices = true }, modifier = Modifier.fillMaxWidth()) {
                                Text("Choose libraries")
                            }
                        }
                        OutlinedButton(onClick = onRefresh, enabled = !refreshing, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                when {
                                    refreshing -> "Refreshing…"
                                    attention != null -> "Retry import"
                                    else -> "Refresh library"
                                },
                            )
                        }
                    }
                }
                SourceCard {
                    Overline("Reading progress")
                    Text(
                        when {
                            progress?.enabled == false -> "Server sync is off for this profile."
                            progress?.supported == false -> "This source doesn't accept progress updates."
                            progress != null && progress.failed > 0 -> "${progress.failed} updates couldn't be sent."
                            progress != null && progress.waiting > 0 -> "${progress.waiting} updates waiting to be sent."
                            else -> "No progress result recorded."
                        },
                        style = HearthText.Body,
                        color = palette.textSecondary,
                        modifier = Modifier.testTag("source-progress-status"),
                    )
                    if (progress?.enabled == true && progress.supported != false && progress.failed + progress.waiting > 0) {
                        OutlinedButton(onClick = onRetryProgress, enabled = !retryingProgress, modifier = Modifier.fillMaxWidth()) {
                            Text(if (retryingProgress) "Sending…" else "Retry progress sync")
                        }
                    }
                }
            }

            SourceCard {
                Overline("Connection")
                SourceField("Name", name, { name = it })
                if (connection.serverAddresses == null) {
                    SourceField("Address", address, { address = it }, KeyboardType.Uri)
                }
                SourceField("Username", username, { username = it })
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Enabled", style = HearthText.Label, color = palette.text)
                        Text("Include this source in library refreshes", style = HearthText.Caption, color = palette.textSecondary)
                    }
                    Switch(
                        checked = enabled,
                        onCheckedChange = {
                            enabled = it
                            onEnabled(it)
                        },
                        colors = SwitchDefaults.colors(
                            checkedTrackColor = palette.ember,
                            checkedThumbColor = palette.readableOnEmber,
                        ),
                    )
                }
                if (connection.source == BookSource.OPDS && connection.username.isNotBlank() && sameAccount) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Sync Calibre reading position", style = HearthText.Label, color = palette.text)
                            Text(
                                "Share EPUB positions with the Calibre content server. Saving requires a writable account.",
                                style = HearthText.Caption,
                                color = palette.textSecondary,
                            )
                        }
                        Switch(
                            checked = syncCalibre,
                            onCheckedChange = { syncCalibre = it },
                            colors = SwitchDefaults.colors(checkedTrackColor = palette.ember, checkedThumbColor = palette.readableOnEmber),
                        )
                    }
                }
                EmberButton("Save changes", onClick = {
                    val edited = connection.copy(name = name.trim(), serverUrl = address.trim(), username = username.trim(), enabled = enabled)
                    onSave(edited.withCalibreProgress(syncCalibre && sameAccount))
                })
            }

            onBrowseCatalog?.let { browse ->
                SourceCard {
                    Overline("Catalog")
                    Text(
                        "Browse this OPDS catalog's navigation, groups, facets and search without waiting for a full library crawl.",
                        style = HearthText.Body,
                        color = palette.textSecondary,
                    )
                    OutlinedButton(onClick = browse, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.AutoMirrored.Outlined.MenuBook, null)
                        Spacer(Modifier.size(Hearth.Spacing.S))
                        Text("Browse catalog")
                    }
                }
            }

            if (ServerAddresses.supports(connection.source)) {
                SourceAddressCard(connection, onSave)
            }

            onOpenBookOrbitTool?.let { open ->
                SourceCard {
                    Overline("${connection.source.displayName} tools")
                    Text(
                        "Browse the smart scopes saved on this server, review its Book Drop inbox, and search this account's highlights.",
                        style = HearthText.Body,
                        color = palette.textSecondary,
                    )
                    BookOrbitTool.entries.forEach { tool ->
                        OutlinedButton(
                            onClick = { open(tool) },
                            modifier = Modifier.fillMaxWidth().testTag("source-bookorbit-${tool.tag}"),
                        ) { Text(tool.label) }
                    }
                }
            }

            SourceCard {
                Overline("Authentication")
                Text(
                    if (connection.needsReauth) "This source needs you to sign in again." else "Credentials are stored securely on this device.",
                    style = HearthText.Body,
                    color = if (connection.needsReauth) palette.statusWarn else palette.textSecondary,
                )
                OutlinedButton(onClick = onReauthenticate, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.AutoMirrored.Outlined.Login, null)
                    Spacer(Modifier.size(Hearth.Spacing.S))
                    Text("Sign in again")
                }
            }

            SourceCard {
                Overline("Danger zone")
                Text(
                    "Removing this source deletes its saved credentials and cached library index. Downloaded files remain on this device.",
                    style = HearthText.Body,
                    color = palette.textSecondary,
                )
                OutlinedButton(
                    onClick = { showDeleteConfirmation = true },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = palette.statusError),
                ) {
                    Icon(Icons.Outlined.Delete, null)
                    Spacer(Modifier.size(Hearth.Spacing.S))
                    Text("Remove source")
                }
            }
        }
    }

    if (showDeleteConfirmation) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmation = false },
            title = { Text("Remove ${connection.name.ifBlank { connection.source.name }}?") },
            text = { Text("This removes the connection, sign-in credentials, and cached library entries. Downloaded books will not be deleted.") },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirmation = false
                    onDelete()
                }) { Text("Remove", color = palette.statusError) }
            },
            dismissButton = { TextButton(onClick = { showDeleteConfirmation = false }) { Text("Cancel") } },
            containerColor = palette.bgElevated,
            titleContentColor = palette.text,
            textContentColor = palette.textSecondary,
        )
    }
}

internal fun sourceStatusMessage(attention: SourceAttention?, serverBookCount: Int?): String = when {
    attention != null -> attention.message
    serverBookCount != null ->
        "The server answered when this page opened and reports ${java.text.NumberFormat.getIntegerInstance().format(serverBookCount)} books. No import problems are recorded."
    else -> "Status unknown. No import problems are recorded, but this source hasn't been checked since this page opened. Refresh the library to check it."
}

@Composable
private fun SourceAddressCard(connection: ProviderConnection, onSave: (ProviderConnection) -> Unit) {
    val addresses = connection.serverAddresses
    var home by remember(connection.id, addresses) { mutableStateOf(addresses?.home.orEmpty()) }
    var remote by remember(connection.id, addresses) { mutableStateOf(addresses?.remote ?: connection.serverUrl) }
    val edited = remember(home, remote) { ServerAddresses.create(home, remote) }
    val usingHome = ServerAddresses.normalized(connection.serverUrl) == addresses?.home && addresses != null
    SourceCard {
        Overline("Server addresses")
        Text(
            if (usingHome) "Using home address" else "Using remote address",
            style = HearthText.Label, color = Hearth.palette.text,
            modifier = Modifier.testTag("source-active-address"),
        )
        Text("Use two addresses for the same server and account. Your library and reading position stay with this source.",
            style = HearthText.Caption, color = Hearth.palette.textSecondary)
        SourceField("Home address", home, { home = it }, KeyboardType.Uri)
        SourceField("Remote address", remote, { remote = it }, KeyboardType.Uri)
        if (home.isNotBlank() && edited == null) {
            Text("Enter two different HTTP or HTTPS addresses.", style = HearthText.Caption, color = Hearth.palette.statusError)
        }
        if (edited != null && edited != addresses) {
            EmberButton("Save addresses", onClick = {
                val active = ServerAddresses.normalized(connection.serverUrl)
                val selected = if (active == edited.home || usingHome) edited.home else edited.remote
                onSave(connection.copy(serverAddresses = edited, serverUrl = selected, urlScheme = selected.urlScheme()))
            })
        }
        if (addresses != null && edited == addresses) {
            val alternate = if (usingHome) addresses.remote else addresses.home
            OutlinedButton(
                onClick = { onSave(connection.copy(serverUrl = alternate, urlScheme = alternate.urlScheme())) },
                modifier = Modifier.fillMaxWidth().testTag("source-switch-address"),
            ) { Text(if (usingHome) "Use remote address" else "Use home address") }
        }
        if (addresses != null) {
            TextButton(onClick = { onSave(connection.copy(serverAddresses = null)) }) { Text("Use a single address") }
        }
    }
}

private fun String.urlScheme(): UrlScheme = if (startsWith("http://")) UrlScheme.HTTP else UrlScheme.HTTPS

@Composable
private fun SourceCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Hearth.palette.bgElevated, RoundedCornerShape(Hearth.Radius.Card))
            .padding(Hearth.Spacing.L),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
        content = content,
    )
}

@Composable
private fun SourceField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
    )
}
