package com.enve.app.ui.screens.reader

import android.content.res.AssetManager
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.app.data.reader.ReaderBackgroundSizing
import com.enve.app.data.reader.ReaderChromeSettings
import com.enve.app.data.reader.ReaderControlContrast
import com.enve.app.data.reader.ReaderDarkImageFilter
import com.enve.app.data.reader.ReaderDialogueEmphasis
import com.enve.app.data.reader.ReaderDockAction
import com.enve.app.data.reader.ReaderDockAlignment
import com.enve.app.data.reader.ReaderFocusTint
import com.enve.app.data.reader.ReaderFontOverrides
import com.enve.app.data.reader.ReaderLesson
import com.enve.app.data.reader.appearanceChanges
import com.enve.app.data.reader.ReaderPageInfoSettings
import com.enve.app.data.reader.ReaderPageInfoStyle
import com.enve.app.data.reader.ReaderPreferences
import com.enve.app.data.reader.ReaderRulerSettings
import com.enve.app.data.reader.ReaderRulerStyle
import com.enve.app.data.reader.ReaderStudioBackground
import com.enve.app.data.reader.ReaderStudioCss
import com.enve.app.data.reader.ReaderInk
import com.enve.app.data.reader.ReaderPaper
import com.enve.app.data.reader.paperInk
import com.enve.app.data.reader.ReaderStudioSettings
import com.enve.app.data.reader.ReaderStudioTheme
import com.enve.app.data.reader.studioFontWeight
import com.enve.app.data.reader.withStudioFontWeight
import com.enve.app.viewmodel.ReaderUiState
import com.enve.app.viewmodel.ReaderViewModel
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.HearthToggleRow
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton
import java.util.Locale
import kotlin.math.roundToInt

private val STUDIO_SWATCHES = listOf(
    0x000000, 0x1D1D1D, 0x3A3A3A, 0x7A7A7A, 0xD8D8D8, 0xFFFFFF, 0xF4ECD8, 0xE8D9B5,
    0x8C5A22, 0xF5921A, 0xC0392B, 0x2F6B4F, 0x2E5AAC, 0x7CB8FF, 0x6A3FA0,
)
private const val STUDIO_DEFAULT_COLOR = 0xF5921A
private const val MIN_STUDIO_MAX_WIDTH = 20f

private fun opaque(rgb: Int) = Color(0xFF000000.toInt() or rgb)

private fun stepped(value: Float, delta: Float, range: ClosedFloatingPointRange<Float>): Float =
    (((value + delta) * 100).roundToInt() / 100f).coerceIn(range)

@Composable
internal fun ReaderStudioControls(vm: ReaderViewModel, state: ReaderUiState, onBack: () -> Unit) {
    val palette = Hearth.palette
    val prefs = state.prefs
    val haptics = rememberReaderHaptics()
    val update: ((ReaderStudioSettings) -> ReaderStudioSettings) -> Unit = { transform ->
        haptics.tick()
        vm.updateStudio(transform)
    }
    val updatePrefs: (ReaderPreferences) -> Unit = { next ->
        if (next != prefs) haptics.tick()
        vm.updatePreferences(next)
    }
    var confirmingReset by remember { mutableStateOf(false) }
    var lesson by rememberSaveable { mutableStateOf<ReaderLesson?>(null) }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.M).padding(bottom = Hearth.Spacing.XS),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Back", tint = palette.text)
            }
            Overline("Reader Studio")
        }
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = Hearth.Spacing.XL)
                .padding(bottom = Hearth.Spacing.XXL),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
        ) {
            ChangesSection(prefs, updatePrefs)
            ThemeSection(vm, prefs)
            ProfileSection(vm)
            ControlsSection(prefs.studio.chrome, update, onLesson = { lesson = it })
            BackgroundSection(vm, prefs, update)
            PageInfoSection(prefs.studio.pageInfo, update)
            TypeSection(prefs, update, updatePrefs)
            FontCandidates(vm, prefs, update)
            DialogueSection(prefs.studio, update)
            RulerSection(prefs.studio.ruler, update)
            ImageSection(prefs.studio, update)
            LayoutSection(prefs.studio, update)
            CssSection(prefs.studio.customCss, update)
            QuietButton("Reset appearance", onClick = { confirmingReset = true }, modifier = Modifier.fillMaxWidth())
        }
    }
    if (confirmingReset) {
        AlertDialog(
            onDismissRequest = { confirmingReset = false },
            confirmButton = {
                EmberButton("Reset", onClick = {
                    confirmingReset = false
                    haptics.tick()
                    vm.resetStudioAppearance()
                })
            },
            dismissButton = { QuietButton("Cancel", onClick = { confirmingReset = false }) },
            title = { Text("Reset reader appearance?", style = HearthText.BookTitle, color = palette.text) },
            text = { Text("Saved profiles, themes and fonts are kept.", style = HearthText.Body, color = palette.text) },
            shape = if (Hearth.eink.sharpCorners) RectangleShape else RoundedCornerShape(Hearth.Radius.Card),
            containerColor = palette.bgElevated,
        )
    }
    lesson?.let { start ->
        val chrome = prefs.studio.chrome
        ReaderLessonSheet(
            start = start,
            completed = chrome.completedLessons,
            offersSkip = false,
            onComplete = { done -> vm.updateStudio { it.copy(chrome = it.chrome.copy(completedLessons = it.chrome.completedLessons + done)) } },
            onSkip = { lesson = null },
            onClose = { lesson = null },
        )
    }
}

