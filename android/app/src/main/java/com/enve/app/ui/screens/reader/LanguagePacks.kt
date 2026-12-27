package com.enve.app.ui.screens.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.enve.app.packs.PackUnavailable
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun LanguagePacks(session: BilingualSession, close: () -> Unit) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val scope = rememberCoroutineScope()
    var installed by remember { mutableStateOf<Set<String>?>(null) }
    var query by remember { mutableStateOf("") }
    var wifiOnly by remember { mutableStateOf(true) }
    var downloading by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<String?>(null) }
    var confirmRemove by remember { mutableStateOf<PackLanguage?>(null) }
    var status by remember { mutableStateOf<String?>(null) }

    var retry by remember { mutableStateOf(false) }
    LaunchedEffect(retry) {
        status = null
        try {
            installed = session.installed()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            status = "Couldn't load language packs."
        }
    }

    fun download(code: String) {
        if (downloading != null || removing != null) return
        downloading = code
        status = null
        scope.launch {
            try {
                session.download(code, wifiOnly)
                installed = session.installed()
            } catch (e: CancellationException) {
                throw e
            } catch (e: PackUnavailable) {
                status = e.message
            } catch (e: Exception) {
                status = "Download didn't finish. It may still be running in the background."
            } finally {
                downloading = null
            }
        }
    }

    fun remove(code: String) {
        if (downloading != null || removing != null) return
        removing = code
        status = null
        scope.launch {
            try {
                session.remove(code)
                installed = session.installed()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "Couldn't remove the pack."
            } finally {
                removing = null
            }
        }
    }

    BilingualDialogShell(title = "Language packs", close = close) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.L, vertical = Hearth.Spacing.S),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
        ) {
            PackSearchField(query) { query = it }
            WifiOnlyRow(wifiOnly) { wifiOnly = it }
            PackDownloadNote()
            status?.let { Text(it, style = HearthText.Caption, color = palette.textSecondary) }
        }
        val packs = installed
        if (packs == null) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (status != null) {
                    PackButton("Try again", onClick = { retry = !retry })
                } else {
                    Text("Checking installed packs…", style = HearthText.Body, color = palette.textSecondary)
                }
            }
        } else {
            val trimmed = query.trim()
            val filtered = session.languages.filter {
                trimmed.isEmpty() ||
                    it.name.contains(trimmed, ignoreCase = true) ||
                    it.code.contains(trimmed, ignoreCase = true)
            }.sortedByDescending { it.code in packs }
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth().imePadding(),
                contentPadding = PaddingValues(vertical = Hearth.Spacing.S),
            ) {
                items(filtered, key = { it.code }) { language ->
                    PackRow(
                        language = language,
                        builtIn = language.code == "en",
                        downloaded = language.code in packs,
                        busyLabel = when (language.code) {
                            downloading -> "Downloading…"
                            removing -> "Removing…"
                            else -> null
                        },
                        actionsEnabled = downloading == null && removing == null,
                        onDownload = { download(language.code) },
                        onRemove = { confirmRemove = language },
                    )
                }
                if (filtered.isEmpty()) {
                    item {
                        Text(
                            "No languages match \"$trimmed\".",
                            style = HearthText.Body,
                            color = palette.textSecondary,
                            modifier = Modifier.padding(horizontal = Hearth.Spacing.L, vertical = Hearth.Spacing.L),
                        )
                    }
                }
            }
        }
    }

    confirmRemove?.let { language ->
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Card),
            containerColor = palette.bgElevated,
            titleContentColor = palette.text,
            textContentColor = palette.textSecondary,
            title = { Text("Remove ${language.name}?", style = HearthText.Label) },
            text = {
                Text(
                    "Reading side by side in ${language.name} will need this pack downloaded again, about 30 MB.",
                    style = HearthText.Body,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = null
                    remove(language.code)
                }) {
                    Text("Remove", color = if (eink.monochrome) palette.text else palette.ember)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = null }) {
                    Text("Cancel", color = palette.textSecondary)
                }
            },
        )
    }
}

