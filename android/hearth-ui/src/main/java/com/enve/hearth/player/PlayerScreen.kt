package com.enve.hearth.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.FastForward
import androidx.compose.material.icons.outlined.FastRewind
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.PauseCircle
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.hearth.shell.profileViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.BookSource
import com.enve.engine.clubs.ClubsFacade
import com.enve.engine.playback.LiveCaptionsState
import com.enve.engine.playback.ReadAloudLyricLine
import com.enve.hearth.design.CoverTile
import com.enve.hearth.design.EmberGlow
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthDismissState
import com.enve.hearth.design.HearthDismissStyle
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.hearthDisplay
import com.enve.hearth.detail.FilterLinkRow
import com.enve.hearth.library.BookFilter
import com.enve.hearth.library.BookFilterKind
import com.enve.hearth.library.contributorNames
import com.enve.hearth.library.seriesLabel
import com.enve.hearth.library.seriesPosition
import com.enve.hearth.library.seriesPositionLabel
import com.enve.engine.library.LibraryDownloadStatus
import kotlin.math.roundToInt
import com.enve.hearth.design.hearthDismissExclusion
import com.enve.hearth.shell.LocalStoryCompanion
import com.enve.hearth.shell.StoryRequest
import com.enve.hearth.design.hearthDismissGesture
import com.enve.hearth.design.rememberHearthDismissState