@Composable
private fun ChangesSection(prefs: ReaderPreferences, updatePrefs: (ReaderPreferences) -> Unit) {
    val palette = Hearth.palette
    val changes = remember(prefs) { prefs.appearanceChanges() }
    StudioSection("Changed from default")
    if (changes.isEmpty()) {
        StudioCaption("Everything matches the reader defaults.")
        return
    }
    StudioCaption("These settings apply to every book in this profile.")
    changes.forEach { change ->
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics(mergeDescendants = true) { },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
        ) {
            Column(Modifier.weight(1f)) {
                Text(change.label, style = HearthText.Label, color = palette.text)
                Text(change.value, style = HearthText.Caption, color = palette.textSecondary)
            }
            QuietButton("Reset", onClick = { updatePrefs(change.reset(prefs)) })
        }
    }
}

@Composable
private fun ControlsSection(
    chrome: ReaderChromeSettings,
    update: ((ReaderStudioSettings) -> ReaderStudioSettings) -> Unit,
    onLesson: (ReaderLesson) -> Unit,
) {
    val palette = Hearth.palette
    val edit: ((ReaderChromeSettings) -> ReaderChromeSettings) -> Unit = { transform ->
        update { it.copy(chrome = transform(it.chrome)) }
    }
    val favorites = chrome.sanitized().favorites
    StudioSection("Reader controls")
    Text("Dock position", style = HearthText.Body, color = palette.text)
    StudioChoices(ReaderDockAlignment.entries, chrome.dockAlignment, { it.label }) { alignment ->
        edit { it.copy(dockAlignment = alignment) }
    }
    favorites.forEachIndexed { slot, action ->
        Text(if (slot == 0) "Closest action" else "Second action", style = HearthText.Body, color = palette.text)
        StudioChoices(ReaderDockAction.entries, action, { it.label }) { chosen ->
            edit { it.withFavorite(slot, chosen) }
        }
    }
    StudioCaption("Your two favorite actions sit nearest the side you choose. Long-press Contents or Search for more, or use the More menu.")
    Text("Control colors", style = HearthText.Body, color = palette.text)
    StudioChoices(ReaderControlContrast.entries, chrome.contrast, { it.label }) { contrast ->
        edit { it.copy(contrast = contrast) }
    }
    StudioCaption("Choose light or dark controls regardless of the page or app theme. E-ink always uses black on white.")
    StudioSection("Reading lessons")
    StudioCaption("A tiny sample book with a page turn, a detour and a practice note. Nothing touches this book.")
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        ReaderLesson.entries.forEach { lesson ->
            HearthChip(
                if (lesson in chrome.completedLessons) "✓ ${lesson.title}" else lesson.title,
                selected = false,
                onClick = { onLesson(lesson) },
            )
        }
    }
}

