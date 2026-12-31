package com.enve.engine.playback

import kotlinx.coroutines.flow.StateFlow

data class LiveCaptionCue(val startMs: Long, val endMs: Long, val text: String)

enum class LiveCaptionPause { BATTERY_SAVER, LOW_BATTERY, HEAT }

sealed interface LiveCaptionsState {
    data object Off : LiveCaptionsState
    data object NeedsModel : LiveCaptionsState
    data class Unavailable(val message: String) : LiveCaptionsState
    data class Active(
        val bookKey: String,
        val cues: List<LiveCaptionCue> = emptyList(),
        val transcribing: Boolean = false,
        val pause: LiveCaptionPause? = null,
    ) : LiveCaptionsState
}

interface LiveCaptionsFacade {
    val state: StateFlow<LiveCaptionsState>

    fun start(bookKey: String)
    fun stop()
}
