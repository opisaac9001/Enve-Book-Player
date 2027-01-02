package com.enve.app.data.reader

import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class ReaderStudioTheme(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val text: Int,
    val background: Int,
    val accent: Int,
) {
    val isDark: Boolean
        get() {
            val r = (background shr 16) and 0xFF
            val g = (background shr 8) and 0xFF
            val b = background and 0xFF
            return (0.299 * r + 0.587 * g + 0.114 * b) / 255 < 0.5
        }

    companion object {
        fun cssHex(value: Int): String = String.format(Locale.US, "#%06X", value and 0xFFFFFF)
    }
}

@Serializable
enum class ReaderPageInfoStyle(val label: String) {
    OFF("Off"),
    CHAPTER("Chapter"),
    PERCENT("Percent"),
    PAGE("Page"),
    PAGES_LEFT("Pages left"),
}

@Serializable
data class ReaderPageInfoSettings(
    val header: ReaderPageInfoStyle = ReaderPageInfoStyle.OFF,
    val footer: ReaderPageInfoStyle = ReaderPageInfoStyle.OFF,
    val color: Int? = null,
    val size: Float = 11f,
) {
    val visible: Boolean get() = header != ReaderPageInfoStyle.OFF || footer != ReaderPageInfoStyle.OFF

    companion object {
        val SIZE_RANGE = 9f..18f

        fun text(
            style: ReaderPageInfoStyle,
            progress: Float?,
            page: Int?,
            totalPages: Int,
            chapterTitle: String?,
        ): String? = when (style) {
            ReaderPageInfoStyle.OFF -> null
            ReaderPageInfoStyle.CHAPTER -> chapterTitle?.takeIf { it.isNotBlank() }
            ReaderPageInfoStyle.PERCENT -> progress?.let { "${(it.coerceIn(0f, 1f) * 100).roundToInt()}%" }
            ReaderPageInfoStyle.PAGE -> page?.takeIf { totalPages > 0 }
                ?.let { "${it.coerceIn(1, totalPages)} / $totalPages" }
            ReaderPageInfoStyle.PAGES_LEFT -> page?.takeIf { totalPages > 0 }?.let {
                val left = (totalPages - it.coerceIn(1, totalPages)).coerceAtLeast(0)
                if (left == 1) "1 page left" else "$left pages left"
            }
        }
    }
}

@Serializable
enum class ReaderBackgroundSizing(val label: String) { FILL("Fill"), FIT("Fit"), TILE("Tile") }

@Serializable
data class ReaderStudioBackground(
    val fileName: String,
    val sizing: ReaderBackgroundSizing = ReaderBackgroundSizing.FILL,
    val opacity: Float = DEFAULT_OPACITY,
) {
    companion object {
        const val DEFAULT_OPACITY = 0.2f
        val OPACITY_RANGE = 0.05f..0.6f
    }
}

@Serializable
enum class ReaderDialogueEmphasis(val label: String) { NONE("None"), UNDERLINE("Underline"), BOLD("Bold") }

@Serializable
data class ReaderFontOverrides(
    val serif: String? = null,
    val sans: String? = null,
    val mono: String? = null,
) {
    val isEmpty: Boolean get() = serif == null && sans == null && mono == null

    fun sanitized(): ReaderFontOverrides = ReaderFontOverrides(
        serif = serif?.takeIf { it in SERIF_CHOICES },
        sans = sans?.takeIf { it in SANS_CHOICES },
        mono = mono?.takeIf { it in MONO_CHOICES },
    )

    companion object {
        val SERIF_CHOICES = listOf("Literata")
        val SANS_CHOICES = listOf("Atkinson Hyperlegible", "Lexend", "OpenDyslexic")
        val MONO_CHOICES = listOf("iA Writer Duo")

        fun familyCss(family: String): String = when (family) {
            "iA Writer Duo" -> "\"iA Writer Duo\", \"iA Writer Duospace\""
            else -> "\"$family\""
        }
    }
}

@Serializable
enum class ReaderFocusTint(val label: String, val rgb: Int) {
    NEUTRAL("Gray", 0x808080),
    GOLD("Gold", 0xF5BE3C),
    GREEN("Green", 0x50C878),
    BLUE("Blue", 0x5AA0FA),
    ROSE("Rose", 0xF56E8C),
    PURPLE("Purple", 0xA56EF5);

