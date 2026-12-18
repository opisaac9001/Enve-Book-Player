package com.enve.app.insights

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.app.data.insights.InsightBook
import com.enve.app.data.insights.InsightLexicon
import com.enve.app.profiles.ProfileRuntimeComponent
import com.enve.app.ui.screens.VocabStudyScreen
import com.enve.app.ui.screens.VocabularyTheme
import com.enve.app.viewmodel.VocabSelection
import com.enve.core.data.model.VocabEntry
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.hearthDisplay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val CLOUD_SIZE = 40

@Composable
internal fun InsightWords(
    current: InsightBook,
    books: List<InsightBook>,
    lexicon: InsightLexicon,
    component: ProfileRuntimeComponent,
    initialTerm: String?,
    onBack: () -> Unit,
) {
    val library = remember(current, books) { (listOf(current) + books).distinctBy { it.id } }
    val language = current.analysis.language
    val titles = remember(library) { library.associate { it.book.id to it.book.title } }

    val catalog by produceState<InsightWordCatalog?>(null, library, lexicon) {
        value = null
        value = withContext(Dispatchers.Default) {
            buildInsightWordCatalog(
                currentId = current.id,
                sources = library.map {
                    InsightWordSource(it.id, it.book.title, it.analysis.words, it.analysis.counts, it.analysis.forms)
                },
                zipf = lexicon::zipf,
                isCommon = lexicon::isCommon,
            )
        }
    }

    val vocabRepository = remember(component) { component.vocabRepository() }
    val entries by vocabRepository.all.collectAsStateWithLifecycle(emptyList())
    val vocabByWord = remember(entries) { entries.groupBy { it.word.trim().lowercase() } }

    var selected by rememberSaveable { mutableStateOf(initialTerm?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }) }
    var openedFromList by rememberSaveable { mutableStateOf(false) }
    var study by remember { mutableStateOf<Set<String>?>(null) }

    val closeDetail = {
        if (openedFromList) {
            selected = null
            openedFromList = false
        } else {
            onBack()
        }
    }

    BackHandler(enabled = study != null || selected != null) {
        if (study != null) study = null else closeDetail()
    }

    val studyIds = study
    val word = selected
    val loaded = catalog
    when {
        studyIds != null -> VocabularyTheme {
            VocabStudyScreen(onBack = { study = null }, selection = VocabSelection(entryIds = studyIds))
        }
        loaded == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        }
        word != null -> InsightWordProfile(
            word = word,
            catalog = loaded,
            current = current,
            lexicon = lexicon,
            saved = vocabByWord[word].orEmpty(),
            component = component,
            onOpenWord = {
                selected = it
                openedFromList = true
            },
            onStudy = { study = it },
            onBack = closeDetail,
        )
        else -> WordExplorer(
            current = current,
            catalog = loaded,
            lexicon = lexicon,
            component = component,
            entries = entries,
            vocabByWord = vocabByWord,
            language = language,
            titles = titles,
            onOpen = {
                selected = it
                openedFromList = true
            },
            onStudy = { study = it },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WordExplorer(
    current: InsightBook,
    catalog: InsightWordCatalog,
    lexicon: InsightLexicon,
    component: ProfileRuntimeComponent,
    entries: List<VocabEntry>,
    vocabByWord: Map<String, List<VocabEntry>>,
    language: String,
    titles: Map<String, String>,
    onOpen: (String) -> Unit,
    onStudy: (Set<String>) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var tab by rememberSaveable { mutableStateOf(InsightWordTab.FREQUENT) }
    var sort by rememberSaveable { mutableStateOf(InsightWordSort.COUNT) }
    var text by rememberSaveable { mutableStateOf("") }
    var hideCommon by rememberSaveable { mutableStateOf(true) }
    var dictionaryOnly by rememberSaveable { mutableStateOf(false) }

    val dictionaryStore = remember(component) { component.installedDictionariesStore() }
    val dictionaries by dictionaryStore.dictionaries.collectAsStateWithLifecycle()
    val dictionaryActive = dictionaryOnly && dictionaries.isNotEmpty()

    val dictionaryWords by produceState<Set<String>?>(null, catalog, dictionaryActive, dictionaries) {
        value = null
        if (!dictionaryActive) return@produceState
        value = withContext(Dispatchers.IO) {
            catalog.libraryWords.mapNotNullTo(HashSet()) { stat ->
                ensureActive()
                stat.word.takeIf { dictionaryStore.contains(it) }
            }
        }
    }

    val query = InsightWordQuery(tab, sort, text, hideCommon, dictionaryWords.takeIf { dictionaryActive })
    val waitingForDictionary = dictionaryActive && dictionaryWords == null
    val words by produceState<List<InsightWordStat>?>(null, catalog, query, waitingForDictionary) {
        if (waitingForDictionary) {
            value = null
            return@produceState
        }
        value = withContext(Dispatchers.Default) { catalog.select(query) }
    }
    val cloud = remember(words) { words?.let { catalog.cloud(it, CLOUD_SIZE) }.orEmpty() }

    val collections by produceState(emptyList<InsightStudyCollection>(), entries, language, titles, lexicon) {
        value = withContext(Dispatchers.Default) {
            insightStudyCollections(entries, language, titles, lexicon::zipf, lexicon.supported, System.currentTimeMillis())
        }
    }

    val tabs = InsightWordTab.entries.filter { lexicon.supported || it != InsightWordTab.RARE }
    val sorts = InsightWordSort.entries.filter {
        (lexicon.supported || it != InsightWordSort.FREQUENCY) &&
            (tab != InsightWordTab.LIBRARY || it != InsightWordSort.LIFT)
    }
    val bookEntries = remember(entries, current.book.id) { entries.filter { it.bookStableId == current.book.id } }
    val onceOnly = remember(catalog) { catalog.bookWords.count { it.count == 1 && it.books == 1 } }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "summary") {
            InsightCard(title = "Vocabulary") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    SummaryFigure("Distinct", catalog.bookWords.size.toString())
                    SummaryFigure("Once only", onceOnly.toString())
                    SummaryFigure("Saved", bookEntries.size.toString())
                    SummaryFigure("Learned", bookEntries.count { it.isMastered }.toString())
                }
                if (bookEntries.isNotEmpty()) {
                    LinearProgressIndicator(
                        progress = { bookEntries.count { it.isMastered }.toFloat() / bookEntries.size },
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        color = colors.primary,
                        trackColor = colors.surfaceVariant,
                    )
                }
            }
        }

        if (collections.isNotEmpty()) {
            item(key = "collections") {
                InsightCard(title = "Study collections") {
                    collections.forEach { collection ->
                        CollectionRow(collection, onStudy)
                    }
                }
            }
        }

        item(key = "controls") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    placeholder = { Text("Search words and forms", style = HearthText.Body) },
                    textStyle = HearthText.Body,
                )
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    tabs.forEach { option ->
                        FilterChip(
                            selected = tab == option,
                            onClick = {
                                tab = option
                                if (option == InsightWordTab.LIBRARY && sort == InsightWordSort.LIFT) sort = InsightWordSort.COUNT
                            },
                            label = { Text(option.label, style = HearthText.Caption) },
                        )
                    }
                }
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Overline("Sort", color = colors.onSurfaceVariant)
                    sorts.forEach { option ->
                        FilterChip(
                            selected = sort == option,
                            onClick = { sort = option },
                            label = { Text(option.label, style = HearthText.Caption) },
                        )
                    }
                }
                ToggleRow("Hide common words", hideCommon) { hideCommon = it }
                if (dictionaries.isNotEmpty()) {
                    ToggleRow("Only words in installed dictionaries", dictionaryOnly) { dictionaryOnly = it }
                }
                if (tab == InsightWordTab.RARE) {
                    Text(
                        "Words under Zipf ${formatInsightNumber(INSIGHT_RARE_ZIPF, 0)} in everyday ${insightLanguageName(current.analysis.language)}.",
                        style = HearthText.Caption,
                        color = colors.onSurfaceVariant,
                    )
                }
                if (tab == InsightWordTab.DISTINCTIVE) {
                    Text(
                        "Used at least ${formatInsightNumber(INSIGHT_DISTINCTIVE_LIFT, 0)}× more here than across your other books.",
                        style = HearthText.Caption,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }

        if (cloud.isNotEmpty()) {
            item(key = "cloud") {
                InsightCard(title = "Word cloud") {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        cloud.forEach { (stat, weight) ->
                            Text(
                                stat.word,
                                style = hearthDisplay((13 + weight * 17).sp),
                                color = if (weight > 0.5f) colors.primary else colors.onSurface.copy(alpha = 0.55f + weight * 0.45f),
                                modifier = Modifier.clickable { onOpen(stat.word) },
                            )
                        }
                    }
                }
            }
        }

        val list = words
        if (list == null) {
            item(key = "loading") {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = colors.primary)
                }
            }
        } else {
            item(key = "count") {
                Overline(
                    if (list.size == 1) "1 word" else "${list.size} words",
                    color = colors.onSurfaceVariant,
                )
            }
            if (list.isEmpty()) {
                item(key = "empty") {
                    Text("No words match.", style = HearthText.Body, color = colors.onSurfaceVariant)
                }
            }
            items(list, key = { "word:${it.word}" }) { stat ->
                val saved = vocabByWord[stat.word].orEmpty()
                WordRow(
                    stat = stat,
                    library = tab == InsightWordTab.LIBRARY,
                    saved = saved.isNotEmpty(),
                    learned = saved.isNotEmpty() && saved.all { it.isMastered },
                    onClick = { onOpen(stat.word) },
                )
            }
        }
        item(key = "bottom") { Box(Modifier.navigationBarsPadding()) }
    }
}

