package com.enve.app.webimport

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText

internal object WebStoryChapterSelection {
    fun range(from: String, to: String, count: Int): IntRange? {
        val first = from.trim().toIntOrNull() ?: return null
        val last = to.trim().toIntOrNull() ?: return null
        return if (first in 1..last && last <= count) (first - 1)..(last - 1) else null
    }

    fun isPartial(range: IntRange, count: Int): Boolean = range != 0 until count
}

@Composable
internal fun ChapterRangeFields(
    chapters: List<WebStoryChapterRef>,
    from: String,
    to: String,
    onFrom: (String) -> Unit,
    onTo: (String) -> Unit,
) {
    val palette = Hearth.palette
    val numeric = KeyboardOptions(keyboardType = KeyboardType.Number)
    Row(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        ImportTextField("From chapter", from, { onFrom(it.filter(Char::isDigit).take(5)) }, Modifier.weight(1f), keyboardOptions = numeric)
        ImportTextField("To chapter", to, { onTo(it.filter(Char::isDigit).take(5)) }, Modifier.weight(1f), keyboardOptions = numeric)
    }
    val range = WebStoryChapterSelection.range(from, to, chapters.size)
    if (range == null) {
        ImportErrorText("Choose chapters between 1 and ${chapters.size}, with the first no later than the last.")
    } else {
        Text(
            "${chapters[range.first].title} → ${chapters[range.last].title}",
            style = HearthText.Caption,
            color = palette.textSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (WebStoryChapterSelection.isPartial(range, chapters.size)) {
            Text(
                "A partial import is saved as a snapshot and isn't followed for new chapters.",
                style = HearthText.Caption,
                color = palette.textSecondary,
            )
        }
    }
}
