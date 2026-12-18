package com.enve.app.ui.screens.reader

import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import java.util.Locale

@Composable
internal fun WordListeningControls(word: String, sentence: String, language: String?) {
    val context = LocalContext.current
    var ready by remember { mutableStateOf(false) }
    var speaker by remember { mutableStateOf<TextToSpeech?>(null) }
    DisposableEffect(context) {
        val engine = TextToSpeech(context.applicationContext) { ready = it == TextToSpeech.SUCCESS }
        speaker = engine
        onDispose {
            engine.stop()
            engine.shutdown()
        }
    }
    DisposableEffect(word, sentence) {
        onDispose { speaker?.stop() }
    }

    fun pronounce(text: String) {
        val engine = speaker ?: return
        val locale = language?.let(Locale::forLanguageTag) ?: Locale.getDefault()
        if (engine.setLanguage(locale) < TextToSpeech.LANG_AVAILABLE ||
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "vocabulary") == TextToSpeech.ERROR
        ) {
            Toast.makeText(context, "No voice available for this language", Toast.LENGTH_SHORT).show()
        }
    }

    FlowRow {
        if (ready) {
            TextButton(onClick = { pronounce(word) }) {
                Text("Hear word", style = HearthText.Label, color = Hearth.palette.ember)
            }
            if (sentence.isNotBlank() && sentence != word) {
                TextButton(onClick = { pronounce(sentence) }) {
                    Text("Hear sentence", style = HearthText.Label, color = Hearth.palette.ember)
                }
            }
        }
        ReaderLookup.translationText(sentence.ifBlank { word })?.let { text ->
            TextButton(onClick = {
                if (!ReaderLookup.openSystemTranslator(context, text)) {
                    Toast.makeText(context, "No translation app installed", Toast.LENGTH_SHORT).show()
                }
            }) {
                Text("Translate", style = HearthText.Label, color = Hearth.palette.ember)
            }
        }
    }
}
