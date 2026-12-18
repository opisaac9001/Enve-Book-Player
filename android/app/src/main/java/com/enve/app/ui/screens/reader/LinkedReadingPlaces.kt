package com.enve.app.ui.screens.reader

import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.enve.app.data.reader.ReaderPlace
import com.enve.app.ui.screens.ReaderHardwareKeyPolicy
import com.enve.app.ui.screens.ReaderPlaceKeyCommand
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

enum class LinkedJump { HELD_PLACE, LIVE_AUDIO }

data class LinkedDestination(val chapter: String, val edition: String)

sealed interface LinkedPlaceOutcome {
    data object Save : LinkedPlaceOutcome
    data class Preview(val jump: LinkedJump) : LinkedPlaceOutcome
    data class Apply(val jump: LinkedJump) : LinkedPlaceOutcome
    data object Dismiss : LinkedPlaceOutcome
    data class Unavailable(val message: String) : LinkedPlaceOutcome
}

class ReaderPlaceCommands {
    private val emitted = MutableSharedFlow<ReaderPlaceKeyCommand>(extraBufferCapacity = 8)
    val commands: SharedFlow<ReaderPlaceKeyCommand> = emitted.asSharedFlow()

    @Volatile var previewPending: Boolean = false

    fun dispatch(event: KeyEvent): Boolean {
        val command = ReaderHardwareKeyPolicy.placeCommandFor(event.keyCode, previewPending) ?: return false
        if (ReaderHardwareKeyPolicy.shouldTriggerTurn(event.action, event.repeatCount)) emitted.tryEmit(command)
        return true
    }
}

object LinkedPlaceRouting {
    fun route(
        command: ReaderPlaceKeyCommand,
        pending: LinkedJump?,
        liveActive: Boolean,
        following: Boolean,
        hasHeldPlace: Boolean,
    ): LinkedPlaceOutcome = when (command) {
        ReaderPlaceKeyCommand.SAVE_PLACE -> LinkedPlaceOutcome.Save
        ReaderPlaceKeyCommand.RETURN_TO_PLACE -> when {
            !hasHeldPlace -> LinkedPlaceOutcome.Unavailable("No saved place yet. Press X to save this one.")
            !liveActive || pending == LinkedJump.HELD_PLACE -> LinkedPlaceOutcome.Apply(LinkedJump.HELD_PLACE)
            else -> LinkedPlaceOutcome.Preview(LinkedJump.HELD_PLACE)
        }
        ReaderPlaceKeyCommand.CATCH_UP_TO_AUDIO -> when {
            !liveActive -> LinkedPlaceOutcome.Unavailable("Read along isn't following a linked audiobook.")
            following -> LinkedPlaceOutcome.Unavailable("Already following the audiobook.")
            pending == LinkedJump.LIVE_AUDIO -> LinkedPlaceOutcome.Apply(LinkedJump.LIVE_AUDIO)
            else -> LinkedPlaceOutcome.Preview(LinkedJump.LIVE_AUDIO)
        }
        ReaderPlaceKeyCommand.CONFIRM -> pending?.let { LinkedPlaceOutcome.Apply(it) } ?: LinkedPlaceOutcome.Dismiss
        ReaderPlaceKeyCommand.CANCEL -> LinkedPlaceOutcome.Dismiss
    }

    fun destination(jump: LinkedJump, heldPlace: ReaderPlace?, liveChapter: String): LinkedDestination = when (jump) {
        LinkedJump.HELD_PLACE -> LinkedDestination(
            chapter = heldPlace?.let(::pinTitle) ?: "Saved place",
            edition = "Ebook · your saved place",
        )
        LinkedJump.LIVE_AUDIO -> LinkedDestination(
            chapter = liveChapter.ifBlank { "Current narration" },
            edition = "Audiobook · live narration",
        )
    }

    fun nextLiveChapter(previous: String, liveActive: Boolean, following: Boolean, section: String): String = when {
        !liveActive -> ""
        following && section.isNotBlank() -> section
        else -> previous
    }
}

@Composable
internal fun rememberLiveNarrationChapter(liveActive: Boolean, following: Boolean, section: String): String {
    var chapter by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(liveActive, following, section) {
        chapter = LinkedPlaceRouting.nextLiveChapter(chapter, liveActive, following, section)
    }
    return chapter
}