    fun cssRgba(alpha: Float): String =
        "rgba(${(rgb shr 16) and 0xFF},${(rgb shr 8) and 0xFF},${rgb and 0xFF},${String.format(Locale.US, "%.2f", alpha)})"
}

@Serializable
enum class ReaderRulerStyle(val label: String) { BAND("Band"), LINE("Line") }

@Serializable
data class ReaderRulerSettings(
    val enabled: Boolean = false,
    val style: ReaderRulerStyle = ReaderRulerStyle.BAND,
    val tint: ReaderFocusTint = ReaderFocusTint.NEUTRAL,
    val position: Float = 0.4f,
    val lines: Int = 2,
    val opacity: Float = 0.5f,
    val thickness: Float = 2f,
) {
    fun sanitized(): ReaderRulerSettings = copy(
        position = position.coerceIn(POSITION_RANGE),
        lines = lines.coerceIn(LINE_RANGE),
        opacity = opacity.coerceIn(OPACITY_RANGE),
        thickness = thickness.coerceIn(THICKNESS_RANGE),
    )

    companion object {
        val POSITION_RANGE = 0.05f..0.95f
        val LINE_RANGE = 1..5
        val OPACITY_RANGE = 0.1f..1f
        val THICKNESS_RANGE = 1f..8f
    }
}

data class ReaderRulerLayout(val top: Float, val height: Float) {
    companion object {
        fun estimatedLineHeight(fontSize: Float, lineHeight: Float): Float = 16f * fontSize * lineHeight

        fun of(settings: ReaderRulerSettings, containerHeight: Float, lineHeight: Float): ReaderRulerLayout {
            val container = containerHeight.coerceAtLeast(0f)
            val wanted = when (settings.style) {
                ReaderRulerStyle.BAND -> lineHeight * settings.lines
                ReaderRulerStyle.LINE -> settings.thickness
            }
            val height = wanted.coerceAtLeast(1f).coerceAtMost((container / 2f).coerceAtLeast(1f))
            val top = (container * settings.position - height / 2f)
                .coerceAtMost((container - height).coerceAtLeast(0f))
                .coerceAtLeast(0f)
            return ReaderRulerLayout(top, height)
        }
    }
}

@Serializable
enum class ReaderDarkImageFilter(val label: String) { NONE("Original"), DIM("Dim"), INVERT("Invert") }

@Serializable
enum class ReaderDockAlignment(val label: String) { LEFT("Left"), CENTER("Center"), RIGHT("Right") }

@Serializable
enum class ReaderControlContrast(val label: String) {
    AUTO("Match page"),
    LIGHT("Light"),
    DARK("Dark"),
    ;

    fun dark(pageIsDark: Boolean): Boolean = when (this) {
        AUTO -> pageIsDark
        LIGHT -> false
        DARK -> true
    }
}

@Serializable
enum class ReaderDockAction(val label: String) {
    CONTENTS("Contents"),
    APPEARANCE("Appearance"),
    SEARCH("Search"),
    READ_ALOUD("Read aloud"),
    BOOKMARK("Bookmark"),
    NOTE("Note"),
    HOLD("Hold place"),
}

@Serializable
enum class ReaderLesson(val title: String, val summary: String) {
    TURN("Turn a page", "Tap the right side, swipe or press a page key."),
    DETOUR("Take a detour", "Hold your place, follow a note and come back."),
    NOTE("Save a note", "Mark a line with a thought of your own."),
}

@Serializable
data class ReaderChromeSettings(
    val dockAlignment: ReaderDockAlignment = ReaderDockAlignment.CENTER,
    val contrast: ReaderControlContrast = ReaderControlContrast.AUTO,
    val favorites: List<ReaderDockAction> = DEFAULT_FAVORITES,
    val completedLessons: Set<ReaderLesson> = emptySet(),
    val tourSkipped: Boolean = false,
) {
    val offersTour: Boolean get() = !tourSkipped && completedLessons.isEmpty()

    fun sanitized(): ReaderChromeSettings {
        val chosen = favorites.distinct().take(FAVORITE_COUNT)
        val filled = chosen + DEFAULT_FAVORITES.filterNot(chosen::contains)
        return copy(favorites = filled.take(FAVORITE_COUNT))
    }

    fun withFavorite(slot: Int, action: ReaderDockAction): ReaderChromeSettings {
        val current = sanitized().favorites
        if (slot !in current.indices || current[slot] == action) return this
        val swapped = current.toMutableList()
        val existing = swapped.indexOf(action)
        if (existing >= 0) swapped[existing] = current[slot]
        swapped[slot] = action
        return copy(favorites = swapped)
    }

    fun dockOrder(available: List<ReaderDockAction>): List<ReaderDockAction> {
        val favored = sanitized().favorites
        val rest = available.filterNot(favored::contains)
        return when (dockAlignment) {
            ReaderDockAlignment.LEFT -> favored + rest
            ReaderDockAlignment.RIGHT -> rest + favored.reversed()
            ReaderDockAlignment.CENTER -> {
                val half = rest.size / 2
                rest.take(half) + favored + rest.drop(half)
            }
        }
    }

    companion object {
        const val FAVORITE_COUNT = 2
        val DEFAULT_FAVORITES = listOf(ReaderDockAction.CONTENTS, ReaderDockAction.APPEARANCE)
    }
}