@Composable
private fun FontCandidates(
    vm: ReaderViewModel,
    prefs: ReaderPreferences,
    update: ((ReaderStudioSettings) -> ReaderStudioSettings) -> Unit,
) {
    val palette = Hearth.palette
    val assets = LocalContext.current.assets
    val shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    val sample by produceState<String?>(null, vm) {
        value = vm.bilingualPage()?.sentences?.takeIf { it.isNotEmpty() }?.let { readerSamplerText(it.joinToString(" ")) }
    }
    val text = sample ?: readerSamplerText("")
    val language = vm.bilingualSourceLanguage
    val locales = remember(language) { language?.let { LocaleList(it) } }
    val overrides = prefs.studio.fontOverrides
    Text("Candidates on this page", style = HearthText.Body, color = palette.text)
    StudioCaption(
        if (sample == null) "Open a page with text to compare its words. Showing a sample at ${(prefs.fontSize * 100).roundToInt()}%."
        else "The current page at ${(prefs.fontSize * 100).roundToInt()}%. Choose one to use it for that kind of text.",
    )
    STUDIO_CANDIDATES.forEach { candidate ->
        val family = remember(candidate.asset) {
            candidate.asset?.let { name -> runCatching { FontFamily(Font("reader-fonts/$name", assets)) }.getOrNull() }
        }
        val missing = remember(candidate.asset, text) {
            candidate.asset?.let { isolatedTypeface(assets, it) }?.let { typeface ->
                val paint = Paint().apply { this.typeface = typeface }
                missingGlyphs(text, paint::hasGlyph)
            }.orEmpty()
        }
        val selected = candidate.family == overrides.serif || candidate.family == overrides.sans || candidate.family == overrides.mono
        Column(
            Modifier.fillMaxWidth().clip(shape)
                .background(if (selected) palette.ember.copy(alpha = 0.12f) else palette.bg)
                .border(if (selected) 2.dp else 1.dp, if (selected) palette.ember else palette.hairline, shape)
                .selectable(selected = selected, role = Role.RadioButton) {
                    update { it.copy(fontOverrides = candidate.applied(it.fontOverrides, !selected)) }
                }
                .padding(Hearth.Spacing.M),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
        ) {
            Text("${candidate.family} · ${candidate.kind}", style = HearthText.Label, color = if (selected) palette.ember else palette.text)
            Text(
                text,
                style = HearthText.Body.copy(fontFamily = family, fontSize = (17f * prefs.fontSize).sp, localeList = locales),
                color = palette.text,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
            when {
                family == null -> StudioCaption("Preview unavailable here. The page uses its own copy of this font.")
                missing.isNotEmpty() -> StudioCaption("Missing ${missing.joinToString(" ")}. These characters fall back to another font.")
            }
        }
    }
}

private class StudioCandidate(val family: String, val kind: String, val asset: String?) {
    fun applied(overrides: ReaderFontOverrides, on: Boolean): ReaderFontOverrides {
        val value = family.takeIf { on }
        return when (family) {
            in ReaderFontOverrides.SERIF_CHOICES -> overrides.copy(serif = value)
            in ReaderFontOverrides.SANS_CHOICES -> overrides.copy(sans = value)
            else -> overrides.copy(mono = value)
        }
    }
}

private val STUDIO_CANDIDATES = listOf(
    StudioCandidate("Literata", "serif", "Literata.ttf"),
    StudioCandidate("Atkinson Hyperlegible", "sans-serif", "AtkinsonHyperlegible.ttf"),
    StudioCandidate("Lexend", "sans-serif", "Lexend.ttf"),
    StudioCandidate("OpenDyslexic", "sans-serif", null),
    StudioCandidate("iA Writer Duo", "monospaced", null),
)

private fun isolatedTypeface(assets: AssetManager, name: String): Typeface? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
    return runCatching {
        val font = android.graphics.fonts.Font.Builder(assets, "reader-fonts/$name").build()
        Typeface.CustomFallbackBuilder(android.graphics.fonts.FontFamily.Builder(font).build()).build()
    }.getOrNull()
}

@Composable
private fun StudioSection(title: String) {
    Box(Modifier.padding(top = Hearth.Spacing.M)) { Overline(title) }
}

@Composable
private fun StudioCaption(text: String) {
    Text(text, style = HearthText.Caption, color = Hearth.palette.textSecondary)
}

@Composable
private fun <T> StudioChoices(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        options.forEach { option ->
            HearthChip(label(option), selected = option == selected, onClick = { if (option != selected) onSelect(option) })
        }
    }
}