enum class PlayerSheet { SPEED, SLEEP, CHAPTERS, BOOKMARKS, HISTORY, QUEUE, AMBIENT, PRACTICE, RECOVERY, LANDMARKS, STOPS }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlayerScreen(
    onDismiss: () -> Unit,
    topAction: @Composable () -> Unit = {},
    clubs: ClubsFacade? = null,
    onOpenFilter: (BookFilter) -> Unit = {},
    startReadingKey: String? = null,
) {
    val vm: HearthPlayerViewModel = profileViewModel()
    val transport by vm.transport.collectAsStateWithLifecycle()
    val now by vm.nowPlaying.collectAsStateWithLifecycle()
    val nowBook by vm.nowBook.collectAsStateWithLifecycle()
    val nextInSeries by vm.nextInSeries.collectAsStateWithLifecycle()
    val nextDownloadState by vm.nextDownloadState.collectAsStateWithLifecycle()
    val nextDownloadFailedKey by vm.nextDownloadFailedKey.collectAsStateWithLifecycle()
    val chapters by vm.chapters.collectAsStateWithLifecycle()
    val chapterIndex by vm.currentChapterIndex.collectAsStateWithLifecycle()
    val sleepRemaining by vm.sleepRemainingSec.collectAsStateWithLifecycle()
    val queue by vm.queue.collectAsStateWithLifecycle()
    val bookmarks by vm.bookmarks.collectAsStateWithLifecycle()
    val clips by vm.clips.collectAsStateWithLifecycle()
    val clipBookKey by vm.clipBookKey.collectAsStateWithLifecycle()
    val skipForwardSeconds by vm.skipForwardSeconds.collectAsStateWithLifecycle()
    val skipBackwardSeconds by vm.skipBackwardSeconds.collectAsStateWithLifecycle()
    val readAloud by vm.readAloud.collectAsStateWithLifecycle()
    val companionState by vm.companions.state.collectAsStateWithLifecycle()
    var companionsOpen by remember { mutableStateOf(false) }
    val liveCaptions by vm.liveCaptions.collectAsStateWithLifecycle()
    val captionMessage by vm.captionMessage.collectAsStateWithLifecycle()
    val transcriptionModel by vm.transcriptionModel.collectAsStateWithLifecycle()
    val palette = Hearth.palette
    var sheet by remember { mutableStateOf<PlayerSheet?>(null) }
    var moreOpen by remember { mutableStateOf(false) }
    var findOpen by rememberSaveable(now?.bookKey) { mutableStateOf(false) }
    var readMode by remember(now?.bookKey, startReadingKey) { mutableStateOf(startReadingKey != null && startReadingKey == now?.bookKey) }
    val readAvailable = readAloud.available && readAloud.bookKey == now?.bookKey
    val showReadMode = readMode && readAvailable
    var captionsOn by rememberSaveable(now?.bookKey) { mutableStateOf(false) }
    val captionBookKey = now?.bookKey?.takeIf { captionsOn && !readAvailable && transport.hasMedia }
    LifecycleStartEffect(captionBookKey) {
        captionBookKey?.let(vm::startCaptions)
        onStopOrDispose { if (captionBookKey != null) vm.stopCaptions() }
    }
    val captionState = liveCaptions.takeUnless { it is LiveCaptionsState.Active && it.bookKey != captionBookKey }
        ?: LiveCaptionsState.Off
    val sentences = remember(readAloud, readAvailable) {
        if (readAvailable) PlayerPracticePolicy.reliableLines(readAloud.lines) else emptyList()
    }
    val companion = LocalStoryCompanion.current
    var story by remember(now?.bookKey) { mutableStateOf<StoryRequest?>(null) }
    story?.let { companion?.invoke(it) { story = null } }
    val openStory: (Long) -> Unit = { position ->
        nowBook?.takeIf { it.uniqueKey == now?.bookKey }?.let {
            story = StoryRequest(it.copy(chapters = chapters.ifEmpty { it.chapters }), position, sentences) {
                vm.seekTo(PlayerPracticePolicy.briefRewindTarget(position))
            }
        }
    }
    var stepBySentence by rememberSaveable { mutableStateOf(true) }
    val practice = vm.practice
    PlayerPracticeEffects(vm, practice)
    PlayerClubStopsEffect(clubs, vm, practice)
    val loop = practice.loop?.takeIf { it.bookKey == now?.bookKey }
    val browseMs = practice.browse?.takeIf { it.bookKey == now?.bookKey }?.positionMs
    val held = practice.held?.takeIf { it.bookKey == now?.bookKey }
    val stops = practice.stops.takeIf { practice.bookKey == now?.bookKey }.orEmpty()
    val landmarks = remember(now?.bookKey, bookmarks, clips, clipBookKey, practice.sleepStarts, stops) {
        PlayerTimelinePolicy.landmarks(now?.bookKey, bookmarks, clips, clipBookKey, practice.sleepStarts, stops)
    }
    val narrationAt: (Long) -> ReadAloudLyricLine? = remember(sentences) { { time -> PlayerPracticePolicy.lineAt(sentences, time) } }
    val chapterTitleAt: (Long) -> String? = remember(chapters) {
        { time -> chapters.lastOrNull { it.startTime * 1000L <= time }?.title }
    }
    val dismissState = rememberHearthDismissState(HearthDismissStyle.Cover, onDismiss)

    Box(Modifier.fillMaxSize().hearthDismissGesture(dismissState).background(palette.bgSunken)) {
        EmberGlow(color = palette.ember, playing = transport.isPlaying, modifier = Modifier.fillMaxSize())

        BoxWithConstraints(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(),
        ) {
            val twoPane = maxWidth >= 480.dp && maxWidth > maxHeight
            val shortPanel = maxHeight < if (twoPane) 320.dp else 620.dp
            val sideHeader = twoPane && shortPanel
            val compactPanel = maxWidth < 380.dp || maxHeight < 760.dp || Hearth.typeCompact
            val horizontalPadding = when {
                maxWidth < 380.dp || sideHeader -> Hearth.Spacing.M
                maxWidth < 440.dp -> Hearth.Spacing.L
                else -> Hearth.Spacing.XL
            }
            val readModeHeight = maxHeight * if (twoPane) 0.52f else 0.38f
            val coverWidth = if (twoPane) {
                minOf(maxHeight * if (shortPanel) 0.36f else 0.52f, maxWidth * 0.32f, 360.dp)
            } else {
                minOf(maxWidth * 0.76f, maxHeight * 0.35f, (maxHeight - 420.dp).coerceIn(84.dp, 460.dp))
            }
            val sectionGap = when {
                shortPanel -> Hearth.Spacing.S
                compactPanel -> Hearth.Spacing.M
                else -> Hearth.Spacing.XXL
            }
            val utilityGap = when {
                shortPanel -> Hearth.Spacing.S
                compactPanel -> Hearth.Spacing.L
                else -> Hearth.Spacing.XXXL
            }
            val playButtonSize = if (compactPanel) 64.dp else 76.dp
            val playIconSize = if (compactPanel) 34.dp else 38.dp
            val transportIconSize = if (compactPanel) 30.dp else 34.dp
            val transportTouchPadding = maxOf(Hearth.Spacing.S, (48.dp - transportIconSize) / 2)
            val utilityIconSize = if (compactPanel) 22.dp else 24.dp
            val utilityTextSize = if (compactPanel) 11.sp else 12.sp

            val book: @Composable ColumnScope.() -> Unit = {
                if (showReadMode) {
                    PlayerReadAloudLyrics(
                        state = readAloud,
                        onSeek = vm::seekToReadAloudLine,
                        modifier = Modifier.fillMaxWidth().height(readModeHeight),
                    )
                } else if (captionBookKey != null) {
                    PlayerLiveCaptions(
                        state = captionState,
                        model = transcriptionModel,
                        message = captionMessage,
                        positionMs = transport.positionMs,
                        onSeek = vm::seekTo,
                        onInstallModel = { vm.installCaptionModel(captionBookKey) },
                        modifier = Modifier.fillMaxWidth().height(readModeHeight),
                    )
                } else {
                    CoverTile(
                        model = now?.coverUrl,
                        title = now?.title,
                        author = now?.author,
                        mediaType = AppMediaType.AUDIOBOOK,
                        modifier = Modifier.width(coverWidth),
                    )
                }
                Spacer(Modifier.height(sectionGap))
                val chapterTitle = chapters.getOrNull(chapterIndex)?.title
                Text(
                    when {
                        chapterTitle == null -> "Now playing"
                        chapterTitle.contains("chapter", ignoreCase = true) -> chapterTitle
                        else -> "Chapter ${chapterIndex + 1} · $chapterTitle"
                    }.uppercase(),
                    style = HearthText.Overline,
                    color = palette.textSecondary,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(Hearth.Spacing.S))
                Text(
                    now?.title ?: "",
                    style = hearthDisplay(if (compactPanel) 20.sp else 24.sp, FontWeight.SemiBold),
                    color = palette.text,
                    maxLines = 2,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().semantics {
                        customActions = listOf(CustomAccessibilityAction("Close player") { onDismiss(); true })
                    },
                )
                val authors = contributorNames(nowBook?.author ?: now?.author)
                if (authors.isNotEmpty()) {
                    Spacer(Modifier.height(Hearth.Spacing.XS))
                    FilterLinkRow(
                        names = authors,
                        kind = BookFilterKind.AUTHOR,
                        style = HearthText.Body.copy(fontSize = if (compactPanel) 14.sp else 16.sp),
                        color = palette.textSecondary,
                        onOpenFilter = onOpenFilter,
                    )
                }
                val seriesBook = nowBook
                seriesBook?.seriesName?.takeIf { it.isNotBlank() }?.let { series ->
                    Spacer(Modifier.height(Hearth.Spacing.XS))
                    HearthChip(
                        label = seriesLabel(series, seriesPosition(seriesBook)),
                        selected = false,
                        onClick = { onOpenFilter(BookFilter(BookFilterKind.SERIES, series)) },
                    )
                }
            }

            val controls: @Composable ColumnScope.() -> Unit = {
                val scrubChapter by vm.scrubChapter.collectAsStateWithLifecycle()
                val chapterNow = chapters.getOrNull(chapterIndex)
                val chapterStartMs = (chapterNow?.startTime ?: 0L) * 1000
                val chapterEndMs = ((chapterNow?.endTime ?: 0L) * 1000).takeIf { it > chapterStartMs }
                    ?: transport.durationMs
                val chapterScope = scrubChapter && chapterNow != null && chapterEndMs > chapterStartMs
                val spanStartMs = if (chapterScope) chapterStartMs else 0L
                val spanLenMs = ((if (chapterScope) chapterEndMs else transport.durationMs) - spanStartMs).coerceAtLeast(1L)
                val ribbon = remember(landmarks, practice.hiddenLandmarks, spanStartMs, spanLenMs) {
                    PlayerTimelinePolicy.visible(
                        landmarks,
                        practice.hiddenLandmarks,
                        spanStartMs,
                        spanLenMs,
                        (spanLenMs * PlayerTimelinePolicy.LANDMARK_MIN_GAP_FRACTION).toLong(),
                    )
                }
                val nextLandmark = PlayerTimelinePolicy.nextLandmark(ribbon.shown, transport.positionMs)
                val previousLandmark = PlayerTimelinePolicy.previousLandmark(ribbon.shown, transport.positionMs)
                ChapterScrubber(
                    positionMs = (transport.positionMs - spanStartMs).coerceIn(0L, spanLenMs),
                    durationMs = spanLenMs,
                    startMs = spanStartMs,
                    bookKey = now?.bookKey,
                    landmarks = ribbon.shown,
                    browseMs = browseMs,
                    browsing = practice.browsing,
                    destination = { time -> narrationAt(time)?.text ?: chapterTitleAt(time) },
                    chapters = if (chapterScope) emptyList() else chapters.map { it.startTime * 1000f / (transport.durationMs.takeIf { d -> d > 0 } ?: 1L) },
                    loopStart = loop?.startMs?.let { ((it - spanStartMs).toFloat() / spanLenMs).takeIf { f -> f in 0f..1f } },
                    loopEnd = loop?.endMs?.let { ((it - spanStartMs).toFloat() / spanLenMs).takeIf { f -> f in 0f..1f } },
                    landmarkActions = listOfNotNull(
                        previousLandmark?.let { mark ->
                            CustomAccessibilityAction("Previous ${mark.kind.singular.lowercase()}: ${mark.label}") { practice.jumpTo(vm, mark.startMs); true }
                        },
                        nextLandmark?.let { mark ->
                            CustomAccessibilityAction("Next ${mark.kind.singular.lowercase()}: ${mark.label}") { practice.jumpTo(vm, mark.startMs); true }
                        },
                    ),
                    onSeek = { fraction -> practice.jumpTo(vm, spanStartMs + (fraction * spanLenMs).toLong()) },
                    onBrowse = { fraction -> practice.browseTo(vm, spanStartMs + (fraction * spanLenMs).toLong()) },
                    dismissState = dismissState,
                )
                if (transport.hasMedia) {
                    Spacer(Modifier.height(Hearth.Spacing.S))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
                    ) {
                        if (chapters.isNotEmpty()) {
                            PlayerSegmentToggle(
                                options = listOf(false to "Book", true to "Chapter"),
                                selected = scrubChapter,
                                actionPrefix = "Scrub across",
                                onSelect = vm::setScrubChapter,
                            )
                        }
                        PlayerBrowseToggle(browsing = practice.browsing, onToggle = practice::enableBrowsing)
                        if (sentences.isNotEmpty()) {
                            PlayerSegmentToggle(
                                options = listOf(true to "Sentence", false to "Time"),
                                selected = stepBySentence,
                                actionPrefix = "Skip buttons step by",
                                onSelect = { stepBySentence = it },
                            )
                        }
                    }
                }
                if (browseMs != null) {
                    Spacer(Modifier.height(Hearth.Spacing.S))
                    PlayerBrowseCard(
                        browseMs = browseMs,
                        chapterTitle = chapterTitleAt(browseMs),
                        narration = narrationAt(browseMs)?.text,
                        liveMs = transport.positionMs,
                        playing = transport.isPlaying,
                        onJump = { practice.jumpTo(vm, browseMs) },
                        onFollow = practice::followAudio,
                    )
                }

                Spacer(Modifier.height(sectionGap))
                val previousChapterTarget = PlayerPracticePolicy.previousChapterTarget(chapters, chapterIndex, transport.positionMs)
                val restartsChapter = previousChapterTarget != null && previousChapterTarget == chapterNow
                val canGoNextChapter = chapterIndex in 0 until chapters.lastIndex
                val sentenceSteps = stepBySentence && sentences.isNotEmpty()
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Filled.SkipPrevious,
                            contentDescription = if (restartsChapter) "Restart chapter" else "Previous chapter",
                            tint = if (previousChapterTarget != null) palette.text else palette.textSecondary,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable(enabled = previousChapterTarget != null, role = Role.Button) {
                                    previousChapterTarget?.let(vm::seekToChapter)
                                }
                                .padding(transportTouchPadding)
                                .size(transportIconSize),
                        )
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        if (sentenceSteps) {
                            SentenceStepButton(
                                forward = false,
                                target = PlayerPracticePolicy.previousSentence(sentences, transport.positionMs),
                                skipSeconds = skipBackwardSeconds,
                                iconSize = transportIconSize,
                                touchPadding = transportTouchPadding,
                                onStep = vm::seekToReadAloudLine,
                                onSkip = vm::skipBackward,
                            )
                        } else {
                            SkipIntervalButton(
                                seconds = skipBackwardSeconds,
                                forward = false,
                                tint = palette.text,
                                iconSize = transportIconSize,
                                touchPadding = transportTouchPadding,
                                onClick = vm::skipBackward,
                            )
                        }
                    }
                    Box(
                        Modifier.size(playButtonSize).clip(CircleShape).background(palette.ember).clickable { vm.togglePlay() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            if (transport.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = if (transport.isPlaying) "Pause" else "Play",
                            tint = palette.readableOnEmber, modifier = Modifier.size(playIconSize),
                        )
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        if (sentenceSteps) {
                            SentenceStepButton(
                                forward = true,
                                target = PlayerPracticePolicy.nextSentence(sentences, transport.positionMs),
                                skipSeconds = skipForwardSeconds,
                                iconSize = transportIconSize,
                                touchPadding = transportTouchPadding,
                                onStep = vm::seekToReadAloudLine,
                                onSkip = vm::skipForward,
                            )
                        } else {
                            SkipIntervalButton(
                                seconds = skipForwardSeconds,
                                forward = true,
                                tint = palette.text,
                                iconSize = transportIconSize,
                                touchPadding = transportTouchPadding,
                                onClick = vm::skipForward,
                            )
                        }
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Filled.SkipNext,
                            contentDescription = "Next chapter",
                            tint = if (canGoNextChapter) palette.text else palette.textSecondary,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable(enabled = canGoNextChapter, role = Role.Button) { vm.nextChapter() }
                                .padding(transportTouchPadding)
                                .size(transportIconSize),
                        )
                    }
                }

                if (loop != null || practice.recovery?.takeIf { it.bookKey == now?.bookKey } != null) {
                    Spacer(Modifier.height(Hearth.Spacing.S))
                    PlayerPracticeBanner(
                        practice = practice,
                        bookKey = now?.bookKey,
                        onOpenPractice = { sheet = PlayerSheet.PRACTICE },
                        onOpenRecovery = { sheet = PlayerSheet.RECOVERY },
                        onStory = if (companion != null && nowBook != null) openStory else null,
                        onExitLoop = { practice.exitLoop(vm) },
                    )
                }
                val stopReached = practice.stopReached?.takeIf { practice.bookKey == now?.bookKey }
                if (stopReached != null) {
                    Spacer(Modifier.height(Hearth.Spacing.S))
                    PlayerStopBanner(
                        stop = stopReached,
                        narration = narrationAt(stopReached.positionMs)?.text,
                        clubs = clubs,
                        onContinue = { practice.continuePastStop(vm) },
                        onDismiss = practice::dismissStop,
                        onCompleted = { practice.completeClubStop(stopReached) },
                    )
                }
                val returnChoices = if (loop == null && browseMs == null) {
                    PlayerTimelinePolicy.returnChoices(held, now?.bookKey, transport.positionMs)
                } else {
                    null
                }
                if (returnChoices != null) {
                    Spacer(Modifier.height(Hearth.Spacing.S))
                    PlayerReturnBanner(
                        choices = returnChoices,
                        heldDetail = chapterTitleAt(returnChoices.heldMs),
                        liveDetail = chapterTitleAt(returnChoices.liveMs),
                        onBack = { practice.returnToHeld(vm) },
                        onKeep = practice::keepLive,
                    )
                }
                Spacer(Modifier.height(utilityGap))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(if (compactPanel) Hearth.Spacing.XS else Hearth.Spacing.S),
                ) {
                    UtilityPill(
                        Icons.Outlined.Speed,
                        speedLabel(transport.speed),
                        utilityIconSize,
                        utilityTextSize,
                        Modifier.weight(1f),
                    ) { sheet = PlayerSheet.SPEED }
                    UtilityPill(
                        Icons.AutoMirrored.Outlined.List,
                        "Chapters",
                        utilityIconSize,
                        utilityTextSize,
                        Modifier.weight(1f),
                    ) { sheet = PlayerSheet.CHAPTERS }
                    if (readAvailable) {
                        UtilityPill(
                            Icons.AutoMirrored.Outlined.MenuBook,
                            "Read",
                            utilityIconSize,
                            utilityTextSize,
                            Modifier.weight(1f).testTag("Player.ReadModeToggle"),
                            selected = readMode,
                        ) { readMode = !readMode }
                    }
                    Box(Modifier.weight(1f)) {
                        UtilityPill(
                            Icons.Outlined.MoreHoriz,
                            "More",
                            utilityIconSize,
                            utilityTextSize,
                            Modifier.fillMaxWidth().semantics {
                                stateDescription = sleepRemaining?.let { "Sleep timer ${fmt(it * 1000)} remaining" } ?: ""
                            },
                            active = sleepRemaining != null,
                            accessibilityLabel = "More player tools",
                        ) { moreOpen = true }
                        DropdownMenu(
                            expanded = moreOpen,
                            onDismissRequest = { moreOpen = false },
                            shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 4.dp else Hearth.Radius.Inner),
                            containerColor = palette.bgElevated,
                            tonalElevation = 0.dp,
                            shadowElevation = if (Hearth.eink.borderInsteadOfShadow) 0.dp else 8.dp,
                            border = BorderStroke(1.dp, palette.hairline),
                        ) {
                            DropdownMenuItem(
                                text = { Text(sleepRemaining?.let { "Sleep · ${fmt(it * 1000)}" } ?: "Sleep", color = palette.text) },
                                leadingIcon = { Icon(Icons.Outlined.Bedtime, null, tint = if (sleepRemaining != null) palette.ember else palette.textSecondary) },
                                onClick = { moreOpen = false; sheet = PlayerSheet.SLEEP },
                            )
                            if (companion != null && nowBook?.uniqueKey == now?.bookKey && nowBook != null && transport.hasMedia) {
                                DropdownMenuItem(
                                    text = { Text("Story Guide · Where was I?", color = palette.text) },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Outlined.MenuBook, null, tint = palette.textSecondary) },
                                    onClick = { moreOpen = false; openStory(transport.positionMs) },
                                )
                            }
                            if (transport.hasMedia) DropdownMenuItem(
                                text = { Text("Find in audiobook", color = palette.text) },
                                leadingIcon = { Icon(Icons.Outlined.Search, null, tint = palette.textSecondary) },
                                onClick = { moreOpen = false; findOpen = true },
                            )
                            if (transport.hasMedia && !readAvailable && now != null) DropdownMenuItem(
                                text = { Text(if (captionsOn) "Live captions · on" else "Live captions", color = palette.text) },
                                leadingIcon = { Icon(Icons.Outlined.ClosedCaption, null, tint = if (captionsOn) palette.ember else palette.textSecondary) },
                                modifier = Modifier.testTag("Player.LiveCaptionsToggle"),
                                onClick = { moreOpen = false; captionsOn = !captionsOn },
                            )
                            if (transport.hasMedia) {
                                val saved = held?.positionMs
                                DropdownMenuItem(
                                    text = { Text(if (saved == null) "Hold my place" else "Return to " + fmt(saved), color = palette.text) },
                                    onClick = {
                                        moreOpen = false
                                        if (saved == null) practice.holdHere(vm) else practice.returnToHeld(vm)
                                    },
                                )
                                if (saved != null) DropdownMenuItem(
                                    text = { Text("Clear held place", color = palette.textSecondary) },
                                    onClick = { practice.keepLive(); moreOpen = false },
                                )
                            }
                            if (transport.hasMedia) DropdownMenuItem(
                                text = { Text(if (loop != null) "Practice loop · on" else "Practice loop", color = palette.text) },
                                leadingIcon = { Icon(Icons.Outlined.Repeat, null, tint = if (loop != null) palette.ember else palette.textSecondary) },
                                onClick = { moreOpen = false; sheet = PlayerSheet.PRACTICE },
                            )
                            if (transport.hasMedia) DropdownMenuItem(
                                text = {
                                    Text(
                                        when {
                                            stops.isEmpty() -> "Stop points"
                                            practice.autoStop -> "Stop points · ${stops.size}"
                                            else -> "Stop points · off"
                                        },
                                        color = palette.text,
                                    )
                                },
                                leadingIcon = { Icon(Icons.Outlined.PauseCircle, null, tint = if (stops.isNotEmpty() && practice.autoStop) palette.ember else palette.textSecondary) },
                                onClick = { moreOpen = false; sheet = PlayerSheet.STOPS },
                            )
                            val companionBook = nowBook?.takeIf { it.source == BookSource.ENVE_LIBRARY && it.uniqueKey == now?.bookKey }
                            if (companionBook != null) DropdownMenuItem(
                                text = { Text("Companion PDFs", color = palette.text) },
                                leadingIcon = { Icon(Icons.Outlined.PictureAsPdf, null, tint = palette.textSecondary) },
                                onClick = {
                                    moreOpen = false
                                    companionsOpen = true
                                    vm.companions.load(companionBook)
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Session history", color = palette.text) },
                                leadingIcon = { Icon(Icons.Outlined.History, null, tint = palette.textSecondary) },
                                onClick = { moreOpen = false; sheet = PlayerSheet.HISTORY },
                            )
                            DropdownMenuItem(
                                text = { Text("Bookmarks", color = palette.text) },
                                leadingIcon = { Icon(Icons.Outlined.Bookmark, null, tint = palette.textSecondary) },
                                onClick = { moreOpen = false; sheet = PlayerSheet.BOOKMARKS },
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (ribbon.collapsed.isNotEmpty()) "Timeline landmarks · some hidden" else "Timeline landmarks",
                                        color = palette.text,
                                    )
                                },
                                leadingIcon = { Icon(Icons.Outlined.Flag, null, tint = palette.textSecondary) },
                                onClick = { moreOpen = false; sheet = PlayerSheet.LANDMARKS },
                            )
                            DropdownMenuItem(
                                text = { Text(if (queue.isEmpty()) "Queue" else "Queue ${queue.size}", color = palette.text) },
                                leadingIcon = { Icon(Icons.AutoMirrored.Outlined.QueueMusic, null, tint = palette.textSecondary) },
                                onClick = { moreOpen = false; sheet = PlayerSheet.QUEUE },
                            )
                            DropdownMenuItem(
                                text = { Text("Ambient sound", color = palette.text) },
                                leadingIcon = { Icon(Icons.Outlined.GraphicEq, null, tint = palette.textSecondary) },
                                onClick = { moreOpen = false; sheet = PlayerSheet.AMBIENT },
                            )
                            nextInSeries?.let { next ->
                                val failed = nextDownloadFailedKey == next.book.uniqueKey ||
                                    nextDownloadState.status == LibraryDownloadStatus.FAILED
                                val status = when {
                                    nextDownloadState.status == LibraryDownloadStatus.QUEUED -> "Queued"
                                    nextDownloadState.isActive -> "Downloading ${(nextDownloadState.progress.coerceIn(0f, 1f) * 100).roundToInt()}%"
                                    nextDownloadState.status == LibraryDownloadStatus.COMPLETED -> "Downloaded"
                                    failed -> "Failed, tap to retry"
                                    else -> null
                                }
                                val title = listOfNotNull(next.position?.let { "#" + seriesPositionLabel(it) }, next.book.title).joinToString(" ")
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text("Download next", color = palette.text)
                                            Text(
                                                listOfNotNull(title, status).joinToString(" · "),
                                                style = HearthText.Caption,
                                                color = if (failed) palette.statusError else palette.textSecondary,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    },
                                    leadingIcon = { Icon(Icons.Outlined.Download, null, tint = palette.textSecondary) },
                                    enabled = !nextDownloadState.isActive && nextDownloadState.status != LibraryDownloadStatus.COMPLETED,
                                    onClick = { moreOpen = false; vm.downloadNextInSeries() },
                                )
                            }
                        }
                    }
                }
            }

            val header: @Composable () -> Unit = {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = if (twoPane || shortPanel) 0.dp else Hearth.Spacing.S),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Outlined.KeyboardArrowDown,
                            contentDescription = "Close",
                            tint = palette.textSecondary,
                            modifier = Modifier.size(30.dp),
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    topAction()
                }
            }

            Column(
                Modifier.fillMaxSize().padding(horizontal = horizontalPadding),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (!sideHeader) header()
                if (twoPane) {
                    Row(
                        Modifier.widthIn(max = 900.dp).fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(if (sideHeader) Hearth.Spacing.L else Hearth.Spacing.XXXL),
                    ) {
                        Column(
                            Modifier.weight(0.4f).fillMaxHeight().verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            if (sideHeader) header()
                            book()
                        }
                        Column(
                            Modifier.weight(0.6f).fillMaxHeight().verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            content = controls,
                        )
                    }
                } else {
                    Column(
                        Modifier.widthIn(max = 560.dp).fillMaxSize().verticalScroll(rememberScrollState())
                            .padding(vertical = Hearth.Spacing.S),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = if (this@BoxWithConstraints.maxHeight > 1000.dp) {
                            Arrangement.spacedBy(48.dp, Alignment.CenterVertically)
                        } else {
                            Arrangement.SpaceEvenly
                        },
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, content = book)
                        Column(
                            Modifier.padding(top = if (shortPanel) 0.dp else Hearth.Spacing.M),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            content = controls,
                        )
                    }
                }
            }
        }
    }

    PlayerSheets(sheet = sheet, vm = vm, practice = practice, onDismiss = { sheet = null })
    val companionDocument = companionState.document
    if (companionDocument != null) {
        PlayerCompanionViewer(
            document = companionDocument,
            view = companionState.view,
            playing = transport.isPlaying,
            onTogglePlay = vm::togglePlay,
            onView = vm.companions::updateView,
            onClose = {
                companionsOpen = false
                vm.companions.close()
            },
        )
    } else if (companionsOpen) {
        PlayerCompanionSheet(
            state = companionState,
            onOpen = vm.companions::open,
            onDismiss = { companionsOpen = false },
        )
    }
    if (findOpen) FindNarrationSheet(vm, onDismiss = { findOpen = false })
}

