package com.enve.app.ui.screens.reader

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.app.R
import com.enve.app.packs.PackUnavailable
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.hearthDisplay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun BilingualReader(
    initial: BilingualPage,
    sourceLanguage: String?,
    session: BilingualSession,
    turn: (suspend (Boolean) -> BilingualPage?)?,
    close: () -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val scope = rememberCoroutineScope()
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    val listState = rememberLazyListState()

    var page by remember { mutableStateOf(initial) }
    var source by remember { mutableStateOf(session.sourceCode(sourceLanguage, initial.sentences.joinToString(" "))) }
    var target by remember { mutableStateOf<String?>(null) }
    var installed by remember { mutableStateOf<Set<String>?>(null) }
    var translations by remember { mutableStateOf(mapOf<Int, String>()) }
    var translating by remember { mutableStateOf(false) }
    var autoTranslate by remember { mutableStateOf(false) }
    var turning by remember { mutableStateOf(false) }
    var hiddenTranslations by remember { mutableStateOf(false) }
    var revealed by remember { mutableStateOf(setOf<Int>()) }
    var downloading by remember { mutableStateOf<String?>(null) }
    var wifiOnly by remember { mutableStateOf(true) }
    var status by remember { mutableStateOf<String?>(null) }
    var generation by remember { mutableIntStateOf(0) }
    var translationJob by remember { mutableStateOf<Job?>(null) }

    fun stopTranslation() {
        translationJob?.cancel()
        translationJob = null
        generation += 1
        translations = emptyMap()
        translating = false
        status = null
    }

    fun startTranslation() {
        val from = source
        val to = target
        stopTranslation()
        val packs = installed
        if (to == null || packs == null || from == to) return
        if (from !in packs || to !in packs) return
        if (page.sentences.isEmpty()) return
        translating = true
        val gen = generation
        translationJob = scope.launch {
            try {
                session.translate(from, to, page.sentences) { index, text ->
                    if (gen == generation) translations = translations + (index to text)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: PackUnavailable) {
                if (gen == generation) status = e.message
            } catch (e: Exception) {
                if (gen == generation) status = "Translation failed. Try again."
            } finally {
                if (gen == generation) translating = false
            }
        }
    }

    fun changePair(newSource: String, newTarget: String?) {
        val rememberNew = newTarget != null && newTarget != target
        stopTranslation()
        revealed = emptySet()
        source = newSource
        target = newTarget
        if (rememberNew) {
            scope.launch {
                try {
                    session.rememberTarget(newTarget)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: java.io.IOException) {
                    status = "Couldn’t save the preferred language."
                }
            }
        }
        if (autoTranslate) startTranslation()
    }

    fun turnPage(forward: Boolean) {
        val turner = turn ?: return
        if (turning) return
        turning = true
        scope.launch {
            try {
                val next = turner(forward)
                if (next != null) {
                    stopTranslation()
                    revealed = emptySet()
                    page = next
                    if (autoTranslate) startTranslation()
                } else {
                    status = "No further page available."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "Couldn't turn the page."
            } finally {
                turning = false
            }
        }
    }

    fun downloadPack(code: String) {
        if (downloading != null) return
        downloading = code
        status = null
        scope.launch {
            try {
                session.download(code, wifiOnly)
                installed = session.installed()
                if (autoTranslate) startTranslation()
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

    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(retry) {
        status = null
        try {
            val preferred = session.preferredTarget()
            if (target == null) target = resolveTarget(session.languages, source, preferred, Locale.current.language)
            installed = session.installed()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            status = "Couldn't load language packs."
        }
    }

    LaunchedEffect(page.id) { listState.scrollToItem(0) }

    BilingualDialogShell(
        title = "Bilingual reading",
        close = close,
        trailing = {
            DialogGlyph(
                icon = if (hiddenTranslations) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                label = if (hiddenTranslations) "Show translations" else "Hide translations",
                onClick = {
                    hiddenTranslations = !hiddenTranslations
                    revealed = emptySet()
                },
                tint = palette.textSecondary,
            )
        },
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.L, vertical = Hearth.Spacing.XS),
            horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LanguageChip(
                languages = session.languages,
                selectedCode = source,
                excludeCode = target,
                label = "Original language",
                modifier = Modifier.weight(1f),
                onSelect = { changePair(it, target) },
            )
            DialogGlyph(
                icon = Icons.Outlined.SwapHoriz,
                label = "Swap languages",
                onClick = { target?.let { changePair(it, source) } },
                enabled = target != null,
                tint = palette.textSecondary,
            )
            LanguageChip(
                languages = session.languages,
                selectedCode = target,
                excludeCode = source,
                label = "Translation language",
                modifier = Modifier.weight(1f),
                onSelect = { changePair(source, it) },
            )
        }

        val packs = installed
        val currentTarget = target
        val missing = if (packs == null) {
            emptyList()
        } else {
            listOfNotNull(source, currentTarget).distinct().filter { it !in packs }
        }
        val ready = packs != null && currentTarget != null && currentTarget != source && missing.isEmpty()

        Column(
            Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.L),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
        ) {
            when {
                packs == null && status != null -> PackButton("Try again", onClick = { retry++ })
                packs == null -> Text("Checking language packs…", style = HearthText.Caption, color = palette.textTertiary)
                missing.isNotEmpty() -> DownloadPanel(
                    languages = session.languages,
                    missing = missing,
                    downloading = downloading,
                    wifiOnly = wifiOnly,
                    onWifiOnly = { wifiOnly = it },
                    onDownload = { downloadPack(it) },
                )
                ready && !translating && translations.size < page.sentences.size && page.sentences.isNotEmpty() -> PackButton(
                    label = "Translate with Google",
                    modifier = Modifier.fillMaxWidth(),
                    emphasized = true,
                    icon = Icons.Outlined.Translate,
                    onClick = {
                        autoTranslate = true
                        startTranslation()
                    },
                )
            }
            if (translating) {
                if (eink.suppressAnimations) {
                    Text("Translating…", style = HearthText.Caption, color = palette.textSecondary)
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                    ) {
                        CircularProgressIndicator(color = palette.ember, strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                        Text("Translating…", style = HearthText.Caption, color = palette.textSecondary)
                    }
                }
            }
            status?.let { Text(it, style = HearthText.Caption, color = palette.textSecondary) }
        }

        if (page.sentences.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("Nothing to read on this page.", style = HearthText.Body, color = palette.textSecondary)
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = Hearth.Spacing.L, vertical = Hearth.Spacing.M),
                verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XL),
            ) {
                itemsIndexed(page.sentences, key = { index, _ -> "${page.id}#$index" }) { index, sentence ->
                    val translation = translations[index]
                    val concealed = hiddenTranslations && translation != null && index !in revealed
                    SentencePair(
                        original = sentence,
                        translation = translation,
                        sourceCode = source,
                        targetCode = currentTarget,
                        wide = wide,
                        pending = translating && translation == null,
                        concealed = concealed,
                        onReveal = if (hiddenTranslations && translation != null) ({
                            revealed = if (concealed) revealed + index else revealed - index
                        }) else null,
                    )
                }
            }
        }

        val showCredit = translating || translations.isNotEmpty()
        if (turn != null || showCredit) {
            if (eink.active) Box(Modifier.fillMaxWidth().height(1.dp).background(palette.hairline))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.M, vertical = Hearth.Spacing.XS),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (turn != null) FooterAction("Previous", enabled = !turning) { turnPage(false) }
                if (showCredit) TranslateAttribution(Modifier.weight(1f))
                if (turn != null) FooterAction("Next", enabled = !turning) { turnPage(true) }
            }
        }
    }
}

