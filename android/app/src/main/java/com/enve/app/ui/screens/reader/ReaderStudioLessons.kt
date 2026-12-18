package com.enve.app.ui.screens.reader

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.app.data.reader.ReaderLesson
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton
import com.enve.hearth.design.hearthDisplay
import kotlin.math.abs

internal data class ReaderLessonState(
    val lesson: ReaderLesson,
    val page: Int,
    val heldPage: Int? = null,
    val note: String? = null,
    val done: Boolean = false,
) {
    val onAppendix: Boolean get() = page == APPENDIX

    fun turn(forward: Boolean): ReaderLessonState {
        if (onAppendix) return if (forward) this else copy(page = LINK_PAGE)
        val target = if (forward) page + 1 else page - 1
        if (target !in 0..LAST_STORY_PAGE) return this
        return copy(page = target, done = done || (lesson == ReaderLesson.TURN && forward))
    }

    fun hold(): ReaderLessonState = if (onAppendix) this else copy(heldPage = page)

    fun followNote(): ReaderLessonState = if (page == LINK_PAGE) copy(page = APPENDIX) else this

    fun returnToHeld(): ReaderLessonState {
        val held = heldPage ?: return this
        return copy(page = held, heldPage = null, done = done || (lesson == ReaderLesson.DETOUR && onAppendix))
    }

    fun saveNote(text: String): ReaderLessonState {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || page != NOTE_PAGE) return this
        return copy(note = trimmed, done = done || lesson == ReaderLesson.NOTE)
    }

    val hint: String
        get() = when {
            done -> next?.let { "Nicely done. Next: ${it.title.lowercase()}." } ?: "That’s the whole tour. Replay any lesson from Reader Studio."
            lesson == ReaderLesson.TURN -> "Tap the right side of the page, swipe left or press the right arrow key."
            lesson == ReaderLesson.NOTE && page != NOTE_PAGE -> "Turn to the page about the fog."
            lesson == ReaderLesson.NOTE -> "Choose Add a practice note and write a thought."
            onAppendix && heldPage == null -> "Turn back, then hold your place before following the note."
            onAppendix -> "Choose Back to your place."
            heldPage == null -> "Choose Hold this place first."
            page != LINK_PAGE -> "Turn back to the page with the map note."
            else -> "Now follow the map note to the back of the notebook."
        }

    val next: ReaderLesson? get() = ReaderLesson.entries.getOrNull(lesson.ordinal + 1)

    companion object {
        const val LINK_PAGE = 1
        const val NOTE_PAGE = 2
        const val LAST_STORY_PAGE = 2
        const val APPENDIX = 3

        fun start(lesson: ReaderLesson): ReaderLessonState = ReaderLessonState(
            lesson = lesson,
            page = when (lesson) {
                ReaderLesson.TURN -> 0
                ReaderLesson.DETOUR -> LINK_PAGE
                ReaderLesson.NOTE -> NOTE_PAGE
            },
        )
    }
}

private val LESSON_PAGES = listOf(
    "Every evening the keeper climbed the ninety steps of the lighthouse and wrote one line about the sea. The first page is only the beginning.",
    "Night one. The water lay flat and the lamp drew long silver roads across it. In the margin, a small mark points to the map at the back of the notebook.",
    "Night two. Fog arrived before supper. She counted ships by their horns, three low and one high, and wrote: the sea is loudest when you cannot see it.",
    "The map. A rough sketch of the coast: the harbour, the reef, the lighthouse on its rock, and a dotted path back to wherever you were reading.",
)

private const val LESSON_SWIPE_DP = 48

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderLessonSheet(
    start: ReaderLesson,
    completed: Set<ReaderLesson>,
    offersSkip: Boolean,
    onComplete: (ReaderLesson) -> Unit,
    onSkip: () -> Unit,
    onClose: () -> Unit,
) {
    val palette = Hearth.palette
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = if (Hearth.eink.sharpCorners) RectangleShape else androidx.compose.material3.BottomSheetDefaults.ExpandedShape,
        containerColor = palette.bgElevated,
    ) {
        ReaderLessonBook(start, completed, offersSkip, onComplete, onSkip, onClose)
    }
}

