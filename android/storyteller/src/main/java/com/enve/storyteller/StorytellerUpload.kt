package com.enve.storyteller

import java.io.File
import java.io.InputStream
import java.net.URI
import java.util.Base64
import java.util.UUID

enum class StorytellerUploadFormat(val wire: String, val label: String) {
    EBOOK("ebook", "Ebook"),
    AUDIOBOOK("audiobook", "Audiobook"),
    READALOUD("readaloud", "Narrated EPUB"),
}

class StorytellerUploadAsset(
    val filename: String,
    val format: StorytellerUploadFormat,
    val size: Long,
    val open: () -> InputStream,
) {
    constructor(file: File, format: StorytellerUploadFormat, filename: String = file.name) :
        this(filename, format, file.length(), { file.inputStream() })

    internal val type: String
        get() {
            val ext = filename.substringAfterLast('.', "").lowercase()
            if (format != StorytellerUploadFormat.AUDIOBOOK) {
                if (ext != "epub") throw StorytellerUploadError("Choose an EPUB for this format.")
                return "application/epub+zip"
            }
            return when (ext) {
                "mp3" -> "audio/mpeg"
                "m4b", "m4a", "mp4" -> "audio/mp4"
                "ogg", "oga", "mogg" -> "audio/ogg"
                "aac", "opus", "wav", "aiff", "flac" -> "audio/$ext"
                "alac" -> "audio/x-alac"
                "weba" -> "audio/webm"
                else -> throw StorytellerUploadError("Choose supported audiobook tracks, such as M4B or MP3.")
            }
        }
}

class StorytellerUploadError(message: String) : Exception(message)

internal class StorytellerUploadPlan(
    private val assets: List<StorytellerUploadAsset>,
    replacing: String?,
) {
    val bookId = replacing ?: UUID.randomUUID().toString()
    private val replacingFormat = replacing != null
    private val batchId = UUID.randomUUID().toString()
    val path = if (replacingFormat) "api/v2/books/$bookId/replace-asset/upload" else "api/v2/books/upload"
    val total: Long

    init {
        if (runCatching { UUID.fromString(bookId).toString() }.getOrNull() != bookId.lowercase()) {
            throw StorytellerUploadError("Select a valid Storyteller book.")
        }
        if (assets.isEmpty()) throw StorytellerUploadError("Choose a file to upload.")
        val formats = assets.map { it.format }.toSet()
        if ((replacingFormat && formats.size > 1) ||
            (StorytellerUploadFormat.READALOUD in formats && formats.size > 1) ||
            assets.count { it.format != StorytellerUploadFormat.AUDIOBOOK } > 1
        ) throw StorytellerUploadError("Upload one EPUB or a set of audio tracks. Add a narrated EPUB separately.")
        val names = mutableSetOf<String>()
        var sum = 0L
        assets.forEach { asset ->
            val name = asset.filename
            if (name.isBlank() || name.startsWith('.') || name.any { it.isISOControl() || it == '/' || it == '\\' } ||
                name.toByteArray().size > 255 || !names.add(name.lowercase())
            ) throw StorytellerUploadError("Use distinct filenames without paths or control characters.")
            if (asset.size <= 0 || asset.size > Long.MAX_VALUE - sum) {
                throw StorytellerUploadError("Each file must have a known, nonzero size.")
            }
            asset.type
            sum += asset.size
        }
        total = sum
    }

    fun metadata(asset: StorytellerUploadAsset): String {
        val fields = linkedMapOf(
            "bookUuid" to bookId,
            "filename" to asset.filename,
            "filetype" to asset.type,
            "totalFiles" to assets.size.toString(),
        )
        if (replacingFormat) {
            fields["batchId"] = batchId
            fields["format"] = asset.format.wire
            fields["metadataFieldOverrides"] = preserveMetadata
        }
        if (asset.format == StorytellerUploadFormat.AUDIOBOOK) {
            fields["totalAudioFiles"] = assets.count { it.format == StorytellerUploadFormat.AUDIOBOOK }.toString()
        }
        return fields.entries.joinToString(",") { (key, value) ->
            "$key " + Base64.getEncoder().encodeToString(value.toByteArray())
        }
    }

    fun resource(location: String?, endpoint: URI): String {
        val target = location?.let { runCatching { URI(it) }.getOrNull() }
        val id = target?.rawPath?.substringAfterLast('/')
        if (target == null || id == null || !resourceId.matches(id) ||
            target.rawQuery != null || target.rawFragment != null || target.rawUserInfo != null ||
            target.rawAuthority != null && (!target.scheme.equals(endpoint.scheme, true) || !target.rawAuthority.equals(endpoint.rawAuthority, true)) ||
            target.rawPath !in setOf(id, "/$path/$id", "${endpoint.rawPath.trimEnd('/')}/$id")
        ) throw StorytellerUploadError("Storyteller returned an invalid upload location.")
        return "$path/$id"
    }

    companion object {
        private val resourceId = Regex("[a-fA-F0-9]{32}(?:\\.[A-Za-z0-9]{1,8})?")
        private val preserveMetadata = listOf(
            "cover", "title", "subtitle", "description", "language", "publicationDate",
            "authors", "narrators", "creators", "series", "tags", "identifiers",
        ).joinToString(",", "{", "}") { "\"$it\":\"skip\"" }
    }
}