data class ReaderAppearanceChange(
    val label: String,
    val value: String,
    val reset: (ReaderPreferences) -> ReaderPreferences,
)

fun ReaderPreferences.appearanceChanges(): List<ReaderAppearanceChange> {
    val defaults = ReaderPreferences()
    val studioDefaults = ReaderStudioSettings()
    fun percent(value: Float) = "${(value * 100).roundToInt()}%"
    fun decimal(value: Float) = String.format(Locale.US, "%.2f", value)
    return buildList {
        if (studio.customTheme != null) {
            add(ReaderAppearanceChange("Theme", studio.customTheme.name) { it.copy(studio = it.studio.copy(customTheme = null)) })
        } else if (theme != defaults.theme) {
            val name = when (theme) {
                ReaderTheme.LIGHT -> "Paper"
                ReaderTheme.SEPIA -> "Sepia"
                ReaderTheme.DARK -> "Ink"
                ReaderTheme.OLED -> "Black"
            }
            add(ReaderAppearanceChange("Theme", name) { it.copy(theme = defaults.theme) })
        }
        if (font != defaults.font || customFontName != defaults.customFontName) {
            add(ReaderAppearanceChange("Font", customFontName ?: font.displayName) {
                it.copy(font = defaults.font, customFontName = defaults.customFontName)
            })
        }
        if (fontSize != defaults.fontSize) {
            add(ReaderAppearanceChange("Text size", percent(fontSize)) { it.copy(fontSize = defaults.fontSize) })
        }
        if (fontWeight != defaults.fontWeight) {
            add(ReaderAppearanceChange("Weight", "$studioFontWeight") { it.copy(fontWeight = defaults.fontWeight) })
        }
        if (lineHeight != defaults.lineHeight) {
            add(ReaderAppearanceChange("Line spacing", decimal(lineHeight)) { it.copy(lineHeight = defaults.lineHeight) })
        }
        if (pageMargins != defaults.pageMargins || verticalMargins != defaults.verticalMargins) {
            add(ReaderAppearanceChange("Margins", "${decimal(pageMargins)} × ${decimal(verticalMargins)}") {
                it.copy(pageMargins = defaults.pageMargins, verticalMargins = defaults.verticalMargins)
            })
        }
        if (paragraphSpacing != defaults.paragraphSpacing || paragraphIndent != defaults.paragraphIndent) {
            add(ReaderAppearanceChange("Paragraphs", "${decimal(paragraphSpacing)} em · ${decimal(paragraphIndent)} em indent") {
                it.copy(paragraphSpacing = defaults.paragraphSpacing, paragraphIndent = defaults.paragraphIndent)
            })
        }
        if (wordSpacing != defaults.wordSpacing || letterSpacing != defaults.letterSpacing) {
            add(ReaderAppearanceChange("Spacing", "${decimal(wordSpacing)} em words · ${decimal(letterSpacing)} em letters") {
                it.copy(wordSpacing = defaults.wordSpacing, letterSpacing = defaults.letterSpacing)
            })
        }
        if (!studio.fontOverrides.isEmpty) {
            val families = listOfNotNull(studio.fontOverrides.serif, studio.fontOverrides.sans, studio.fontOverrides.mono)
            add(ReaderAppearanceChange("Font overrides", families.joinToString()) {
                it.copy(studio = it.studio.copy(fontOverrides = studioDefaults.fontOverrides))
            })
        }
        if (studio.minimumFontSize != studioDefaults.minimumFontSize) {
            add(ReaderAppearanceChange("Minimum text size", "${studio.minimumFontSize.roundToInt()} px") {
                it.copy(studio = it.studio.copy(minimumFontSize = studioDefaults.minimumFontSize))
            })
        }
        if (studio.dialogueTint || studio.dialogueTextColor != null || studio.dialogueEmphasis != studioDefaults.dialogueEmphasis) {
            add(ReaderAppearanceChange("Dialogue", "Styled") {
                it.copy(studio = it.studio.copy(
                    dialogueTint = studioDefaults.dialogueTint,
                    dialogueTextColor = studioDefaults.dialogueTextColor,
                    dialogueEmphasis = studioDefaults.dialogueEmphasis,
                ))
            })
        }
        if (studio.ruler.enabled) {
            add(ReaderAppearanceChange("Reading ruler", studio.ruler.style.label) {
                it.copy(studio = it.studio.copy(ruler = it.studio.ruler.copy(enabled = false)))
            })
        }
        if (studio.pageInfo.visible) {
            add(ReaderAppearanceChange("Header and footer", "${studio.pageInfo.header.label} · ${studio.pageInfo.footer.label}") {
                it.copy(studio = it.studio.copy(pageInfo = studioDefaults.pageInfo))
            })
        }
        if (studio.maxWidth != studioDefaults.maxWidth || studio.columnGap != studioDefaults.columnGap ||
            studio.leftMargin != studioDefaults.leftMargin || studio.rightMargin != studioDefaults.rightMargin
        ) {
            add(ReaderAppearanceChange("Studio layout", "Custom") {
                it.copy(studio = it.studio.copy(
                    maxWidth = studioDefaults.maxWidth,
                    columnGap = studioDefaults.columnGap,
                    leftMargin = studioDefaults.leftMargin,
                    rightMargin = studioDefaults.rightMargin,
                ))
            })
        }
        if (studio.darkImageFilter != studioDefaults.darkImageFilter || studio.blendImageBackgrounds != studioDefaults.blendImageBackgrounds) {
            add(ReaderAppearanceChange("Images", studio.darkImageFilter.label) {
                it.copy(studio = it.studio.copy(
                    darkImageFilter = studioDefaults.darkImageFilter,
                    blendImageBackgrounds = studioDefaults.blendImageBackgrounds,
                ))
            })
        }
        if (studio.customCss.isNotEmpty()) {
            add(ReaderAppearanceChange("Custom CSS", "${studio.customCss.length} characters") {
                it.copy(studio = it.studio.copy(customCss = ""))
            })
        }
    }
}

