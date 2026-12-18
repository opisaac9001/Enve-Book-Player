package com.enve.app.ui.screens.reader

import kotlinx.serialization.Serializable
import java.net.URI
import java.net.URISyntaxException
import kotlin.math.abs
import kotlin.math.exp
import kotlin.random.Random

const val DEFAULT_SCENE_LEVEL = 0.8f
const val READER_SPEECH_DUCK = 0.3f
const val READER_SLEEP_FADE_MS = 30_000L
const val MAX_READER_STREAMS = 20
const val MAX_READER_SOUND_FILES = 20
const val MAX_READER_SOUND_FILE_BYTES = 100L * 1024 * 1024

private const val SLOW_TURN_MS = 1_200L
private const val FAST_TURN_MS = 150L
private const val RUSTLE_SLOW_MS = 170
private const val RUSTLE_FAST_MS = 90
private const val RIFFLE_SPACING_MS = 28
private const val RIFFLE_FLIP_MS = 45
private const val RIFFLE_MIN_FLIPS = 3
private const val RIFFLE_MAX_FLIPS = 14
private const val PCM_PEAK = 0.7f * Short.MAX_VALUE
private const val LAYOUT_SETTLE_MS = 1_500L
private const val STARTER_PREFIX = "starter:"
private const val PROFILE_PREFIX = "profile:"
private const val STREAM_PREFIX = "stream:"
private const val FILE_PREFIX = "file:"
private const val SOUND_NAME_LENGTH = 40

enum class ReaderWeather { RAIN, FIRE, SEA }

enum class ReaderBundledSound(val assetId: String, val title: String, val weather: ReaderWeather) {
    RAIN("rainfall", "Rain", ReaderWeather.RAIN),
    FIRE("fireplace", "Fire", ReaderWeather.FIRE),
    RAINFOREST("rainforest", "Rainforest", ReaderWeather.RAIN),
    OCEAN("ocean-waves", "Sea", ReaderWeather.SEA);

    val sourceId: String get() = "bundled:$assetId"
}

data class ReaderSoundSource(
    val id: String,
    val title: String,
    val uri: String,
    val remote: Boolean,
    val weather: ReaderWeather?,
) {
    val imported: Boolean get() = id.startsWith(FILE_PREFIX)
}

@Serializable
data class ReaderSoundStream(val id: String, val name: String, val url: String) {
    val sourceId: String get() = STREAM_PREFIX + id
}

@Serializable
data class ReaderSoundFile(val id: String, val name: String, val path: String) {
    val sourceId: String get() = FILE_PREFIX + id

    fun toSource(): ReaderSoundSource = ReaderSoundSource(sourceId, name, "file://$path", remote = false, weather = null)
}

fun readerSoundFileName(displayName: String?): String =
    displayName.orEmpty().substringBeforeLast('.').trim().take(SOUND_NAME_LENGTH).ifEmpty { "My sound" }

fun readerSoundImportProblem(savedFiles: Int, sizeBytes: Long?): String? = when {
    savedFiles >= MAX_READER_SOUND_FILES -> "You can save up to $MAX_READER_SOUND_FILES sound files."
    sizeBytes != null && sizeBytes > MAX_READER_SOUND_FILE_BYTES ->
        "That file is larger than ${MAX_READER_SOUND_FILE_BYTES / (1024 * 1024)} MB."
    else -> null
}

@Serializable
data class ReaderSceneSoundBinding(val sourceId: String? = null, val level: Float = DEFAULT_SCENE_LEVEL)

@Serializable
data class ReaderSceneSuggestion(
    val enabled: Boolean = false,
    val sceneKey: String = ReaderSceneKeys.starter(ReaderStarterScene.FIRELIGHT),
    val minuteOfDay: Int = 20 * 60,
    val lastOfferedEpochDay: Long? = null,
) {
    fun isDue(nowMinuteOfDay: Int, epochDay: Long): Boolean =
        enabled && lastOfferedEpochDay != epochDay && nowMinuteOfDay >= minuteOfDay
}