@Composable
private fun ThemeSection(vm: ReaderViewModel, prefs: ReaderPreferences) {
    val studio = prefs.studio
    val themes by vm.studioThemes.collectAsStateWithLifecycle()
    var name by rememberSaveable { mutableStateOf("") }
    StudioSection("Custom themes")
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        HearthChip("Built-in", selected = studio.customTheme == null, onClick = {
            vm.updateStudio { it.copy(customTheme = null) }
        })
        themes.forEach { theme ->
            HearthChip(theme.name, selected = studio.customTheme?.id == theme.id, onClick = {
                vm.updateStudio { it.copy(customTheme = theme) }
            })
        }
    }
    studio.customTheme?.let { theme ->
        StudioColorRow("Text", theme.text) { vm.editStudioTheme(theme.copy(text = it)) }
        StudioColorRow("Background", theme.background) { vm.editStudioTheme(theme.copy(background = it)) }
        StudioColorRow("Accent", theme.accent) { vm.editStudioTheme(theme.copy(accent = it)) }
        QuietButton("Delete theme", onClick = { vm.deleteStudioTheme(theme.id) })
    }
    StudioNameField("Theme name", name, { name = it }, "Create theme") {
        val base = studio.customTheme
        vm.createStudioTheme(
            name = name,
            text = base?.text ?: (prefs.primaryTextColor and 0xFFFFFF),
            background = base?.background ?: (prefs.backgroundColor and 0xFFFFFF),
            accent = base?.accent ?: STUDIO_DEFAULT_COLOR,
        )
        name = ""
    }
}

@Composable
private fun ProfileSection(vm: ReaderViewModel) {
    val palette = Hearth.palette
    val profiles by vm.studioProfiles.collectAsStateWithLifecycle()
    var name by rememberSaveable { mutableStateOf("") }
    StudioSection("Reading profiles")
    if (profiles.isEmpty()) StudioCaption("Save the current look to switch back to it in any book.")
    profiles.forEach { profile ->
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
        ) {
            Text(profile.name, style = HearthText.Label, color = palette.text, modifier = Modifier.weight(1f))
            QuietButton("Apply", onClick = { vm.applyStudioProfile(profile) })
            IconButton(onClick = { vm.deleteStudioProfile(profile) }) {
                Icon(Icons.Outlined.Delete, "Delete ${profile.name}", tint = palette.textSecondary)
            }
        }
    }
    StudioNameField("Profile name", name, { name = it }, "Save profile") {
        vm.saveStudioProfile(name)
        name = ""
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> PaperChoices(choices: List<T>, selected: T, title: (T) -> String, onSelect: (T) -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
    ) {
        choices.forEach { choice ->
            HearthChip(title(choice), selected = choice == selected, onClick = { onSelect(choice) })
        }
    }
}

@Composable
private fun BackgroundSection(
    vm: ReaderViewModel,
    prefs: ReaderPreferences,
    update: ((ReaderStudioSettings) -> ReaderStudioSettings) -> Unit,
) {
    val studio = prefs.studio
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let(vm::importStudioBackground)
    }
    StudioSection("Page background")
    HearthToggleRow("Paper texture", studio.paperTexture) { on -> update { it.copy(paperTexture = on) } }
    if (studio.paperTexture) {
        PaperChoices(ReaderPaper.entries, studio.paper, { it.label }) { value ->
            update { it.copy(paper = value) }
        }
        Text("Ink", style = HearthText.Label, color = Hearth.palette.text)
        PaperChoices(ReaderInk.entries, studio.ink, { it.label }) { value ->
            update { it.copy(ink = value) }
        }
        val page = studio.customTheme?.background ?: prefs.backgroundColor
        Box(Modifier.fillMaxWidth().background(Color(page or 0xFF000000.toInt()))) {
            Text(
                "The wind turned a leaf, and the room was still again.",
                modifier = Modifier.padding(Hearth.Spacing.L),
                style = HearthText.BookTitle,
                color = Color(prefs.paperInk or 0xFF000000.toInt()),
            )
            if (!Hearth.eink.active) Box(Modifier.matchParentSize()) { ReaderPaperTexture(studio.paper) }
        }
    }
    QuietButton(
        if (studio.background == null) "Choose photo" else "Replace photo",
        onClick = { pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
    )
    studio.background?.let { background ->
        StudioChoices(ReaderBackgroundSizing.entries, background.sizing, { it.label }) { sizing ->
            update { it.copy(background = it.background?.copy(sizing = sizing)) }
        }
        Stepper(
            "Photo opacity",
            "${(background.opacity * 100).roundToInt()}%",
            { update { it.withBackgroundOpacity(background.opacity - 0.05f) } },
            { update { it.withBackgroundOpacity(background.opacity + 0.05f) } },
        )
        QuietButton("Remove photo", onClick = vm::removeStudioBackground)
    }
    StudioCaption("Photos and paper texture are hidden on e-ink displays.")
}