@Serializable
enum class ReaderPaper(val label: String, val absorption: Float) {
    GRAIN("Fine grain", 0.03f), LAID("Laid", 0.07f), LINEN("Linen", 0.10f)
}

@Serializable
enum class ReaderInk(val label: String, private val light: Int, private val dark: Int) {
    ORIGINAL("Book", 0, 0),
    GRAPHITE("Graphite", 0x24262B, 0xE0E1E3),
    WALNUT("Walnut", 0x442819, 0xFFE2BF),
    INDIGO("Indigo", 0x1B294A, 0xD0DFFF),
    PINE("Pine", 0x12392E, 0xC5F4E4);

    fun colorOn(paper: Int, original: Int, stock: ReaderPaper): Int {
        if (this == ORIGINAL) return original and 0xFFFFFF
        fun luminance(rgb: Int): Double {
            fun channel(shift: Int): Double {
                val c = (rgb ushr shift and 255) / 255.0
                return if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
            }
            return channel(16) * 0.2126 + channel(8) * 0.7152 + channel(0) * 0.0722
        }
        val base = luminance(paper)
        val ink = if (base >= 0.18) light else dark
        fun absorbed(shift: Int): Int {
            val pigment = ink ushr shift and 255
            val ground = paper ushr shift and 255
            return (pigment + (ground - pigment) * stock.absorption).roundToInt() shl shift
        }
        val mixed = absorbed(16) or absorbed(8) or absorbed(0)
        val text = luminance(mixed)
        if ((maxOf(base, text) + 0.05) / (minOf(base, text) + 0.05) >= 4.5) return mixed
        return if (base >= 0.18) 0 else 0xFFFFFF
    }
}

val ReaderPreferences.paperInk: Int
    get() = studio.ink.colorOn(studio.customTheme?.background ?: backgroundColor, studio.customTheme?.text ?: primaryTextColor, studio.paper)

@Serializable
enum class NarrationFollow(val label: String) { SENTENCE("Sentence"), PARAGRAPH("Paragraph") }

