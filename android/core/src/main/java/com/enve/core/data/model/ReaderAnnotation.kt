package com.enve.core.data.model

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.enve.core.data.sync.AcceptedAnnotation
import kotlinx.coroutines.flow.Flow
import java.util.UUID

enum class AnnotationKind {
    HIGHLIGHT, NOTE, BOOKMARK;

    val label: String get() = when (this) {
        HIGHLIGHT -> "Highlight"
        NOTE      -> "Note"
        BOOKMARK  -> "Bookmark"
    }

    companion object {
        fun parse(name: String?): AnnotationKind = name?.let {
            runCatching { valueOf(it) }.getOrNull()
        } ?: HIGHLIGHT
    }
}

enum class AnnotationStyle {
    HIGHLIGHT, UNDERLINE, STRIKETHROUGH, SQUIGGLY, NONE;

    val label: String get() = when (this) {
        HIGHLIGHT     -> "Highlight"
        UNDERLINE     -> "Underline"
        STRIKETHROUGH -> "Strike"
        SQUIGGLY      -> "Squiggle"
        NONE          -> "-"
    }

    companion object {
        fun parse(name: String?): AnnotationStyle = name?.let {
            runCatching { valueOf(it) }.getOrNull()
        } ?: HIGHLIGHT
    }
}

enum class AnnotationMedia {
    EPUB, PDF, CBZ, AUDIOBOOK;

    companion object {
        fun parse(name: String?): AnnotationMedia = name?.let {
            runCatching { valueOf(it) }.getOrNull()
        } ?: EPUB
    }
}

@Entity(
    tableName = "reader_annotations",
    indices = [
        Index("bookId"),
        Index("kind"),
        Index("updatedAt"),
        Index("deletedAt"),
        Index("serverId"),
        Index("connectionId"),
    ],
)
data class ReaderAnnotation(
    @PrimaryKey val id:           String,
    @ColumnInfo val bookId:       String,

    @ColumnInfo val kind:         String = AnnotationKind.HIGHLIGHT.name,
    @ColumnInfo val media:        String = AnnotationMedia.EPUB.name,
    @ColumnInfo val style:        String = AnnotationStyle.HIGHLIGHT.name,
    @ColumnInfo val colorHex:     String = "#FFF59D",

    @ColumnInfo val locatorJson:  String? = null,
    @ColumnInfo val pdfPage:      Int?    = null,
    @ColumnInfo val pdfRectsJson: String? = null,
    @ColumnInfo val cbzPage:      Int?    = null,
    @ColumnInfo val audioPositionMs: Long? = null,
    @ColumnInfo val chapterId:    String? = null,

    @ColumnInfo val cfi:                 String? = null,
    @ColumnInfo val cssSelector:         String? = null,
    @ColumnInfo val textQuoteExact:      String? = null,
    @ColumnInfo val textQuotePrefix:     String? = null,
    @ColumnInfo val textQuoteSuffix:     String? = null,
    @ColumnInfo val progression:         Double? = null,
    @ColumnInfo val totalProgression:    Double? = null,

    @ColumnInfo val selectedText: String  = "",
    @ColumnInfo val note:         String  = "",
    @ColumnInfo val tagsJson: String = "[]",

    @ColumnInfo val attachmentUriString: String? = null,
    @ColumnInfo val attachmentKind:      String? = null,

    @ColumnInfo val createdAt:    Long    = System.currentTimeMillis(),
    @ColumnInfo val updatedAt:    Long    = System.currentTimeMillis(),
    @ColumnInfo val deletedAt:    Long?   = null,
    @ColumnInfo val serverId:     String? = null,
    @ColumnInfo val providerSource: String = "local",
    @ColumnInfo val syncDirty:    Boolean = true,
    @ColumnInfo val syncEtag:     String? = null,
    @ColumnInfo val connectionId: String? = null,
    @ColumnInfo val connectionUnresolved: Boolean = false,
)

@Dao
interface ReaderAnnotationDao {