private fun ReaderStudioSettings.withBackgroundOpacity(value: Float): ReaderStudioSettings =
    copy(background = background?.copy(opacity = stepped(value, 0f, ReaderStudioBackground.OPACITY_RANGE)))

@Composable
private fun PageInfoSection(
    pageInfo: ReaderPageInfoSettings,
    update: ((ReaderStudioSettings) -> ReaderStudioSettings) -> Unit,
) {
    val palette = Hearth.palette
    StudioSection("Header and footer")
    Text("Header", style = HearthText.Body, color = palette.text)
    StudioChoices(ReaderPageInfoStyle.entries, pageInfo.header, { it.label }) { style ->
        update { it.copy(pageInfo = it.pageInfo.copy(header = style)) }
    }
    Text("Footer", style = HearthText.Body, color = palette.text)
    StudioChoices(ReaderPageInfoStyle.entries, pageInfo.footer, { it.label }) { style ->
        update { it.copy(pageInfo = it.pageInfo.copy(footer = style)) }
    }
    if (pageInfo.visible) {
        Stepper(
            "Size",
            "${pageInfo.size.roundToInt()} pt",
            { update { it.copy(pageInfo = it.pageInfo.copy(size = stepped(pageInfo.size, -1f, ReaderPageInfoSettings.SIZE_RANGE))) } },
            { update { it.copy(pageInfo = it.pageInfo.copy(size = stepped(pageInfo.size, 1f, ReaderPageInfoSettings.SIZE_RANGE))) } },
        )
        StudioOptionalColorRow("Custom color", pageInfo.color) { color ->
            update { it.copy(pageInfo = it.pageInfo.copy(color = color)) }
        }
    }
}

@Composable
private fun TypeSection(
    prefs: ReaderPreferences,
    update: ((ReaderStudioSettings) -> ReaderStudioSettings) -> Unit,
    updatePrefs: (ReaderPreferences) -> Unit,
) {
    val studio = prefs.studio
    val overrides = studio.fontOverrides
    StudioSection("Type details")
    Stepper(
        "Weight",
        "${prefs.studioFontWeight}",
        { updatePrefs(prefs.withStudioFontWeight(prefs.studioFontWeight - 100)) },
        { updatePrefs(prefs.withStudioFontWeight(prefs.studioFontWeight + 100)) },
    )
    FontOverrideChoices("Serif text", ReaderFontOverrides.SERIF_CHOICES, overrides.serif) { family ->
        update { it.copy(fontOverrides = it.fontOverrides.copy(serif = family)) }
    }
    FontOverrideChoices("Sans-serif text", ReaderFontOverrides.SANS_CHOICES, overrides.sans) { family ->
        update { it.copy(fontOverrides = it.fontOverrides.copy(sans = family)) }
    }
    FontOverrideChoices("Monospaced text", ReaderFontOverrides.MONO_CHOICES, overrides.mono) { family ->
        update { it.copy(fontOverrides = it.fontOverrides.copy(mono = family)) }
    }
    Stepper(
        "Minimum text size",
        if (studio.minimumFontSize > 0f) "${studio.minimumFontSize.roundToInt()} px" else "Off",
        { update { it.copy(minimumFontSize = stepped(studio.minimumFontSize, -2f, ReaderStudioSettings.MINIMUM_FONT_SIZE_RANGE)) } },
        { update { it.copy(minimumFontSize = stepped(studio.minimumFontSize, 2f, ReaderStudioSettings.MINIMUM_FONT_SIZE_RANGE)) } },
    )
    Stepper(
        "Highlight opacity",
        "${(studio.highlightOpacity * 100).roundToInt()}%",
        { update { it.copy(highlightOpacity = stepped(studio.highlightOpacity, -0.1f, ReaderStudioSettings.HIGHLIGHT_OPACITY_RANGE)) } },
        { update { it.copy(highlightOpacity = stepped(studio.highlightOpacity, 0.1f, ReaderStudioSettings.HIGHLIGHT_OPACITY_RANGE)) } },
    )
}