@Serializable
data class ReaderSceneSoundSettings(
    val volume: Float = 0.5f,
    val bindings: Map<String, ReaderSceneSoundBinding> = emptyMap(),
    val streams: List<ReaderSoundStream> = emptyList(),
    val files: List<ReaderSoundFile> = emptyList(),
    val pageSounds: Boolean = false,
    val pageVolume: Float = 0.5f,
    val riffleSounds: Boolean = false,
    val riffleVolume: Float = 0.5f,
    val weatherGlimpses: Boolean = true,
    val suggestion: ReaderSceneSuggestion = ReaderSceneSuggestion(),
) {
    val sources: List<ReaderSoundSource>
        get() = ReaderBundledSound.entries.map {
            ReaderSoundSource(it.sourceId, it.title, "asset:///ambient/ambient-${it.assetId}.mp3", remote = false, weather = it.weather)
        } + files.map { it.toSource() } +
            streams.map { ReaderSoundSource(it.sourceId, it.name, it.url, remote = true, weather = null) }

    fun source(id: String?): ReaderSoundSource? = id?.let { wanted -> sources.firstOrNull { it.id == wanted } }

    fun binding(sceneKey: String): ReaderSceneSoundBinding =
        bindings[sceneKey] ?: ReaderSceneSoundBinding(ReaderSceneKeys.starterOf(sceneKey)?.sound?.sourceId)

    fun binding(sceneKey: String, binding: ReaderSceneSoundBinding): ReaderSceneSoundSettings =
        copy(bindings = bindings + (sceneKey to binding))

    fun forgettingScene(sceneKey: String): ReaderSceneSoundSettings = copy(
        bindings = bindings - sceneKey,
        suggestion = if (suggestion.sceneKey == sceneKey) ReaderSceneSuggestion(lastOfferedEpochDay = suggestion.lastOfferedEpochDay) else suggestion,
    )

    fun removingStream(id: String): ReaderSceneSoundSettings =
        clearingSource(STREAM_PREFIX + id).copy(streams = streams.filterNot { it.id == id })

    fun removingFile(id: String): ReaderSceneSoundSettings =
        clearingSource(FILE_PREFIX + id).copy(files = files.filterNot { it.id == id })

    private fun clearingSource(sourceId: String): ReaderSceneSoundSettings = copy(
        bindings = bindings.mapValues { (_, binding) -> if (binding.sourceId == sourceId) binding.copy(sourceId = null) else binding },
    )
}

object ReaderSceneKeys {
    fun starter(scene: ReaderStarterScene): String = STARTER_PREFIX + scene.name

    fun profile(id: String): String = PROFILE_PREFIX + id

    fun starterOf(key: String): ReaderStarterScene? =
        if (key.startsWith(STARTER_PREFIX)) ReaderStarterScene.entries.firstOrNull { it.name == key.removePrefix(STARTER_PREFIX) } else null

    fun profileIdOf(key: String): String? = if (key.startsWith(PROFILE_PREFIX)) key.removePrefix(PROFILE_PREFIX) else null
}

sealed interface ReaderStreamLink {
    data class Accepted(val url: String, val host: String) : ReaderStreamLink
    data class Rejected(val reason: String) : ReaderStreamLink
}

fun checkReaderStreamLink(raw: String): ReaderStreamLink {
    val uri = try {
        URI(raw.trim())
    } catch (_: URISyntaxException) {
        return ReaderStreamLink.Rejected("That isn't a valid link.")
    }
    if (!uri.scheme.equals("https", ignoreCase = true)) return ReaderStreamLink.Rejected("Use a link that starts with https.")
    val host = uri.host?.lowercase()?.removePrefix("[")?.removeSuffix("]")
        ?: return ReaderStreamLink.Rejected("That isn't a valid link.")
    if (uri.rawUserInfo != null) return ReaderStreamLink.Rejected("Links with a username or password can't be saved.")
    if (isLocalNetworkHost(host)) return ReaderStreamLink.Rejected("Local network addresses aren't supported.")
    val params = uri.rawQuery?.split('&')?.map { it.substringBefore('=').lowercase() }.orEmpty()
    if (params.any { it in SIGNED_PARAMS || it.startsWith("x-amz-") || it.startsWith("x-goog-") }) {
        return ReaderStreamLink.Rejected("Signed or private links expire, so they can't be saved.")
    }
    return ReaderStreamLink.Accepted(uri.toString(), host)
}

private val SIGNED_PARAMS = setOf(
    "signature", "sig", "token", "access_token", "auth", "key", "api_key", "apikey", "expires", "policy", "key-pair-id", "hmac",
)

private val LOCAL_SUFFIXES = listOf(".local", ".lan", ".home", ".internal", ".localdomain", ".localhost", ".home.arpa")

internal fun isLocalNetworkHost(host: String): Boolean {
    if (host == "localhost" || ('.' !in host && ':' !in host)) return true
    if (LOCAL_SUFFIXES.any { host.endsWith(it) }) return true
    if (':' in host) {
        return host == "::1" || host == "::" || host.startsWith("fc") || host.startsWith("fd") ||
            host.matches(Regex("fe[89ab].*")) || host.startsWith("::ffff:")
    }
    val parts = host.split('.')
    val octets = parts.mapNotNull { part -> part.toIntOrNull()?.takeIf { it in 0..255 } }
    if (parts.size != 4 || octets.size != 4) return false
    val (a, b) = octets
    return a == 0 || a == 10 || a == 127 || (a == 169 && b == 254) || (a == 172 && b in 16..31) ||
        (a == 192 && b == 168) || (a == 100 && b in 64..127)
}