@Composable
private fun SummaryFigure(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = hearthDisplay(22.sp), color = MaterialTheme.colorScheme.onSurface)
        Text(label, style = HearthText.Caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = HearthText.Label, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun CollectionRow(collection: InsightStudyCollection, onStudy: (Set<String>) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val remaining = collection.entryIds.size - collection.learned
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                "${collection.kind.label} · ${collection.title}",
                style = HearthText.Label,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "${collection.entryIds.size} saved · ${collection.due} due · ${collection.learned} learned",
                style = HearthText.Caption,
                color = colors.onSurfaceVariant,
            )
        }
        TextButton(onClick = { onStudy(collection.entryIds) }, enabled = remaining > 0) {
            Text("Study", style = HearthText.Label)
        }
    }
}

@Composable
private fun WordRow(
    stat: InsightWordStat,
    library: Boolean,
    saved: Boolean,
    learned: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val details = buildList {
        add(if (stat.count == 1) "1 use" else "${stat.count} uses")
        add("${formatInsightNumber(stat.perTenK, 1)} per 10k")
        stat.zipf?.let { add("Zipf ${formatInsightNumber(it, 1)}") }
        if (library) add(if (stat.books == 1) "1 book" else "${stat.books} books")
        else stat.lift?.let { add("lift ${formatInsightNumber(it, 1)}×") }
    }.joinToString(" · ")
    Column {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stat.word, style = HearthText.Label, color = colors.onSurface)
                Text(details, style = HearthText.Caption, color = colors.onSurfaceVariant)
            }
            when {
                learned -> Icon(Icons.Filled.CheckCircle, contentDescription = "Learned", tint = colors.primary)
                saved -> Icon(Icons.Filled.Bookmark, contentDescription = "Saved", tint = colors.primary)
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
    }
}