@Composable
private fun PackRow(
    language: PackLanguage,
    builtIn: Boolean,
    downloaded: Boolean,
    busyLabel: String?,
    actionsEnabled: Boolean,
    onDownload: () -> Unit,
    onRemove: () -> Unit,
) {
    val palette = Hearth.palette
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp)
            .padding(horizontal = Hearth.Spacing.L, vertical = Hearth.Spacing.S),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = Hearth.Spacing.M)) {
            Text(language.name, style = HearthText.Body, color = palette.text)
            Text(
                when {
                    builtIn -> "Built in"
                    downloaded -> "Downloaded"
                    else -> "About 30 MB"
                },
                style = HearthText.Caption,
                color = palette.textTertiary,
            )
        }
        when {
            builtIn -> Unit
            busyLabel != null -> Text(busyLabel, style = HearthText.Caption, color = palette.textSecondary)
            downloaded -> PackButton("Remove", enabled = actionsEnabled, onClick = onRemove)
            else -> PackButton("Download", enabled = actionsEnabled, onClick = onDownload)
        }
    }
}

@Composable
private fun PackSearchField(value: String, onChange: (String) -> Unit) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp)
            .clip(shape).border(1.dp, palette.hairline, shape)
            .padding(horizontal = Hearth.Spacing.M),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Search, contentDescription = null, tint = palette.textTertiary, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(Hearth.Spacing.S))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text("Search languages", style = HearthText.Body, color = palette.textTertiary)
            }
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = true,
                textStyle = HearthText.Body.copy(color = palette.text),
                cursorBrush = SolidColor(if (eink.monochrome) palette.text else palette.ember),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Search languages" },
            )
        }
        if (value.isNotEmpty()) {
            DialogGlyph(Icons.Outlined.Close, "Clear search", { onChange("") }, tint = palette.textSecondary)
        }
    }
}

@Composable
internal fun BilingualDialogShell(
    title: String,
    close: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(Modifier.fillMaxSize().background(palette.bg)) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(
                    Modifier.fillMaxWidth()
                        .padding(horizontal = Hearth.Spacing.S, vertical = Hearth.Spacing.XS),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DialogGlyph(Icons.Outlined.Close, "Close", close)
                    Text(
                        title.uppercase(),
                        style = HearthText.Overline,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(horizontal = Hearth.Spacing.S),
                    )
                    trailing?.invoke()
                }
                if (eink.active) Box(Modifier.fillMaxWidth().height(1.dp).background(palette.hairline))
                content()
            }
        }
    }
}

@Composable
internal fun DialogGlyph(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    tint: Color? = null,
) {
    val resolved = tint ?: Hearth.palette.text
    Box(
        Modifier.size(48.dp).clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = resolved.copy(alpha = if (enabled) resolved.alpha else resolved.alpha * 0.38f),
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
internal fun PackButton(
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    emphasized: Boolean = false,
    icon: ImageVector? = null,
    onClick: () -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    val accent = if (eink.monochrome) palette.text else palette.ember
    val content = (if (emphasized) accent else palette.text).copy(alpha = if (enabled) 1f else 0.38f)
    Row(
        modifier.clip(shape)
            .border(1.dp, if (emphasized) content else palette.hairline, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = Hearth.Spacing.M),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(Hearth.Spacing.XS))
        }
        Text(label, style = HearthText.Label, color = content, maxLines = 1)
    }
}

@Composable
internal fun WifiOnlyRow(checked: Boolean, onChange: (Boolean) -> Unit) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Download on Wi-Fi only",
            style = HearthText.Body,
            color = palette.text,
            modifier = Modifier.weight(1f),
        )
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            colors = CheckboxDefaults.colors(
                checkedColor = if (eink.monochrome) palette.text else palette.ember,
                uncheckedColor = palette.textTertiary,
                checkmarkColor = palette.bg,
            ),
        )
    }
}

@Composable
internal fun PackDownloadNote() {
    Text(
        "Downloaded languages work offline. Downloads can continue after you close this screen.",
        style = HearthText.Caption,
        color = Hearth.palette.textTertiary,
    )
}