    @Query("""
        SELECT * FROM reader_annotations
        WHERE bookId = :bookId AND deletedAt IS NULL
          AND connectionUnresolved = 0
          AND (connectionId = :connectionId OR (:connectionId IS NULL AND connectionId IS NULL))
        ORDER BY createdAt DESC
    """)
    fun flowByBook(bookId: String, connectionId: String?): Flow<List<ReaderAnnotation>>

    @Query("""
        SELECT * FROM reader_annotations
        WHERE bookId = :bookId AND kind = :kind AND deletedAt IS NULL
          AND connectionUnresolved = 0
          AND (connectionId = :connectionId OR (:connectionId IS NULL AND connectionId IS NULL))
        ORDER BY createdAt ASC
    """)
    fun flowByBookAndKind(bookId: String, connectionId: String?, kind: String): Flow<List<ReaderAnnotation>>

    @Query("SELECT * FROM reader_annotations WHERE deletedAt IS NULL ORDER BY updatedAt DESC")
    fun flowAll(): Flow<List<ReaderAnnotation>>

    @Query("""
        SELECT * FROM reader_annotations
        WHERE deletedAt IS NULL
          AND (selectedText LIKE :pattern OR note LIKE :pattern OR tagsJson LIKE :pattern)
        ORDER BY updatedAt DESC
    """)
    fun search(pattern: String): Flow<List<ReaderAnnotation>>

    @Query("""
        SELECT * FROM reader_annotations
        WHERE bookId = :bookId AND deletedAt IS NULL
          AND connectionUnresolved = 0
          AND (connectionId = :connectionId OR (:connectionId IS NULL AND connectionId IS NULL))
        ORDER BY createdAt DESC
    """)
    suspend fun getByBook(bookId: String, connectionId: String?): List<ReaderAnnotation>

