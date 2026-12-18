package com.enve.app.ui.screens.reader

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.enve.app.data.reader.ReaderStudioProfile
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.HearthToggleRow
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.roundToInt

private val SLEEP_CHOICES = listOf(15, 30, 60)
private const val SUGGESTION_STEP_MINUTES = 15
private const val MINUTES_PER_DAY = 24 * 60

@Composable
internal fun ReaderSceneSoundSection(audio: ReaderSceneAudio, active: ReaderScenePreview?, profiles: List<ReaderStudioProfile>) {
    val palette = Hearth.palette
    val settings = audio.settings
    val selected = audio.selected

    Box(Modifier.padding(top = Hearth.Spacing.M)) { Overline("Ambience") }
    Text(
        "Plays quietly while you read and lowers under narration. It never starts narration.",
        style = HearthText.Caption,
        color = palette.textSecondary,
    )
    SourceChips(settings.sources, selected?.id, includeOff = true, onSelect = audio::select)
    selected?.let { source ->
        SourceStatus(audio, source)
        Row(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S), verticalAlignment = Alignment.CenterVertically) {
            QuietButton(if (audio.isPreviewing) "Previewing" else "Preview", onClick = { audio.preview(source) })
            if (audio.isPlaying) EmberButton("Stop", onClick = audio::stop) else EmberButton(if (source.remote) "Play link" else "Play", onClick = audio::play)
        }
    }
    LevelSlider(
        label = "Ambience volume",
        value = settings.volume,
        onChange = { value -> audio.adjust { it.copy(volume = value) } },
        onDone = {
            val value = audio.settings.volume
            audio.save { it.copy(volume = value) }
        },
    )
    Text("Sleep timer", style = HearthText.Label, color = palette.text)
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        HearthChip("Off", selected = audio.sleepMinutes == null, onClick = { audio.setSleep(null) })
        SLEEP_CHOICES.forEach { minutes ->
            HearthChip("$minutes min", selected = audio.sleepMinutes == minutes, onClick = { audio.setSleep(minutes) })
        }
    }
    audio.sleepRemainingMs?.let { remaining ->
        Text(
            readerSleepLabel(remaining) + ", fading out gently.",
            style = HearthText.Caption,
            color = palette.textSecondary,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    audio.message?.let { message ->
        Text(message, style = HearthText.Caption, color = palette.ember, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }

    active?.sceneKey?.let { sceneKey -> SceneSoundEditor(audio, sceneKey, active.label) }

    SoundFiles(audio)
    StreamLinks(audio)
    PageTurnSounds(audio)

    Box(Modifier.padding(top = Hearth.Spacing.M)) { Overline("Weather and evenings") }
    HearthToggleRow("Weather glimpse in the margins", settings.weatherGlimpses) { on -> audio.save { it.copy(weatherGlimpses = on) } }
    Text(
        "A brief wash of rain, embers or waves when you choose that sound. It never replays when you open a book.",
        style = HearthText.Caption,
        color = palette.textSecondary,
    )
    SuggestionControls(audio, profiles)
}

@Composable
private fun SourceChips(sources: List<ReaderSoundSource>, selectedId: String?, includeOff: Boolean, onSelect: (ReaderSoundSource?) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        if (includeOff) HearthChip("Off", selected = selectedId == null, onClick = { onSelect(null) })
        sources.forEach { source ->
            HearthChip(source.title, selected = selectedId == source.id, onClick = { onSelect(source) })
        }
    }
}

@Composable
private fun SourceStatus(audio: ReaderSceneAudio, source: ReaderSoundSource) {
    val palette = Hearth.palette
    val error = audio.errors[source.id]
    val status = when {
        error != null -> error
        source.remote && audio.isConnecting -> "Connecting…"
        source.remote && !audio.online -> "Offline. This link needs a connection."
        source.remote -> "Streams from the web. Plays only when you press Play."
        source.imported -> "Saved to this profile. Plays offline."
        else -> "Bundled with Enve. Plays offline."
    }
    Text(
        status,
        style = HearthText.Caption,
        color = if (error != null) palette.ember else palette.textSecondary,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun SceneSoundEditor(audio: ReaderSceneAudio, sceneKey: String, label: String) {
    val palette = Hearth.palette
    val binding = audio.settings.binding(sceneKey)
    Box(Modifier.padding(top = Hearth.Spacing.M)) { Overline("Sound in $label") }
    Text(
        "Saved with this scene. Bundled sounds start when you keep the scene; web links wait for Play.",
        style = HearthText.Caption,
        color = palette.textSecondary,
    )
    SourceChips(audio.settings.sources, binding.sourceId, includeOff = true) { source ->
        audio.bindScene(sceneKey, binding.copy(sourceId = source?.id))
    }
    LevelSlider(
        label = "Scene level",
        value = binding.level,
        onChange = { audio.previewSceneLevel(sceneKey, it) },
        onDone = { audio.bindScene(sceneKey, audio.settings.binding(sceneKey)) },
    )
}

@Composable
private fun SoundFiles(audio: ReaderSceneAudio) {
    val palette = Hearth.palette
    var pickerError by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(audio::importFile) }
    Box(Modifier.padding(top = Hearth.Spacing.M)) { Overline("Your sound files") }
    Text(
        "Import audio from your device. Enve keeps a private copy for this profile, so it plays offline.",
        style = HearthText.Caption,
        color = palette.textSecondary,
    )
    audio.settings.files.forEach { file ->
        val error = audio.errors[file.sourceId]
        SavedSoundRow(file.name, error ?: "On this device · plays offline", error != null) { audio.removeFile(file) }
    }
    pickerError?.let { Text(it, style = HearthText.Caption, color = palette.ember, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    QuietButton(if (audio.isImporting) "Importing…" else "Import audio file", onClick = {
        if (audio.isImporting) return@QuietButton
        pickerError = try {
            picker.launch(arrayOf("audio/*"))
            null
        } catch (_: ActivityNotFoundException) {
            "No file picker is available on this device."
        }
    })
}

@Composable
private fun SavedSoundRow(name: String, status: String, failed: Boolean, onRemove: () -> Unit) {
    val palette = Hearth.palette
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
            Text(name, style = HearthText.Body, color = palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(status, style = HearthText.Caption, color = if (failed) palette.ember else palette.textSecondary)
        }
        IconButton(onClick = onRemove) {
            Icon(Icons.Outlined.Delete, contentDescription = "Remove $name", tint = palette.textTertiary)
        }
    }
}

@Composable
private fun StreamLinks(audio: ReaderSceneAudio) {
    val palette = Hearth.palette
    var name by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    Box(Modifier.padding(top = Hearth.Spacing.M)) { Overline("Your sound links") }
    Text(
        "Add a direct https audio stream. Signed links and local network addresses aren't supported.",
        style = HearthText.Caption,
        color = palette.textSecondary,
    )
    audio.settings.streams.forEach { stream ->
        val error = audio.errors[stream.sourceId]
        val status = error ?: if (audio.online) "Needs a connection · plays when you press Play" else "Unavailable offline"
        SavedSoundRow(stream.name, status, error != null) { audio.removeStream(stream) }
    }
    SceneTextField(name, { name = it.take(40) }, "Name (optional)", KeyboardType.Text)
    SceneTextField(url, { url = it.take(2_048); error = null }, "Stream link (https://)", KeyboardType.Uri)
    error?.let { Text(it, style = HearthText.Caption, color = palette.ember, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    QuietButton("Add link", onClick = {
        error = audio.addStream(name, url)
        if (error == null) {
            name = ""
            url = ""
        }
    })
}

@Composable
private fun PageTurnSounds(audio: ReaderSceneAudio) {
    val palette = Hearth.palette
    val settings = audio.settings
    Box(Modifier.padding(top = Hearth.Spacing.M)) { Overline("Page sounds") }
    Text(
        "Off by default. Quiet whenever your phone is on silent or vibrate, or while narration speaks.",
        style = HearthText.Caption,
        color = palette.textSecondary,
    )
    HearthToggleRow("Page turn rustle", settings.pageSounds) { on -> audio.save { it.copy(pageSounds = on) } }
    if (settings.pageSounds) {
        LevelSlider(
            label = "Page turn volume",
            value = settings.pageVolume,
            onChange = { value -> audio.adjust { it.copy(pageVolume = value) } },
            onDone = {
                val value = audio.settings.pageVolume
                audio.save { it.copy(pageVolume = value) }
                audio.testPageSound(ReaderPageTurn.SINGLE)
            },
        )
    }
    HearthToggleRow("Riffle when skipping pages", settings.riffleSounds) { on -> audio.save { it.copy(riffleSounds = on) } }
    if (settings.riffleSounds) {
        LevelSlider(
            label = "Riffle volume",
            value = settings.riffleVolume,
            onChange = { value -> audio.adjust { it.copy(riffleVolume = value) } },
            onDone = {
                val value = audio.settings.riffleVolume
                audio.save { it.copy(riffleVolume = value) }
                audio.testPageSound(ReaderPageTurn.RIFFLE)
            },
        )
    }
}

@Composable
private fun SuggestionControls(audio: ReaderSceneAudio, profiles: List<ReaderStudioProfile>) {
    val palette = Hearth.palette
    val suggestion = audio.settings.suggestion
    HearthToggleRow("Suggest an evening scene", suggestion.enabled) { on ->
        audio.save { it.copy(suggestion = it.suggestion.copy(enabled = on)) }
    }
    Text(
        "Enve asks once a day at this time. Your page, typography and sound stay as they are until you accept.",
        style = HearthText.Caption,
        color = palette.textSecondary,
    )
    if (!suggestion.enabled) return
    val choices = ReaderStarterScene.entries.map { ReaderSceneKeys.starter(it) to it.title } +
        profiles.map { ReaderSceneKeys.profile(it.id) to it.name }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        choices.forEach { (key, title) ->
            HearthChip(title, selected = suggestion.sceneKey == key, onClick = {
                audio.save { it.copy(suggestion = it.suggestion.copy(sceneKey = key)) }
            })
        }
    }
    val time = LocalTime.of(suggestion.minuteOfDay / 60, suggestion.minuteOfDay % 60)
        .format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))
    fun shift(by: Int) {
        val next = Math.floorMod(suggestion.minuteOfDay + by, MINUTES_PER_DAY)
        audio.save { it.copy(suggestion = it.suggestion.copy(minuteOfDay = next, lastOfferedEpochDay = null)) }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        QuietButton("Earlier", onClick = { shift(-SUGGESTION_STEP_MINUTES) })
        Text(
            time,
            style = HearthText.Body,
            color = palette.text,
            modifier = Modifier.semantics { contentDescription = "Suggestion time $time" },
        )
        QuietButton("Later", onClick = { shift(SUGGESTION_STEP_MINUTES) })
    }
}

@Composable
private fun LevelSlider(label: String, value: Float, onChange: (Float) -> Unit, onDone: () -> Unit) {
    val palette = Hearth.palette
    val percent = (value * 100).roundToInt()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = HearthText.Caption, color = palette.textSecondary, modifier = Modifier.weight(0.4f))
        Slider(
            value = value,
            onValueChange = onChange,
            onValueChangeFinished = onDone,
            valueRange = 0f..1f,
            colors = SliderDefaults.colors(
                thumbColor = palette.ember,
                activeTrackColor = palette.ember,
                inactiveTrackColor = palette.hairline,
            ),
            modifier = Modifier.weight(0.6f).semantics {
                contentDescription = label
                stateDescription = "$percent%"
            },
        )
    }
}

@Composable
private fun SceneTextField(value: String, onValueChange: (String) -> Unit, placeholder: String, keyboardType: KeyboardType) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    Box(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(shape).background(palette.bg).border(1.dp, palette.hairline, shape)
            .padding(horizontal = Hearth.Spacing.M),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) Text(placeholder, style = HearthText.Body, color = palette.textTertiary)
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = HearthText.Body.copy(color = palette.text),
            cursorBrush = SolidColor(palette.ember),
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = placeholder },
        )
    }
}