@Composable
private fun ReaderLessonBook(
    start: ReaderLesson,
    completed: Set<ReaderLesson>,
    offersSkip: Boolean,
    onComplete: (ReaderLesson) -> Unit,
    onSkip: () -> Unit,
    onClose: () -> Unit,
) {
    val palette = Hearth.palette
    val haptics = rememberReaderHaptics()
    var lesson by rememberSaveable { mutableStateOf(start) }
    var state by remember(lesson) { mutableStateOf(ReaderLessonState.start(lesson)) }
    var forward by remember { mutableStateOf(true) }
    var noteDraft by remember(lesson) { mutableStateOf<String?>(null) }
    LaunchedEffect(state.done) { if (state.done) onComplete(state.lesson) }
    fun turn(next: Boolean) {
        val turned = state.turn(next)
        if (turned.page != state.page) {
            forward = next
            haptics.tick()
        }
        state = turned
    }
    fun jump(transform: (ReaderLessonState) -> ReaderLessonState) {
        val moved = transform(state)
        forward = moved.page > state.page
        state = moved
    }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding()
            .padding(horizontal = Hearth.Spacing.XL).padding(bottom = Hearth.Spacing.XXL),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
    ) {
        Overline("Sample book")
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
            ReaderLesson.entries.forEach { option ->
                HearthChip(
                    if (option in completed) "✓ ${option.title}" else option.title,
                    selected = option == lesson,
                    onClick = { lesson = option },
                )
            }
        }
        Text(lesson.summary, style = HearthText.Caption, color = palette.textSecondary)
        LessonPage(
            state = state,
            forward = forward,
            onTurn = ::turn,
            onFollowNote = { jump(ReaderLessonState::followNote) },
            onHold = { state = state.hold() },
            onReturn = { jump(ReaderLessonState::returnToHeld) },
        )
        state.heldPage?.takeIf { it != state.page }?.let { held ->
            QuietButton("Back to your place · page ${held + 1}", onClick = { jump(ReaderLessonState::returnToHeld) }, modifier = Modifier.fillMaxWidth())
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
            QuietButton("Previous page", onClick = { turn(false) }, modifier = Modifier.weight(1f))
            QuietButton("Next page", onClick = { turn(true) }, modifier = Modifier.weight(1f))
        }
        if (!state.onAppendix) {
            QuietButton(
                if (state.heldPage == state.page) "Place held on page ${state.page + 1}" else "Hold this place",
                onClick = { state = state.hold() },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (state.page == ReaderLessonState.NOTE_PAGE) {
            val draft = noteDraft
            when {
                state.note != null -> Unit
                draft == null -> QuietButton("Add a practice note", onClick = { noteDraft = "" }, modifier = Modifier.fillMaxWidth())
                else -> PracticeNoteField(
                    value = draft,
                    onValueChange = { noteDraft = it },
                    onSave = {
                        state = state.saveNote(draft)
                        if (state.note != null) noteDraft = null
                    },
                )
            }
        }
        Text(
            state.hint,
            style = HearthText.Body,
            color = palette.text,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        Text(
            "Practice notes stay in the sample book and disappear when you close it.",
            style = HearthText.Caption,
            color = palette.textTertiary,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S), verticalAlignment = Alignment.CenterVertically) {
            if (offersSkip && completed.isEmpty() && !state.done) {
                QuietButton("Skip the tour", onClick = onSkip)
            }
            Spacer(Modifier.weight(1f))
            val next = state.next
            when {
                state.done && next != null -> EmberButton("Next lesson", onClick = { lesson = next })
                state.done -> EmberButton("Done", onClick = onClose)
                else -> QuietButton("Close", onClick = onClose)
            }
        }
    }
}