@Composable
private fun FontOverrideChoices(title: String, choices: List<String>, selected: String?, onSelect: (String?) -> Unit) {
    Text(title, style = HearthText.Body, color = Hearth.palette.text)
    StudioChoices(listOf<String?>(null) + choices, selected, { it ?: "Book default" }, onSelect)
}

@Composable
private fun DialogueSection(
    studio: ReaderStudioSettings,
    update: ((ReaderStudioSettings) -> ReaderStudioSettings) -> Unit,
) {
    StudioSection("Dialogue")
    HearthToggleRow("Tint dialogue", studio.dialogueTint) { on -> update { it.copy(dialogueTint = on) } }
    if (studio.dialogueTint) {
        StudioTintPicker("Dialogue tint", studio.dialogueTintColor) { tint -> update { it.copy(dialogueTintColor = tint) } }
    }
    StudioOptionalColorRow("Dialogue color", studio.dialogueTextColor) { color ->
        update { it.copy(dialogueTextColor = color) }
    }
    Text("Emphasis", style = HearthText.Body, color = Hearth.palette.text)
    StudioChoices(ReaderDialogueEmphasis.entries, studio.dialogueEmphasis, { it.label }) { emphasis ->
        update { it.copy(dialogueEmphasis = emphasis) }
    }
    StudioCaption("Styles text inside quotation marks without changing the book or your highlights.")
}

@Composable
private fun RulerSection(
    ruler: ReaderRulerSettings,
    update: ((ReaderStudioSettings) -> ReaderStudioSettings) -> Unit,
) {
    val edit: ((ReaderRulerSettings) -> ReaderRulerSettings) -> Unit = { transform ->
        update { it.copy(ruler = transform(it.ruler)) }
    }
    val band = ruler.style == ReaderRulerStyle.BAND
    StudioSection("Reading ruler")
    HearthToggleRow("Show reading ruler", ruler.enabled) { on -> edit { it.copy(enabled = on) } }
    if (!ruler.enabled) return
    StudioChoices(ReaderRulerStyle.entries, ruler.style, { it.label }) { style -> edit { it.copy(style = style) } }
    Stepper(
        "Position",
        "${(ruler.position * 100).roundToInt()}%",
        { edit { it.copy(position = stepped(ruler.position, -0.05f, ReaderRulerSettings.POSITION_RANGE)) } },
        { edit { it.copy(position = stepped(ruler.position, 0.05f, ReaderRulerSettings.POSITION_RANGE)) } },
    )
    if (band) {
        Stepper(
            "Lines",
            "${ruler.lines}",
            { edit { it.copy(lines = (ruler.lines - 1).coerceIn(ReaderRulerSettings.LINE_RANGE)) } },
            { edit { it.copy(lines = (ruler.lines + 1).coerceIn(ReaderRulerSettings.LINE_RANGE)) } },
        )
    } else {
        Stepper(
            "Thickness",
            "${ruler.thickness.roundToInt()} dp",
            { edit { it.copy(thickness = stepped(ruler.thickness, -1f, ReaderRulerSettings.THICKNESS_RANGE)) } },
            { edit { it.copy(thickness = stepped(ruler.thickness, 1f, ReaderRulerSettings.THICKNESS_RANGE)) } },
        )
    }
    Stepper(
        if (band) "Dimming" else "Opacity",
        "${(ruler.opacity * 100).roundToInt()}%",
        { edit { it.copy(opacity = stepped(ruler.opacity, -0.1f, ReaderRulerSettings.OPACITY_RANGE)) } },
        { edit { it.copy(opacity = stepped(ruler.opacity, 0.1f, ReaderRulerSettings.OPACITY_RANGE)) } },
    )
    StudioTintPicker(if (band) "Band tint" else "Line color", ruler.tint) { tint -> edit { it.copy(tint = tint) } }
    StudioCaption("The ruler stays in place while you read. Taps and selections pass through it.")
}

