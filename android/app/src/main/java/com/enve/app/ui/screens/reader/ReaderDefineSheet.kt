package com.enve.app.ui.screens.reader

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.app.viewmodel.ReaderDefinition
import com.enve.core.data.model.VocabEntry
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton
import com.enve.hearth.design.hearthDisplay

@Composable
internal fun ReaderDefineSheet(
    definition: ReaderDefinition,
    onSaveWord: () -> Unit,
    onExplainInContext: () -> Unit,
    onKeepDefinition: (String) -> Unit,
    dictionaries: List<String> = emptyList(),
    recentWords: List<VocabEntry> = emptyList(),
    onPractice: ((VocabEntry) -> Unit)? = null,
) {
    val palette = Hearth.palette
    var dictionaryExpanded by rememberSaveable(definition.id) { mutableStateOf(false) }
    var reopenedId by rememberSaveable(definition.id) { mutableStateOf<String?>(null) }
    val hasMeaning = definition.likelyMeaning != null || definition.explanation != null
    val recent = remember(recentWords, definition.term) {
        recentWords.filterNot { it.word.equals(definition.term, ignoreCase = true) }
            .distinctBy { it.word.lowercase() }
            .take(RECENT_TERMS)
    }
    val reopened = recent.firstOrNull { it.id == reopenedId }
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Hearth.Spacing.XL)
            .padding(bottom = Hearth.Spacing.XXL),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.L),
    ) {
        if (reopened != null) {
            RecentWordCard(reopened, onBack = { reopenedId = null }, onPractice = onPractice)
            RecentTerms(recent, reopened.id) { reopenedId = it.id }
            return@Column
        }
        Text(definition.term, style = hearthDisplay(26.sp, FontWeight.SemiBold), color = palette.text)
        LookupSources(definition.language, dictionaries)
        if (!definition.loading) {
            if (definition.sentence.isNotBlank() && definition.sentence != definition.term) {
                Text(definition.sentence, style = hearthDisplay(16.sp), color = palette.textSecondary)
            }
            definition.likelyMeaning?.takeIf { definition.explanation == null }?.let { meaning ->
                Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                    Overline("Likely meaning", color = palette.ember)
                    Text(meaning, style = hearthDisplay(16.sp, FontWeight.Normal), color = palette.text)
                    KeepDefinitionButton(meaning, definition.keptDefinition, onKeepDefinition)
                }
            }
            if (definition.hasContextSentence) {
                ExplainInContextSection(definition, onExplainInContext, onKeepDefinition)
            }
            WordListeningControls(definition.term, definition.sentence, definition.language)
            if (definition.saveError) {
                Text("Couldn’t save the meaning. Try again.", style = HearthText.Caption, color = palette.textSecondary)
            }
            if (definition.savedEntryId != null && definition.keptDefinition == null) {
                Text("Kept in your vocabulary.", style = HearthText.Caption, color = palette.textSecondary)
            } else if (definition.likelyMeaning == null && definition.explanation == null) {
                QuietButton("Save word", onSaveWord)
            }
        }
        when {
            definition.loading -> Box(Modifier.fillMaxWidth().heightIn(min = 96.dp), contentAlignment = Alignment.Center) {
                if (Hearth.eink.suppressAnimations) {
                    Text("Looking up…", style = HearthText.Body, color = palette.textSecondary)
                } else {
                    CircularProgressIndicator(color = palette.ember)
                }
            }
            definition.text.isNullOrBlank() -> Text(
                "No definition found for “${definition.term}”.",
                style = HearthText.Body,
                color = palette.textSecondary,
            )
            else -> {
                if (hasMeaning) {
                    QuietButton(if (dictionaryExpanded) "Hide dictionary meanings" else "Dictionary meanings", onClick = { dictionaryExpanded = !dictionaryExpanded })
                }
                if (!hasMeaning || dictionaryExpanded) {
                    Text(definition.text, style = hearthDisplay(16.sp, FontWeight.Normal), color = palette.text)
                }
            }
        }
        TranslateSection(definition.term, definition.sentence)
        val saved = definition.savedEntryId?.let { id -> recentWords.firstOrNull { it.id == id } }
        if (saved != null && onPractice != null) {
            QuietButton("Practice this word", onClick = { onPractice(saved) })
        }
        if (recent.isNotEmpty()) RecentTerms(recent, null) { reopenedId = it.id }
    }
}

