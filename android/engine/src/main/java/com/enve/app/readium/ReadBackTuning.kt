package com.enve.app.readium

import kotlinx.serialization.Serializable

const val SYSTEM_SPEECH_ENGINE = "system"
const val MIN_READ_BACK_SPEED = 0.5f
const val MAX_READ_BACK_SPEED = 3f
const val MAX_SPEECH_PAUSE_MS = 2_000
const val MAX_NARRATOR_BUFFER = 4
private const val MAX_ENGINE_SPEEDS = 32

@Serializable
data class ReadBackTuning(
    val speeds: Map<String, Float> = emptyMap(),
    val sentencePauseMs: Int = 0,
    val ellipsisPauseMs: Int = 0,
    val narratorBuffer: Int = 1,
    val preservesPitch: Boolean = true,
    val speechCues: SpeechCues = SpeechCues(),
) {
    val pauses: SpeechPauses get() = SpeechPauses(sentencePauseMs.toLong(), ellipsisPauseMs.toLong())

    fun speed(engine: String): Float? = speeds[engine]

    fun withSpeed(engine: String, speed: Float): ReadBackTuning =
        copy(speeds = speeds + (engine to speed.coerceIn(MIN_READ_BACK_SPEED, MAX_READ_BACK_SPEED)))

    fun rememberingSpeed(engine: String, speed: Float): ReadBackTuning =
        if (engine in speeds) this else withSpeed(engine, speed)

    fun sanitized(): ReadBackTuning = ReadBackTuning(
        speeds = speeds.entries.filter { it.key.isNotBlank() && it.value.isFinite() }.take(MAX_ENGINE_SPEEDS)
            .associate { it.key to it.value.coerceIn(MIN_READ_BACK_SPEED, MAX_READ_BACK_SPEED) },
        sentencePauseMs = sentencePauseMs.coerceIn(0, MAX_SPEECH_PAUSE_MS),
        ellipsisPauseMs = ellipsisPauseMs.coerceIn(0, MAX_SPEECH_PAUSE_MS),
        narratorBuffer = narratorBuffer.coerceIn(1, MAX_NARRATOR_BUFFER),
        preservesPitch = preservesPitch,
        speechCues = speechCues.sanitized(),
    )
}