@Composable
private fun ImageSection(
    studio: ReaderStudioSettings,
    update: ((ReaderStudioSettings) -> ReaderStudioSettings) -> Unit,
) {
    StudioSection("Images")
    Text("In dark themes", style = HearthText.Body, color = Hearth.palette.text)
    StudioChoices(ReaderDarkImageFilter.entries, studio.darkImageFilter, { it.label }) { filter ->
        update { it.copy(darkImageFilter = filter) }
    }
    HearthToggleRow("Blend white backgrounds", studio.blendImageBackgrounds) { on ->
        update { it.copy(blendImageBackgrounds = on) }
    }
    StudioCaption("Lets the page color show through white image backgrounds. In dark themes this needs Invert.")
}

@Composable
private fun LayoutSection(
    studio: ReaderStudioSettings,
    update: ((ReaderStudioSettings) -> ReaderStudioSettings) -> Unit,
) {
    val maxWidth: (Float) -> Unit = { delta ->
        val next = if (studio.maxWidth == 0f && delta > 0f) MIN_STUDIO_MAX_WIDTH else studio.maxWidth + delta
        val resolved = if (next < MIN_STUDIO_MAX_WIDTH) 0f else next.coerceAtMost(ReaderStudioSettings.MAX_WIDTH_RANGE.endInclusive)
        update { it.copy(maxWidth = resolved) }
    }
    StudioSection("Layout")
    Stepper(
        "Max width",
        if (studio.maxWidth > 0f) "${studio.maxWidth.roundToInt()} em" else "Off",
        { maxWidth(-5f) },
        { maxWidth(5f) },
    )
    Stepper(
        "Column gap",
        if (studio.columnGap > 0f) "${studio.columnGap.roundToInt()} px" else "Default",
        { update { it.copy(columnGap = stepped(studio.columnGap, -8f, ReaderStudioSettings.GAP_RANGE)) } },
        { update { it.copy(columnGap = stepped(studio.columnGap, 8f, ReaderStudioSettings.GAP_RANGE)) } },
    )
    Stepper(
        "Left margin",
        String.format(Locale.US, "%.1f em", studio.leftMargin),
        { update { it.copy(leftMargin = stepped(studio.leftMargin, -0.5f, ReaderStudioSettings.SIDE_MARGIN_RANGE)) } },
        { update { it.copy(leftMargin = stepped(studio.leftMargin, 0.5f, ReaderStudioSettings.SIDE_MARGIN_RANGE)) } },
    )
    Stepper(
        "Right margin",
        String.format(Locale.US, "%.1f em", studio.rightMargin),
        { update { it.copy(rightMargin = stepped(studio.rightMargin, -0.5f, ReaderStudioSettings.SIDE_MARGIN_RANGE)) } },
        { update { it.copy(rightMargin = stepped(studio.rightMargin, 0.5f, ReaderStudioSettings.SIDE_MARGIN_RANGE)) } },
    )
    StudioCaption("Column gap applies when the layout uses two columns.")
}

@Composable
private fun CssSection(
    customCss: String,
    update: ((ReaderStudioSettings) -> ReaderStudioSettings) -> Unit,
) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    var draft by rememberSaveable(customCss) { mutableStateOf(customCss) }
    var rejected by remember { mutableStateOf(false) }
    StudioSection("Custom CSS")
    Box(
        Modifier.fillMaxWidth().heightIn(min = 110.dp).clip(shape).background(palette.bgSunken)
            .border(1.dp, palette.hairline, shape).padding(Hearth.Spacing.M),
    ) {
        if (draft.isEmpty()) {
            Text("p { text-align: left; }", style = HearthText.Caption.copy(fontFamily = FontFamily.Monospace), color = palette.textTertiary)
        }
        BasicTextField(
            value = draft,
            onValueChange = {
                draft = it.take(ReaderStudioSettings.CUSTOM_CSS_LIMIT)
                rejected = false
            },
            textStyle = HearthText.Caption.copy(fontFamily = FontFamily.Monospace, color = palette.text),
            cursorBrush = SolidColor(palette.ember),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, keyboardType = KeyboardType.Ascii),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Custom CSS" },
        )
    }
    if (rejected) {
        Text(
            "Remove URLs, imports, font faces and backslashes, and keep braces balanced.",
            style = HearthText.Caption,
            color = palette.statusError,
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        QuietButton("Apply CSS", onClick = {
            val safe = ReaderStudioCss.sanitize(draft)
            if (safe == null) {
                rejected = true
            } else {
                update { it.copy(customCss = safe) }
            }
        })
        QuietButton("Reset CSS", onClick = {
            draft = ""
            rejected = false
            update { it.copy(customCss = "") }
        })
    }
}

