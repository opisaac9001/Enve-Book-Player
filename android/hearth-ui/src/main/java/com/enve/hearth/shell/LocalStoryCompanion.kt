package com.enve.hearth.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import com.enve.core.data.model.Book
import com.enve.engine.playback.ReadAloudLyricLine

data class StoryRequest(
    val book: Book,
    val positionMs: Long? = null,
    val lines: List<ReadAloudLyricLine> = emptyList(),
    val onRewind: (() -> Unit)? = null,
)

val LocalStoryCompanion = staticCompositionLocalOf<(@Composable (StoryRequest, () -> Unit) -> Unit)?> { null }

fun Book.needsStoryReminder(now: Long): Boolean =
    !isFinished && lastReadTime > 0 && now - lastReadTime >= 72 * 3_600_000L &&
        (progress > 0f || (epubProgress ?: 0f) > 0f)