@Serializable
enum class NarrationHighlight(val label: String) {
    AUTO("Automatic"), SENTENCE("Sentence"), WORD("Word"), SENTENCE_AND_WORD("Sentence + Word"), PARAGRAPH("Paragraph")
}

@Serializable
data class ReaderStudioSettings(
    val customTheme: ReaderStudioTheme? = null,
    val fontOverrides: ReaderFontOverrides = ReaderFontOverrides(),
    val highlightOpacity: Float = DEFAULT_HIGHLIGHT_OPACITY,
    val dialogueTextColor: Int? = null,
    val dialogueEmphasis: ReaderDialogueEmphasis = ReaderDialogueEmphasis.NONE,
    val dialogueTint: Boolean = false,
    val dialogueTintColor: ReaderFocusTint = ReaderFocusTint.GOLD,
    val maxWidth: Float = 0f,
    val columnGap: Float = 0f,
    val leftMargin: Float = 0f,
    val rightMargin: Float = 0f,
    val customCss: String = "",
    val background: ReaderStudioBackground? = null,
    val paperTexture: Boolean = false,
    val paper: ReaderPaper = ReaderPaper.GRAIN,
    val ink: ReaderInk = ReaderInk.ORIGINAL,
    val pageInfo: ReaderPageInfoSettings = ReaderPageInfoSettings(),
    val ruler: ReaderRulerSettings = ReaderRulerSettings(),
    val darkImageFilter: ReaderDarkImageFilter = ReaderDarkImageFilter.NONE,
    val blendImageBackgrounds: Boolean = false,
    val minimumFontSize: Float = 0f,
    val chrome: ReaderChromeSettings = ReaderChromeSettings(),
    val narrationFollow: NarrationFollow = NarrationFollow.SENTENCE,
    val narrationStrength: Int = 40,
    val narrationHighlight: NarrationHighlight = NarrationHighlight.AUTO,
) {
    fun sanitized(): ReaderStudioSettings = copy(
        chrome = chrome.sanitized(),
        narrationStrength = narrationStrength.coerceIn(15, 80),
        fontOverrides = fontOverrides.sanitized(),
        highlightOpacity = highlightOpacity.coerceIn(HIGHLIGHT_OPACITY_RANGE),
        maxWidth = maxWidth.coerceIn(MAX_WIDTH_RANGE),
        columnGap = columnGap.coerceIn(GAP_RANGE),
        leftMargin = leftMargin.coerceIn(SIDE_MARGIN_RANGE),
        rightMargin = rightMargin.coerceIn(SIDE_MARGIN_RANGE),
        customCss = ReaderStudioCss.sanitize(customCss).orEmpty(),
        background = background
            ?.takeIf { it.fileName.endsWith(".jpg") && '/' !in it.fileName && '\\' !in it.fileName }
            ?.let { it.copy(opacity = it.opacity.coerceIn(ReaderStudioBackground.OPACITY_RANGE)) },
        pageInfo = pageInfo.copy(size = pageInfo.size.coerceIn(ReaderPageInfoSettings.SIZE_RANGE)),
        ruler = ruler.sanitized(),
        minimumFontSize = minimumFontSize.coerceIn(MINIMUM_FONT_SIZE_RANGE),
    )

    companion object {
        const val DEFAULT_HIGHLIGHT_OPACITY = 0.4f
        const val CUSTOM_CSS_LIMIT = 4000
        val HIGHLIGHT_OPACITY_RANGE = 0.1f..0.9f
        val MAX_WIDTH_RANGE = 0f..60f
        val GAP_RANGE = 0f..80f
        val SIDE_MARGIN_RANGE = 0f..4f
        val MINIMUM_FONT_SIZE_RANGE = 0f..24f
        val FONT_WEIGHT_RANGE = 300..800
    }
}

@Serializable
data class ReaderStudioProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val preferences: ReaderPreferences,
)

private const val DEFAULT_WEB_MINIMUM_FONT_SIZE = 8

val ReaderStudioSettings.webMinimumFontSize: Int
    get() = minimumFontSize.roundToInt().takeIf { it > 0 } ?: DEFAULT_WEB_MINIMUM_FONT_SIZE

val ReaderPreferences.isDarkPage: Boolean
    get() = studio.customTheme?.isDark ?: (theme == ReaderTheme.DARK || theme == ReaderTheme.OLED)