@Composable
private fun StudioColorRow(title: String, value: Int, onChange: (Int) -> Unit) {
    val palette = Hearth.palette
    val fieldShape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    var draft by remember(value) { mutableStateOf(ReaderStudioTheme.cssHex(value).removePrefix("#")) }
    Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = HearthText.Body, color = palette.text, modifier = Modifier.weight(1f))
            Box(Modifier.size(24.dp).clip(CircleShape).background(opaque(value)).border(1.dp, palette.hairline, CircleShape))
            Box(
                Modifier.padding(start = Hearth.Spacing.S).width(92.dp).clip(fieldShape).background(palette.bgSunken)
                    .border(1.dp, palette.hairline, fieldShape)
                    .padding(horizontal = Hearth.Spacing.S, vertical = Hearth.Spacing.XS),
            ) {
                BasicTextField(
                    value = "#$draft",
                    onValueChange = { input ->
                        val cleaned = input.removePrefix("#")
                            .filter { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
                            .take(6)
                            .uppercase(Locale.ROOT)
                        draft = cleaned
                        if (cleaned.length == 6) onChange(cleaned.toInt(16))
                    },
                    singleLine = true,
                    textStyle = HearthText.Caption.copy(fontFamily = FontFamily.Monospace, color = palette.text),
                    cursorBrush = SolidColor(palette.ember),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, keyboardType = KeyboardType.Ascii),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "$title hex color" },
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
        ) {
            STUDIO_SWATCHES.forEach { swatch ->
                val selected = swatch == value
                Box(
                    Modifier.size(32.dp).clip(CircleShape).background(opaque(swatch))
                        .border(if (selected) 2.dp else 1.dp, if (selected) palette.ember else palette.hairline, CircleShape)
                        .selectable(selected = selected, role = Role.RadioButton) { onChange(swatch) }
                        .semantics { contentDescription = "$title ${ReaderStudioTheme.cssHex(swatch)}" },
                )
            }
        }
    }
}

@Composable
private fun StudioOptionalColorRow(title: String, value: Int?, onChange: (Int?) -> Unit) {
    HearthToggleRow(title, value != null) { onChange(if (it) STUDIO_DEFAULT_COLOR else null) }
    if (value != null) StudioColorRow("$title value", value) { onChange(it) }
}

@Composable
private fun StudioTintPicker(label: String, selection: ReaderFocusTint, onSelect: (ReaderFocusTint) -> Unit) {
    val palette = Hearth.palette
    Row(
        Modifier.fillMaxWidth().semantics { contentDescription = label },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = HearthText.Body, color = palette.text, modifier = Modifier.weight(1f))
        ReaderFocusTint.entries.forEach { tint ->
            val selected = tint == selection
            Box(
                Modifier.size(width = 36.dp, height = 48.dp)
                    .selectable(selected = selected, role = Role.RadioButton) { if (!selected) onSelect(tint) }
                    .semantics { contentDescription = tint.label },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(24.dp).clip(CircleShape).background(opaque(tint.rgb))
                        .border(if (selected) 2.dp else 1.dp, if (selected) palette.ember else palette.hairline, CircleShape),
                )
            }
        }
    }
}

@Composable
private fun StudioNameField(
    placeholder: String,
    value: String,
    onValueChange: (String) -> Unit,
    action: String,
    onSubmit: () -> Unit,
) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    val submit = { if (value.isNotBlank()) onSubmit() }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        Box(
            Modifier.weight(1f).clip(shape).background(palette.bg).border(1.dp, palette.hairline, shape)
                .padding(Hearth.Spacing.M),
        ) {
            if (value.isEmpty()) Text(placeholder, style = HearthText.Body, color = palette.textTertiary)
            BasicTextField(
                value = value,
                onValueChange = { onValueChange(it.take(40)) },
                singleLine = true,
                textStyle = HearthText.Body.copy(color = palette.text),
                cursorBrush = SolidColor(palette.ember),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = placeholder },
            )
        }
        QuietButton(action, onClick = submit)
    }
}
