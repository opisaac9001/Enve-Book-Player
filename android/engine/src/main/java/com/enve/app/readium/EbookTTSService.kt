package com.enve.app.readium

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.enve.app.readium.narrator.NarratorAudio
import com.enve.app.readium.pronunciation.SpokenText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.html.cssSelector

data class EbookTTSParagraph(
    val text: String,
    val locator: Locator? = null,
    val literal: Boolean = false,
    val selector: String? = locator?.locations?.cssSelector,
    val endsBox: Boolean = true,
    val box: String? = SpeechCues.box(selector),
    val singleBreak: Boolean? = null,
)

data class SpeechPauses(val sentenceMs: Long = 0, val ellipsisMs: Long = 0) {
    val active: Boolean get() = sentenceMs > 0 || ellipsisMs > 0
}

data class EbookTTSState(
    val active: Boolean = false,
    val playing: Boolean = false,
    val preparing: Boolean = false,
    val paragraph: Int = 0,
    val spoken: Locator? = null,
    val passage: String = "",
    val sleep: ReadBackSleep? = null,
    val failure: String? = null,
)

class EbookTTSService(
    private val scope: CoroutineScope,
    private val speak: (String, String) -> Boolean,
    private val stopSpeech: () -> Unit,
    private val onNavigate: (Locator) -> Unit,
    private val onFailure: (String) -> Unit,
    var maxInputLength: Int = 4_000,
    private val prepareSpeech: (String) -> Unit = {},
    private val pauseSpeech: () -> Boolean = { false },
    private val resumeSpeech: () -> Boolean = { false },
    private val startTimeoutMs: () -> Long? = { null },
    private val pronounce: (String) -> SpokenText = { SpokenText(it) },
) {
    var pauses = SpeechPauses()
    var speechCues = SpeechCues()
    private var cues = ArrayDeque<SpeechCues.Cue>()
    private var speakingCue = false
    var prepareAhead = 1
        set(value) { field = value.coerceAtLeast(1) }
    private val _state = MutableStateFlow(EbookTTSState())
    val state = _state.asStateFlow()
    private val history = mutableListOf<EbookTTSParagraph>()
    private var speech: SpokenText? = null
    private var speechIndex = -1
    private var nextParagraph: (suspend () -> EbookTTSParagraph?)? = null
    private var contentJob: Job? = null
    private var pauseJob: Job? = null
    private var startTimer: Job? = null
    private var generation = 0L
    private var sequence = 0L
    private var ready = false
    private var index = 0
    private var offset = 0
    private var spokenOffset = 0
    private var spokenLength = 0
    private var utteranceId: String? = null
    private var needsNext = false
    private var exhausted = false
    private var held = false
    private var automaticAdvance = false

    fun setSleep(sleep: ReadBackSleep?) {
        if (!_state.value.active) return
        _state.value = _state.value.copy(sleep = sleep)
    }

    fun setReady(ready: Boolean) {
        this.ready = ready
        if (ready && _state.value.playing && utteranceId == null && !needsNext) speakCurrent()
    }

    fun start(nextParagraph: suspend () -> EbookTTSParagraph?) {
        stop()
        this.nextParagraph = nextParagraph
        _state.value = EbookTTSState(active = true, playing = true, preparing = true)
        loadNext()
    }

    fun pause() {
        if (!_state.value.active) return
        if (!held) {
            if (utteranceId != null && pauseSpeech()) held = true else interrupt()
        }
        _state.value = _state.value.copy(playing = false, preparing = false)
    }

    fun resume() {
        if (!_state.value.active || _state.value.playing) return
        _state.value = _state.value.copy(playing = true, preparing = true, failure = null)
        if (held) {
            held = false
            if (resumeSpeech()) return
            interrupt()
        }
        if (needsNext) {
            if (contentJob?.isActive != true) loadNext()
        } else {
            speakCurrent()
        }
    }

    fun restart() {
        if (held) {
            interrupt()
            return
        }
        if (!_state.value.playing) return
        interrupt()
        if (!needsNext) speakCurrent()
    }

    fun refreshPronunciations() {
        val current = speech?.takeIf { speechIndex == index }
        speech = null
        speechIndex = -1
        if (!_state.value.active || needsNext || current == null) return
        offset = speechAt(index).spokenOffset(current.sourceOffset(offset))
        restart()
    }

    fun narrationParagraph(): Locator? = history.getOrNull(index)?.takeUnless { it.literal }?.locator

    fun narrationAnchor(): Locator? {
        val paragraph = history.getOrNull(index)?.takeUnless { it.literal } ?: return null
        val base = paragraph.locator ?: return null
        val text = paragraph.text
        val cursor = speechAt(index).sourceOffset(offset).coerceIn(0, text.length)
        val first = text.lastIndexOfAny(charArrayOf('.', '!', '?', '。', '！', '？'), cursor - 1) + 1
        val last = text.indexOfAny(charArrayOf('.', '!', '?', '。', '！', '？'), cursor).let { if (it < 0) text.length else it + 1 }
        val quote = text.substring(first, last).trim().takeIf(String::isNotEmpty) ?: return null
        return base.copy(text = Locator.Text(
            before = (base.text.before.orEmpty() + text.take(first)).takeLast(SPOKEN_CONTEXT),
            highlight = quote,
            after = (text.drop(last) + base.text.after.orEmpty()).take(SPOKEN_CONTEXT),
        ))
    }

    fun previous() {
        if (!_state.value.active || history.isEmpty()) return
        interrupt()
        speech = null
        if (needsNext) needsNext = false else index = (index - 1).coerceAtLeast(0)
        offset = 0
        _state.value = _state.value.copy(paragraph = index)
        if (_state.value.playing) speakCurrent()
    }

    fun next() = advance(automatic = false)

    private fun advance(automatic: Boolean) {
        if (!_state.value.active || (needsNext && contentJob?.isActive == true)) return
        interrupt()
        offset = 0
        automaticAdvance = automatic
        if (index < history.lastIndex) {
            index += 1
            _state.value = _state.value.copy(paragraph = index)
            if (sleepsBetween(history[index - 1], history[index])) return
            if (_state.value.playing) speakCurrent()
        } else {
            loadNext()
        }
    }

    private fun sleepsBetween(from: EbookTTSParagraph?, to: EbookTTSParagraph): Boolean {
        val sleep = _state.value.sleep as? ReadBackSleep.Chapters ?: return false
        if (!automaticAdvance || !from.startsNewChapter(to)) return false
        if (sleep.remaining > 1) {
            _state.value = _state.value.copy(sleep = ReadBackSleep.Chapters(sleep.remaining - 1))
            return false
        }
        sleepNow()
        return true
    }

    private fun sleepNow() {
        _state.value = _state.value.copy(sleep = null)
        pause()
    }

    fun stop() {
        generation += 1
        contentJob?.cancel()
        contentJob = null
        interrupt()
        nextParagraph = null
        history.clear()
        speech = null
        speechIndex = -1
        cues.clear()
        index = 0
        offset = 0
        needsNext = false
        exhausted = false
        _state.value = EbookTTSState()
    }

    fun onStart(id: String?) {
        if (id == null || id != utteranceId) return
        startTimer?.cancel()
        if (speakingCue) return
        val paragraph = history.getOrNull(index)
        if (paragraph == null) {
            _state.value = _state.value.copy(preparing = false, spoken = null, passage = "")
            return
        }
        val spoken = speechAt(index)
        val start = spoken.sourceOffset(spokenOffset)
        _state.value = _state.value.copy(
            preparing = false,
            spoken = paragraph.spokenWord(start),
            passage = paragraph.text.substring(start, spoken.sourceOffset(spokenOffset + spokenLength, end = true)).trim(),
        )
        paragraph.locator?.let(onNavigate)
    }

    fun onRangeStart(id: String?, start: Int) {
        if (id == null || id != utteranceId || speakingCue || start !in 0 until spokenLength) return
        startTimer?.cancel()
        offset = spokenOffset + start
        val paragraph = history.getOrNull(index) ?: return
        paragraph.spokenWord(speechAt(index).sourceOffset(offset))?.let { _state.value = _state.value.copy(spoken = it) }
    }

    fun onDone(id: String?) {
        if (id == null || id != utteranceId) return
        startTimer?.cancel()
        utteranceId = null
        if (speakingCue) {
            speakingCue = false
            cues.removeFirst()
            continueAfter(speechAt(index).text)
            return
        }
        offset = spokenOffset + spokenLength
        val text = speechAt(index).text
        val pause = pauseAfter(text, offset)
        if (pause <= 0) {
            continueAfter(text)
            return
        }
        waitForPause(pause, text)
    }

    private fun waitForPause(pause: Long, text: String) {
        pauseJob = scope.launch {
            delay(pause)
            pauseJob = null
            if (_state.value.playing && utteranceId == null) continueAfter(text)
        }
    }

    private fun continueAfter(text: String) {
        when {
            offset < text.length || cues.isNotEmpty() -> speakCurrent()
            _state.value.sleep == ReadBackSleep.Paragraph -> sleepNow()
            else -> advance(automatic = true)
        }
    }

    fun onError(id: String?) {
        if (id == null || id != utteranceId) return
        fail("Couldn't speak this passage. You can try another voice or resume.")
    }

    private fun interrupt() {
        startTimer?.cancel()
        pauseJob?.cancel()
        pauseJob = null
        held = false
        speakingCue = false
        utteranceId = null
        stopSpeech()
    }

    private fun requestSpeech(text: String, id: String): Boolean {
        startTimer?.cancel()
        startTimer = startTimeoutMs()?.let { timeout ->
            scope.launch {
                delay(timeout)
                if (utteranceId == id && _state.value.playing) {
                    fail("The device voice didn't start. Resume or choose another voice.")
                }
            }
        }
        return speak(text, id)
    }

    private fun speakCurrent() {
        if (!_state.value.playing) return
        if (!ready) {
            _state.value = _state.value.copy(preparing = true)
            return
        }
        if (history.getOrNull(index) == null || pauseJob != null) return
        val text = speechAt(index).text
        while (cues.firstOrNull()?.let { it.offset < offset } == true) cues.removeFirst()
        val cue = cues.firstOrNull()?.takeIf { it.offset == offset }
        if (cue != null) {
            if (cue.pauseMs > 0) {
                cues.removeFirst()
                waitForPause(cue.pauseMs.toLong(), text)
            } else {
                speakingCue = true
                val id = "enve-cue-${++sequence}"
                utteranceId = id
                if (!requestSpeech(cue.phrase, id)) onError(id)
            }
            return
        }
        if (offset >= text.length) {
            advance(automatic = true)
            return
        }
        val end = chunkEnd(text, offset)
        spokenOffset = offset
        spokenLength = end - offset
        val id = "enve-tts-${++sequence}"
        utteranceId = id
        _state.value = _state.value.copy(preparing = true)
        if (!requestSpeech(text.substring(offset, end), id)) {
            onError(id)
            return
        }
        prepareUpcoming(text, end)
    }

    private fun prepareUpcoming(text: String, from: Int) {
        var start = from
        var remaining = prepareAhead
        while (remaining > 0 && start < text.length) {
            val end = chunkEnd(text, start)
            prepareSpeech(text.substring(start, end))
            start = end
            remaining--
        }
        if (remaining == 0) return
        when {
            index < history.lastIndex -> prepareOpening(history[index + 1])
            contentJob?.isActive != true && !exhausted -> fetch()
        }
    }

    private fun chunksAfter(text: String, from: Int): Int {
        var start = from
        var count = 0
        while (start < text.length && count < prepareAhead) {
            start = chunkEnd(text, start)
            count++
        }
        return count
    }

    private fun pauseAfter(text: String, end: Int): Long {
        if (!pauses.active) return 0
        return when (text.pauseBefore(end)) {
            SpeechBreak.ELLIPSIS -> pauses.ellipsisMs
            SpeechBreak.SENTENCE -> pauses.sentenceMs
            null -> 0
        }
    }

    private fun prepareOpening(paragraph: EbookTTSParagraph) {
        val text = speechFor(paragraph).text
        prepareSpeech(text.substring(0, chunkEnd(text, 0)))
    }

    private fun speechAt(paragraph: Int): SpokenText {
        speech?.takeIf { speechIndex == paragraph }?.let { return it }
        return speechFor(history[paragraph]).also {
            speech = it
            speechIndex = paragraph
            cues = ArrayDeque(speechCues.plan(it.text, history.getOrNull(paragraph - 1), history[paragraph]))
        }
    }

    private fun speechFor(paragraph: EbookTTSParagraph): SpokenText =
        if (paragraph.literal) SpokenText(paragraph.text) else pronounce(paragraph.text)

    private fun chunkEnd(text: String, start: Int): Int {
        val boundary = if (text === speech?.text) cues.firstOrNull { it.offset > start }?.offset else null
        val limit = (start + maxInputLength).coerceAtMost(boundary ?: text.length)
        if (pauses.active) pauseBoundary(text, start, limit)?.let { return it }
        if (limit == text.length || limit == boundary) return limit
        var space = -1
        for (i in limit - 1 downTo start + maxInputLength / 2 + 1) {
            if (text[i] != ' ') continue
            if (text.endsSentenceBefore(i)) return i + 1
            if (space < 0) space = i
        }
        return when {
            space >= 0 -> space + 1
            text[limit - 1].isHighSurrogate() -> limit - 1
            else -> limit
        }
    }

    private fun pauseBoundary(text: String, start: Int, limit: Int): Int? {
        for (i in start + 1 until limit) {
            if (text[i] != ' ' || pauseAfter(text, i) <= 0) continue
            if (text.pauseBefore(i) == SpeechBreak.SENTENCE && text.nextLetterIsLowercase(i)) continue
            return i + 1
        }
        return null
    }

    private fun loadNext() {
        needsNext = true
        _state.value = _state.value.copy(preparing = _state.value.playing)
        when {
            contentJob?.isActive == true -> Unit
            exhausted -> finish()
            else -> fetch()
        }
    }

    private fun fetch() {
        val load = nextParagraph ?: return
        val session = generation
        contentJob = scope.launch {
            try {
                var paragraph: EbookTTSParagraph?
                do {
                    paragraph = load()
                } while (paragraph != null && paragraph.text.isBlank())
                if (session != generation) return@launch
                contentJob = null
                if (paragraph == null) {
                    exhausted = true
                    if (needsNext) finish()
                    return@launch
                }
                val previous = history.lastOrNull()
                history += paragraph
                if (needsNext) {
                    needsNext = false
                    index = history.lastIndex
                    offset = 0
                    _state.value = _state.value.copy(paragraph = index)
                    if (sleepsBetween(previous, paragraph)) return@launch
                    if (_state.value.playing) speakCurrent()
                } else if (
                    utteranceId != null && !speakingCue && index == history.lastIndex - 1 &&
                    chunksAfter(speechAt(index).text, spokenOffset + spokenLength) < prepareAhead
                ) {
                    prepareOpening(paragraph)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (session != generation) return@launch
                contentJob = null
                if (needsNext) fail("Couldn't load this passage. Try starting read back again.")
            }
        }
    }

    private fun finish() {
        val wasEmpty = history.isEmpty()
        stop()
        if (wasEmpty) onFailure("No readable text was found here.")
    }

    private fun fail(message: String) {
        pause()
        _state.value = _state.value.copy(failure = message)
        onFailure(message)
    }
}

private const val SPOKEN_CONTEXT = 80

internal fun EbookTTSParagraph?.startsNewChapter(next: EbookTTSParagraph): Boolean {
    val before = this?.locator?.href?.toString()?.substringBefore('#') ?: return false
    val after = next.locator?.href?.toString()?.substringBefore('#') ?: return false
    return before != after
}

internal fun EbookTTSParagraph.spokenWord(from: Int): Locator? {
    val base = locator ?: return null
    var start = from.coerceIn(0, text.length)
    while (start < text.length && text[start].isWhitespace()) start++
    var end = start
    while (end < text.length && !text[end].isWhitespace()) end++
    if (end <= start) return null
    return base.copy(
        text = Locator.Text(
            before = (base.text.before.orEmpty() + text.substring(0, start)).takeLast(SPOKEN_CONTEXT).ifEmpty { null },
            highlight = text.substring(start, end),
            after = (text.substring(end) + base.text.after.orEmpty()).take(SPOKEN_CONTEXT).ifEmpty { null },
        ),
    )
}

private const val SENTENCE_ENDS = ".!?;:…"
private const val SENTENCE_CLOSERS = "\"'”’)]"

private fun String.endsSentenceBefore(space: Int): Boolean {
    var i = space - 1
    while (i > 0 && this[i] in SENTENCE_CLOSERS) i--
    return this[i] in SENTENCE_ENDS
}

private enum class SpeechBreak { SENTENCE, ELLIPSIS }

private fun String.pauseBefore(end: Int): SpeechBreak? {
    var i = end - 1
    while (i >= 0 && (this[i].isWhitespace() || this[i] in SENTENCE_CLOSERS)) i--
    if (i < 0) return null
    return when {
        this[i] == '…' || (this[i] == '.' && i > 0 && this[i - 1] == '.') -> SpeechBreak.ELLIPSIS
        this[i] == '.' && abbreviationBefore(i) -> null
        this[i] in ".!?" -> SpeechBreak.SENTENCE
        else -> null
    }
}

private val SPOKEN_ABBREVIATIONS = setOf("mr", "mrs", "ms", "dr", "st", "jr", "sr", "prof", "vs", "etc", "e.g", "i.e")

private fun String.abbreviationBefore(period: Int): Boolean {
    var start = period
    while (start > 0 && (this[start - 1].isLetter() || this[start - 1] == '.')) start--
    return substring(start, period).lowercase(java.util.Locale.ROOT) in SPOKEN_ABBREVIATIONS
}

private fun String.nextLetterIsLowercase(from: Int): Boolean {
    for (i in from until length) {
        if (this[i].isLetter()) return this[i].isLowerCase()
    }
    return false
}

interface NarratorAudioOutput {
    suspend fun play(audio: NarratorAudio, paused: StateFlow<Boolean>, onProgress: (Float) -> Unit)
}

class LocalNarratorSpeaker(
    private val scope: CoroutineScope,
    private val synthesize: suspend (String) -> NarratorAudio,
    private val output: NarratorAudioOutput,
    private val onStart: (String) -> Unit,
    private val onRangeStart: (String, Int) -> Unit,
    private val onDone: (String) -> Unit,
    private val onError: (String) -> Unit,
) {
    var capacity = 2
        set(value) {
            field = value.coerceAtLeast(1)
            while (prepared.size > field) prepared.remove(prepared.keys.first())?.cancel()
        }
    private val prepared = LinkedHashMap<String, Deferred<Result<NarratorAudio>>>()
    private var paused = MutableStateFlow(false)
    private var playback: Job? = null
    private var audio: Deferred<Result<NarratorAudio>>? = null
    private var utteranceId: String? = null
    private var started = false

    fun speak(text: String, id: String): Boolean {
        stop()
        val rendering = prepared.remove(text) ?: render(text)
        invalidate()
        val gate = MutableStateFlow(false)
        paused = gate
        audio = rendering
        utteranceId = id
        playback = scope.launch {
            try {
                val pcm = rendering.await().getOrThrow()
                gate.first { !it }
                started = true
                onStart(id)
                var reported = -1
                output.play(pcm, gate) { fraction ->
                    val start = text.wordStartAt(fraction)
                    if (start != reported) {
                        reported = start
                        scope.launch { if (utteranceId == id) onRangeStart(id, start) }
                    }
                }
                finish(id, onDone)
            } catch (_: CancellationException) {
                ensureActive()
                finish(id, onError)
            } catch (_: Exception) {
                finish(id, onError)
            }
        }
        return true
    }

    fun prepare(text: String) {
        if (text in prepared) return
        prepared[text] = render(text)
        while (prepared.size > capacity) prepared.remove(prepared.keys.first())?.cancel()
    }

    fun pause(): Boolean {
        if (utteranceId == null) return false
        paused.value = true
        return true
    }

    fun resume(): Boolean {
        val id = utteranceId ?: return false
        paused.value = false
        if (started) onStart(id)
        return true
    }

    fun stop() {
        playback?.cancel()
        playback = null
        audio?.cancel()
        audio = null
        utteranceId = null
        started = false
    }

    fun invalidate() {
        prepared.values.forEach { it.cancel() }
        prepared.clear()
    }

    fun release() {
        stop()
        invalidate()
    }

    private fun finish(id: String, callback: (String) -> Unit) {
        if (utteranceId != id) return
        utteranceId = null
        audio = null
        started = false
        callback(id)
    }

    private fun render(text: String): Deferred<Result<NarratorAudio>> = scope.async {
        try {
            Result.success(synthesize(text))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

}

private fun String.wordStartAt(fraction: Float): Int =
    lastIndexOf(' ', (fraction * length).toInt().coerceIn(0, lastIndex)) + 1

class AudioTrackNarratorOutput : NarratorAudioOutput {
    @Volatile var preservesPitch = true

    override suspend fun play(audio: NarratorAudio, paused: StateFlow<Boolean>, onProgress: (Float) -> Unit) {
        withContext(Dispatchers.IO) {
            val samples = audio.samples
            if (samples.isEmpty()) return@withContext
            val minBuffer = AudioTrack.getMinBufferSize(
                audio.sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_FLOAT,
            )
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(audio.sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(maxOf(minBuffer, audio.sampleRate / 4 * Float.SIZE_BYTES))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            val silence = FloatArray(SILENCE_FRAMES)
            var written = 0
            var reportedAt = 0L
            try {
                if (audio.playbackSpeed != 1f) {
                    val pitch = if (preservesPitch) 1f else audio.playbackSpeed
                    track.playbackParams = android.media.PlaybackParams().setSpeed(audio.playbackSpeed).setPitch(pitch)
                }
                track.play()
                while (true) {
                    if (paused.value) {
                        track.pause()
                        paused.first { !it }
                        track.play()
                    }
                    val remaining = samples.size - written
                    val count = if (remaining > 0) {
                        track.write(samples, written, remaining, AudioTrack.WRITE_NON_BLOCKING)
                    } else {
                        track.write(silence, 0, silence.size, AudioTrack.WRITE_NON_BLOCKING)
                    }
                    check(count >= 0) { "Audio output failed ($count)" }
                    if (remaining > 0) written += count
                    val played = track.playbackHeadPosition
                    if (played >= samples.size) break
                    val now = System.nanoTime()
                    if (now - reportedAt >= PROGRESS_INTERVAL_NS) {
                        reportedAt = now
                        onProgress(played.toFloat() / samples.size)
                    }
                    delay(WRITE_INTERVAL_MS)
                }
            } finally {
                track.pause()
                track.flush()
                track.release()
            }
        }
    }

    private companion object {
        const val SILENCE_FRAMES = 1_024
        const val WRITE_INTERVAL_MS = 20L
        const val PROGRESS_INTERVAL_NS = 250_000_000L
    }
}