val ReaderPreferences.studioFontWeight: Int
    get() = ((fontWeight * 4f).roundToInt() * 100).coerceIn(ReaderStudioSettings.FONT_WEIGHT_RANGE)

fun ReaderPreferences.withStudioFontWeight(weight: Int): ReaderPreferences =
    copy(fontWeight = weight.coerceIn(ReaderStudioSettings.FONT_WEIGHT_RANGE) / 400f)

fun ReaderPreferences.resetAppearance(): ReaderPreferences {
    val defaults = ReaderPreferences()
    return copy(
        theme = defaults.theme,
        font = defaults.font,
        fontSize = defaults.fontSize,
        lineHeight = defaults.lineHeight,
        pageMargins = defaults.pageMargins,
        verticalMargins = defaults.verticalMargins,
        wordSpacing = defaults.wordSpacing,
        letterSpacing = defaults.letterSpacing,
        fontWeight = defaults.fontWeight,
        paragraphSpacing = defaults.paragraphSpacing,
        paragraphIndent = defaults.paragraphIndent,
        publisherStyles = defaults.publisherStyles,
        justified = defaults.justified,
        hyphenate = defaults.hyphenate,
        columns = defaults.columns,
        bionicReading = defaults.bionicReading,
        studio = ReaderStudioSettings(
            chrome = studio.chrome,
            narrationFollow = studio.narrationFollow,
            narrationHighlight = studio.narrationHighlight,
            narrationStrength = studio.narrationStrength,
        ),
    )
}

fun ReaderPreferences.restoring(profile: ReaderStudioProfile): ReaderPreferences =
    profile.preferences.copy(
        readAloudSyncOffsetMs = readAloudSyncOffsetMs,
        studio = profile.preferences.studio.copy(chrome = studio.chrome).sanitized(),
    )

object ReaderStudioCss {
    private val forbidden = listOf(
        "url(", "@import", "@namespace", "@font-face", "expression(", "javascript:", "behavior:",
        "-moz-binding", "image-set(", "</", "<!--", "\\",
    )

    fun sanitize(css: String): String? {
        val trimmed = css.trim()
        if (trimmed.length > ReaderStudioSettings.CUSTOM_CSS_LIMIT) return null
        val folded = trimmed.lowercase(Locale.ROOT).filterNot(Char::isWhitespace)
        if (forbidden.any(folded::contains)) return null
        if (trimmed.any { it.code < 0x20 && it != '\n' && it != '\t' }) return null
        if (trimmed.count { it == '{' } != trimmed.count { it == '}' }) return null
        return trimmed
    }

    fun make(prefs: ReaderPreferences): String = buildString {
        val studio = prefs.studio
        fun hex(value: Int) = ReaderStudioTheme.cssHex(value)
        studio.customTheme?.let { theme ->
            append("html, body { color: ${hex(theme.text)} !important; background-color: ${hex(theme.background)} !important; }")
            append("a { color: ${hex(theme.accent)} !important; }")
        }
        if (studio.paperTexture && studio.ink != ReaderInk.ORIGINAL) {
            append("html, body { color: ${hex(prefs.paperInk)} !important; }")
        }
        if (studio.maxWidth > 0f) {
            append("body { max-width: ${format(studio.maxWidth)}em !important; margin-left: auto !important; margin-right: auto !important; }")
        }
        if (studio.leftMargin > 0f || studio.rightMargin > 0f) {
            append("body { padding-left: ${format(studio.leftMargin)}em !important; padding-right: ${format(studio.rightMargin)}em !important; }")
        }
        if (studio.columnGap > 0f) {
            append(":root { --RS__colGap: ${studio.columnGap.toInt()}px !important; }")
        }
        val overrides = studio.fontOverrides.sanitized()
        listOf("serif" to overrides.serif, "sans" to overrides.sans, "mono" to overrides.mono).forEach { (kind, family) ->
            if (family != null) {
                append(".enve-studio-$kind { font-family: ${ReaderFontOverrides.familyCss(family)} !important; }")
            }
        }
        val dialogue = buildString {
            if (studio.dialogueTint) {
                append("background-color: ${studio.dialogueTintColor.cssRgba(if (prefs.isDarkPage) 0.3f else 0.22f)};")
            }
            studio.dialogueTextColor?.let { append("color: ${hex(it)};") }
            when (studio.dialogueEmphasis) {
                ReaderDialogueEmphasis.NONE -> Unit
                ReaderDialogueEmphasis.UNDERLINE -> append("text-decoration: underline;")
                ReaderDialogueEmphasis.BOLD -> append("text-shadow: -0.35px 0 currentColor, 0.35px 0 currentColor;")
            }
        }
        if (dialogue.isNotEmpty()) append("::highlight($DIALOGUE_KEY) { $dialogue }")
        if (studio.highlightOpacity != ReaderStudioSettings.DEFAULT_HIGHLIGHT_OPACITY) {
            append("::selection { background-color: rgba(245,146,26,${format(studio.highlightOpacity)}) !important; }")
        }
        if (prefs.isDarkPage) {
            when (studio.darkImageFilter) {
                ReaderDarkImageFilter.NONE -> Unit
                ReaderDarkImageFilter.DIM -> append("html body img, html body svg { filter: brightness(0.65) !important; }")
                ReaderDarkImageFilter.INVERT -> append("html body img, html body svg { filter: invert(1) hue-rotate(180deg) !important; }")
            }
        }
        imageBlend(prefs)?.let { append("html body img, html body svg { mix-blend-mode: $it !important; }") }
        sanitize(studio.customCss)?.takeIf { it.isNotEmpty() }?.let(::append)
    }

