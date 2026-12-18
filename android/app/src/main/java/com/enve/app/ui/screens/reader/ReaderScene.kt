package com.enve.app.ui.screens.reader

import com.enve.app.data.reader.ReaderFont
import com.enve.app.data.reader.ReaderPreferences
import com.enve.app.data.reader.ReaderStudioProfile
import com.enve.app.data.reader.ReaderTheme
import com.enve.app.data.reader.restoring

enum class ReaderStarterScene(val title: String, val summary: String, val sound: ReaderBundledSound?) {
    RAINY_EVENING("Rainy evening", "Ink page, Literata, open lines, dimmed a quarter, rain", ReaderBundledSound.RAIN),
    FIRELIGHT("Firelight", "Sepia page, serif, generous size, dimmed by half, fire", ReaderBundledSound.FIRE),
    QUIET_STUDY("Quiet study", "Paper page, Atkinson Hyperlegible, ragged right, silence", null);

    fun applied(to: ReaderPreferences): ReaderPreferences {
        val base = to.copy(customFontName = null, studio = to.studio.copy(customTheme = null))
        return when (this) {
            RAINY_EVENING -> base.copy(
                theme = ReaderTheme.DARK,
                font = ReaderFont.LITERATA,
                fontSize = 1.1f,
                lineHeight = 1.6f,
                paragraphSpacing = 0.5f,
                screenBrightness = 0.75f,
            )
            FIRELIGHT -> base.copy(
                theme = ReaderTheme.SEPIA,
                font = ReaderFont.SERIF,
                fontSize = 1.15f,
                lineHeight = 1.5f,
                paragraphSpacing = 0.25f,
                screenBrightness = 0.5f,
            )
            QUIET_STUDY -> base.copy(
                theme = ReaderTheme.LIGHT,
                font = ReaderFont.ATKINSON,
                fontSize = 1.0f,
                lineHeight = 1.45f,
                justified = false,
                hyphenate = false,
                screenBrightness = -1f,
            )
        }
    }
}

data class ReaderScenePreview(
    val label: String,
    val original: ReaderPreferences,
    val candidate: ReaderPreferences,
    val profile: ReaderStudioProfile? = null,
    val sceneKey: String? = null,
) {
    val changes: List<String>
        get() = buildList {
            if (candidate.theme != original.theme || candidate.studio.customTheme != original.studio.customTheme) add("page colour")
            if (candidate.font != original.font || candidate.customFontName != original.customFontName) add("font")
            if (candidate.fontSize != original.fontSize) add("text size")
            if (candidate.lineHeight != original.lineHeight || candidate.paragraphSpacing != original.paragraphSpacing) add("spacing")
            if (candidate.pageMargins != original.pageMargins || candidate.verticalMargins != original.verticalMargins) add("margins")
            if (candidate.justified != original.justified || candidate.hyphenate != original.hyphenate) add("typesetting")
            if (candidate.scroll != original.scroll) add("layout")
            if (candidate.screenBrightness != original.screenBrightness) add("dimmer")
        }

    companion object {
        fun starter(scene: ReaderStarterScene, current: ReaderPreferences, active: ReaderScenePreview?): ReaderScenePreview {
            val original = active?.original ?: current
            return ReaderScenePreview(scene.title, original, scene.applied(original), sceneKey = ReaderSceneKeys.starter(scene))
        }

        fun saved(profile: ReaderStudioProfile, current: ReaderPreferences, active: ReaderScenePreview?): ReaderScenePreview {
            val original = active?.original ?: current
            return ReaderScenePreview(profile.name, original, original.restoring(profile), profile, ReaderSceneKeys.profile(profile.id))
        }
    }
}

const val READER_SAMPLER_FALLBACK =
    "The lamp had burned low by the time she turned the last page of the letter. Outside, rain worked " +
        "patiently at the window, and the fire answered it with small, contented sounds."

fun readerSamplerText(selection: String): String =
    selection.replace(Regex("\\s+"), " ").trim().take(320).ifEmpty { READER_SAMPLER_FALLBACK }

fun missingGlyphs(text: String, hasGlyph: (String) -> Boolean): List<String> =
    text.codePoints().toArray().asSequence()
        .filterNot { Character.isWhitespace(it) || Character.isISOControl(it) }
        .map { String(Character.toChars(it)) }
        .distinct()
        .filterNot(hasGlyph)
        .take(MAX_REPORTED_GLYPHS)
        .toList()

private const val MAX_REPORTED_GLYPHS = 8