    @Query("SELECT * FROM reader_annotations WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ReaderAnnotation?

    @Query("""
        SELECT * FROM reader_annotations
        WHERE serverId = :serverId AND providerSource = :providerSource AND bookId = :bookId AND connectionUnresolved = 0
          AND (connectionId = :connectionId OR (:connectionId IS NULL AND connectionId IS NULL))
        LIMIT 1
    """)
    suspend fun getByServerIdForBook(serverId: String, providerSource: String, bookId: String, connectionId: String?): ReaderAnnotation?

    @Query("SELECT * FROM reader_annotations WHERE syncDirty = 1")
    suspend fun getDirty(): List<ReaderAnnotation>

    @Query("""
        SELECT * FROM reader_annotations
        WHERE bookId = :bookId AND syncDirty = 1 AND connectionUnresolved = 0
          AND (connectionId = :connectionId OR (:connectionId IS NULL AND connectionId IS NULL))
    """)
    suspend fun getDirtyForBook(bookId: String, connectionId: String?): List<ReaderAnnotation>

    @Query("""
        SELECT * FROM reader_annotations
        WHERE bookId = :bookId AND providerSource = :providerSource AND syncDirty = 1 AND connectionUnresolved = 0
          AND (connectionId = :connectionId OR (:connectionId IS NULL AND connectionId IS NULL))
    """)
    suspend fun getDirtyForBookAndProvider(bookId: String, connectionId: String?, providerSource: String): List<ReaderAnnotation>

    @Query("SELECT DISTINCT bookId FROM reader_annotations WHERE syncDirty = 1")
    suspend fun getDirtyBookIds(): List<String>

    @Query("UPDATE reader_annotations SET syncDirty = 0, syncEtag = :etag, serverId = COALESCE(:serverId, serverId) WHERE id = :id")
    suspend fun markClean(id: String, etag: String?, serverId: String?)

    @Query("UPDATE reader_annotations SET bookId = :targetBookId, updatedAt = :now, syncDirty = 1 WHERE bookId = :sourceBookId")
    suspend fun moveBook(sourceBookId: String, targetBookId: String, now: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(a: ReaderAnnotation)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(list: List<ReaderAnnotation>)

    @Update
    suspend fun update(a: ReaderAnnotation)

    @Query("UPDATE reader_annotations SET deletedAt = :now, updatedAt = :now, syncDirty = 1 WHERE id = :id")
    suspend fun softDelete(id: String, now: Long = System.currentTimeMillis())

    @Query("UPDATE reader_annotations SET deletedAt = NULL, updatedAt = :now, syncDirty = 1 WHERE id = :id")
    suspend fun restore(id: String, now: Long = System.currentTimeMillis())

    @Delete
    suspend fun delete(a: ReaderAnnotation)

    @Query("DELETE FROM reader_annotations WHERE id = :id")
    suspend fun purge(id: String)

    @Query("""
        DELETE FROM reader_annotations
        WHERE bookId = :bookId AND providerSource = :providerSource AND syncDirty = 0 AND serverId IS NOT NULL
          AND connectionUnresolved = 0
          AND (connectionId = :connectionId OR (:connectionId IS NULL AND connectionId IS NULL))
    """)
    suspend fun purgeCleanProviderRows(bookId: String, connectionId: String?, providerSource: String)

    @Query("""
        DELETE FROM reader_annotations
        WHERE bookId = :bookId AND providerSource = :providerSource AND syncDirty = 0 AND serverId IS NOT NULL
          AND serverId NOT IN (:serverIds) AND connectionUnresolved = 0
          AND (connectionId = :connectionId OR (:connectionId IS NULL AND connectionId IS NULL))
    """)
    suspend fun purgeCleanProviderRowsMissing(
        bookId: String,
        connectionId: String?,
        providerSource: String,
        serverIds: List<String>,
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(a: ReaderAnnotation)

    @Transaction
    suspend fun reconcileRemote(remotes: List<ReaderAnnotation>) {
        remotes.forEach { reconcileRemoteRow(it) }
    }

    @Transaction
    suspend fun reconcileAuthoritativeRemote(
        bookId: String,
        connectionId: String?,
        providerSource: String,
        remotes: List<ReaderAnnotation>,
    ) {
        remotes.forEach { reconcileRemoteRow(it) }
        val serverIds = remotes.mapNotNull(ReaderAnnotation::serverId).distinct()
        if (serverIds.isEmpty()) {
            purgeCleanProviderRows(bookId, connectionId, providerSource)
        } else {
            purgeCleanProviderRowsMissing(bookId, connectionId, providerSource, serverIds)
        }
    }

    @Transaction
    suspend fun acknowledgePushed(sent: List<ReaderAnnotation>, accepted: List<AcceptedAnnotation>) {
        val sentById = sent.associateBy(ReaderAnnotation::id)
        accepted.forEach { ack ->
            val snapshot = sentById[ack.id] ?: return@forEach
            val current = getById(ack.id) ?: return@forEach
            when {
                current == snapshot -> markClean(ack.id, ack.etag, ack.serverId)
                current.syncDirty -> update(
                    current.copy(serverId = ack.serverId ?: current.serverId, syncEtag = ack.etag),
                )
            }
        }
    }
}

private suspend fun ReaderAnnotationDao.reconcileRemoteRow(remote: ReaderAnnotation) {
    val sameId = getById(remote.id)
    val local = remote.serverId?.let { getByServerIdForBook(it, remote.providerSource, remote.bookId, remote.connectionId) }
        ?: sameId?.takeIf {
            it.bookId == remote.bookId && it.providerSource == remote.providerSource &&
                it.connectionId == remote.connectionId && !it.connectionUnresolved
        }
    val deletedAt = local?.deletedAt
    when {
        local == null && sameId == null -> upsert(remote)
        local == null && remote.serverId != null -> upsert(remote.copy(id = UUID.randomUUID().toString()))
        local == null || local.syncDirty -> Unit
        deletedAt != null && remote.deletedAt == null && remote.updatedAt <= deletedAt -> Unit
        remote.providerSource == "webdav" && remote.updatedAt < local.updatedAt -> Unit
        remote.providerSource == "webdav" -> upsert(local.copy(
            kind = remote.kind, style = remote.style, colorHex = remote.colorHex,
            locatorJson = remote.locatorJson, chapterId = remote.chapterId, totalProgression = remote.totalProgression,
            selectedText = remote.selectedText, note = remote.note, updatedAt = remote.updatedAt,
            deletedAt = remote.deletedAt, serverId = remote.serverId,
        ))
        else -> upsert(remote.copy(id = local.id))
    }
}