@Composable
private fun SentencePair(
    original: String,
    translation: String?,
    sourceCode: String,
    targetCode: String?,
    wide: Boolean,
    pending: Boolean,
    concealed: Boolean,
    onReveal: (() -> Unit)?,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    val container = Modifier.fillMaxWidth()
        .then(
            if (onReveal != null) {
                Modifier.clip(shape).clickable(role = Role.Button, onClickLabel = if (concealed) "Show translation" else "Hide translation", onClick = onReveal)
            } else {
                Modifier
            },
        )
        .semantics(mergeDescendants = true) {}
    val translationBlock: @Composable () -> Unit = {
        when {
            concealed -> Text("Tap to show translation", style = HearthText.Caption, color = palette.textTertiary)
            translation != null -> Text(
                localizedText(translation, targetCode ?: sourceCode),
                style = HearthText.Body.copy(fontSize = 15.sp, lineHeight = 21.sp),
                color = palette.textSecondary,
            )
            pending -> Text("…", style = HearthText.Caption, color = palette.textTertiary)
        }
    }
    if (wide) {
        Row(container, horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.XL)) {
            Text(
                localizedText(original, sourceCode),
                style = hearthDisplay(18.sp, FontWeight.Normal).copy(lineHeight = 24.sp),
                color = palette.text,
                modifier = Modifier.weight(1f),
            )
            Box(Modifier.weight(1f)) { translationBlock() }
        }
    } else {
        Column(container, verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
            Text(
                localizedText(original, sourceCode),
                style = hearthDisplay(18.sp, FontWeight.Normal).copy(lineHeight = 24.sp),
                color = palette.text,
            )
            translationBlock()
        }
    }
}