    private fun imageBlend(prefs: ReaderPreferences): String? = when {
        !prefs.studio.blendImageBackgrounds -> null
        !prefs.isDarkPage -> "multiply"
        prefs.studio.darkImageFilter == ReaderDarkImageFilter.INVERT -> "screen"
        else -> null
    }

    private fun format(value: Float): String = String.format(Locale.US, "%.2f", value)

    const val DIALOGUE_KEY = "enve-dialogue"
}

object ReaderStudioScript {
    @Serializable
    data class Configuration(
        val css: String? = null,
        val dialogue: Boolean = false,
        val fontTags: Boolean = false,
        val darkPageText: String? = null,
    )

    private val json = Json { encodeDefaults = true }

    fun configuration(prefs: ReaderPreferences): Configuration {
        val studio = prefs.studio
        val css = ReaderStudioCss.make(prefs)
        return Configuration(
            css = css.ifEmpty { null },
            dialogue = studio.dialogueTint || studio.dialogueTextColor != null ||
                studio.dialogueEmphasis != ReaderDialogueEmphasis.NONE,
            fontTags = !studio.fontOverrides.sanitized().isEmpty,
            darkPageText = if (prefs.isDarkPage && studio.customTheme == null) {
                ReaderStudioTheme.cssHex(if (studio.paperTexture) prefs.paperInk else prefs.primaryTextColor)
            } else null,
        )
    }

    fun needsScript(prefs: ReaderPreferences): Boolean = configuration(prefs) != Configuration()

    fun configurationJson(prefs: ReaderPreferences): String = json.encodeToString(configuration(prefs))

    fun documentScript(prefs: ReaderPreferences): String =
        "(function() { ($APPLY_TO_DOCUMENT)(document, ${configurationJson(prefs)}); })();"

