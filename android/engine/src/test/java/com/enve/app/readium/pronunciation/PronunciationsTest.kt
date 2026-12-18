package com.enve.app.readium.pronunciation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PronunciationsTest {
    private val key = "grimmory:conn:42"

    private fun rule(id: String, written: String, spoken: String, matchCase: Boolean = true) =
        PronunciationRule(id = id, written = written, spoken = spoken, matchCase = matchCase)

    private fun speak(text: String, vararg rules: PronunciationRule) = PronunciationMatcher(rules.toList()).speak(text).text

    @Test
    fun bookRuleOverridesSharedRuleWithTheSameSpelling() {
        val dictionary = PronunciationDictionary()
            .saveRule(key, PronunciationScope.SHARED, rule("shared", "Lyra", "Lie-ra"))
            .saveRule(key, PronunciationScope.BOOK, rule("book", "Lyra", "Leer-a"))

        assertEquals(listOf("book"), dictionary.activeRules(key).map { it.id })
        assertEquals(listOf("shared"), dictionary.activeRules("other").map { it.id })
    }

    @Test
    fun disabledRulesAndDisabledBooksAreIgnored() {
        val dictionary = PronunciationDictionary()
            .saveRule(key, PronunciationScope.SHARED, rule("shared", "Lyra", "Lie-ra"))
            .setRuleEnabled(key, "shared", false)

        assertTrue(dictionary.activeRules(key).isEmpty())
        assertEquals(listOf("shared"), dictionary.setRuleEnabled(key, "shared", true).activeRules(key).map { it.id })
        assertTrue(dictionary.setRuleEnabled(key, "shared", true).setBookEnabled(key, false).activeRules(key).isEmpty())
    }

    @Test
    fun identityRuleOnlySurvivesToShieldAnAnyCaseRule() {
        val identity = rule("identity", "Lyra", "Lyra")
        val alone = PronunciationDictionary().saveRule(key, PronunciationScope.BOOK, identity)
        assertTrue(alone.activeRules(key).isEmpty())

        val shielded = alone.saveRule(key, PronunciationScope.SHARED, rule("folded", "lyra", "Lie-ra", matchCase = false))
        val active = shielded.activeRules(key)
        assertEquals(setOf("identity", "folded"), active.map { it.id }.toSet())
        assertEquals("Lyra and Lie-ra", PronunciationMatcher(active).speak("Lyra and lyra").text)
    }

    @Test
    fun exactCaseRulesBeatAnyCaseRulesAtTheSamePosition() {
        val active = PronunciationDictionary()
            .saveRule(key, PronunciationScope.SHARED, rule("folded", "nasa", "nah-sah", matchCase = false))
            .saveRule(key, PronunciationScope.SHARED, rule("exact", "NASA", "N A S A"))
            .activeRules(key)
        assertEquals("N A S A and nah-sah", PronunciationMatcher(active).speak("NASA and Nasa").text)
    }

    @Test
    fun matchesRespectWordBoundaries() {
        assertEquals("kat concatenate cat_ kat. 2cat", speak("cat concatenate cat_ cat. 2cat", rule("r", "cat", "kat")))
    }

    @Test
    fun spellingsEndingInPunctuationNeedNoTrailingBoundary() {
        assertEquals("C sharps rock", speak("C#s rock", rule("r", "C#", "C sharp")))
    }

    @Test
    fun theLongestSpellingWinsAtTheSamePosition() {
        val rules = arrayOf(rule("short", "New", "Noo"), rule("long", "New York", "Noo Yawk"))
        assertEquals("Noo Yawk and Noo.", speak("New York and New.", *rules))
    }

    @Test
    fun aTrailingDotIsNotSpokenTwice() {
        assertEquals("Doctor. Smith", speak("Dr. Smith", rule("r", "Dr", "Doctor.")))
        assertEquals("Doctor. Smith", speak("Dr Smith", rule("r", "Dr", "Doctor.")))
    }

    @Test
    fun anyCaseRulesFoldUnicodeCase() {
        val rule = rule("r", "Éowyn", "Ay-o-win", matchCase = false)
        assertEquals("Ay-o-win and Ay-o-win", speak("ÉOWYN and éowyn", rule))
    }

    @Test
    fun exactCaseRulesLeaveOtherCasesAlone() {
        assertEquals("Lie-ra and lyra", speak("Lyra and lyra", rule("r", "Lyra", "Lie-ra")))
    }

    @Test
    fun emptyMatcherLeavesTextUnchanged() {
        val spoken = PronunciationMatcher.Empty.speak("Nothing changes.")
        assertEquals("Nothing changes.", spoken.text)
        assertEquals(7, spoken.sourceOffset(7))
    }

    @Test
    fun spokenOffsetsMapBackToTheSourceRange() {
        val spoken = SpokenText("I met NASA today", listOf(PronunciationEdit(6, 10, "Nasa space agency")))
        assertEquals("I met Nasa space agency today", spoken.text)

        assertEquals(0, spoken.sourceOffset(0))
        assertEquals(6, spoken.sourceOffset(6))
        assertEquals(6, spoken.sourceOffset(15))
        assertEquals(10, spoken.sourceOffset(15, end = true))
        assertEquals(6, spoken.sourceOffset(6, end = true))
        assertEquals(10, spoken.sourceOffset(23))
        assertEquals(10, spoken.sourceOffset(23, end = true))
        assertEquals(11, spoken.sourceOffset(24))
        assertEquals(16, spoken.sourceOffset(spoken.text.length))

        assertEquals(6, spoken.spokenOffset(6))
        assertEquals(6, spoken.spokenOffset(8))
        assertEquals(23, spoken.spokenOffset(10))
        assertEquals(spoken.text.length, spoken.spokenOffset(16))
    }

    @Test
    fun saveRuleTrimsAndPrependsNewRules() {
        val dictionary = PronunciationDictionary()
            .saveRule(key, PronunciationScope.BOOK, rule("a", " Lyra ", " Leer-a "))
            .saveRule(key, PronunciationScope.BOOK, rule("b", "Pan", "Pahn"))

        assertEquals(listOf("b", "a"), dictionary.rules(key, PronunciationScope.BOOK).map { it.id })
        assertEquals("Lyra", dictionary.rules(key, PronunciationScope.BOOK).last().written)

        val edited = dictionary.saveRule(key, PronunciationScope.BOOK, rule("a", "Lyra", "Lie-ra"))
        assertEquals(listOf("b", "a"), edited.rules(key, PronunciationScope.BOOK).map { it.id })
        assertEquals("Lie-ra", edited.rules(key, PronunciationScope.BOOK).last().spoken)
    }

    @Test
    fun saveRuleRejectsInvalidText() {
        val empty = PronunciationDictionary()
        assertThrows(PronunciationException::class.java) { empty.saveRule(key, PronunciationScope.BOOK, rule("a", " ", "x")) }
        assertThrows(PronunciationException::class.java) { empty.saveRule(key, PronunciationScope.BOOK, rule("a", "x", "")) }
        assertThrows(PronunciationException::class.java) {
            empty.saveRule(key, PronunciationScope.BOOK, rule("a", "x".repeat(PRONUNCIATION_TEXT_LIMIT + 1), "y"))
        }
        assertThrows(PronunciationException::class.java) { empty.saveRule(key, PronunciationScope.BOOK, rule("a", "a\nb", "c")) }
    }

    @Test
    fun saveRuleRejectsDuplicateSpellingsInTheSameList() {
        val dictionary = PronunciationDictionary()
            .saveRule(key, PronunciationScope.BOOK, rule("exact", "Lyra", "Lie-ra"))
            .saveRule(key, PronunciationScope.BOOK, rule("folded", "pan", "Pahn", matchCase = false))

        assertThrows(PronunciationException::class.java) {
            dictionary.saveRule(key, PronunciationScope.BOOK, rule("dup", "Lyra", "Leer-a"))
        }
        assertThrows(PronunciationException::class.java) {
            dictionary.saveRule(key, PronunciationScope.BOOK, rule("dup", "PAN", "Pan", matchCase = false))
        }
        val lower = dictionary.saveRule(key, PronunciationScope.BOOK, rule("lower", "lyra", "lee-ra"))
        assertEquals(3, lower.rules(key, PronunciationScope.BOOK).size)
        val shared = dictionary.saveRule(key, PronunciationScope.SHARED, rule("shared", "Lyra", "Lie-ra"))
        assertEquals(1, shared.shared.size)
    }

    @Test
    fun saveRuleEnforcesTheRuleLimit() {
        var dictionary = PronunciationDictionary()
        repeat(PRONUNCIATION_RULE_LIMIT) { dictionary = dictionary.saveRule(key, PronunciationScope.SHARED, rule("r$it", "w$it", "s$it")) }
        assertThrows(PronunciationException::class.java) {
            dictionary.saveRule(key, PronunciationScope.SHARED, rule("extra", "extra", "extra spoken"))
        }
        val edited = dictionary.saveRule(key, PronunciationScope.SHARED, rule("r0", "w0", "changed"))
        assertEquals(PRONUNCIATION_RULE_LIMIT, edited.shared.size)
    }

    @Test
    fun deletingASharedRuleClearsItFromEveryBooksDisabledList() {
        val dictionary = PronunciationDictionary()
            .saveRule(key, PronunciationScope.SHARED, rule("shared", "Lyra", "Lie-ra"))
            .setRuleEnabled(key, "shared", false)
            .setRuleEnabled("other", "shared", false)
            .deleteRule(key, PronunciationScope.SHARED, "shared")

        assertTrue(dictionary.shared.isEmpty())
        assertTrue(dictionary.books.values.all { it.disabled.isEmpty() })
    }

    @Test
    fun sanitizedDropsMalformedAndDuplicateRules() {
        val dictionary = PronunciationDictionary(
            shared = listOf(
                rule("ok", "Lyra", "Lie-ra"),
                rule("ok", "Pan", "Pahn"),
                rule("bad id!", "Will", "Wil"),
                rule("spaced", " Iorek", "Yorek"),
                rule("dup", "Lyra", "Leer-a"),
            ),
            books = mapOf(
                key to BookPronunciations(
                    disabled = setOf("ok", "gone"),
                    rules = listOf(rule("ok", "Roger", "Rodger"), rule("own", "Asriel", "Az-ree-el")),
                ),
            ),
        ).sanitized()

        assertEquals(listOf("ok"), dictionary.shared.map { it.id })
        assertEquals(listOf("own"), dictionary.book(key).rules.map { it.id })
        assertEquals(setOf("ok"), dictionary.book(key).disabled)
        assertFalse(dictionary.book(key).disabled.contains("gone"))
    }
}
