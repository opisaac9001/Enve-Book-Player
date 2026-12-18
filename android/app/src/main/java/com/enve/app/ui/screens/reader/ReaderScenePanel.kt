package com.enve.app.ui.screens.reader

import android.content.res.AssetManager
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.app.data.reader.ReaderFont
import com.enve.app.data.reader.ReaderStudioProfile
import com.enve.app.viewmodel.ReaderUiState
import com.enve.app.viewmodel.ReaderViewModel
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton
import kotlin.math.roundToInt

@Stable
internal class ReaderScenePreviewState(private val vm: ReaderViewModel) {
    var active by mutableStateOf<ReaderScenePreview?>(null)
        private set

    fun start(next: ReaderScenePreview) {
        active = next
        vm.updatePreferences(next.candidate)
    }

    fun keep() {
        val preview = active ?: return
        active = null
        preview.profile?.let { profile ->
            vm.updatePreferences(preview.original)
            vm.applyStudioProfile(profile)
        }
    }

    fun revert() {
        val preview = active ?: return
        active = null
        vm.updatePreferences(preview.original)
    }

    fun settle() {
        active = null
    }
}

@Composable
internal fun rememberReaderScenePreviewState(vm: ReaderViewModel): ReaderScenePreviewState {
    val state = remember(vm) { ReaderScenePreviewState(vm) }
    DisposableEffect(state) { onDispose { state.revert() } }
    return state
}

@Composable
internal fun ReaderScenePreviewBar(preview: ReaderScenePreviewState) {
    val active = preview.active ?: return
    val audio = LocalReaderSceneAudio.current
    val palette = Hearth.palette
    val shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Card)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Hearth.Spacing.XL, vertical = Hearth.Spacing.S)
            .clip(shape)
            .background(palette.bg)
            .border(1.dp, palette.ember, shape)
            .padding(Hearth.Spacing.M)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        Text("Previewing ${active.label}", style = HearthText.Label, color = palette.text)
        Text(
            active.changes.takeIf { it.isNotEmpty() }?.let { "Changes ${it.joinToString()}" } ?: "Matches your current settings",
            style = HearthText.Caption,
            color = palette.textSecondary,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
            QuietButton("Revert", onClick = preview::revert)
            EmberButton("Keep", onClick = {
                preview.keep()
                active.sceneKey?.let { audio?.applyScene(it) }
            })
        }
    }
}

@Composable
internal fun ReaderScenesSection(vm: ReaderViewModel, state: ReaderUiState, preview: ReaderScenePreviewState) {
    val palette = Hearth.palette
    val profiles by vm.studioProfiles.collectAsStateWithLifecycle()
    val audio = LocalReaderSceneAudio.current
    var sceneName by rememberSaveable { mutableStateOf("") }
    val active = preview.active
    Box(Modifier.padding(top = Hearth.Spacing.M)) { Overline("Reading scenes") }
    Text(
        "Try a scene on this page, then keep or revert it. Scenes save page, font, layout, narration voice and ambient sound together.",
        style = HearthText.Caption,
        color = palette.textSecondary,
    )
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        ReaderStarterScene.entries.forEach { scene ->
            HearthChip(scene.title, selected = active?.label == scene.title && active.profile == null, onClick = {
                preview.start(ReaderScenePreview.starter(scene, state.prefs, active))
                if (sceneName.isBlank()) sceneName = scene.title
            })
        }
    }
    active?.let { current ->
        ReaderStarterScene.entries.firstOrNull { it.title == current.label && current.profile == null }?.let {
            Text(it.summary, style = HearthText.Caption, color = palette.textSecondary)
        }
    }
    profiles.forEach { profile ->
        SavedSceneRow(
            profile,
            previewing = active?.profile?.id == profile.id,
            onPreview = { preview.start(ReaderScenePreview.saved(profile, state.prefs, active)) },
            onDelete = {
                if (active?.profile?.id == profile.id) preview.revert()
                vm.deleteStudioProfile(profile)
                audio?.forgetScene(ReaderSceneKeys.profile(profile.id))
            },
        )
    }
    val save = {
        val name = sceneName.trim()
        if (name.isNotEmpty()) {
            val sceneKey = active?.sceneKey
            val sound = audio?.let { if (sceneKey != null) it.settings.binding(sceneKey) else it.currentBinding() }
            preview.keep()
            sceneKey?.let { audio?.applyScene(it) }
            vm.saveStudioProfile(name)
            sound?.let { audio.bindSavedScene(name, it, vm.studioProfiles) }
            sceneName = ""
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        val shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
        Box(
            Modifier.weight(1f).heightIn(min = 48.dp).clip(shape).background(palette.bg).border(1.dp, palette.hairline, shape)
                .padding(horizontal = Hearth.Spacing.M),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (sceneName.isEmpty()) Text("Scene name", style = HearthText.Body, color = palette.textTertiary)
            BasicTextField(
                value = sceneName,
                onValueChange = { sceneName = it.take(40) },
                singleLine = true,
                textStyle = HearthText.Body.copy(color = palette.text),
                cursorBrush = SolidColor(palette.ember),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Scene name" },
            )
        }
        EmberButton("Save scene", onClick = save)
    }
    audio?.let { ReaderSceneSoundSection(it, active, profiles) }
}

