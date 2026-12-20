package com.enve.hearth.detail

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.core.data.model.Book
import com.enve.engine.playback.PlaybackFacade
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import kotlinx.coroutines.launch

@Composable
internal fun PeekModePicker(book: Book, playback: PlaybackFacade) {
    val scope = rememberCoroutineScope()
    val palette = Hearth.palette
    val peeking by remember(book.uniqueKey, playback) { playback.observePeekMode(book) }.collectAsStateWithLifecycle(initialValue = null)
    Column(Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.L)) {
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            listOf("Track", "Peek").forEachIndexed { index, label ->
                val peek = index == 1
                Row(
                    Modifier.weight(1f).selectable(
                        selected = peeking == peek,
                        role = Role.RadioButton,
                        onClick = { scope.launch { playback.setPeekMode(book, peek) } },
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(
                        selected = peeking == peek,
                        onClick = null,
                        modifier = Modifier.padding(Hearth.Spacing.M),
                        colors = RadioButtonDefaults.colors(selectedColor = palette.ember, unselectedColor = palette.textSecondary),
                    )
                    Text(label, style = HearthText.Label, color = palette.text)
                }
            }
        }
        if (peeking == true) {
            Text(
                "Peek keeps your saved place and skips reading history. Bookmarks, notes and highlights still save.",
                style = HearthText.Caption,
                color = palette.textSecondary,
            )
        }
    }
}