@Composable
private fun LanguageChip(
    languages: List<PackLanguage>,
    selectedCode: String?,
    excludeCode: String?,
    label: String,
    modifier: Modifier = Modifier,
    onSelect: (String) -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    var expanded by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    val name = languages.firstOrNull { it.code == selectedCode }?.name
        ?: selectedCode?.uppercase()
        ?: "Choose"
    Box(modifier) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .clip(shape).border(1.dp, palette.hairline, shape)
                .clickable(role = Role.DropdownList, onClickLabel = label) { expanded = true }
                .padding(start = Hearth.Spacing.M, end = Hearth.Spacing.XS),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                name,
                style = HearthText.Label,
                color = palette.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = null, tint = palette.textSecondary, modifier = Modifier.size(18.dp))
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Card),
            containerColor = palette.bgElevated,
            border = BorderStroke(1.dp, palette.hairline),
        ) {
            languages.forEach { language ->
                if (language.code == excludeCode) return@forEach
                val selected = language.code == selectedCode
                DropdownMenuItem(
                    text = { Text(language.name, style = HearthText.Body) },
                    onClick = {
                        expanded = false
                        if (!selected) onSelect(language.code)
                    },
                    colors = MenuDefaults.itemColors(
                        textColor = if (selected) {
                            if (eink.monochrome) palette.text else palette.ember
                        } else {
                            palette.text
                        },
                    ),
                )
            }
        }
    }
}

@Composable
private fun DownloadPanel(
    languages: List<PackLanguage>,
    missing: List<String>,
    downloading: String?,
    wifiOnly: Boolean,
    onWifiOnly: (Boolean) -> Unit,
    onDownload: (String) -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Card)
    Column(
        Modifier.fillMaxWidth().clip(shape)
            .background(palette.bgElevated)
            .border(1.dp, palette.hairline, shape)
            .padding(Hearth.Spacing.L),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        Text("Download to translate", style = HearthText.Label, color = palette.text)
        missing.forEach { code ->
            val name = languages.firstOrNull { it.code == code }?.name ?: code.uppercase()
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = Hearth.Spacing.M)) {
                    Text(name, style = HearthText.Body, color = palette.text)
                    Text("About 30 MB", style = HearthText.Caption, color = palette.textTertiary)
                }
                if (downloading == code) {
                    Text("Downloading…", style = HearthText.Caption, color = palette.textSecondary)
                } else {
                    PackButton("Download", enabled = downloading == null, onClick = { onDownload(code) })
                }
            }
        }
        WifiOnlyRow(wifiOnly, onWifiOnly)
        PackDownloadNote()
    }
}

@Composable
private fun FooterAction(label: String, enabled: Boolean, onClick: () -> Unit) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    Box(
        Modifier.clip(shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = Hearth.Spacing.L),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = HearthText.Label, color = palette.text.copy(alpha = if (enabled) 1f else 0.38f))
    }
}

@Composable
private fun TranslateAttribution(modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    Box(
        modifier.heightIn(min = 40.dp), contentAlignment = Alignment.Center,
    ) {
        Image(
            painterResource(R.drawable.google_translate_attribution),
            contentDescription = "Translated by Google",
            contentScale = ContentScale.Fit,
            modifier = Modifier.clip(shape).background(Color.White).padding(4.dp).height(16.dp),
        )
    }
}

private fun resolveTarget(
    languages: List<PackLanguage>,
    source: String,
    preferred: String?,
    device: String,
): String? {
    val candidates = listOfNotNull(preferred, device, "en", "es") + languages.map { it.code }
    return candidates.firstOrNull { code -> code != source && languages.any { it.code == code } }
}

private fun localizedText(text: String, code: String) = buildAnnotatedString {
    withStyle(SpanStyle(localeList = LocaleList(Locale(code)))) { append(text) }
}