@Composable
private fun SavedSceneRow(profile: ReaderStudioProfile, previewing: Boolean, onPreview: () -> Unit, onDelete: () -> Unit) {
    val palette = Hearth.palette
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(profile.name, style = HearthText.Body, color = if (previewing) palette.ember else palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${profile.preferences.font.displayName} · ${(profile.preferences.fontSize * 100).roundToInt()}%",
                style = HearthText.Caption,
                color = palette.textSecondary,
            )
        }
        QuietButton(if (previewing) "Previewing" else "Preview", onClick = onPreview)
        IconButton(onClick = onDelete) {
            Icon(Icons.Outlined.Delete, contentDescription = "Delete ${profile.name}", tint = palette.textTertiary)
        }
    }
}

@Composable
internal fun ReaderTypographySampler(state: ReaderUiState, preview: ReaderScenePreviewState) {
    val palette = Hearth.palette
    val prefs = state.prefs
    val sample = remember(state.selectionText) { readerSamplerText(state.selectionText) }
    val assets = LocalContext.current.assets
    val shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else 12.dp)
    val sizePercent = (prefs.fontSize * 100).roundToInt()
    Overline("Font sampler")
    Text(
        if (state.selectionText.isBlank()) "Select a passage to sample it here. Showing at $sizePercent%."
        else "Your selection at $sizePercent%. Tap a font to preview it on the page.",
        style = HearthText.Caption,
        color = palette.textSecondary,
    )
    ReaderFont.entries.forEach { font ->
        val family = readerFontFamily(font)
        val missing = remember(font, sample) { glyphTypeface(assets, font)?.let { missingIn(it, sample) }.orEmpty() }
        val selected = prefs.font == font && prefs.customFontName == null
        Column(
            Modifier.fillMaxWidth().clip(shape)
                .background(if (selected) palette.ember.copy(alpha = 0.12f) else palette.bg)
                .border(if (selected) 2.dp else 1.dp, if (selected) palette.ember else palette.hairline, shape)
                .selectable(selected = selected, role = Role.RadioButton) {
                    val base = preview.active?.original ?: state.prefs
                    preview.start(ReaderScenePreview(font.displayName, base, base.copy(font = font, customFontName = null)))
                }
                .padding(Hearth.Spacing.M),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
        ) {
            Text(font.displayName, style = HearthText.Label, color = if (selected) palette.ember else palette.text)
            Text(
                sample,
                style = HearthText.Body.copy(fontFamily = family, fontSize = (17f * prefs.fontSize).sp, lineHeight = prefs.lineHeight.em),
                color = palette.text,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
            when {
                family == null -> Text("Preview unavailable here. The page uses its own copy of this font.", style = HearthText.Caption, color = palette.textTertiary)
                missing.isNotEmpty() -> Text(
                    "Missing ${missing.joinToString(" ")}. These characters fall back to another font.",
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
            }
        }
    }
}

private fun missingIn(typeface: Typeface, text: String): List<String> {
    val paint = Paint().apply { this.typeface = typeface }
    return missingGlyphs(text, paint::hasGlyph)
}

private fun glyphTypeface(assets: AssetManager, font: ReaderFont): Typeface? = when (font) {
    ReaderFont.SERIF -> Typeface.SERIF
    ReaderFont.SANS -> Typeface.SANS_SERIF
    ReaderFont.MONO, ReaderFont.IA_WRITER -> Typeface.MONOSPACE
    ReaderFont.LITERATA -> isolatedAssetTypeface(assets, "Literata.ttf")
    ReaderFont.ATKINSON -> isolatedAssetTypeface(assets, "AtkinsonHyperlegible.ttf")
    ReaderFont.LEXEND -> isolatedAssetTypeface(assets, "Lexend.ttf")
    ReaderFont.DYSLEXIC -> null
}

private fun isolatedAssetTypeface(assets: AssetManager, name: String): Typeface? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
    return runCatching {
        val font = android.graphics.fonts.Font.Builder(assets, "reader-fonts/$name").build()
        Typeface.CustomFallbackBuilder(android.graphics.fonts.FontFamily.Builder(font).build()).build()
    }.getOrNull()
}