@Composable
private fun LessonPage(
    state: ReaderLessonState,
    forward: Boolean,
    onTurn: (Boolean) -> Unit,
    onFollowNote: () -> Unit,
    onHold: () -> Unit,
    onReturn: () -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val reduceMotion = Hearth.reduceMotion
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    val swipe = with(androidx.compose.ui.platform.LocalDensity.current) { LESSON_SWIPE_DP.dp.toPx() }
    val actions = buildList {
        add(CustomAccessibilityAction("Next page") { onTurn(true); true })
        add(CustomAccessibilityAction("Previous page") { onTurn(false); true })
        if (!state.onAppendix) add(CustomAccessibilityAction("Hold this place") { onHold(); true })
        if (state.page == ReaderLessonState.LINK_PAGE) add(CustomAccessibilityAction("Follow the map note") { onFollowNote(); true })
        if (state.heldPage != null && state.heldPage != state.page) add(CustomAccessibilityAction("Back to your place") { onReturn(); true })
    }
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 240.dp)
            .clip(shape)
            .background(palette.bg)
            .border(1.dp, palette.hairline, shape)
            .semantics {
                contentDescription = "Sample book page"
                stateDescription = if (state.onAppendix) "Back of the notebook" else "Page ${state.page + 1} of ${ReaderLessonState.LAST_STORY_PAGE + 1}"
                customActions = actions
            }
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (event.key) {
                    Key.DirectionRight, Key.PageDown, Key.Spacebar -> { onTurn(true); true }
                    Key.DirectionLeft, Key.PageUp -> { onTurn(false); true }
                    else -> false
                }
            }
            .focusable()
            .pointerInput(state.page) {
                detectTapGestures { offset -> onTurn(offset.x > size.width / 2f) }
            }
            .pointerInput(state.page) {
                var dragged = 0f
                detectHorizontalDragGestures(
                    onDragStart = { dragged = 0f },
                    onDragEnd = { if (abs(dragged) > swipe) onTurn(dragged < 0f) },
                ) { change, amount ->
                    change.consume()
                    dragged += amount
                }
            },
    ) {
        AnimatedContent(
            targetState = state.page,
            transitionSpec = {
                when {
                    eink.suppressAnimations -> ContentTransform(EnterTransition.None, ExitTransition.None)
                    reduceMotion -> fadeIn(tween(Hearth.Motion.Smooth)) togetherWith fadeOut(tween(Hearth.Motion.Smooth))
                    else -> {
                        val direction = if (forward) 1 else -1
                        (slideInHorizontally(tween(Hearth.Motion.Smooth)) { it * direction } + fadeIn()) togetherWith
                            (slideOutHorizontally(tween(Hearth.Motion.Smooth)) { -it * direction / 3 } + fadeOut())
                    }
                }
            },
            label = "lessonPage",
            modifier = Modifier.fillMaxWidth(),
        ) { page ->
            Column(
                Modifier.fillMaxWidth().heightIn(min = 240.dp).background(palette.bg).padding(Hearth.Spacing.L),
                verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
            ) {
                Text(
                    LESSON_PAGES[page],
                    style = hearthDisplay(17.sp, FontWeight.Normal).copy(lineHeight = 26.sp),
                    color = palette.text,
                )
                if (page == ReaderLessonState.LINK_PAGE) {
                    Text(
                        "Follow the map note",
                        style = HearthText.Label.copy(textDecoration = TextDecoration.Underline),
                        color = if (eink.monochrome) palette.text else palette.ember,
                        modifier = Modifier.heightIn(min = 48.dp)
                            .clickable(role = Role.Button, onClick = onFollowNote)
                            .padding(vertical = Hearth.Spacing.S),
                    )
                }
                if (page == ReaderLessonState.NOTE_PAGE) {
                    state.note?.let { note ->
                        val noteShape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
                        Text(
                            note,
                            style = HearthText.Caption,
                            color = palette.text,
                            modifier = Modifier.fillMaxWidth().clip(noteShape).background(palette.bgSunken)
                                .border(1.dp, if (eink.monochrome) palette.text else palette.ember, noteShape)
                                .padding(Hearth.Spacing.S)
                                .semantics { contentDescription = "Practice note: $note" },
                        )
                    }
                }
                Text(
                    if (page == ReaderLessonState.APPENDIX) "Back of the notebook" else "${page + 1} / ${ReaderLessonState.LAST_STORY_PAGE + 1}",
                    style = HearthText.Caption.copy(fontFeatureSettings = "tnum"),
                    color = palette.textTertiary,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
            }
        }
    }
}

@Composable
private fun PracticeNoteField(value: String, onValueChange: (String) -> Unit, onSave: () -> Unit) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        Box(
            Modifier.weight(1f).heightIn(min = 48.dp).clip(shape).background(palette.bg)
                .border(1.dp, palette.hairline, shape).padding(Hearth.Spacing.M),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) Text("Your practice note…", style = HearthText.Body, color = palette.textTertiary)
            BasicTextField(
                value = value,
                onValueChange = { onValueChange(it.take(140)) },
                singleLine = true,
                textStyle = HearthText.Body.copy(color = palette.text),
                cursorBrush = SolidColor(palette.ember),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onSave() }),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Practice note" },
            )
        }
        EmberButton("Save", onClick = onSave)
    }
}
