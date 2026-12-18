package com.enve.app.data.local

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReaderDatabaseMigrationTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private lateinit var helper: SupportSQLiteOpenHelper

    @Before
    fun setUp() {
        context.deleteDatabase(DB_NAME)
        helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(DB_NAME)
                .callback(object : SupportSQLiteOpenHelper.Callback(24) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(CREATE_BOOK_CACHE_V24)
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
    }

    @After
    fun tearDown() {
        helper.close()
        context.deleteDatabase(DB_NAME)
    }

    @Test
    fun migration_24_to_25_backfills_opds_rows_without_dropping_anything() {
        val db = helper.writableDatabase
        insert(db, "conn-1:https://opds.example.com/a.epub", "https://opds.example.com/a.epub", "OPDS", 0.5f)
        insert(db, "conn-1:urn:uuid:stable", "urn:uuid:stable", "OPDS", 0.25f)
        insert(db, "conn-2:https://komga.example.com/b", "https://komga.example.com/b", "KOMGA", 0.75f)

        MIGRATION_24_25.migrate(db)

        assertTrue(columnNames(db, "book_cache").containsAll(setOf("opdsAcquisitionUrl", "opdsProgressionUrl")))
        assertEquals(3, count(db))
        assertEquals(
            "https://opds.example.com/a.epub",
            acquisitionUrl(db, "conn-1:https://opds.example.com/a.epub"),
        )
        assertNull(acquisitionUrl(db, "conn-1:urn:uuid:stable"))
        assertNull(acquisitionUrl(db, "conn-2:https://komga.example.com/b"))
        assertEquals(0.5f, readProgress(db, "conn-1:https://opds.example.com/a.epub"), 0.0001f)
        assertEquals(0.75f, readProgress(db, "conn-2:https://komga.example.com/b"), 0.0001f)
    }

    @Test
    fun the_new_columns_are_nullable_text() {
        val db = helper.writableDatabase
        MIGRATION_24_25.migrate(db)

        assertNullableText(db, "opdsAcquisitionUrl")
        assertNullableText(db, "opdsProgressionUrl")
    }

    @Test
    fun rerunning_the_migration_leaves_the_columns_and_their_values_alone() {
        val db = helper.writableDatabase
        insert(db, "conn-1:https://opds.example.com/a.epub", "https://opds.example.com/a.epub", "OPDS", 0.5f)

        MIGRATION_24_25.migrate(db)
        db.execSQL(
            "UPDATE book_cache SET opdsProgressionUrl = ? WHERE cacheKey = ?",
            arrayOf("https://opds.example.com/a/progression", "conn-1:https://opds.example.com/a.epub"),
        )
        MIGRATION_24_25.migrate(db)

        assertEquals(1, count(db))
        assertEquals(
            "https://opds.example.com/a/progression",
            textColumn(db, "opdsProgressionUrl", "conn-1:https://opds.example.com/a.epub"),
        )
    }

    @Test
    fun the_migration_creates_the_progression_state_table_and_keeps_its_rows_on_a_rerun() {
        val db = helper.writableDatabase

        MIGRATION_24_25.migrate(db)
        assertEquals(
            setOf("bookKey", "unhandledReferences", "updatedAt"),
            columnNames(db, "opds_progression_state"),
        )

        db.execSQL(
            "INSERT INTO opds_progression_state (bookKey, unhandledReferences, updatedAt) VALUES (?, ?, ?)",
            arrayOf<Any>("conn-1:https://opds.example.com/a.epub", """["#xywh=160,120,320,240"]""", 1L),
        )
        MIGRATION_24_25.migrate(db)

        db.query("SELECT unhandledReferences FROM opds_progression_state").use {
            assertEquals(1, it.count)
            it.moveToFirst()
            assertEquals("""["#xywh=160,120,320,240"]""", it.getString(0))
        }
    }

    @Test
    fun migration_25_to_26_adds_the_acquisition_table_without_touching_book_rows() {
        val db = helper.writableDatabase
        insert(db, "conn-1:urn:uuid:stable", "urn:uuid:stable", "OPDS", 0.25f)
        MIGRATION_24_25.migrate(db)

        MIGRATION_25_26.migrate(db)

        assertTrue(
            columnNames(db, "opds_acquisition").containsAll(
                setOf("rowKey", "bookKey", "position", "kind", "href", "format", "drm", "priceValue"),
            ),
        )
        assertEquals(1, count(db))
        assertEquals(0.25f, readProgress(db, "conn-1:urn:uuid:stable"), 0.0001f)
    }

    @Test
    fun rerunning_the_acquisition_migration_keeps_its_rows() {
        val db = helper.writableDatabase
        MIGRATION_24_25.migrate(db)
        MIGRATION_25_26.migrate(db)

        db.execSQL(
            """
            INSERT INTO opds_acquisition (
                rowKey, bookKey, position, kind, href, mediaType, format, drm,
                requiresIndirectFetch, indirectJson, updatedAt
            ) VALUES (?, ?, 0, 'BORROW', ?, 'application/epub+zip', 'EPUB', 'LCP', 0, '[]', 1)
            """.trimIndent(),
            arrayOf("conn-1:urn:uuid:stable|0", "conn-1:urn:uuid:stable", "https://opds.example.com/borrow"),
        )
        MIGRATION_25_26.migrate(db)

        db.query("SELECT kind, drm FROM opds_acquisition").use {
            assertEquals(1, it.count)
            it.moveToFirst()
            assertEquals("BORROW", it.getString(0))
            assertEquals("LCP", it.getString(1))
        }
    }

    @Test
    fun migration_25_to_26_adds_the_progression_state_columns_without_dropping_rows() {
        val db = helper.writableDatabase
        MIGRATION_24_25.migrate(db)
        db.execSQL(
            "INSERT INTO opds_progression_state (bookKey, unhandledReferences, updatedAt) VALUES (?, ?, ?)",
            arrayOf<Any>("conn-1:urn:uuid:stable", """["#xywh=1,2,3,4"]""", 1L),
        )

        MIGRATION_25_26.migrate(db)

        assertTrue(
            columnNames(db, "opds_progression_state").containsAll(setOf("authenticateUrl", "additionalMembers")),
        )
        db.query("SELECT unhandledReferences FROM opds_progression_state").use {
            assertEquals(1, it.count)
            it.moveToFirst()
            assertEquals("""["#xywh=1,2,3,4"]""", it.getString(0))
        }
    }

    @Test
    fun a_half_built_acquisition_table_gains_its_columns_instead_of_being_dropped() {
        val db = helper.writableDatabase
        MIGRATION_24_25.migrate(db)
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS opds_acquisition (
                rowKey TEXT NOT NULL PRIMARY KEY,
                bookKey TEXT NOT NULL,
                position INTEGER NOT NULL,
                kind TEXT NOT NULL,
                href TEXT NOT NULL,
                mediaType TEXT NOT NULL,
                format TEXT NOT NULL,
                drm TEXT NOT NULL,
                requiresIndirectFetch INTEGER NOT NULL,
                indirectJson TEXT NOT NULL,
                updatedAt INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            INSERT INTO opds_acquisition (
                rowKey, bookKey, position, kind, href, mediaType, format, drm,
                requiresIndirectFetch, indirectJson, updatedAt
            ) VALUES (?, ?, 0, 'OPEN_ACCESS', ?, 'application/epub+zip', 'EPUB', 'NONE', 0, '[]', 1)
            """.trimIndent(),
            arrayOf("conn-1:urn:uuid:stable|0", "conn-1:urn:uuid:stable", "https://opds.example.com/a.epub"),
        )

        MIGRATION_25_26.migrate(db)

        assertTrue(
            columnNames(db, "opds_acquisition").containsAll(
                setOf("priceCurrency", "priceValue", "availabilityState", "copiesTotal", "holdsPosition", "title"),
            ),
        )
        db.query("SELECT href, priceValue FROM opds_acquisition").use {
            assertEquals(1, it.count)
            it.moveToFirst()
            assertEquals("https://opds.example.com/a.epub", it.getString(0))
            assertTrue(it.isNull(1))
        }
        assertTrue(indexNames(db, "opds_acquisition").contains("index_opds_acquisition_bookKey"))
    }

    @Test
    fun the_acquisition_index_is_created_even_when_the_table_already_exists() {
        val db = helper.writableDatabase
        MIGRATION_24_25.migrate(db)
        MIGRATION_25_26.migrate(db)
        db.execSQL("DROP INDEX IF EXISTS index_opds_acquisition_bookKey")

        MIGRATION_25_26.migrate(db)

        assertTrue(indexNames(db, "opds_acquisition").contains("index_opds_acquisition_bookKey"))
    }

    @Test
    fun migration_26_to_27_preserves_existing_smart_shelves() {
        val db = helper.writableDatabase
        db.execSQL(
            """
            CREATE TABLE custom_smart_collections (
                id TEXT NOT NULL PRIMARY KEY,
                name TEXT NOT NULL,
                description TEXT,
                mediaType TEXT,
                status TEXT NOT NULL,
                length TEXT NOT NULL,
                addedWithinDays INTEGER,
                query TEXT,
                createdAt INTEGER NOT NULL,
                updatedAt INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            "INSERT INTO custom_smart_collections (id, name, status, length, createdAt, updatedAt) VALUES ('saved', 'My shelf', 'FINISHED', 'ANY', 1, 2)",
        )

        MIGRATION_26_27.migrate(db)

        assertTrue(columnNames(db, "custom_smart_collections").contains("rulesJson"))
        db.query("SELECT name, status, rulesJson FROM custom_smart_collections WHERE id = 'saved'").use {
            assertTrue(it.moveToFirst())
            assertEquals("My shelf", it.getString(0))
            assertEquals("FINISHED", it.getString(1))
            assertTrue(it.isNull(2))
        }
    }

    @Test
    fun migration_27_to_28_keeps_shelf_memberships_and_smart_rules() {
        val db = helper.writableDatabase
        db.execSQL(
            """
            CREATE TABLE user_collections (
                id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, description TEXT,
                iconName TEXT NOT NULL, colorHex TEXT NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE user_collection_books (
                collectionId TEXT NOT NULL, bookKey TEXT NOT NULL, addedAt INTEGER NOT NULL,
                PRIMARY KEY(collectionId, bookKey)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE custom_smart_collections (
                id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, description TEXT, mediaType TEXT,
                status TEXT NOT NULL, length TEXT NOT NULL, addedWithinDays INTEGER, query TEXT,
                createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, rulesJson TEXT
            )
            """.trimIndent(),
        )
        db.execSQL("INSERT INTO user_collections VALUES ('manual', 'Mine', NULL, 'folder', '#F5921A', 1, 2)")
        db.execSQL("INSERT INTO user_collection_books VALUES ('manual', 'book-1', 3)")
        db.execSQL(
            "INSERT INTO custom_smart_collections VALUES ('smart', 'Recent', NULL, NULL, 'ANY', 'ANY', NULL, NULL, 1, 2, ?)",
            arrayOf("""{"logicOperator":"AND","rules":[]}"""),
        )

        MIGRATION_27_28.migrate(db)

        assertTrue(columnNames(db, "user_collections").contains("coverPath"))
        assertTrue(columnNames(db, "custom_smart_collections").containsAll(setOf("iconName", "colorHex", "coverPath")))
        db.query("SELECT bookKey FROM user_collection_books WHERE collectionId = 'manual'").use {
            assertTrue(it.moveToFirst())
            assertEquals("book-1", it.getString(0))
        }
        db.query("SELECT rulesJson, iconName, colorHex FROM custom_smart_collections WHERE id = 'smart'").use {
            assertTrue(it.moveToFirst())
            assertEquals("""{"logicOperator":"AND","rules":[]}""", it.getString(0))
            assertEquals("folder", it.getString(1))
            assertEquals("#F5921A", it.getString(2))
        }
    }

    @Test
    fun migration_28_to_29_adds_comic_metadata_without_touching_progress() {
        val db = helper.writableDatabase
        insert(db, "conn-1:28:34:55", "28:34:55", "KAVITA", 0.4f)
        insert(db, "conn-2:issue", "issue", "KOMGA", 0.9f)

        MIGRATION_28_29.migrate(db)
        MIGRATION_28_29.migrate(db)

        assertNullableText(db, "comicMetadataJson")
        assertNullableText(db, "comicSeriesId")
        assertTrue(indexNames(db, "book_cache").contains("index_book_cache_comicSeriesId"))
        assertEquals(2, count(db))
        assertEquals(0.4f, readProgress(db, "conn-1:28:34:55"), 0.0001f)
        assertEquals(0.9f, readProgress(db, "conn-2:issue"), 0.0001f)
        assertNull(textColumn(db, "comicMetadataJson", "conn-1:28:34:55"))
        assertNull(textColumn(db, "comicSeriesId", "conn-1:28:34:55"))
    }

    @Test
    fun migration_29_to_30_preserves_remote_annotations_without_guessing_owners() {
        val db = helper.writableDatabase
        db.execSQL(
            """
            CREATE TABLE reader_annotations (
                id TEXT NOT NULL PRIMARY KEY, bookId TEXT NOT NULL, note TEXT NOT NULL,
                providerSource TEXT NOT NULL, syncDirty INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        insert(db, "grimmory-a:7", "7", "GRIMMORY", 0.1f)
        insert(db, "abs-a:42", "42", "AUDIOBOOKSHELF", 0.2f)
        insert(db, "abs-b:42", "42", "AUDIOBOOKSHELF", 0.3f)
        db.execSQL(
            "INSERT INTO book_cache (cacheKey, id, connectionId, source, title, readProgress) VALUES ('LOCAL:local-file', 'local-file', NULL, 'LOCAL', 'Local', 0)",
        )
        annotate(db, "unique", "7", "grimmory")
        annotate(db, "legacy-local-tag", "7", "local")
        annotate(db, "ambiguous", "42", "audiobookshelf")
        annotate(db, "uncached", "99", "komga")
        annotate(db, "local-book", "local-file", "local")
        annotate(db, "wrong-source", "7", "komga")

        MIGRATION_29_30.migrate(db)

        assertEquals(null to true, owner(db, "unique"))
        assertEquals(null to true, owner(db, "legacy-local-tag"))
        assertEquals(null to true, owner(db, "ambiguous"))
        assertEquals(null to true, owner(db, "uncached"))
        assertEquals(null to false, owner(db, "local-book"))
        assertEquals(null to true, owner(db, "wrong-source"))
        db.query("SELECT COUNT(*), SUM(syncDirty) FROM reader_annotations").use {
            it.moveToFirst()
            assertEquals(6, it.getInt(0))
            assertEquals(6, it.getInt(1))
        }
        db.query("SELECT note FROM reader_annotations WHERE id = 'ambiguous'").use {
            it.moveToFirst()
            assertEquals("note ambiguous", it.getString(0))
        }
        assertTrue(indexNames(db, "reader_annotations").contains("index_reader_annotations_connectionId"))
        assertEquals(4, count(db))
    }

    @Test
    fun migration_30_to_31_keeps_existing_reviews() {
        val db = helper.writableDatabase
        MIGRATION_8_9.migrate(db)
        db.execSQL("""
            INSERT INTO vocab_entries
            (id, bookStableId, word, sentence, sentenceBefore, sentenceAfter, position,
             lookedUpAt, tags, studyBox, lastReviewedAt, reviewStreak)
            VALUES ('card', 'book', 'art', 'Art is part of life.', '', '', 0, 1, '', 3, 123, 2)
        """.trimIndent())
        MIGRATION_30_31.migrate(db)
        db.query("SELECT studyBox, lastReviewedAt, reviewStreak, firstReviewedAt FROM vocab_entries").use {
            assertTrue(it.moveToFirst())
            assertEquals(3, it.getInt(0))
            assertEquals(123, it.getInt(1))
            assertEquals(2, it.getInt(2))
            assertTrue(it.isNull(3))
        }
    }

    @Test
    fun migration_32_to_33_keeps_progress_and_leaves_links_unset() {
        val db = helper.writableDatabase
        insert(db, "conn-1:book", "book", "GRIMMORY", 0.42f)
        MIGRATION_32_33.migrate(db)
        assertEquals(0.42f, readProgress(db, "conn-1:book"), 0.0001f)
        db.query("SELECT hardcoverBookId, hardcoverSlug FROM book_cache").use {
            assertTrue(it.moveToFirst())
            assertTrue(it.isNull(0))
            assertTrue(it.isNull(1))
        }
    }

    @Test
    fun migration_31_to_32_preserves_failures_and_separates_formats() {
        val db = helper.writableDatabase
        MIGRATION_7_8.migrate(db)
        MIGRATION_16_17.migrate(db)
        db.execSQL("""
            INSERT INTO pending_progress_push VALUES
            ('4','ENVE_LIBRARY','home','AUDIOBOOK',0.25,0,100,3,125,'Try again'),
            ('4','GRIMMORY','travel','EBOOK',1.0,1,120,2,150,NULL)
        """.trimIndent())
        MIGRATION_31_32.migrate(db)
        db.execSQL("INSERT INTO pending_progress_push VALUES ('4','ENVE_LIBRARY','home','EBOOK',0.5,0,200,1,0,NULL)")
        db.query("SELECT source, connectionKey, mediaType, percentage, isFinished, attempts, lastAttemptAt, lastError FROM pending_progress_push ORDER BY createdAt").use {
            assertEquals(3, it.count)
            assertTrue(it.moveToFirst())
            assertEquals("ENVE_LIBRARY", it.getString(0))
            assertEquals("home", it.getString(1))
            assertEquals("AUDIOBOOK", it.getString(2))
            assertEquals(0.25f, it.getFloat(3), 0f)
            assertEquals(3, it.getInt(5))
            assertEquals(125L, it.getLong(6))
            assertEquals("Try again", it.getString(7))
            assertTrue(it.moveToNext())
            assertEquals("GRIMMORY", it.getString(0))
            assertEquals("travel", it.getString(1))
            assertEquals(1, it.getInt(4))
            assertTrue(it.isNull(7))
            assertTrue(it.moveToNext())
            assertEquals("EBOOK", it.getString(2))
        }
    }

    private fun annotate(db: SupportSQLiteDatabase, id: String, bookId: String, providerSource: String) {
        db.execSQL(
            "INSERT INTO reader_annotations (id, bookId, note, providerSource, syncDirty) VALUES (?, ?, ?, ?, 1)",
            arrayOf<Any>(id, bookId, "note $id", providerSource),
        )
    }

    private fun owner(db: SupportSQLiteDatabase, id: String): Pair<String?, Boolean> =
        db.query("SELECT connectionId, connectionUnresolved FROM reader_annotations WHERE id = ?", arrayOf(id)).use {
            it.moveToFirst()
            (if (it.isNull(0)) null else it.getString(0)) to (it.getInt(1) == 1)
        }

    private fun indexNames(db: SupportSQLiteDatabase, table: String): Set<String> =
        db.query("PRAGMA index_list(`$table`)").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            buildSet { while (cursor.moveToNext()) add(cursor.getString(nameIndex)) }
        }

    private fun assertNullableText(db: SupportSQLiteDatabase, column: String) {
        db.query("PRAGMA table_info(`book_cache`)").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            val typeIndex = cursor.getColumnIndexOrThrow("type")
            val notNullIndex = cursor.getColumnIndexOrThrow("notnull")
            while (cursor.moveToNext()) {
                if (cursor.getString(nameIndex) != column) continue
                assertEquals("TEXT", cursor.getString(typeIndex))
                assertEquals(0, cursor.getInt(notNullIndex))
                return
            }
        }
        throw AssertionError("$column column was not added")
    }

    private fun insert(db: SupportSQLiteDatabase, cacheKey: String, id: String, source: String, progress: Float) {
        db.execSQL(
            "INSERT INTO book_cache (cacheKey, id, connectionId, source, title, readProgress) VALUES (?, ?, ?, ?, ?, ?)",
            arrayOf<Any>(cacheKey, id, cacheKey.substringBefore(':'), source, "Title $id", progress),
        )
    }

    private fun columnNames(db: SupportSQLiteDatabase, table: String): Set<String> =
        db.query("PRAGMA table_info(`$table`)").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            buildSet { while (cursor.moveToNext()) add(cursor.getString(nameIndex)) }
        }

    private fun count(db: SupportSQLiteDatabase): Int =
        db.query("SELECT COUNT(*) FROM book_cache").use { it.moveToFirst(); it.getInt(0) }

    private fun acquisitionUrl(db: SupportSQLiteDatabase, cacheKey: String): String? =
        textColumn(db, "opdsAcquisitionUrl", cacheKey)

    private fun textColumn(db: SupportSQLiteDatabase, column: String, cacheKey: String): String? =
        db.query("SELECT $column FROM book_cache WHERE cacheKey = ?", arrayOf(cacheKey)).use {
            it.moveToFirst()
            if (it.isNull(0)) null else it.getString(0)
        }

    private fun readProgress(db: SupportSQLiteDatabase, cacheKey: String): Float =
        db.query("SELECT readProgress FROM book_cache WHERE cacheKey = ?", arrayOf(cacheKey)).use {
            it.moveToFirst()
            it.getFloat(0)
        }

    private companion object {
        const val DB_NAME = "migration-24-25-test.db"
        val CREATE_BOOK_CACHE_V24 = """
            CREATE TABLE IF NOT EXISTS book_cache (
                cacheKey TEXT NOT NULL PRIMARY KEY,
                id TEXT NOT NULL,
                connectionId TEXT,
                source TEXT NOT NULL,
                title TEXT NOT NULL,
                readProgress REAL NOT NULL
            )
        """.trimIndent()
    }
}
