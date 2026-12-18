package com.enve.app.ui.screens

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.enve.core.data.model.VocabEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

internal fun vocabularyExport(entries: List<VocabEntry>, titles: Map<String, String>): String {
    fun escape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("#", "&#35;").replace('\t', ' ').lines().joinToString("<br>")

    return buildString {
        appendLine("#separator:tab")
        appendLine("#html:true")
        appendLine("#columns:Front\tBack")
        val groups = entries.groupBy { card ->
            val language = card.sourceLanguage?.trim()?.lowercase().orEmpty()
            card.word.lowercase() to language
        }
        for ((key, cards) in groups.toSortedMap(compareBy({ it.first }, { it.second }))) {
            val language = key.second
            append(escape(cards.first().word))
            if (language.isNotEmpty()) append(" [" + escape(language) + "]")
            append('\t')
            appendLine(cards.joinToString("<hr>") { card ->
                val source = listOfNotNull(titles[card.bookStableId], card.chapterTitle).joinToString(" · ")
                listOfNotNull(card.definitionSnapshot, card.sentence, card.userNote, source)
                    .filter { it.isNotEmpty() }.joinToString("<br>") { escape(it) }
            })
        }
    }
}

@Composable
internal fun VocabularyExportButton(entries: List<VocabEntry>, titles: Map<String, String>) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException()
                    stream.bufferedWriter().use { it.write(vocabularyExport(entries, titles)) }
                }
            } catch (_: IOException) {
                Toast.makeText(context, "Couldn’t save vocabulary", Toast.LENGTH_LONG).show()
            } catch (_: SecurityException) {
                Toast.makeText(context, "Can’t write to this location", Toast.LENGTH_LONG).show()
            }
        }
    }
    VocabQuietButton("Export for Anki", onClick = { launcher.launch("Enve Vocabulary.txt") }, enabled = entries.isNotEmpty())
}