@Composable
private fun LookupSources(language: String?, dictionaries: List<String>) {
    val display = LocalConfiguration.current.locales[0]
    val book = ReaderLookup.languageName(language, display)?.let { "Book language: $it" }
    val source = when (dictionaries.size) {
        0 -> "No dictionary installed on this device"
        1 -> "Dictionary: ${dictionaries.single()}"
        else -> "Dictionaries: ${dictionaries.joinToString(", ")}"
    }
    Text(
        listOfNotNull(book, source).joinToString(" · "),
        style = HearthText.Caption,
        color = Hearth.palette.textSecondary,
    )
}

@Composable
private fun TranslateSection(term: String, sentence: String) {
    val context = LocalContext.current
    val display = LocalConfiguration.current.locales[0]
    val palette = Hearth.palette
    var askWeb by rememberSaveable(term) { mutableStateOf<String?>(null) }
    val word = ReaderLookup.translationText(term)
    val passage = ReaderLookup.translationText(sentence)?.takeIf { it != word }
    if (word == null && passage == null) return
    fun translate(text: String) {
        if (!ReaderLookup.openSystemTranslator(context, text)) askWeb = text
    }
    Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        Overline("Translate")
        Row(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
            word?.let { QuietButton("Word", onClick = { translate(it) }) }
            passage?.let { QuietButton("Sentence", onClick = { translate(it) }) }
        }
        askWeb?.let { text ->
            Text(
                "No translation app is installed. Opening the browser sends this text to Google Translate.",
                style = HearthText.Caption,
                color = palette.textSecondary,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                QuietButton("Open browser", onClick = {
                    askWeb = null
                    ReaderLookup.openInBrowser(context, ReaderLookup.webTranslationUrl(text, display))
                })
                QuietButton("Cancel", onClick = { askWeb = null })
            }
        }
    }
}

@Composable
private fun RecentTerms(words: List<VocabEntry>, selectedId: String?, onOpen: (VocabEntry) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        Overline("Recent in this book")
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
        ) {
            words.forEach { word -> HearthChip(word.word, selected = word.id == selectedId, onClick = { onOpen(word) }) }
        }
    }
}

@Composable
private fun RecentWordCard(word: VocabEntry, onBack: () -> Unit, onPractice: ((VocabEntry) -> Unit)?) {
    val palette = Hearth.palette
    Text(word.word, style = hearthDisplay(26.sp, FontWeight.SemiBold), color = palette.text)
    word.chapterTitle?.takeIf { it.isNotBlank() }?.let {
        Text(it, style = HearthText.Caption, color = palette.textSecondary)
    }
    if (word.sentence.isNotBlank()) {
        Text(word.sentence, style = hearthDisplay(16.sp), color = palette.textSecondary)
    }
    Text(
        word.definitionSnapshot?.takeIf { it.isNotBlank() } ?: "No meaning saved yet.",
        style = hearthDisplay(16.sp, FontWeight.Normal),
        color = palette.text,
    )
    word.userNote?.takeIf { it.isNotBlank() }?.let {
        Text("Note: $it", style = HearthText.Body, color = palette.text)
    }
    WordListeningControls(word.word, word.sentence, word.sourceLanguage)
    Row(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        QuietButton("Back to this lookup", onClick = onBack)
        onPractice?.let { practice -> QuietButton("Practice", onClick = { practice(word) }) }
    }
}

private const val RECENT_TERMS = 8

@Composable
private fun ExplainInContextSection(
    definition: ReaderDefinition,
    onExplain: () -> Unit,
    onKeep: (String) -> Unit,
) {
    val palette = Hearth.palette
    when {
        definition.explaining -> Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
            if (Hearth.eink.suppressAnimations) {
                Text("Explaining…", style = HearthText.Body, color = palette.textSecondary)
            } else {
                CircularProgressIndicator(color = palette.ember)
            }
        }
        definition.explanation != null -> Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
            Overline("In this sentence", color = palette.ember)
            Text(definition.explanation, style = hearthDisplay(16.sp, FontWeight.Normal), color = palette.text)
            definition.explanationEngine?.let {
                Text("From $it.", style = HearthText.Caption, color = palette.textSecondary)
            }
            KeepDefinitionButton(definition.explanation, definition.keptDefinition, onKeep)
        }
        definition.explainError != null -> Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
            Text(definition.explainError, style = HearthText.Body, color = palette.textSecondary)
            QuietButton("Try again", onExplain)
        }
        else -> QuietButton("Explain in context", onExplain)
    }
}

@Composable
private fun KeepDefinitionButton(gloss: String, kept: String?, onKeep: (String) -> Unit) {
    if (kept == gloss) {
        Text("Saved to this word's card.", style = HearthText.Caption, color = Hearth.palette.textSecondary)
    } else {
        QuietButton("Save meaning", onClick = { onKeep(gloss) })
    }
}