@Composable
private fun SkipIntervalButton(
    seconds: Int,
    forward: Boolean,
    tint: Color,
    iconSize: Dp,
    touchPadding: Dp,
    onClick: () -> Unit,
) {
    val direction = if (forward) "forward" else "back"
    Box(
        modifier = Modifier
            .semantics {
                contentDescription = "Skip $direction $seconds seconds"
            }
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(touchPadding)
            .size(iconSize),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.Replay,
            contentDescription = null,
            tint = tint,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { scaleX = if (forward) -1f else 1f },
        )
        Text(
            text = seconds.toString(),
            color = tint,
            fontSize = with(LocalDensity.current) { (iconSize * 0.28f).toSp() },
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            modifier = Modifier.offset(y = iconSize / 24),
        )
    }
}

@Composable
private fun SentenceStepButton(
    forward: Boolean,
    target: ReadAloudLyricLine?,
    skipSeconds: Int,
    iconSize: Dp,
    touchPadding: Dp,
    onStep: (ReadAloudLyricLine) -> Unit,
    onSkip: () -> Unit,
) {
    val palette = Hearth.palette
    val label = if (forward) "Next sentence" else "Previous sentence"
    val skipLabel = "Skip ${if (forward) "forward" else "back"} $skipSeconds seconds"
    Icon(
        imageVector = if (forward) Icons.Outlined.FastForward else Icons.Outlined.FastRewind,
        contentDescription = null,
        tint = if (target != null) palette.text else palette.textSecondary,
        modifier = Modifier
            .semantics {
                contentDescription = label
                customActions = listOf(CustomAccessibilityAction(skipLabel) { onSkip(); true })
            }
            .clip(CircleShape)
            .combinedClickable(
                role = Role.Button,
                onLongClickLabel = skipLabel,
                onLongClick = onSkip,
                onClick = { if (target != null) onStep(target) else onSkip() },
            )
            .padding(touchPadding)
            .size(iconSize),
    )
}