fun readerSleepScale(remainingMs: Long?): Float = when {
    remainingMs == null -> 1f
    remainingMs <= 0L -> 0f
    else -> (remainingMs.toFloat() / READER_SLEEP_FADE_MS).coerceAtMost(1f)
}

fun readerAmbientGain(volume: Float, level: Float, speaking: Boolean, sleepScale: Float): Float =
    (volume * level).coerceIn(0f, 1f) * (if (speaking) READER_SPEECH_DUCK else 1f) * sleepScale.coerceIn(0f, 1f)

fun readerSleepLabel(remainingMs: Long): String {
    val seconds = (remainingMs + 999L) / 1_000L
    return if (seconds < 60L) "Stops in $seconds s" else "Stops in ${(seconds + 59L) / 60L} min"
}

enum class ReaderPageTurn { SINGLE, RIFFLE }

fun readerPageTurn(delta: Int): ReaderPageTurn? = when (abs(delta)) {
    0 -> null
    1 -> ReaderPageTurn.SINGLE
    else -> ReaderPageTurn.RIFFLE
}

fun readerRustleSpeed(sinceLastTurnMs: Long): Float =
    ((SLOW_TURN_MS - sinceLastTurnMs).toFloat() / (SLOW_TURN_MS - FAST_TURN_MS)).coerceIn(0f, 1f)

fun readerRiffleFlips(delta: Int): Int = abs(delta).coerceIn(RIFFLE_MIN_FLIPS, RIFFLE_MAX_FLIPS)

fun synthesizeRustle(sampleRate: Int, speed: Float, seed: Long): ShortArray {
    val clamped = speed.coerceIn(0f, 1f)
    val durationMs = RUSTLE_SLOW_MS - (RUSTLE_SLOW_MS - RUSTLE_FAST_MS) * clamped
    return rustle(sampleRate * durationMs.toInt() / 1_000, sampleRate, clamped, Random(seed), 1f).toPcm()
}

fun synthesizeRiffle(sampleRate: Int, flips: Int, seed: Long): ShortArray {
    val count = flips.coerceIn(RIFFLE_MIN_FLIPS, RIFFLE_MAX_FLIPS)
    val spacing = sampleRate * RIFFLE_SPACING_MS / 1_000
    val flipLength = sampleRate * RIFFLE_FLIP_MS / 1_000
    val out = FloatArray(spacing * (count - 1) + flipLength + spacing / 4)
    val random = Random(seed)
    repeat(count) { index ->
        val gain = 0.45f + 0.4f * (1f - index.toFloat() / count) + 0.15f * random.nextFloat()
        val start = index * spacing + random.nextInt(spacing / 4 + 1)
        rustle(flipLength, sampleRate, 0.85f, random, gain).forEachIndexed { i, value ->
            if (start + i < out.size) out[start + i] += value
        }
    }
    return out.toPcm()
}

private fun rustle(length: Int, sampleRate: Int, speed: Float, random: Random, gain: Float): FloatArray {
    val attack = sampleRate * 0.006f
    val brightness = 0.18f + 0.55f * speed
    val crackleChance = 0.002f + 0.004f * speed
    var low = 0f
    var previous = 0f
    return FloatArray(length) { i ->
        low += brightness * (random.nextFloat() * 2f - 1f - low)
        val band = low - previous * 0.6f
        previous = low
        val t = i.toFloat() / length
        val envelope = minOf(1f, i / attack) * exp(-4.5f * t) * (1f - t)
        val crackle = if (random.nextFloat() < crackleChance) (random.nextFloat() - 0.5f) * 1.2f else 0f
        (band * 1.6f + crackle) * envelope * gain
    }
}

private fun FloatArray.toPcm(): ShortArray = ShortArray(size) { (this[it].coerceIn(-1f, 1f) * PCM_PEAK).toInt().toShort() }

internal class ReaderPageTurnTracker {
    private var page: Int? = null
    private var total = -1
    private var layout: Any? = null
    private var layoutChangedAtMs = 0L

    fun observe(page: Int, total: Int, layout: Any, tracking: Boolean, audible: Boolean, nowMs: Long): Int? {
        val previous = this.page
        if (total != this.total || layout != this.layout) layoutChangedAtMs = nowMs
        this.page = page.takeIf { tracking }
        this.total = total
        this.layout = layout
        if (previous == null || !tracking || !audible || nowMs - layoutChangedAtMs < LAYOUT_SETTLE_MS) return null
        return (page - previous).takeIf { it != 0 }
    }
}

internal fun readerGlimpseAlpha(progress: Float): Float = when {
    progress <= 0f || progress >= 1f -> 0f
    progress < 0.15f -> progress / 0.15f
    progress > 0.65f -> (1f - progress) / 0.35f
    else -> 1f
}
