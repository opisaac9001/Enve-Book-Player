package com.enve.app.data.repository.grimmory

import com.enve.app.data.remote.dto.BookDetailDto
import com.enve.app.data.remote.dto.EbookProgressObjectDto
import com.enve.app.data.remote.dto.GrimmoryKoreaderProgressDto
import com.enve.app.data.remote.dto.PageProgressDto
import com.enve.app.data.repository.GrimmoryEbookResetAssessment
import com.enve.core.data.model.Book
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class GrimmoryReadResetRevision(
    val lastReadTime: String?,
    val readStatus: String?,
    val dateFinished: String?,
    val epub: EbookProgressObjectDto?,
    val pdf: PageProgressDto?,
    val comic: PageProgressDto?,
    val koreader: GrimmoryKoreaderProgressDto?,
) {
    constructor(detail: BookDetailDto) : this(
        detail.lastReadTime, detail.readStatus, detail.dateFinished, detail.epubProgress,
        detail.pdfProgress, detail.cbxProgress, detail.koreaderProgress,
    )

    fun encode(): String = Json.encodeToString(this)

    fun hasZeroFileProgress(): Boolean {
        val percentages = listOfNotNull(epub?.percentage, pdf?.percentage, comic?.percentage)
        return percentages.isNotEmpty() && percentages.all { it == 0f } &&
            epub?.cfi == null && (pdf?.page ?: 0) == 0 && (comic?.page ?: 0) == 0
    }
}

@Singleton
class GrimmoryReadResetSnapshots @Inject constructor() {
    private val snapshots = LinkedHashMap<Pair<String, String>, GrimmoryEbookResetAssessment.SoleFile>(32, .75f, true)

    @Synchronized
    internal fun save(book: Book, accountKey: String, snapshot: GrimmoryEbookResetAssessment) {
        val key = book.uniqueKey to accountKey
        if (snapshot is GrimmoryEbookResetAssessment.SoleFile) {
            snapshots[key] = snapshot
            if (snapshots.size > 128) snapshots.remove(snapshots.keys.first())
        } else {
            snapshots.remove(key)
        }
    }

    @Synchronized
    internal fun get(book: Book, accountKey: String): GrimmoryEbookResetAssessment.SoleFile? =
        snapshots[book.uniqueKey to accountKey]
}
