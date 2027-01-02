package com.enve.app.data.reader

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderStudioTest {
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    @Test
    fun narrationPresentationSurvivesRestoreWithoutChangingThePublication() {
        val settings = ReaderStudioSettings(
            narrationFollow = NarrationFollow.PARAGRAPH,
            narrationHighlight = NarrationHighlight.SENTENCE_AND_WORD,
            narrationStrength = 70,
        )
        val prefs = ReaderPreferences(studio = settings, readAloudAutoTurn = false, readAloudHighlight = true)
        val saved = json.encodeToString(ReaderPreferences.serializer(), prefs)
        assertEquals(prefs, json.decodeFromString(ReaderPreferences.serializer(), saved))
        assertEquals(settings, prefs.resetAppearance().studio)
        assertEquals(ReaderStudioCss.make(ReaderPreferences()), ReaderStudioCss.make(prefs))
        assertEquals(15, settings.copy(narrationStrength = -1).sanitized().narrationStrength)
        assertEquals(80, settings.copy(narrationStrength = 999).sanitized().narrationStrength)
        val defaults = json.decodeFromString(ReaderStudioSettings.serializer(), "{}")
        assertEquals(NarrationFollow.SENTENCE, defaults.narrationFollow)
        assertEquals(NarrationHighlight.AUTO, defaults.narrationHighlight)
    }

    @Test
    fun inkChangesWithPaperAndRespectsOriginalText() {
        val original = ReaderPreferences(theme = ReaderTheme.LIGHT)
        val grain = original.copy(studio = ReaderStudioSettings(paperTexture = true, ink = ReaderInk.INDIGO))
        val linen = grain.copy(studio = grain.studio.copy(paper = ReaderPaper.LINEN))
        assertEquals(original.primaryTextColor and 0xFFFFFF, original.paperInk)
        assertFalse(ReaderStudioCss.make(original).contains("html, body { color:"))
        assertTrue(ReaderStudioCss.make(linen).contains(ReaderStudioTheme.cssHex(linen.paperInk)))
        assertTrue(linen.paperInk != grain.paperInk)
        assertTrue(linen.copy(theme = ReaderTheme.OLED).paperInk > 0xAAAAAA)
        assertEquals(0, ReaderInk.INDIGO.colorOn(0x808080, 0, ReaderPaper.LINEN))
        assertEquals(linen.studio, json.decodeFromString(ReaderStudioSettings.serializer(),
            json.encodeToString(ReaderStudioSettings.serializer(), linen.studio)))
    }

    @Test
    fun cssSanitizerRejectsRemoteAndEscapingConstructs() {
        assertNull(ReaderStudioCss.sanitize("body { background: url(https://example.com/x.png) }"))
        assertNull(ReaderStudioCss.sanitize("@import 'x.css';"))
        assertNull(ReaderStudioCss.sanitize("@font-face { font-family: x }"))
        assertNull(ReaderStudioCss.sanitize("p { content: '\\41' }"))
        assertNull(ReaderStudioCss.sanitize("p { color: red"))
        assertNull(ReaderStudioCss.sanitize("</style><script>"))
        assertNull(ReaderStudioCss.sanitize("a".repeat(ReaderStudioSettings.CUSTOM_CSS_LIMIT + 1)))
        assertEquals("p { color: red; }", ReaderStudioCss.sanitize("  p { color: red; }\n"))
    }

    @Test
    fun onlyBuiltInDarkThemesRepairPublisherText() {
        for (theme in listOf(ReaderTheme.LIGHT, ReaderTheme.SEPIA)) {
            assertFalse(ReaderStudioScript.needsScript(ReaderPreferences(theme = theme)))
        }
        val ink = ReaderStudioScript.configuration(ReaderPreferences(theme = ReaderTheme.DARK))
        val black = ReaderStudioScript.configuration(ReaderPreferences(theme = ReaderTheme.OLED))
        assertEquals("#E0E0E0", ink.darkPageText)
        assertEquals("#FFFFFF", black.darkPageText)
    }

    @Test
    fun customThemeColorsAndDarkDetection() {
        val theme = ReaderStudioTheme(name = "Night", text = 0xEEDDCC, background = 0x101820, accent = 0xF5921A)
        val prefs = ReaderPreferences(theme = ReaderTheme.LIGHT, studio = ReaderStudioSettings(customTheme = theme))
        val css = ReaderStudioCss.make(prefs)
        assertTrue(css.contains("color: #EEDDCC !important"))
        assertTrue(css.contains("background-color: #101820 !important"))
        assertTrue(css.contains("a { color: #F5921A !important; }"))
        assertTrue(prefs.isDarkPage)
        assertNull(ReaderStudioScript.configuration(prefs).darkPageText)
    }

    @Test
    fun darkImageFilterOnlyAppliesOnDarkPages() {
        val studio = ReaderStudioSettings(darkImageFilter = ReaderDarkImageFilter.INVERT, blendImageBackgrounds = true)
        val dark = ReaderStudioCss.make(ReaderPreferences(theme = ReaderTheme.OLED, studio = studio))
        val light = ReaderStudioCss.make(ReaderPreferences(theme = ReaderTheme.LIGHT, studio = studio))
        assertTrue(dark.contains("invert(1)"))
        assertTrue(dark.contains("mix-blend-mode: screen"))
        assertFalse(light.contains("invert(1)"))
        assertTrue(light.contains("mix-blend-mode: multiply"))
    }

    @Test
    fun dialogueStylingEnablesHighlightScan() {
        val prefs = ReaderPreferences(
            studio = ReaderStudioSettings(dialogueTextColor = 0x336699, dialogueEmphasis = ReaderDialogueEmphasis.UNDERLINE),
        )
        val configuration = ReaderStudioScript.configuration(prefs)
        assertTrue(configuration.dialogue)
        assertTrue(configuration.css.orEmpty().contains("::highlight(enve-dialogue) { color: #336699;text-decoration: underline; }"))
    }

    @Test
    fun fontOverridesTagGenericFamilies() {
        val prefs = ReaderPreferences(
            studio = ReaderStudioSettings(fontOverrides = ReaderFontOverrides(mono = "iA Writer Duo", serif = "Georgia")),
        )
        val configuration = ReaderStudioScript.configuration(prefs)
        val css = configuration.css.orEmpty()
        assertTrue(configuration.fontTags)
        assertTrue(css.contains(".enve-studio-mono { font-family: \"iA Writer Duo\", \"iA Writer Duospace\" !important; }"))
        assertFalse(css.contains("Georgia"))
    }

    @Test
    fun rulerLayoutStaysInsideContainer() {
        val band = ReaderRulerSettings(enabled = true, position = 0.95f, lines = 5)
        val layout = ReaderRulerLayout.of(band, containerHeight = 800f, lineHeight = 30f)
        assertEquals(150f, layout.height)
        assertEquals(650f, layout.top)
        val line = ReaderRulerLayout.of(band.copy(style = ReaderRulerStyle.LINE, position = 0.05f), 800f, 30f)
        assertEquals(2f, line.height)
        assertEquals(39f, line.top)
    }

    @Test
    fun pageInfoText() {
        assertEquals("42%", ReaderPageInfoSettings.text(ReaderPageInfoStyle.PERCENT, 0.42f, null, 0, null))
        assertEquals("3 / 10", ReaderPageInfoSettings.text(ReaderPageInfoStyle.PAGE, null, 3, 10, null))
        assertEquals("1 page left", ReaderPageInfoSettings.text(ReaderPageInfoStyle.PAGES_LEFT, null, 9, 10, null))
        assertNull(ReaderPageInfoSettings.text(ReaderPageInfoStyle.PAGE, null, 3, 0, null))
        assertNull(ReaderPageInfoSettings.text(ReaderPageInfoStyle.CHAPTER, null, null, 0, " "))
    }

    @Test
    fun sanitizedClampsDecodedValues() {
        val raw = """{"highlightOpacity":5,"maxWidth":-3,"customCss":"a{b:url(x)}",""" +
            """"background":{"fileName":"../x.jpg","opacity":1},"ruler":{"lines":40,"position":2},"minimumFontSize":99,"future":true}"""
        val settings = json.decodeFromString(ReaderStudioSettings.serializer(), raw).sanitized()
        assertEquals(0.9f, settings.highlightOpacity)
        assertEquals(0f, settings.maxWidth)
        assertEquals("", settings.customCss)
        assertNull(settings.background)
        assertEquals(5, settings.ruler.lines)
        assertEquals(0.95f, settings.ruler.position)
        assertEquals(24f, settings.minimumFontSize)
    }

    @Test
    fun profileRoundTripRestoresAppearanceButKeepsSyncOffset() {
        val saved = ReaderPreferences(
            theme = ReaderTheme.SEPIA,
            fontSize = 1.3f,
            readAloudSyncOffsetMs = 100,
            studio = ReaderStudioSettings(paperTexture = true, ruler = ReaderRulerSettings(enabled = true)),
        )
        val profile = ReaderStudioProfile(name = "Night", preferences = saved)
        val decoded = json.decodeFromString(
            ReaderStudioProfile.serializer(),
            json.encodeToString(ReaderStudioProfile.serializer(), profile),
        )
        val restored = ReaderPreferences(readAloudSyncOffsetMs = -250).restoring(decoded)
        assertEquals(ReaderTheme.SEPIA, restored.theme)
        assertEquals(1.3f, restored.fontSize)
        assertTrue(restored.studio.paperTexture)
        assertTrue(restored.studio.ruler.enabled)
        assertEquals(-250, restored.readAloudSyncOffsetMs)
    }

    @Test
    fun resetKeepsBehaviorAndCustomFont() {
        val current = ReaderPreferences(
            theme = ReaderTheme.SEPIA,
            customFontName = "Mine",
            volumeButtonNavigation = false,
            bionicReading = true,
            studio = ReaderStudioSettings(paperTexture = true),
        )
        val reset = current.resetAppearance()
        assertEquals(ReaderPreferences().theme, reset.theme)
        assertEquals("Mine", reset.customFontName)
        assertFalse(reset.volumeButtonNavigation)
        assertFalse(reset.bionicReading)
        assertEquals(ReaderStudioSettings(), reset.studio)
    }

    @Test
    fun studioWeightMapsToReaderWeight() {
        val prefs = ReaderPreferences().withStudioFontWeight(600)
        assertEquals(1.5f, prefs.fontWeight)
        assertEquals(600, prefs.studioFontWeight)
        assertEquals(800, ReaderPreferences().withStudioFontWeight(1200).studioFontWeight)
    }

    @Test
    fun favoritesStayTwoDistinctActionsAndSwapSlots() {
        val duplicated = ReaderChromeSettings(favorites = listOf(ReaderDockAction.SEARCH, ReaderDockAction.SEARCH))
        assertEquals(listOf(ReaderDockAction.SEARCH, ReaderDockAction.CONTENTS), duplicated.sanitized().favorites)
        assertEquals(ReaderChromeSettings.DEFAULT_FAVORITES, ReaderChromeSettings(favorites = emptyList()).sanitized().favorites)

        val swapped = ReaderChromeSettings().withFavorite(0, ReaderDockAction.APPEARANCE)
        assertEquals(listOf(ReaderDockAction.APPEARANCE, ReaderDockAction.CONTENTS), swapped.favorites)
        val replaced = ReaderChromeSettings().withFavorite(1, ReaderDockAction.BOOKMARK)
        assertEquals(listOf(ReaderDockAction.CONTENTS, ReaderDockAction.BOOKMARK), replaced.favorites)
    }

    @Test
    fun dockOrderPutsFavoritesNearTheChosenThumb() {
        val available = listOf(ReaderDockAction.CONTENTS, ReaderDockAction.APPEARANCE, ReaderDockAction.SEARCH, ReaderDockAction.READ_ALOUD)
        val favorites = listOf(ReaderDockAction.SEARCH, ReaderDockAction.CONTENTS)
        fun order(alignment: ReaderDockAlignment) =
            ReaderChromeSettings(dockAlignment = alignment, favorites = favorites).dockOrder(available)

        assertEquals(listOf(ReaderDockAction.SEARCH, ReaderDockAction.CONTENTS, ReaderDockAction.APPEARANCE, ReaderDockAction.READ_ALOUD), order(ReaderDockAlignment.LEFT))
        assertEquals(listOf(ReaderDockAction.APPEARANCE, ReaderDockAction.READ_ALOUD, ReaderDockAction.CONTENTS, ReaderDockAction.SEARCH), order(ReaderDockAlignment.RIGHT))
        assertEquals(listOf(ReaderDockAction.APPEARANCE, ReaderDockAction.SEARCH, ReaderDockAction.CONTENTS, ReaderDockAction.READ_ALOUD), order(ReaderDockAlignment.CENTER))
    }

    @Test
    fun controlContrastIsIndependentOfThePage() {
        assertTrue(ReaderControlContrast.AUTO.dark(pageIsDark = true))
        assertFalse(ReaderControlContrast.AUTO.dark(pageIsDark = false))
        assertFalse(ReaderControlContrast.LIGHT.dark(pageIsDark = true))
        assertTrue(ReaderControlContrast.DARK.dark(pageIsDark = false))
    }

    @Test
    fun appearanceResetsAndProfilesKeepControlLayout() {
        val chrome = ReaderChromeSettings(dockAlignment = ReaderDockAlignment.RIGHT, completedLessons = setOf(ReaderLesson.TURN))
        val prefs = ReaderPreferences(fontSize = 1.4f, studio = ReaderStudioSettings(paperTexture = true, chrome = chrome))
        assertEquals(ReaderStudioSettings(chrome = chrome), prefs.resetAppearance().studio)

        val profile = ReaderStudioProfile(name = "Night", preferences = ReaderPreferences(theme = ReaderTheme.OLED))
        val restored = prefs.restoring(profile)
        assertEquals(ReaderTheme.OLED, restored.theme)
        assertEquals(chrome, restored.studio.chrome)
    }

    @Test
    fun chromeSettingsSurviveSerialization() {
        val settings = ReaderStudioSettings(
            chrome = ReaderChromeSettings(
                dockAlignment = ReaderDockAlignment.LEFT,
                contrast = ReaderControlContrast.DARK,
                favorites = listOf(ReaderDockAction.HOLD, ReaderDockAction.NOTE),
                completedLessons = setOf(ReaderLesson.DETOUR),
                tourSkipped = true,
            ),
        )
        val decoded = json.decodeFromString(ReaderStudioSettings.serializer(), json.encodeToString(ReaderStudioSettings.serializer(), settings))
        assertEquals(settings, decoded)
        assertFalse(decoded.chrome.offersTour)
        assertTrue(ReaderChromeSettings().offersTour)
        assertEquals(ReaderChromeSettings(), json.decodeFromString(ReaderStudioSettings.serializer(), "{}").chrome)
    }

    @Test
    fun appearanceChangesListOnlyNonDefaultsAndResetEachOne() {
        assertTrue(ReaderPreferences().appearanceChanges().isEmpty())
        val prefs = ReaderPreferences(
            theme = ReaderTheme.SEPIA,
            fontSize = 1.2f,
            studio = ReaderStudioSettings(ruler = ReaderRulerSettings(enabled = true), customCss = "p { margin: 0; }"),
        )
        val changes = prefs.appearanceChanges()
        assertEquals(listOf("Theme", "Text size", "Reading ruler", "Custom CSS"), changes.map { it.label })
        assertEquals("Sepia", changes.first().value)
        val cleared = changes.fold(prefs) { current, change -> change.reset(current) }
        assertTrue(cleared.appearanceChanges().isEmpty())
    }
}