    const val APPLY_TO_DOCUMENT: String = """function(document, cfg) {
  if (!document || !document.defaultView) return;
  var window = document.defaultView;
  var STYLE_ID = 'enve-reader-studio';
  var KEY = 'enve-dialogue';
  var tagged = document.querySelectorAll('.enve-studio-serif,.enve-studio-sans,.enve-studio-mono');
  for (var t = 0; t < tagged.length; t++) {
    tagged[t].classList.remove('enve-studio-serif', 'enve-studio-sans', 'enve-studio-mono');
  }
  if (cfg.fontTags && document.body) {
    var all = document.body.getElementsByTagName('*');
    for (var e = 0; e < all.length && e < 20000; e++) {
      var family = (window.getComputedStyle(all[e]).fontFamily || '').toLowerCase();
      var kind = /monospace/.test(family) ? 'mono' : /sans-serif/.test(family) ? 'sans' : /serif/.test(family) ? 'serif' : null;
      if (kind) all[e].classList.add('enve-studio-' + kind);
    }
  }
  var style = document.getElementById(STYLE_ID);
  if (cfg.css) {
    if (!style) {
      style = document.createElement('style');
      style.id = STYLE_ID;
    }
    (document.head || document.documentElement).appendChild(style);
    if (style.textContent !== cfg.css) style.textContent = cfg.css;
  } else if (style) {
    style.remove();
  }
  if (document.__enveRestoreInk) {
    document.__enveRestoreInk();
    delete document.__enveRestoreInk;
  }
  if (cfg.darkPageText && document.body) {
    const fill = '-webkit-text-fill-color';
    const corrections = [];
    const backgrounds = new Map();
    function brightness(color) {
      const rgb = /^rgba?\((\d+), (\d+), (\d+)(?:, ([\d.]+))?\)$/.exec(color);
      if (!rgb || Number(rgb[4]) < 0.5) return null;
      return 0.2126 * rgb[1] + 0.7152 * rgb[2] + 0.0722 * rgb[3];
    }
    function darkSurface(el) {
      if (!el || el === document.body) return true;
      if (!backgrounds.has(el)) {
        const style = window.getComputedStyle(el);
        const level = brightness(style.backgroundColor);
        backgrounds.set(el, style.backgroundImage === 'none' &&
          (level === null ? darkSurface(el.parentElement) : level < 90));
      }
      return backgrounds.get(el);
    }
    const filter = window.NodeFilter;
    const textNodes = document.createTreeWalker(document.body, filter.SHOW_ELEMENT | filter.SHOW_TEXT, {
      acceptNode(node) {
        if (node.nodeType === window.Node.TEXT_NODE) return filter.FILTER_ACCEPT;
        return node.matches('svg,math,script,style,textarea,select,[hidden]')
          ? filter.FILTER_REJECT : filter.FILTER_SKIP;
      }
    });
    const seen = new Set();
    for (let node = textNodes.nextNode(); node; node = textNodes.nextNode()) {
      const el = node.parentElement;
      if (!el || seen.has(el) || !node.data.trim()) continue;
      seen.add(el);
      const text = brightness(window.getComputedStyle(el).webkitTextFillColor);
      if (text === null || text >= 105 || !darkSurface(el)) continue;
      const inline = el.style;
      corrections.push([inline, inline.color, inline.getPropertyPriority('color'),
        inline.getPropertyValue(fill), inline.getPropertyPriority(fill)]);
    }
    for (const [inline] of corrections) {
      inline.setProperty('color', cfg.darkPageText, 'important');
      inline.setProperty(fill, 'currentColor', 'important');
    }
    document.__enveRestoreInk = function() {
      for (const [inline, color, priority, paint, paintPriority] of corrections) {
        inline.setProperty('color', color, priority);
        inline.setProperty(fill, paint, paintPriority);
      }
    };
  }
  var registry = window.CSS && window.CSS.highlights;
  if (!registry || typeof window.Highlight === 'undefined' || !document.body) return;
  if (!cfg.dialogue) { registry.delete(KEY); return; }
  var BLOCKS = 'p,li,dd,dt,blockquote,h1,h2,h3,h4,h5,h6,td,th,caption,figcaption,div,section,article,aside,body';
  var SKIPPED = 'script,style,pre,code,kbd,samp,textarea,rt,rp';
  var QUOTED = /“[^“”]*”|"[^"\n]*"|«[^«»]*»|„[^„“”]*[“”]|「[^「」]*」|『[^『』]*』|‘(?:[^‘’]|’(?=\p{L}))*’(?!\p{L})/gu;
  function locate(segments, offset, isEnd) {
    for (var i = 0; i < segments.length; i++) {
      var node = segments[i][0], start = segments[i][1], end = start + node.data.length;
      if (isEnd ? (offset > start && offset <= end) : offset < end) return [node, offset - start];
    }
    return null;
  }
  var ranges = [], segments = [], text = '', block = null;
  function flush() {
    QUOTED.lastIndex = 0;
    var match;
    while (segments.length && (match = QUOTED.exec(text)) !== null) {
      var from = locate(segments, match.index, false);
      var to = locate(segments, match.index + match[0].length, true);
      if (!from || !to) continue;
      var range = document.createRange();
      range.setStart(from[0], from[1]);
      range.setEnd(to[0], to[1]);
      ranges.push(range);
    }
    segments = [];
    text = '';
  }
  var walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
  for (var node = walker.nextNode(); node; node = walker.nextNode()) {
    var parent = node.parentElement;
    if (!parent || parent.closest(SKIPPED)) continue;
    var owner = parent.closest(BLOCKS);
    if (owner !== block) { flush(); block = owner; }
    segments.push([node, text.length]);
    text += node.data;
  }
  flush();
  var highlight = new window.Highlight();
  for (var r = 0; r < ranges.length; r++) highlight.add(ranges[r]);
  highlight.priority = -1;
  registry.set(KEY, highlight);
}"""
}
