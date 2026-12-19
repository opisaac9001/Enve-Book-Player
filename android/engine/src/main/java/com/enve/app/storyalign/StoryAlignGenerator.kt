package com.enve.app.storyalign

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.webkit.MimeTypeMap
import com.enve.app.data.offline.ComicOfflineStorage
import com.enve.app.data.offline.OfflineAudioStorage
import com.enve.app.data.offline.OfflineDownloadManager
import com.enve.app.data.offline.OfflineDownloadStatus
import com.enve.app.data.offline.offlineDownloadKey
import com.enve.app.data.repository.AggregatorRepository
import com.enve.app.storyalign.align.AlignedChapter
import com.enve.app.storyalign.align.AlignmentDecision
import com.enve.app.storyalign.align.AlignmentRejection
import com.enve.app.storyalign.align.AlignmentQualityEvaluator
import com.enve.app.storyalign.align.AudioFile
import com.enve.app.storyalign.align.SentenceAligner
import com.enve.app.storyalign.align.Transcription
import com.enve.app.storyalign.align.TranscriptionBuilder
import com.enve.app.storyalign.align.TranscriptionSegment
import com.enve.app.storyalign.align.TranscriptionToken
import com.enve.app.storyalign.align.WordNormalizer
import com.enve.app.storyalign.audio.AudioDecoder
import com.enve.app.storyalign.epub.EpubParser
import com.enve.app.storyalign.epub.EpubZip
import com.enve.app.storyalign.export.ReadAloudEpubBuilder
import com.enve.app.storyalign.export.StoryAlignOutputQuality
import com.enve.app.storyalign.ctc.QuartzNetBookAligner
import com.enve.app.storyalign.ctc.QuartzNetModelStore
import com.enve.engine.storyalign.StoryAlignEngine
import com.enve.engine.storyalign.StoryAlignGranularity
import com.enve.app.storyalign.transcribe.WhisperContext
import com.enve.app.storyalign.transcribe.WhisperModelManager
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.BookExtrasDao
import com.enve.core.data.local.decodeAudioTracks
import com.enve.core.data.local.toBook
import com.enve.core.data.local.toCachedBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ReadStatus
import com.enve.core.data.remote.ConnectionScope
import com.enve.engine.storyalign.StoryAlignSettings
import com.enve.engine.storyalign.StoryAlignStage
import dagger.hilt.android.qualifiers.ApplicationContext
import com.enve.app.data.offline.withDownloadCalls
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class StoryAlignGenerator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val aggregator: AggregatorRepository,
    private val okHttpClient: OkHttpClient,
    private val ebookStorage: ComicOfflineStorage,
    private val offlineDownloads: OfflineDownloadManager,
    private val bookCacheDao: BookCacheDao,
    private val modelManager: WhisperModelManager,
    private val outputs: StoryAlignOutputStore,
    private val quartzNetModels: QuartzNetModelStore,
    private val audioStorage: OfflineAudioStorage,
    private val bookExtras: BookExtrasDao,
) {
    fun interface ProgressSink {
        suspend fun onStage(stage: StoryAlignStage, stageProgress: Float, overallProgress: Float)
    }

    data class Result(val outputPath: String, val outputBookId: String, val report: StoryAlignReport)

    private class Track(val index: Int, val file: File, val durationSec: Double)

    suspend fun generate(job: StoryAlignJobEntity, settings: StoryAlignSettings, sink: ProgressSink): Result {
        val staging = File(job.sessionDir, "local-audio")
        try {
            return generate(job, settings, sink, staging)
        } finally {
            staging.deleteRecursively()
        }
    }

    private suspend fun generate(
        job: StoryAlignJobEntity,
        settings: StoryAlignSettings,
        sink: ProgressSink,
        staging: File,
    ): Result {
        val ebook = bookCacheDao.getByCacheKey(job.ebookKey)?.toBook()
            ?: throw IllegalStateException("Ebook not found in library")
        val audiobook = bookCacheDao.getByCacheKey(job.audiobookKey)?.toBook()
            ?: throw IllegalStateException("Audiobook not found in library")
        val sessionDir = File(job.sessionDir).apply { mkdirs() }

        sink.onStage(StoryAlignStage.DOWNLOAD, 0f, 0f)
        val epubZip = loadEpub(ebook, sessionDir)
        sink.onStage(StoryAlignStage.DOWNLOAD, 0.1f, 0.02f)
        sink.onStage(StoryAlignStage.EPUB_PARSE, 0f, 0.02f)
        val doc = EpubParser.parse(epubZip, settings.granularity)
        sink.onStage(StoryAlignStage.EPUB_PARSE, 1f, 0.02f)

        if (settings.engine == StoryAlignEngine.QUARTZNET_CTC) {
            val language = (settings.language ?: doc.metaInfo.language)?.trim()?.lowercase(Locale.ROOT)
                ?.substringBefore('-')?.substringBefore('_')?.takeIf { it.isNotEmpty() }
            require(language == null || language in setOf("en", "eng", "english", "und")) {
                "QuartzNet currently supports English books. Choose Whisper for the existing transcription method."
            }
            require(settings.granularity == StoryAlignGranularity.SENTENCE) {
                "QuartzNet alignment currently supports sentence highlighting."
            }
        }
        val tracks = prepareAudio(audiobook, staging) { p ->
            sink.onStage(StoryAlignStage.DOWNLOAD, 0.1f + 0.8f * p, 0.02f + 0.28f * p)
        }
        val modelFile = when (settings.engine) {
            StoryAlignEngine.WHISPER -> ensureModel(settings) { p ->
                sink.onStage(StoryAlignStage.DOWNLOAD, 0.9f + 0.1f * p, 0.30f + 0.05f * p)
            }
            StoryAlignEngine.QUARTZNET_CTC -> {
                quartzNetModels.prepare { p ->
                    sink.onStage(StoryAlignStage.DOWNLOAD, 0.9f + 0.1f * p, 0.30f + 0.05f * p)
                }
            }
        }

        val chapters = when (settings.engine) {
            StoryAlignEngine.WHISPER -> {
                val transcription = transcribe(tracks, modelFile, settings) { p ->
                    sink.onStage(StoryAlignStage.TRANSCRIBE, p, 0.37f + 0.53f * p)
                }
                sink.onStage(StoryAlignStage.ALIGN, 0.2f, 0.90f)
                SentenceAligner().alignBook(doc.spineOrderedManifest, transcription)
            }
            StoryAlignEngine.QUARTZNET_CTC -> {
                QuartzNetBookAligner(context).align(
                    doc.spineOrderedManifest,
                    tracks.map { QuartzNetBookAligner.Track(it.index, it.file, it.durationSec) },
                    modelFile,
                    File(sessionDir, "ctc-checkpoints"),
                ) { p -> sink.onStage(StoryAlignStage.ANALYZE, p, 0.37f + 0.53f * p) }
            }
        }
        val total = chapters.sumOf { it.manifestItem.xhtmlSentences.size }
        val assessment = AlignmentQualityEvaluator.assess(
            chapters,
            tracks.associate { it.index to it.durationSec },
        )
        val retained = outputs.acceptedFile(job.id)
        val incumbent = if (retained.isFile) StoryAlignOutputQuality.read(retained) else null
        val incumbentQuality = incumbent?.metadata
        val stored = StoryAlignReport(
            alignedSentences = incumbent?.clipCount ?: 0,
            totalSentences = incumbentQuality?.eligibleSentenceCount ?: maxOf(total, incumbent?.clipCount ?: 0),
            acceptedQuality = incumbentQuality?.assessment,
        )
        val audioCoverage = (assessment.units.sumOf { it.sentenceRange.duration } /
            tracks.sumOf { it.durationSec }.coerceAtLeast(0.001)).coerceIn(0.0, 1.0)
        val candidateQuality = StoryAlignOutputQuality(assessment.units.size, total, audioCoverage, assessment.quality)
        val cannotReplace = retained.isFile && (incumbent == null ||
            assessment.units.size < incumbent.clipCount ||
            incumbentQuality != null && settings.engine == StoryAlignEngine.QUARTZNET_CTC &&
                (candidateQuality.textCoverage + 0.02 < incumbentQuality.textCoverage ||
                    candidateQuality.audioCoverage + 0.02 < incumbentQuality.audioCoverage))
        val decision = if (cannotReplace) {
            AlignmentDecision(
                accepted = false,
                explanation = "The existing read-aloud book was kept because its alignment is stronger or could not be verified.",
                quality = assessment.quality,
                rejection = AlignmentRejection.INFERIOR_CANDIDATE,
            )
        } else if (settings.engine == StoryAlignEngine.QUARTZNET_CTC &&
            (assessment.quality.coverage < 0.70 || assessment.units.size < 3)
        ) {
            AlignmentDecision(
                accepted = false,
                explanation = "QuartzNet could not confidently align enough of this edition. The previous output was kept if available.",
                quality = assessment.quality,
                rejection = AlignmentRejection.INVALID_CANDIDATE,
            )
        } else {
            AlignmentQualityEvaluator.decide(assessment, incumbentQuality?.assessment)
        }
        sink.onStage(StoryAlignStage.ALIGN, 1f, 0.94f)

        if (!decision.accepted) {
            check(retained.exists()) { decision.explanation }
            return Result(
                retained.absolutePath,
                job.outputBookId ?: registerReadAloud(ebook, retained),
                stored.retaining(decision),
            )
        }

        sink.onStage(StoryAlignStage.EXPORT, 0.2f, 0.95f)
        val clips = tracks.map { ReadAloudEpubBuilder.AudioClipRef(it.file.name, it.file) }
        val candidate = outputs.prepareCandidate(job.id)
        val acceptedUnits = assessment.units.toSet()
        val verifiedChapters = chapters.map { chapter ->
            AlignedChapter(
                manifestItem = chapter.manifestItem,
                transcriptionStartOffset = chapter.transcriptionStartOffset,
                transcriptionEndOffset = chapter.transcriptionEndOffset,
                alignedSentences = chapter.alignedSentences.filter { it in acceptedUnits },
                skippedSentences = chapter.skippedSentences,
            )
        }
        try {
            ReadAloudEpubBuilder.buildToFile(
                candidate, epubZip, doc, verifiedChapters, clips, isoNow(), candidateQuality,
                fullSourceTagging = settings.engine == StoryAlignEngine.QUARTZNET_CTC,
            )
        } catch (error: Exception) {
            outputs.discardCandidate(job.id)
            throw error
        }
        val outFile = outputs.promoteCandidate(job.id)
        sink.onStage(StoryAlignStage.EXPORT, 1f, 0.98f)

        sink.onStage(StoryAlignStage.REGISTER, 0.5f, 0.99f)
        val outputBookId = registerReadAloud(ebook, outFile)
        sink.onStage(StoryAlignStage.REGISTER, 1f, 1f)

        return Result(outFile.absolutePath, outputBookId, stored.installing(decision, total))
    }

    private suspend fun loadEpub(book: Book, sessionDir: File): EpubZip = withContext(Dispatchers.IO) {
        if (book.source != BookSource.LOCAL) {
            return@withContext EpubZip.from(downloadEbook(book, sessionDir))
        }

        val uri = ebookStorage.getDownloadedFile(book.offlineDownloadKey)?.let(Uri::fromFile) ?: Uri.parse(book.id)
        val input = try {
            when (uri.scheme) {
                "content", "file" -> context.contentResolver.openInputStream(uri)
                else -> null
            }
        } catch (_: FileNotFoundException) {
            null
        } catch (_: SecurityException) {
            null
        }
        checkNotNull(input) { "Local ebook unavailable. Import the EPUB again and retry." }
        input.buffered().use { EpubZip.from(it) }
    }

    private suspend fun downloadEbook(book: Book, sessionDir: File): File {
        val url = aggregator.getEbookDownloadUrl(book.id, book.source, book.connectionId)
            ?: throw IllegalStateException("No ebook download URL for ${book.title}")
        val dest = File(sessionDir, "source.epub")
        val fetch: suspend () -> Unit = {
            okHttpClient.withDownloadCalls { calls ->
                calls.execute(Request.Builder().url(url).get().build()).use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("Ebook download HTTP ${resp.code}")
                    val body = resp.body ?: throw IllegalStateException("Empty ebook response")
                    body.byteStream().use { it.writeTo(dest) }
                }
            }
        }
        val scope = book.connectionId?.let { ConnectionScope.asContextElement(it) }
        if (scope != null) withContext(scope) { fetch() } else fetch()
        return dest
    }

    private suspend fun InputStream.writeTo(destination: File) {
        destination.outputStream().use { output ->
            val buffer = ByteArray(65_536)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = read(buffer)
                if (count < 0) break
                output.write(buffer, 0, count)
            }
        }
    }

    private suspend fun prepareAudio(
        book: Book,
        staging: File,
        onProgress: suspend (Float) -> Unit,
    ): List<Track> {
        val key = book.offlineDownloadKey
        if (book.source == BookSource.LOCAL) {
            val tracks = withContext(Dispatchers.IO) {
                if (offlineDownloads.isDownloaded(key)) {
                    manifestTracks(checkNotNull(offlineDownloads.getManifest(key)) { LOCAL_AUDIO_MISSING })
                        .map { localTrack(it.index, it.file, it.durationSec) }
                } else {
                    localAudio(book, staging, onProgress)
                }
            }
            onProgress(1f)
            return tracks
        }
        if (!offlineDownloads.isDownloaded(key)) {
            downloadAudio(book, onProgress)
        }
        var manifest = offlineDownloads.getManifest(key)
            ?: throw IllegalStateException("Audiobook download did not produce tracks")
        var tracks = manifestTracks(manifest)
        val badTrack = tracks.firstOrNull { it.file.audioDurationSeconds() == null }
        if (badTrack != null) {
            offlineDownloads.removeDownload(key)
            downloadAudio(book, onProgress)
            manifest = offlineDownloads.getManifest(key)
                ?: throw IllegalStateException("Audiobook download did not produce tracks")
            tracks = manifestTracks(manifest)
            val retriedBadTrack = tracks.firstOrNull { it.file.audioDurationSeconds() == null }
            if (retriedBadTrack != null) {
                throw IllegalStateException("Downloaded audio is not playable: ${retriedBadTrack.file.name}")
            }
        }
        return tracks
    }

    private suspend fun localAudio(
        book: Book,
        staging: File,
        onProgress: suspend (Float) -> Unit,
    ): List<Track> {
        val tracks = bookExtras.get(book.uniqueKey)?.decodeAudioTracks().orEmpty().ifEmpty {
            if (book.connectionId == null) emptyList()
            else aggregator.getAudioTracks(book).getOrElse {
                if (it is kotlinx.coroutines.CancellationException) throw it
                error(LOCAL_AUDIO_MISSING)
            }
        }
        val inputs = tracks.sortedBy { it.index }.map {
            Uri.parse(it.contentUrl ?: it.fileId ?: error(LOCAL_AUDIO_MISSING)) to it.durationMs
        }.ifEmpty { listOf(Uri.parse(book.id) to book.duration * 1000L) }
        check(staging.isDirectory || staging.mkdirs()) { "Could not create space for the audiobook." }
        return inputs.mapIndexed { index, (uri, durationMs) ->
            currentCoroutineContext().ensureActive()
            check(uri.scheme == "content" || uri.scheme == "file") { LOCAL_AUDIO_MISSING }
            val file = try {
                val extension = uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)
                    ?.takeIf { it.matches(AUDIO_EXTENSION) }
                    ?: MimeTypeMap.getSingleton().getExtensionFromMimeType(context.contentResolver.getType(uri))
                    ?: "mp3"
                val target = File(staging, "track-$index.$extension")
                checkNotNull(context.contentResolver.openInputStream(uri)) { LOCAL_AUDIO_MISSING }.use { it.writeTo(target) }
                target
            } catch (_: SecurityException) {
                error(LOCAL_AUDIO_MISSING)
            } catch (_: FileNotFoundException) {
                error(LOCAL_AUDIO_MISSING)
            } catch (_: IOException) {
                currentCoroutineContext().ensureActive()
                error("Could not copy local audio. Check available storage and retry.")
            }
            if (index < inputs.lastIndex) onProgress((index + 1f) / inputs.size)
            localTrack(index, file, durationMs / 1000.0)
        }
    }

    private fun localTrack(index: Int, file: File, fallbackDuration: Double): Track {
        val duration = file.audioDurationSeconds() ?: error("Local audio track ${index + 1} is not playable.")
        val seconds = duration.takeIf { it > 0 } ?: fallbackDuration
        check(seconds > 0) { "Could not determine the length of local audio track ${index + 1}." }
        return Track(index, file, seconds)
    }

    private suspend fun downloadAudio(book: Book, onProgress: suspend (Float) -> Unit) {
        offlineDownloads.startAudiobookDownload(book, allowCellular = true)
        val result = offlineDownloads.progressByDownloadKey
            .map { it[book.offlineDownloadKey] }
            .first { p ->
                if (p != null) onProgress(p.progress)
                p?.status == OfflineDownloadStatus.COMPLETED || p?.status == OfflineDownloadStatus.FAILED
            }
        if (result?.status != OfflineDownloadStatus.COMPLETED) {
            throw IllegalStateException(result?.errorMessage ?: "Audiobook download failed")
        }
    }

    private fun manifestTracks(manifest: com.enve.app.data.offline.OfflineAudioManifest): List<Track> =
        manifest.tracks.sortedBy { it.index }.map { t ->
            Track(t.index, audioStorage.absolutePath(t.relativePath), t.durationMs / 1000.0)
        }

    private fun File.audioDurationSeconds(): Double? {
        if (!isFile || length() <= 0L) return null
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(absolutePath)
            val format = (0 until extractor.trackCount).map(extractor::getTrackFormat)
                .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return null
            if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) / 1_000_000.0 else 0.0
        } catch (_: Exception) {
            null
        } finally {
            extractor.release()
        }
    }

    private suspend fun ensureModel(settings: StoryAlignSettings, onProgress: suspend (Float) -> Unit): File {
        val model = WhisperModelManager.byId(settings.model) ?: WhisperModelManager.TINY_EN
        if (!modelManager.isInstalled(model)) modelManager.download(model) { }
        onProgress(1f)
        return modelManager.modelFile(model)
    }

    private suspend fun transcribe(
        tracks: List<Track>,
        modelFile: File,
        settings: StoryAlignSettings,
        onProgress: suspend (Float) -> Unit,
    ): Transcription = coroutineScope {
        val threads = settings.threadCount ?: DEFAULT_THREADS
        val normalizer = WordNormalizer()
        val ctx = WhisperContext.fromFile(modelFile.absolutePath)
        val segments = ArrayList<TranscriptionSegment>()
        val totalDur = tracks.sumOf { it.durationSec }.coerceAtLeast(1.0)

        val processedMs = AtomicLong(0L)
        val poller = launch {
            var last = -1f
            while (isActive) {
                val p = (processedMs.get() / 1000.0 / totalDur).toFloat().coerceIn(0f, 1f)
                if (p != last) { last = p; onProgress(p) }
                delay(2000)
            }
        }
        try {
            withContext(Dispatchers.Default) {
                val executionContext = currentCoroutineContext()
                var doneDur = 0.0
                for (track in tracks) {
                    executionContext.ensureActive()
                    val audioFile = AudioFile(track.index, 0.0, track.durationSec, "storyalign/Audio/${track.file.name}")
                    val base = doneDur
                    val buf = FloatArray(WINDOW_SAMPLES)
                    var fill = 0
                    var windowStart = 0.0
                    AudioDecoder().decode(track.file.absolutePath) { chunk, _ ->
                        executionContext.ensureActive()
                        var i = 0
                        while (i < chunk.size) {
                            val n = minOf(chunk.size - i, WINDOW_SAMPLES - fill)
                            System.arraycopy(chunk, i, buf, fill, n)
                            fill += n
                            i += n
                            if (fill == WINDOW_SAMPLES) {
                                collectWindow(ctx, buf, threads, windowStart, audioFile, segments)
                                windowStart += WINDOW_SECONDS
                                processedMs.set(((base + windowStart) * 1000).toLong())
                                fill = 0
                            }
                        }
                    }
                    if (fill > 0) collectWindow(ctx, buf.copyOf(fill), threads, windowStart, audioFile, segments)
                    doneDur += track.durationSec
                    processedMs.set((doneDur * 1000).toLong())
                }
            }
        } finally {
            poller.cancel()
            ctx.release()
        }
        onProgress(1f)
        TranscriptionBuilder.fromSegments(segments, normalizer)
    }

    private fun collectWindow(
        ctx: WhisperContext,
        pcm: FloatArray,
        threads: Int,
        windowStart: Double,
        audioFile: AudioFile,
        out: MutableList<TranscriptionSegment>,
    ) {
        val rc = ctx.transcribe(pcm, "en", threads)
        check(rc == 0) { "whisper_full failed (rc=$rc)" }
        for (s in 0 until ctx.segmentCount()) {
            val tokens = ArrayList<TranscriptionToken>()
            for (t in 0 until ctx.tokenCount(s)) {
                val text = ctx.tokenText(s, t)
                if (text.isEmpty() || (text.startsWith("[") && text.endsWith("]"))) continue
                tokens.add(TranscriptionToken(text, windowStart + ctx.tokenStartSec(s, t), windowStart + ctx.tokenEndSec(s, t)))
            }
            if (tokens.isEmpty()) continue
            out.add(
                TranscriptionSegment(
                    text = ctx.segmentText(s),
                    start = windowStart + ctx.segmentStartSec(s),
                    end = windowStart + ctx.segmentEndSec(s),
                    audioFile = audioFile,
                    tokens = tokens,
                ),
            )
        }
    }

    private suspend fun registerReadAloud(ebook: Book, outFile: File): String {
        val now = System.currentTimeMillis()

        val out = ebook.copy(
            id = Uri.fromFile(outFile).toString(),
            source = BookSource.LOCAL,
            mediaType = AppMediaType.EBOOK,
            connectionId = null,
            libraryId = "storyalign-local",
            libraryName = "Read-aloud",
            duration = 0L,
            currentTime = 0L,
            isFinished = false,
            readStatus = ReadStatus.UNREAD,
            readProgress = 0f,
            epubProgress = 0f,
            epubLocator = null,
            lastReadTime = now,
            addedOn = now,
            readAlongAvailable = true,
            hasAudio = true,
            hasEbook = true,
            isDownloaded = true,
            primaryFileType = "epub",
        )
        bookCacheDao.upsert(listOf(out.toCachedBook(now)))
        return out.id
    }

    private fun isoNow(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(java.util.Date(System.currentTimeMillis()))
    }

    companion object {
        private val AUDIO_EXTENSION = Regex("[a-z0-9]{1,8}")
        private const val LOCAL_AUDIO_MISSING = "Local audiobook unavailable. Reconnect its folder or import the audio again and retry."
        private const val DEFAULT_THREADS = 6
        private const val WINDOW_SECONDS = 300.0
        private const val WINDOW_SAMPLES = (WINDOW_SECONDS * AudioDecoder.TARGET_SAMPLE_RATE).toInt()
    }
}
