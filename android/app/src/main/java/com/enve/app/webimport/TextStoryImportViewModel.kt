package com.enve.app.webimport

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.UUID

sealed interface TextImportUiState {
    data class Entry(val error: String? = null) : TextImportUiState
    data object Reading : TextImportUiState
    data class Editing(
        val draft: TextStoryDraft,
        val error: String? = null,
        val notice: String? = null,
        val targets: List<TextAppendTarget>? = null,
    ) : TextImportUiState
    data class Saving(val title: String) : TextImportUiState
    data class Saved(val title: String, val chapters: Int, val appended: TextAppendResult? = null, val restored: Boolean = false) : TextImportUiState
}

class TextStoryImportViewModel(application: Application) : AndroidViewModel(application) {
    private val workDir = File(application.cacheDir, "text-story-import")
    private val limits = WebStoryLimits()
    private val _state = MutableStateFlow<TextImportUiState>(TextImportUiState.Entry())
    val state: StateFlow<TextImportUiState> = _state.asStateFlow()
    private var job: Job? = null

    fun previewText(text: String, format: TextStoryFormat) = parse { parseText(text, format, PASTED_TITLE) to null }

    fun previewFile(uri: Uri) = parse {
        val resolver = getApplication<Application>().contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
        val mimeType = resolver.getType(uri)
        val title = name?.substringBeforeLast('.')?.ifBlank { null } ?: PASTED_TITLE
        if (PdfStoryReader.isPdf(name, mimeType)) return@parse previewPdf(uri, title)
        val format = TextStoryFormat.detect(name, mimeType) ?: throw WebStoryImportException(WebStoryImportException.Reason.UNSUPPORTED)
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                output.write(buffer, 0, count)
                if (output.size() > MAX_FILE_BYTES) throw WebStoryImportException(WebStoryImportException.Reason.TOO_LARGE)
            }
            output.toByteArray()
        } ?: throw IOException("The file couldn't be opened.")
        parseText(decode(bytes), format, title) to null
    }

    fun editPage(preview: WebStoryPreview.Page) {
        job?.cancel()
        _state.value = TextImportUiState.Editing(TextStoryEditor.fromPage(preview), notice = EDITED_PAGE)
    }

    fun setTitle(title: String) = edit { it.copy(title = title.take(MAX_FIELD)) }

    fun setAuthor(author: String) = edit { it.copy(author = author.take(MAX_FIELD)) }

    fun setSectionTitle(index: Int, title: String) = edit { draft ->
        draft.copy(sections = draft.sections.mapIndexed { i, section -> if (i == index) section.copy(title = title.take(MAX_FIELD)) else section })
    }

    fun toggleBreak(index: Int) = edit { draft ->
        if (index == 0) draft else draft.copy(sections = draft.sections.mapIndexed { i, section ->
            if (i == index) section.copy(startsChapter = !section.startsChapter) else section
        })
    }

    fun setSectionBody(index: Int, text: String) = edit { TextStoryEditor.setBody(it, index, text) }

    fun split(index: Int, offset: Int) = edit { TextStoryEditor.split(it, index, offset) }

    fun insertChapter(after: Int) = edit { TextStoryEditor.insertChapter(it, after) }

    fun mergeWithPrevious(index: Int) = edit { TextStoryEditor.mergeWithPrevious(it, index) }

    fun move(index: Int, delta: Int) = edit { TextStoryEditor.move(it, index, delta) }

    fun setIncluded(index: Int, included: Boolean) = edit { TextStoryEditor.setIncluded(it, index, included) }

    fun loadTargets(service: TextStoryAppendService) {
        val editing = _state.value as? TextImportUiState.Editing ?: return
        job?.cancel()
        job = viewModelScope.launch {
            val targets = try {
                service.targets()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            _state.update { current ->
                if (current is TextImportUiState.Editing && current.draft == editing.draft) current.copy(targets = targets, error = null) else current
            }
        }
    }

    fun closeTargets() {
        _state.update { if (it is TextImportUiState.Editing) it.copy(targets = null) else it }
    }

    fun append(service: TextStoryAppendService, target: TextAppendTarget) {
        val editing = _state.value as? TextImportUiState.Editing ?: return
        val chapters = editing.draft.chapters()
        if (chapters.isEmpty()) {
            _state.value = editing.copy(error = NOTHING_INCLUDED)
            return
        }
        job?.cancel()
        _state.value = TextImportUiState.Saving(target.title)
        job = viewModelScope.launch {
            _state.value = try {
                val result = service.append(target, chapters, workDir, limits.maxEpubBytes)
                TextImportUiState.Saved(result.title, result.added, appended = result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: WebStoryImportException) {
                editing.copy(error = e.displayMessage, targets = null)
            } catch (e: IllegalStateException) {
                editing.copy(error = e.message ?: APPEND_FAILED, targets = null)
            } catch (_: Exception) {
                editing.copy(error = APPEND_FAILED, targets = null)
            }
        }
    }

    fun restore(service: TextStoryAppendService) {
        val saved = _state.value as? TextImportUiState.Saved ?: return
        val result = saved.appended ?: return
        job?.cancel()
        _state.value = TextImportUiState.Saving(result.title)
        job = viewModelScope.launch {
            _state.value = try {
                service.restore(result)
                saved.copy(restored = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                TextImportUiState.Entry(e.message ?: RESTORE_FAILED)
            }
        }
    }

    fun import(onImport: suspend (File) -> String, saveImages: Boolean = false) {
        val editing = _state.value as? TextImportUiState.Editing ?: return
        val draft = editing.draft
        if (draft.chapterCount == 0) {
            _state.value = editing.copy(error = NOTHING_INCLUDED)
            return
        }
        job?.cancel()
        _state.value = TextImportUiState.Saving(draft.title)
        job = viewModelScope.launch {
            val file = try {
                withContext(Dispatchers.IO) {
                    val images = linkedMapOf<okhttp3.HttpUrl, ByteArray>()
                    if (saveImages) {
                        val collector = StoryImageCollector()
                        for (section in draft.sections) {
                            if (section.included) collector.collect(section.bodyXhtml) { url, data -> images[url] = data }
                        }
                    }
                    draft.writeEpub(workDir, limits.maxEpubBytes, images)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: WebStoryImportException) {
                _state.value = editing.copy(error = e.displayMessage)
                return@launch
            } catch (_: IOException) {
                _state.value = editing.copy(error = FILE_FAILED)
                return@launch
            }
            try {
                onImport(file)
                _state.value = TextImportUiState.Saved(draft.title, draft.chapterCount)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.value = editing.copy(error = COMMIT_FAILED)
            } finally {
                withContext(Dispatchers.IO) { file.delete() }
            }
        }
    }

    fun startOver() {
        job?.cancel()
        _state.value = TextImportUiState.Entry()
    }

    override fun onCleared() {
        workDir.deleteRecursively()
    }

    private fun parse(load: suspend () -> Pair<TextStoryDraft, String?>) {
        job?.cancel()
        _state.value = TextImportUiState.Reading
        job = viewModelScope.launch {
            _state.value = try {
                val (draft, notice) = withContext(Dispatchers.IO) { load() }
                TextImportUiState.Editing(draft, notice = notice)
            } catch (e: CancellationException) {
                throw e
            } catch (e: PdfImportException) {
                TextImportUiState.Entry(e.message)
            } catch (e: WebStoryImportException) {
                TextImportUiState.Entry(e.displayMessage)
            } catch (_: IOException) {
                TextImportUiState.Entry(READ_FAILED)
            } catch (_: SecurityException) {
                TextImportUiState.Entry(READ_FAILED)
            }
        }
    }

    private suspend fun parseText(text: String, format: TextStoryFormat, title: String): TextStoryDraft =
        withContext(Dispatchers.Default) { TextStoryParser.parse(text, format, title, limits.maxChapters) }

    private suspend fun previewPdf(uri: Uri, title: String): Pair<TextStoryDraft, String?> {
        check(workDir.isDirectory || workDir.mkdirs())
        val copy = File(workDir, "${UUID.randomUUID()}.pdf")
        try {
            getApplication<Application>().contentResolver.openInputStream(uri)?.use { PdfStoryReader.copyChecked(it, copy) }
                ?: throw IOException("The file couldn't be opened.")
            val context = currentCoroutineContext()
            val pdf = PdfStoryReader.read(getApplication(), copy) { context.ensureActive() }
            val notice = when (pdf.blankPages) {
                0 -> if (pdf.scannedPages > 0) "Text was recognized on this device. Check the preview for OCR mistakes." else null
                1 -> "1 page had no text, probably a scanned image, and was skipped."
                else -> "${pdf.blankPages} pages had no text, probably scanned images, and were skipped."
            }
            return parseText(pdf.text, TextStoryFormat.PLAIN, title) to notice
        } finally {
            copy.delete()
        }
    }

    private fun edit(change: (TextStoryDraft) -> TextStoryDraft) {
        _state.update { current -> if (current is TextImportUiState.Editing) current.copy(draft = change(current.draft), error = null) else current }
    }

    private fun decode(bytes: ByteArray): String = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        String(bytes, Charsets.ISO_8859_1)
    }

    private companion object {
        const val MAX_FILE_BYTES = 16 * 1024 * 1024
        const val MAX_FIELD = 300
        const val PASTED_TITLE = "Pasted text"
        const val READ_FAILED = "Enve couldn't read that file."
        const val FILE_FAILED = "Enve couldn't save the temporary file. Check the available storage and try again."
        const val COMMIT_FAILED = "Enve couldn't add the book to the library. Try again."
        const val APPEND_FAILED = "Enve couldn't add the chapters to that book. The book wasn't changed."
        const val RESTORE_FAILED = "Enve couldn't restore the previous version."
        const val NOTHING_INCLUDED = "Include at least one section to import."
        const val EDITED_PAGE = "Edited pages are saved as a snapshot and aren't followed for updates."
    }
}
