package com.enve.app.data.local

import com.enve.app.data.local.ReaderDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.CachedBook
import com.enve.core.data.local.PendingProgressPush
import com.enve.core.data.local.BookMetadataOverride
import com.enve.core.data.local.BookMetadataOverrideDao
import com.enve.core.data.local.CustomSmartCollection
import com.enve.core.data.local.CustomSmartCollectionDao
import com.enve.core.data.local.LinkedBookPair
import com.enve.core.data.local.LinkedBookPairDao
import com.enve.core.data.local.UserCollection
import com.enve.core.data.local.UserCollectionBook
import com.enve.core.data.local.UserCollectionDao
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BookCacheDaoTest {

    private lateinit var db: ReaderDatabase
    private lateinit var dao: BookCacheDao
    private lateinit var linkedBookPairDao: LinkedBookPairDao
    private lateinit var userCollectionDao: UserCollectionDao
    private lateinit var metadataOverrideDao: BookMetadataOverrideDao
    private lateinit var customSmartCollectionDao: CustomSmartCollectionDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        db = Room.inMemoryDatabaseBuilder(context, ReaderDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.bookCacheDao()
        linkedBookPairDao = db.linkedBookPairDao()
        userCollectionDao = db.userCollectionDao()
        metadataOverrideDao = db.bookMetadataOverrideDao()
        customSmartCollectionDao = db.customSmartCollectionDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun catalogSampleIsBoundedWithoutDroppingDownloadsOrLocalFilterMetadata() = runBlocking {
        val mirror = (1..1_500).map { index ->
            cachedBook(id = "silo-$index").copy(
                cacheKey = "silo:silo-$index", connectionId = "silo", source = "SILO",
                libraryId = "silo::books", cachedAt = index.toLong(), inProgress = false,
                isDownloaded = index == 1, language = "en", categoriesJson = "[\"Fiction\"]",
            )
        }
        dao.upsert(mirror + cachedBook(id = "local").copy(source = "LOCAL", inProgress = false))
        val sample = dao.observeCatalogLocalBooks(emptyList()).first()
        assertEquals(1_202, sample.size)
        assertNotNull(sample.find { it.id == "silo-1" })
        assertNull(sample.find { it.id == "silo-2" })
        assertEquals("en", sample.first { it.id == "silo-1" }.language)
        assertEquals("[\"Fiction\"]", sample.first { it.id == "silo-1" }.categoriesJson)
        assertEquals(listOf("local"), dao.observeCatalogLocalBooks(listOf("silo::books")).first().map { it.id })
        dao.insertIfAbsent(listOf(mirror.first().copy(language = null, categoriesJson = "[]", isDownloaded = false)))
        assertEquals("en", dao.getByCacheKey("silo:silo-1")!!.language)
        assertEquals(true, dao.getByCacheKey("silo:silo-1")!!.isDownloaded)
    }

    @Test
    fun detectedNarrationSurvivesReplacementWithoutLeakingToAnotherConnection() = runBlocking {
        val first = cachedBook(id = "narrated").copy(cacheKey = "one:narrated", connectionId = "one", readAlongAvailable = false)
        val second = first.copy(cacheKey = "two:narrated", connectionId = "two")
        dao.upsert(listOf(first, second))
        dao.markReadAlongAvailable(first.cacheKey)
        dao.upsert(listOf(first.copy(title = "Refreshed"), second))
        val narrated = dao.getByCacheKey(first.cacheKey)!!
        assertEquals(true, narrated.readAlongAvailable)
        assertEquals(true, narrated.hasAudio)
        assertEquals(true, narrated.hasEbook)
        assertEquals("Refreshed", narrated.title)
        assertEquals(false, dao.getByCacheKey(second.cacheKey)!!.readAlongAvailable)
    }

    @Test
    fun groupBySeries_aggregates_books_with_same_seriesName() = runBlocking {
        dao.upsert(listOf(
            cachedBook(id = "1", seriesName = "Mistborn"),
            cachedBook(id = "2", seriesName = "Mistborn"),
            cachedBook(id = "3", seriesName = "Stormlight"),
            cachedBook(id = "4", seriesName = null),
            cachedBook(id = "5", seriesName = ""),
        ))
        val rows = dao.groupBySeries()
        assertEquals(2, rows.size)
        val byName = rows.associateBy { it.name }
        assertEquals(2, byName["Mistborn"]?.count)
        assertEquals(1, byName["Stormlight"]?.count)
    }

    @Test
    fun groupBySeries_excludes_null_and_empty_seriesName() = runBlocking {
        dao.upsert(listOf(
            cachedBook(id = "1", seriesName = null),
            cachedBook(id = "2", seriesName = ""),
        ))
        assertEquals(0, dao.groupBySeries().size)
    }

    @Test
    fun groupByAuthor_aggregates_distinct_author_strings() = runBlocking {
        dao.upsert(listOf(
            cachedBook(id = "1", author = "Brandon Sanderson"),
            cachedBook(id = "2", author = "Brandon Sanderson"),
            cachedBook(id = "3", author = "Janci Patterson"),
            cachedBook(id = "4", author = null),
        ))
        val rows = dao.groupByAuthor()
        assertEquals(2, rows.size)
        val byName = rows.associateBy { it.name }
        assertEquals(2, byName["Brandon Sanderson"]?.count)
        assertEquals(1, byName["Janci Patterson"]?.count)
    }

    @Test
    fun groupByNarrator_aggregates_distinct_narrator_strings() = runBlocking {
        dao.upsert(listOf(
            cachedBook(id = "1", narrator = "Michael Kramer"),
            cachedBook(id = "2", narrator = "Michael Kramer"),
            cachedBook(id = "3", narrator = "Kate Reading"),
            cachedBook(id = "4", narrator = null),
        ))
        val rows = dao.groupByNarrator()
        assertEquals(2, rows.size)
        val byName = rows.associateBy { it.name }
        assertEquals(2, byName["Michael Kramer"]?.count)
        assertEquals(1, byName["Kate Reading"]?.count)
    }

    @Test
    fun firstCoverForSeries_returns_lowest_seriesNumber_then_oldest() = runBlocking {
        dao.upsert(listOf(
            cachedBook(id = "a", seriesName = "Mistborn", seriesNumber = "2", coverUrl = "cover-2"),
            cachedBook(id = "b", seriesName = "Mistborn", seriesNumber = "1", coverUrl = "cover-1"),
            cachedBook(id = "c", seriesName = "Mistborn", seriesNumber = "3", coverUrl = "cover-3"),
        ))
        assertEquals("cover-1", dao.firstCoverForSeries("Mistborn"))
    }

    @Test
    fun firstCoverForSeries_returns_null_for_unknown_series() = runBlocking {
        dao.upsert(listOf(cachedBook(id = "a", seriesName = "Mistborn", coverUrl = "cover-1")))
        assertNull(dao.firstCoverForSeries("Stormlight"))
    }

    @Test
    fun firstCoverForAuthor_returns_most_recently_added_match() = runBlocking {
        dao.upsert(listOf(
            cachedBook(id = "a", author = "Brandon Sanderson", coverUrl = "old", addedOn = 1000L),
            cachedBook(id = "b", author = "Brandon Sanderson", coverUrl = "new", addedOn = 9000L),
        ))
        assertEquals("new", dao.firstCoverForAuthor("Brandon Sanderson"))
    }

    @Test
    fun booksWhereSeries_returns_only_matching_rows() = runBlocking {
        dao.upsert(listOf(
            cachedBook(id = "1", seriesName = "Mistborn"),
            cachedBook(id = "2", seriesName = "Mistborn"),
            cachedBook(id = "3", seriesName = "Stormlight"),
        ))
        val matches = dao.booksWhereSeries("Mistborn")
        assertEquals(2, matches.size)
        assertEquals(setOf("1", "2"), matches.map { it.id }.toSet())
    }

    @Test
    fun booksWhereAuthorLike_handles_comma_separated_authors() = runBlocking {
        dao.upsert(listOf(
            cachedBook(id = "1", author = "Brandon Sanderson, Janci Patterson"),
            cachedBook(id = "2", author = "Brandon Sanderson"),
            cachedBook(id = "3", author = "Other"),
        ))
        val matches = dao.booksWhereAuthorLike("%Brandon%")
        assertEquals(2, matches.size)
        assertEquals(setOf("1", "2"), matches.map { it.id }.toSet())
    }

    @Test
    fun booksWhereNarratorLike_filters_by_LIKE_substring() = runBlocking {
        dao.upsert(listOf(
            cachedBook(id = "1", narrator = "Michael Kramer"),
            cachedBook(id = "2", narrator = "Kate Reading"),
        ))
        val matches = dao.booksWhereNarratorLike("%Michael%")
        assertEquals(1, matches.size)
        assertEquals("1", matches.first().id)
    }

    @Test
    fun deleteByConnection_removes_only_that_connections_books() = runBlocking {
        dao.upsert(listOf(
            cachedBook(id = "1", connectionId = "conn-a"),
            cachedBook(id = "2", connectionId = "conn-a"),
            cachedBook(id = "3", connectionId = "conn-b"),
        ))
        dao.deleteByConnection("conn-a")
        assertEquals(1, dao.count())
        assertEquals(0, dao.countForConnection("conn-a"))
        assertEquals(1, dao.countForConnection("conn-b"))
    }

    @Test
    fun getConnectionIds_returns_distinct_non_local_connections() = runBlocking {
        dao.upsert(listOf(
            cachedBook(id = "1", connectionId = "conn-a"),
            cachedBook(id = "2", connectionId = "conn-a"),
            cachedBook(id = "3", connectionId = "conn-b"),
            cachedBook(id = "4", connectionId = null),
        ))

        assertEquals(setOf("conn-a", "conn-b"), dao.getConnectionIds().toSet())
    }

    @Test
    fun linkedBookPairs_upsert_and_lookup_by_both_sides() = runBlocking {
        linkedBookPairDao.upsert(
            LinkedBookPair(
                ebookKey = "conn:ebook-1",
                audiobookKey = "conn:audio-1",
                chapterOffset = 2,
                updatedAt = 1000L,
            )
        )

        val byEbook = linkedBookPairDao.getForEbook("conn:ebook-1")
        val byAudiobook = linkedBookPairDao.getForAudiobook("conn:audio-1")

        assertNotNull(byEbook)
        assertEquals("conn:audio-1", byEbook?.audiobookKey)
        assertEquals(2, byAudiobook?.chapterOffset)
    }

    @Test
    fun linkedBookPairs_delete_for_ebook_removes_pair() = runBlocking {
        linkedBookPairDao.upsert(
            LinkedBookPair(
                ebookKey = "conn:ebook-1",
                audiobookKey = "conn:audio-1",
                updatedAt = 1000L,
            )
        )

        linkedBookPairDao.deleteForEbook("conn:ebook-1")

        assertNull(linkedBookPairDao.getForEbook("conn:ebook-1"))
        assertNull(linkedBookPairDao.getForAudiobook("conn:audio-1"))
    }

    @Test
    fun userCollections_summary_membership_and_books_query() = runBlocking {
        dao.upsert(listOf(cachedBook(id = "1", title = "Manual Book")))
        userCollectionDao.upsertCollection(
            UserCollection(
                id = "collection-1",
                name = "Favorites",
                description = null,
                iconName = "folder",
                colorHex = "#F5921A",
                createdAt = 1000L,
                updatedAt = 1000L,
            )
        )
        userCollectionDao.addBook(
            UserCollectionBook(
                collectionId = "collection-1",
                bookKey = "test-conn:1",
                addedAt = 2000L,
            )
        )

        val summary = userCollectionDao.getSummaries().single()
        val membership = userCollectionDao.getMembershipsForBook("test-conn:1").single()
        val books = userCollectionDao.booksInCollection("collection-1")

        assertEquals("Favorites", summary.name)
        assertEquals(1, summary.bookCount)
        assertEquals(true, membership.containsBook)
        assertEquals("Manual Book", books.single().title)
    }

    @Test
    fun userCollections_delete_cascades_memberships() = runBlocking {
        userCollectionDao.upsertCollection(
            UserCollection(
                id = "collection-1",
                name = "Favorites",
                description = null,
                iconName = "folder",
                colorHex = "#F5921A",
                createdAt = 1000L,
                updatedAt = 1000L,
            )
        )
        userCollectionDao.addBook(
            UserCollectionBook(
                collectionId = "collection-1",
                bookKey = "test-conn:1",
                addedAt = 2000L,
            )
        )

        userCollectionDao.deleteCollection("collection-1")

        assertEquals(0, userCollectionDao.getSummaries().size)
        assertEquals(0, userCollectionDao.getMembershipsForBook("test-conn:1").size)
    }

    @Test
    fun metadataOverrides_persist_and_update_cached_row() = runBlocking {
        dao.upsert(listOf(cachedBook(id = "1", title = "Original Title", author = "Original Author")))

        metadataOverrideDao.upsert(
            BookMetadataOverride(
                bookKey = "test-conn:1",
                title = "Edited Title",
                subtitle = "Edited Subtitle",
                author = "Edited Author",
                narrator = null,
                description = "Edited description",
                seriesName = "Edited Series",
                seriesNumber = "2",
                publisher = "Edited Publisher",
                publishedDate = "2026",
                isbn13 = "9781234567890",
                language = "en",
                pageCount = 321,
                updatedAt = 3000L,
            )
        )
        dao.updateLocalMetadata(
            bookKey = "test-conn:1",
            title = "Edited Title",
            subtitle = "Edited Subtitle",
            author = "Edited Author",
            narrator = null,
            coverUrl = "edited-cover",
            duration = 1234L,
            description = "Edited description",
            seriesName = "Edited Series",
            seriesNumber = "2",
            publisher = "Edited Publisher",
            publishedDate = "2026",
            isbn13 = "9781234567890",
            language = "en",
            pageCount = 321,
            categoriesJson = """["Fantasy","Adventure"]""",
            nowMs = 4000L,
        )

        val override = metadataOverrideDao.getForBook("test-conn:1")
        val cached = dao.getByCacheKey("test-conn:1")

        assertEquals("Edited Title", override?.title)
        assertEquals("Edited Title", cached?.title)
        assertEquals("Edited Series", cached?.seriesName)
        assertEquals("edited-cover", cached?.coverUrl)
        assertEquals("""["Fantasy","Adventure"]""", cached?.categoriesJson)
        assertEquals(321, cached?.pageCount)
    }

    @Test
    fun updateUnifiedProgress_keeps_downloaded_audio_inProgress_when_duration_is_unknown() = runBlocking {
        dao.upsert(listOf(
            cachedBook(
                id = "downloaded-audio",
                mediaType = "AUDIOBOOK",
                isDownloaded = true,
            )
        ))

        dao.updateUnifiedProgress(
            bookId = "downloaded-audio",
            connectionId = "test-conn",
            progress = 0f,
            currentTimeSec = 125L,
            locatorJson = null,
            nowMs = 5000L,
        )

        val cached = dao.getByCacheKey("test-conn:downloaded-audio")

        assertEquals(125L, cached?.currentTime)
        assertEquals(0f, cached?.readProgress)
        assertEquals(true, cached?.inProgress)
    }

    @Test
    fun updateUnifiedProgress_preservesExactAudioTimeForEbookOnlyUpdate() = runBlocking {
        dao.upsert(listOf(
            cachedBook(id = "read-aloud").copy(
                duration = 10_000L,
                currentTime = 6_543L,
                readProgress = 0.6543f,
            )
        ))

        dao.updateUnifiedProgress(
            bookId = "read-aloud",
            connectionId = "test-conn",
            progress = 0.2f,
            currentTimeSec = -1L,
            locatorJson = "{\"href\":\"chapter.xhtml\"}",
            nowMs = 5000L,
        )

        val cached = dao.getByCacheKey("test-conn:read-aloud")

        assertEquals(6_543L, cached?.currentTime)
        assertEquals(0.2f, cached?.epubProgress)
        assertEquals("{\"href\":\"chapter.xhtml\"}", cached?.epubLocator)
    }

    @Test
    fun bookOrbitReadingAndListeningKeepSeparateProgress() = runBlocking {
        val book = cachedBook(id = "mixed").copy(
            source = "BOOKORBIT", mediaType = "AUDIOBOOK", hasAudio = true, hasEbook = true,
            currentTime = 40L, readProgress = 0.4f, epubProgress = 0.2f, epubLocator = "reader-checkpoint",
        )
        dao.upsert(listOf(book))
        dao.updateUnifiedProgress(book.id, book.connectionId, 1f, -1L, "finished-epub", 5_000L)
        var row = dao.getByCacheKey(book.cacheKey)!!
        assertEquals(40L, row.currentTime)
        assertEquals(0.4f, row.readProgress)
        assertEquals(false, row.isFinished)
        assertEquals(book.lastReadTime, row.lastReadTime)
        assertEquals(true, row.inProgress)
        assertEquals(1f, row.epubProgress)
        dao.updateAudiobookProgress(book.cacheKey, 0.6f, 60L, 6_000L)
        row = dao.getByCacheKey(book.cacheKey)!!
        assertEquals(1f, row.epubProgress)
        assertEquals("finished-epub", row.epubLocator)
        dao.updateUnifiedProgress(book.id, book.connectionId, 0.7f, 70L, null, 7_000L)
        row = dao.getByCacheKey(book.cacheKey)!!
        assertEquals(0.7f, row.readProgress)
        assertEquals(70L, row.currentTime)
        assertEquals(1f, row.epubProgress)
        assertEquals("finished-epub", row.epubLocator)
        dao.upsert(listOf(book.copy(currentTime = 0L, readProgress = 0f, epubProgress = 0f)))
        dao.updateUnifiedProgress(book.id, book.connectionId, 0.45f, -1L, "reading", 8_000L)
        assertEquals(true, dao.getByCacheKey(book.cacheKey)!!.inProgress)
        dao.updateUnifiedProgress(book.id, book.connectionId, 1f, -1L, "finished", 9_000L)
        assertEquals(false, dao.getByCacheKey(book.cacheKey)!!.inProgress)
    }

    @Test
    fun observeCountExcludingLibrariesUsesCompositeLibraryIdentity() = runBlocking {
        dao.upsert(listOf(
            cachedBook(id = "hidden").copy(libraryId = "connection-a::manga"),
            cachedBook(id = "visible").copy(libraryId = "connection-b::manga"),
            cachedBook(id = "unscoped").copy(libraryId = null),
        ))

        val count = dao.observeCountExcludingLibraries(listOf("connection-a::manga")).first()

        assertEquals(2, count)
    }

    @Test
    fun exclusionAwareListQueriesApplyVisibilityBeforeLimit() = runBlocking {
        dao.upsert(listOf(
            cachedBook(id = "hidden-newest").copy(
                libraryId = "connection-a::hidden",
                addedOn = 2_000L,
            ),
            cachedBook(id = "visible-older").copy(
                libraryId = "connection-b::visible",
                addedOn = 1_000L,
            ),
        ))

        val recent = dao.observeRecentlyAddedExcludingLibraries(
            excludedLibraryIds = listOf("connection-a::hidden"),
            limit = 1,
        ).first()
        val all = dao.observeAllForListExcludingLibraries(listOf("connection-a::hidden")).first()

        assertEquals(listOf("visible-older"), recent.map { it.id })
        assertEquals(listOf("visible-older"), all.map { it.id })
    }

    @Test
    fun listQueriesReturnEveryCachedBookBeyondTwentyThousand() = runBlocking {
        val total = 20_050
        dao.upsert((0 until total).map { index -> cachedBook(id = "book-$index", addedOn = index.toLong()) })
        dao.upsert(listOf(cachedBook(id = "oldest-small-source", addedOn = -1L).copy(libraryId = "kavita::1")))

        val all = dao.observeAllForList().first()
        val visible = dao.observeAllForListExcludingLibraries(listOf("connection-a::hidden")).first()

        assertEquals(total + 1, all.size)
        assertEquals("oldest-small-source", all.last().id)
        assertEquals(total + 1, visible.size)
    }

    @Test
    fun customSmartCollections_persist_update_and_delete() = runBlocking {
        customSmartCollectionDao.upsert(
            CustomSmartCollection(
                id = "smart-1",
                name = "Recent Ebooks",
                description = "Books · Added in 30d",
                mediaType = "EBOOK",
                status = "ANY",
                length = "ANY",
                addedWithinDays = 30,
                query = "shelley",
                createdAt = 1000L,
                updatedAt = 1000L,
            )
        )

        val inserted = customSmartCollectionDao.get("smart-1")
        assertEquals("Recent Ebooks", inserted?.name)
        assertEquals("shelley", inserted?.query)

        customSmartCollectionDao.upsert(
            inserted!!.copy(
                name = "Updated Smart Rule",
                status = "UNFINISHED",
                updatedAt = 2000L,
            )
        )

        val updated = customSmartCollectionDao.getAll().single()
        assertEquals("Updated Smart Rule", updated.name)
        assertEquals("UNFINISHED", updated.status)

        customSmartCollectionDao.delete("smart-1")
        assertEquals(0, customSmartCollectionDao.getAll().size)
    }

    @Test
    fun remoteProgressDoesNotReplaceNewerLocalListening() = runBlocking {
        val local = cachedBook("audio", mediaType = "AUDIOBOOK").copy(
            source = "AUDIOBOOKSHELF", currentTime = 900L, lastReadTime = 3000L,
        )
        dao.upsert(listOf(local))

        assertEquals(0, applyRemoteAudio(updatedAt = 2000L))
        assertEquals(0, applyRemoteAudio(updatedAt = 3000L))
        assertEquals(0, applyRemoteAudio(updatedAt = 0L))
        assertEquals(local, dao.getByCacheKey(local.cacheKey))
    }

    @Test
    fun remoteProgressPreservesPendingLocalUpload() = runBlocking {
        val local = cachedBook("audio").copy(source = "AUDIOBOOKSHELF", currentTime = 900L)
        dao.upsert(listOf(local))
        db.pendingProgressPushDao().upsert(PendingProgressPush(
            bookId = "audio", source = "AUDIOBOOKSHELF", connectionKey = "test-conn",
            mediaType = "AUDIOBOOK", percentage = 0.9f, isFinished = false, createdAt = 1000L,
        ))

        assertEquals(0, applyRemoteAudio(updatedAt = 2000L))
        assertEquals(local, dao.getByCacheKey(local.cacheKey))
    }

    @Test
    fun remoteProgressIsIsolatedByConnectionAndPreservesDownload() = runBlocking {
        val other = cachedBook("audio", connectionId = "other").copy(source = "AUDIOBOOKSHELF")
        dao.upsert(listOf(
            cachedBook("audio", isDownloaded = true).copy(source = "AUDIOBOOKSHELF"), other,
        ))
        db.pendingProgressPushDao().upsert(PendingProgressPush(
            bookId = "audio", source = "AUDIOBOOKSHELF", connectionKey = "other",
            mediaType = "AUDIOBOOK", percentage = 0.9f, isFinished = false, createdAt = 1000L,
        ))

        assertEquals(1, applyRemoteAudio(updatedAt = 2000L))
        val updated = dao.getByCacheKey("test-conn:audio")!!
        assertEquals(120L, updated.currentTime)
        assertEquals(2000L, updated.lastReadTime)
        assertEquals(true, updated.isDownloaded)
        assertEquals(true, updated.inProgress)
        assertEquals(other, dao.getByCacheKey(other.cacheKey))
    }

    @Test
    fun newerRemoteResetClearsPositionAndFinishedState() = runBlocking {
        dao.upsert(listOf(cachedBook("audio").copy(
            source = "AUDIOBOOKSHELF", currentTime = 900L, isFinished = true,
            serverReadStatus = "READ", lastReadTime = 1000L, epubLocator = "old-locator",
        )))

        assertEquals(1, applyRemoteAudio(updatedAt = 2000L, position = 0L, progress = 0f))
        val updated = dao.getByCacheKey("test-conn:audio")!!
        assertEquals(0L, updated.currentTime)
        assertEquals(false, updated.isFinished)
        assertEquals(false, updated.inProgress)
        assertNull(updated.epubLocator)
        assertNull(updated.serverReadStatus)
    }

    @Test
    fun remoteCompletionRemovesBookFromContinueListening() = runBlocking {
        dao.upsert(listOf(cachedBook("audio").copy(
            source = "AUDIOBOOKSHELF", currentTime = 120L, inProgress = true,
        )))

        assertEquals(1, dao.applyRemoteProgress(
            cacheKey = "test-conn:audio", source = "AUDIOBOOKSHELF",
            progress = 0.5f, ebookProgress = null, currentTimeSec = 120L,
            locatorJson = null, finished = true, readStatus = null, updatedAt = 2000L,
        ))
        val updated = dao.getByCacheKey("test-conn:audio")!!
        assertEquals(true, updated.isFinished)
        assertEquals(false, updated.inProgress)
    }

    @Test
    fun insertingRemoteDiscoveryDoesNotReplaceExistingLocalBook() = runBlocking {
        val local = cachedBook("audio", isDownloaded = true).copy(currentTime = 900L)
        dao.upsert(listOf(local))

        assertEquals(-1L, dao.insertIfAbsent(cachedBook("audio")))
        assertEquals(local, dao.getByCacheKey(local.cacheKey))
    }

    @Test
    fun delayedRemoteResumeCannotReplaceNewerLocalAdvanceOrRewind() = runBlocking {
        val initial = cachedBook("audio", mediaType = "AUDIOBOOK").copy(
            source = "AUDIOBOOKSHELF", duration = 1000L, currentTime = 120L,
            readProgress = 0.12f, lastReadTime = 1000L,
        )
        dao.upsert(listOf(initial))
        assertEquals(1, dao.updateAudiobookProgress(initial.cacheKey, 0.24f, 240L, 2000L))
        assertEquals(0, dao.updateAudiobookProgressIfUnchanged(initial, 0.12f, 120L, 3000L))
        val advanced = dao.getByCacheKey(initial.cacheKey)!!
        assertEquals(240L, advanced.currentTime)
        assertEquals(1, dao.updateAudiobookProgress(initial.cacheKey, 0f, 0L, 4000L))
        assertEquals(0, dao.updateAudiobookProgressIfUnchanged(advanced, 0.24f, 240L, 5000L))
        assertEquals(0L, dao.getByCacheKey(initial.cacheKey)!!.currentTime)
        assertEquals(0f, dao.getByCacheKey(initial.cacheKey)!!.readProgress)
    }

    @Test
    fun audiobookCheckpointUsesExactSourceAndConnectionIdentity() = runBlocking {
        val first = cachedBook("same", connectionId = null, mediaType = "AUDIOBOOK").copy(
            cacheKey = "AUDIOBOOKSHELF:same", source = "AUDIOBOOKSHELF",
        )
        val otherSource = first.copy(cacheKey = "GRIMMORY:same", source = "GRIMMORY")
        val otherConnection = first.copy(cacheKey = "two:same", connectionId = "two")
        dao.upsert(listOf(first, otherSource, otherConnection))
        assertEquals(1, dao.updateAudiobookProgressIfUnchanged(first, 0.3f, 300L, 1000L))
        assertEquals(300L, dao.getByCacheKey(first.cacheKey)!!.currentTime)
        assertEquals(otherSource, dao.getByCacheKey(otherSource.cacheKey))
        assertEquals(otherConnection, dao.getByCacheKey(otherConnection.cacheKey))
    }

    @Test
    fun successfulAcknowledgementIgnoresMetadataOnlyChangesButKeepsNewerPendingVersion() = runBlocking {
        val row = cachedBook("ack", mediaType = "AUDIOBOOK").copy(source = "AUDIOBOOKSHELF", currentTime = 240L, readProgress = 0.24f, lastReadTime = 2000L)
        val dirty = PendingProgressPush(row.id, row.source, row.connectionId.orEmpty(), "AUDIOBOOK", 0.24f, false, 2000L)
        dao.upsert(listOf(row))
        db.pendingProgressPushDao().upsert(dirty)
        dao.upsert(listOf(row.copy(title = "Refreshed", cachedAt = 3000L)))
        assertEquals(1, dao.acknowledgeAudiobookProgress(row, dirty.createdAt, dirty.percentage))
        assertNull(db.pendingProgressPushDao().get(row.id, row.source, row.connectionId.orEmpty(), row.mediaType))
        db.pendingProgressPushDao().upsert(dirty.copy(createdAt = 4000L))
        assertEquals(0, dao.acknowledgeAudiobookProgress(row, dirty.createdAt, dirty.percentage))
        assertEquals(4000L, db.pendingProgressPushDao().get(row.id, row.source, row.connectionId.orEmpty(), row.mediaType)!!.createdAt)
    }

    @Test
    fun oldAcknowledgementAndCompletionCannotConsumeNewerZeroCheckpoint() = runBlocking {
        val row = cachedBook("command", mediaType = "AUDIOBOOK").copy(source = "AUDIOBOOKSHELF", currentTime = 240L, readProgress = 0.24f, lastReadTime = 2000L)
        val dirty = PendingProgressPush(row.id, row.source, row.connectionId.orEmpty(), "AUDIOBOOK", 0.24f, false, 2000L)
        dao.upsert(listOf(row))
        db.pendingProgressPushDao().upsert(dirty)
        assertEquals(1, dao.updateAudiobookProgress(row.cacheKey, 0f, 0L, 3000L))
        db.pendingProgressPushDao().upsert(dirty.copy(percentage = 0f, createdAt = 3000L))
        assertEquals(0, dao.acknowledgeAudiobookProgress(row, dirty.createdAt, dirty.percentage))
        assertEquals(0, dao.commitAudiobookCommandIfUnchanged(row, 1f, 1000L, true, false, "READ", 4000L, dirty.createdAt, dirty.percentage))
        assertEquals(0L, dao.getByCacheKey(row.cacheKey)!!.currentTime)
        assertEquals(3000L, db.pendingProgressPushDao().get(row.id, row.source, row.connectionId.orEmpty(), row.mediaType)!!.createdAt)
    }

    @Test
    fun resetCommitsAgainstUnchangedCheckpointAndClearsOnlyItsDirtyRow() = runBlocking {
        val row = cachedBook("reset", mediaType = "AUDIOBOOK").copy(source = "AUDIOBOOKSHELF", currentTime = 240L, readProgress = 0.24f, lastReadTime = 2000L)
        val dirty = PendingProgressPush(row.id, row.source, row.connectionId.orEmpty(), "AUDIOBOOK", 0.24f, false, 2000L)
        dao.upsert(listOf(row))
        db.pendingProgressPushDao().upsert(dirty)
        assertEquals(1, dao.commitAudiobookCommandIfUnchanged(row, 0f, 0L, false, false, null, 3000L, dirty.createdAt, dirty.percentage))
        assertEquals(0L, dao.getByCacheKey(row.cacheKey)!!.currentTime)
        assertEquals(0f, dao.getByCacheKey(row.cacheKey)!!.readProgress)
        assertNull(db.pendingProgressPushDao().get(row.id, row.source, row.connectionId.orEmpty(), row.mediaType))
    }

    @Test
    fun catalogInvalidationRetainsAudioZeroCheckpointAndPendingRows() = runBlocking {
        val zero = cachedBook("zero", mediaType = "AUDIOBOOK").copy(source = "AUDIOBOOKSHELF", lastReadTime = 2000L)
        val fresh = cachedBook("fresh", mediaType = "AUDIOBOOK")
        val pending = fresh.copy(id = "pending", cacheKey = "test-conn:pending")
        dao.upsert(listOf(zero, fresh, pending, cachedBook("ebook")))
        db.pendingProgressPushDao().upsert(PendingProgressPush(pending.id, pending.source, "test-conn", "AUDIOBOOK", 0f, false, 1000L))
        dao.deleteCatalogForConnectionPreservingAudioCheckpoints("test-conn")
        assertEquals(zero, dao.getByCacheKey(zero.cacheKey))
        assertEquals(pending, dao.getByCacheKey(pending.cacheKey))
        assertNull(dao.getByCacheKey(fresh.cacheKey))
        assertNull(dao.getByCacheKey("test-conn:ebook"))
        dao.clearCatalogPreservingAudioCheckpoints()
        assertEquals(zero, dao.getByCacheKey(zero.cacheKey))
        assertEquals(pending, dao.getByCacheKey(pending.cacheKey))
    }

    private suspend fun applyRemoteAudio(updatedAt: Long, position: Long = 120L, progress: Float = 0.2f) =
        dao.applyRemoteProgress(
            cacheKey = "test-conn:audio", source = "AUDIOBOOKSHELF",
            progress = progress, ebookProgress = null, currentTimeSec = position,
            locatorJson = null, finished = false, readStatus = null, updatedAt = updatedAt,
        )

    private fun cachedBook(
        id: String,
        title: String = "Title $id",
        connectionId: String? = "test-conn",
        seriesName: String? = null,
        seriesNumber: String? = null,
        author: String? = null,
        narrator: String? = null,
        coverUrl: String? = null,
        addedOn: Long = 0L,
        mediaType: String = "EBOOK",
        isDownloaded: Boolean = false,
    ) = CachedBook(
        cacheKey = "${connectionId.orEmpty()}:$id",
        id = id,
        connectionId = connectionId,
        source = "GRIMMORY",
        mediaType = mediaType,
        title = title,
        author = author,
        narrator = narrator,
        coverUrl = coverUrl,
        duration = 0L,
        currentTime = 0L,
        isFinished = false,
        readProgress = 0f,
        epubProgress = null,
        epubLocator = null,
        lastReadTime = 0L,
        addedOn = addedOn,
        libraryId = null,
        libraryName = null,
        seriesName = seriesName,
        seriesNumber = seriesNumber,
        publisher = null,
        publishedDate = null,
        description = null,
        language = null,
        pageCount = null,
        isDownloaded = isDownloaded,
        hideFromContinue = false,
        readAlongAvailable = false,
        categoriesJson = "[]",
        subtitle = null,
        isbn13 = null,
        personalRating = null,
        goodreadsRating = null,
        primaryFileType = null,
        inProgress = false,
        cachedAt = 0L,
    )
}