@Composable
private fun PlayerSegmentToggle(
    options: List<Pair<Boolean, String>>,
    selected: Boolean,
    actionPrefix: String,
    onSelect: (Boolean) -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = if (eink.sharpCorners) RoundedCornerShape(4.dp) else CircleShape
    Row(
        Modifier
            .clip(shape)
            .background(palette.bgElevated)
            .border(1.dp, palette.hairline, shape)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEach { (value, label) ->
            val active = value == selected
            Box(
                Modifier
                    .clip(shape)
                    .background(if (active && !eink.active) palette.ember else Color.Transparent)
                    .then(if (active && eink.active) Modifier.border(2.dp, palette.ember, shape) else Modifier)
                    .semantics { stateDescription = if (active) "Selected" else "Not selected" }
                    .clickable(role = Role.Button, onClickLabel = "$actionPrefix ${label.lowercase()}") { onSelect(value) }
                    .sizeIn(minWidth = 76.dp, minHeight = 48.dp)
                    .padding(horizontal = Hearth.Spacing.S, vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = HearthText.Caption.copy(fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium),
                    color = when {
                        active && eink.active -> palette.ember
                        active -> palette.readableOnEmber
                        else -> palette.textSecondary
                    },
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun PlayerBrowseToggle(browsing: Boolean, onToggle: (Boolean) -> Unit) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = if (eink.sharpCorners) RoundedCornerShape(4.dp) else CircleShape
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(if (browsing && !eink.active) palette.ember else palette.bgElevated)
            .border(if (browsing && eink.active) 2.dp else 1.dp, if (browsing) palette.ember else palette.hairline, shape)
            .toggleable(value = browsing, role = Role.Switch, onValueChange = onToggle)
            .semantics { contentDescription = "Preview the timeline without moving the audio" }
            .padding(horizontal = Hearth.Spacing.M),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "Preview",
            style = HearthText.Caption.copy(fontWeight = if (browsing) FontWeight.SemiBold else FontWeight.Medium),
            color = when {
                browsing && eink.active -> palette.ember
                browsing -> palette.readableOnEmber
                else -> palette.textSecondary
            },
            maxLines = 1,
        )
    }
}

@Composable
private fun UtilityPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    iconSize: Dp,
    textSize: TextUnit,
    modifier: Modifier = Modifier,
    selected: Boolean? = null,
    active: Boolean = false,
    accessibilityLabel: String = label,
    onClick: () -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 4.dp else Hearth.Radius.Inner)
    val highlighted = selected == true || active
    val tint = if (highlighted) palette.ember else palette.textSecondary
    Column(
        modifier
            .sizeIn(minHeight = 52.dp)
            .clip(shape)
            .then(if (highlighted && eink.active) Modifier.border(2.dp, palette.ember, shape) else Modifier)
            .then(
                if (selected != null) {
                    Modifier.toggleable(value = selected, role = Role.Switch, onValueChange = { onClick() })
                } else {
                    Modifier.clickable(onClick = onClick)
                },
            )
            .padding(horizontal = Hearth.Spacing.XS, vertical = Hearth.Spacing.S),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Icon(icon, contentDescription = accessibilityLabel, tint = tint, modifier = Modifier.size(iconSize))
        Text(
            label,
            style = HearthText.Overline.copy(fontSize = textSize, letterSpacing = 0.5.sp),
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ChapterScrubber(
    positionMs: Long,
    durationMs: Long,
    chapters: List<Float>,
    bookKey: String?,
    startMs: Long,
    landmarks: List<TimelineLandmark>,
    browseMs: Long?,
    browsing: Boolean,
    loopStart: Float?,
    loopEnd: Float?,
    landmarkActions: List<CustomAccessibilityAction>,
    destination: (Long) -> String?,
    onSeek: (Float) -> Unit,
    onBrowse: (Float) -> Unit,
    dismissState: HearthDismissState,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val progress = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    var dragFraction by remember(bookKey, startMs, durationMs) { mutableStateOf<Float?>(null) }
    var precision by remember { mutableStateOf(1f) }
    val commit by rememberUpdatedState(if (browsing) onBrowse else onSeek)
    val browseFraction = browseMs?.let { ((it - startMs).toFloat() / durationMs).takeIf { f -> f in 0f..1f } }
    val shown = dragFraction ?: browseFraction ?: progress
    val detached = browsing && (dragFraction != null || browseFraction != null)
    val fillTo = if (detached) progress else shown

    Box(Modifier.fillMaxWidth()) {
        dragFraction?.let { fraction ->
            val time = startMs + (fraction * durationMs).toLong()
            val detail = destination(time)
            val factor = if (precision < 1f) " · $precision× precision" else ""
            Text(
                listOfNotNull(fmt(time) + factor, detail).joinToString("  "),
                modifier = Modifier.align(Alignment.TopCenter).offset(y = (-38).dp)
                    .background(palette.bgElevated, RoundedCornerShape(if (eink.sharpCorners) 0.dp else 12.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                color = palette.text, style = HearthText.Caption, maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(top = if (landmarks.isEmpty() && loopStart == null && loopEnd == null) 36.dp else 46.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(fmt(positionMs), style = HearthText.Caption, color = palette.textSecondary)
            Text("-" + fmt((durationMs - positionMs).coerceAtLeast(0)), style = HearthText.Caption, color = palette.textSecondary)
        }
        Canvas(
            Modifier.fillMaxWidth().height(48.dp).hearthDismissExclusion(dismissState)
                .semantics {
                    contentDescription = if (browsing) "Preview position, audio keeps playing" else "Playback position"
                    stateDescription = buildString {
                        append(fmt(positionMs) + " of " + fmt(durationMs))
                        browseFraction?.let { append(", previewing " + fmt((it * durationMs).toLong())) }
                        if (loopStart != null && loopEnd != null) append(", practice loop set")
                        if (landmarks.isNotEmpty()) append(", ${landmarks.size} landmarks")
                    }
                    progressBarRangeInfo = ProgressBarRangeInfo(browseFraction ?: progress, 0f..1f)
                    setProgress { target -> commit(target.coerceIn(0f, 1f)); true }
                    customActions = landmarkActions
                }
                .pointerInput(bookKey, startMs, durationMs) {
                    var originY = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            originY = offset.y
                            precision = 1f
                            dragFraction = (offset.x / size.width).coerceIn(0f, 1f)
                        },
                        onHorizontalDrag = { change, delta ->
                            val rise = originY - change.position.y
                            precision = when {
                                rise >= 156.dp.toPx() -> 0.1f
                                rise >= 104.dp.toPx() -> 0.25f
                                rise >= 52.dp.toPx() -> 0.5f
                                else -> 1f
                            }
                            dragFraction = if (rise < -56.dp.toPx()) null
                            else dragFraction?.let { (it + delta * precision / size.width).coerceIn(0f, 1f) }
                        },
                        onDragEnd = { dragFraction?.let(commit); dragFraction = null },
                        onDragCancel = { dragFraction = null },
                    )
                },
        ) {
            val barH = if (eink.active) 6.dp.toPx() else 4.dp.toPx()
            val y = size.height / 2f
            val fill = if (eink.monochrome) palette.text else palette.ember

            drawLine(palette.hairline, Offset(0f, y), Offset(size.width, y), strokeWidth = barH, cap = StrokeCap.Round)

            if (loopStart != null && loopEnd != null) {
                val loopColor = if (eink.monochrome) palette.textSecondary else palette.ember.copy(alpha = 0.35f)
                drawLine(
                    loopColor,
                    Offset(size.width * loopStart, y),
                    Offset(size.width * loopEnd, y),
                    strokeWidth = barH * 3f,
                )
            }
            listOfNotNull(loopStart, loopEnd).forEach { edge ->
                val x = size.width * edge
                drawLine(palette.ember, Offset(x, y + 6.dp.toPx()), Offset(x, y + 14.dp.toPx()), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
            }

            drawLine(fill, Offset(0f, y), Offset(size.width * fillTo, y), strokeWidth = barH, cap = StrokeCap.Round)

            val tickColor = if (palette.isInk) Color.White.copy(alpha = 0.5f) else palette.bg
            chapters.forEach { t ->
                val x = size.width * t.coerceIn(0f, 1f)
                drawLine(tickColor, Offset(x, y - barH), Offset(x, y + barH), strokeWidth = 1.5.dp.toPx())
            }

            landmarks.forEach { mark ->
                val from = size.width * ((mark.startMs - startMs).toFloat() / durationMs).coerceIn(0f, 1f)
                val to = size.width * ((mark.endMs - startMs).toFloat() / durationMs).coerceIn(0f, 1f)
                when (mark.kind) {
                    LandmarkKind.STOP -> drawLine(
                        if (eink.monochrome) palette.text else palette.ember,
                        Offset(from, y - 16.dp.toPx()),
                        Offset(from, y + 16.dp.toPx()),
                        strokeWidth = 2.dp.toPx(),
                        cap = StrokeCap.Square,
                    )
                    LandmarkKind.BOOKMARK -> drawLine(palette.text, Offset(from, y - 14.dp.toPx()), Offset(from, y - 6.dp.toPx()), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
                    LandmarkKind.NOTE -> {
                        drawLine(palette.text, Offset(from, y - 12.dp.toPx()), Offset(from, y - 6.dp.toPx()), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                        drawCircle(palette.text, radius = 3.dp.toPx(), center = Offset(from, y - 15.dp.toPx()))
                    }
                    LandmarkKind.CLIP -> drawLine(
                        palette.textSecondary,
                        Offset(from, y + 9.dp.toPx()),
                        Offset(maxOf(to, from + 3.dp.toPx()), y + 9.dp.toPx()),
                        strokeWidth = 3.dp.toPx(),
                        cap = StrokeCap.Butt,
                    )
                    LandmarkKind.SLEEP -> drawCircle(
                        palette.textSecondary,
                        radius = 3.5.dp.toPx(),
                        center = Offset(from, y + 15.dp.toPx()),
                        style = Stroke(width = 1.5.dp.toPx()),
                    )
                }
            }
            if (detached) {
                drawCircle(
                    palette.text,
                    radius = barH * 2.4f,
                    center = Offset(size.width * progress, y),
                    style = Stroke(width = 2.dp.toPx()),
                )
                val x = size.width * shown
                drawLine(fill, Offset(x, y - 10.dp.toPx()), Offset(x, y + 10.dp.toPx()), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
            } else {
                drawCircle(fill, radius = barH * 1.6f, center = Offset(size.width * shown, y))
            }
        }
    }
}

internal fun fmt(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}
