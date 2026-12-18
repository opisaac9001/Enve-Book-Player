package com.enve.app.data.vocab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContextualDefinitionTest {
    private val river = "The sloping edge of a river."
    private val finance = "A business where customers borrow money."

    @Test
    fun distinguishesSensesOfTheSameWord() {
        val html = "<i>noun</i><br><ol><li>$finance</li><li>$river</li></ol>"
        val gloss = DefinitionLookupService.dictionaryText(html)
        assertEquals(river, ContextualDefinition.suggest("bank", "We moored the boat by the river bank.", gloss))
        assertEquals(finance, ContextualDefinition.suggest("bank", "They went to the bank to borrow money.", gloss))
        assertNull(ContextualDefinition.suggest("bank", "She saw the bank.", gloss))
    }

    @Test
    fun keepsTheSelectionWhenBoundingLongSentences() {
        val sentence = "along the water ".repeat(100) + "the river bank was steep."
        val excerpt = ContextualDefinition.excerpt("bank", sentence)
        assertEquals(600, excerpt?.length)
        assertEquals(true, excerpt?.endsWith("the river bank was steep."))
        assertNull(ContextualDefinition.excerpt("bank", "“BANK!”"))
        assertNull(ContextualDefinition.excerpt("port", "A quiet river bank"))
    }

    @Test
    fun declinesTiesAndMissingContext() {
        val gloss = "$finance\n$river"
        for (sentence in listOf("bank", "Past the bank were a river and a business.", "The river flows east.")) {
            assertNull(ContextualDefinition.suggest("bank", sentence, gloss))
        }
        assertNull(ContextualDefinition.suggest("bank", "The river bank", "$river\n$river"))
        assertNull(ContextualDefinition.suggest("bank", "The river bank", null))
    }
}
