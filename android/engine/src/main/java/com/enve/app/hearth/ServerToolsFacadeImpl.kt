package com.enve.app.hearth

import com.enve.app.data.servertools.GrimmoryToolsRepository
import com.enve.app.data.servertools.KavitaToolsRepository
import com.enve.audiobookshelf.AudiobookshelfPersonalRepository
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.local.toBook
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.remote.ConnectionScope
import com.enve.engine.bookorbit.BookOrbitFacade
import com.enve.engine.bookorbit.BookOrbitHighlightQuery
import com.enve.engine.servertools.ServerAchievementSummary
import com.enve.engine.servertools.ServerBookmark
import com.enve.engine.servertools.ServerFeature
import com.enve.engine.servertools.ServerHighlight
import com.enve.engine.servertools.ServerHistoryEntry
import com.enve.engine.servertools.ServerReadingGoal
import com.enve.engine.servertools.ServerFeatureUnsupportedException
import com.enve.engine.servertools.ServerStatGroup
import com.enve.engine.servertools.ServerToolsFacade
import com.enve.engine.servertools.ServerToolsTarget
import com.enve.envelibrary.api.EnveLibraryApi
import com.enve.envelibrary.dto.EnveGoalSettingsDto
import com.enve.envelibrary.dto.EnveReadingGoalUpdate
import com.enve.silo.SiloPersonalRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

private const val INSIGHTS_WINDOW_DAYS = 30

@Singleton
class ServerToolsFacadeImpl @Inject constructor(
    private val connectionRegistry: ConnectionRegistry,
    private val bookCache: BookCacheDao,
    private val bookOrbit: BookOrbitFacade,
    private val grimmoryTools: GrimmoryToolsRepository,
    private val kavitaTools: KavitaToolsRepository,
    private val absPersonal: AudiobookshelfPersonalRepository,
    private val siloPersonal: SiloPersonalRepository,
    private val enveApi: EnveLibraryApi,
) : ServerToolsFacade {

    override val targets: Flow<List<ServerToolsTarget>> = connectionRegistry.connections.map { connections ->
        connections.map { connection ->
            ServerToolsTarget(
                connectionId = connection.id,
                source = connection.source,
                name = connection.name.ifBlank { connection.serverUrl },
                serverUrl = connection.serverUrl,
                enabled = connection.enabled,
                isAdmin = connection.isAdmin,
                features = featuresFor(connection.source),
            )
        }
    }

    override suspend fun stats(connectionId: String): List<ServerStatGroup> =
        when (sourceOf(connectionId)) {
            BookSource.ENVE_LIBRARY, BookSource.BOOKORBIT -> bookOrbit.insights(connectionId, INSIGHTS_WINDOW_DAYS)
                ?.let(ServerToolsMapping::bookOrbitStats)
                .orEmpty()
            BookSource.GRIMMORY -> scoped(connectionId) {
                grimmoryTools.stats().getOrThrow()?.let(ServerToolsMapping::grimmoryStats).orEmpty()
            }
            BookSource.KAVITA -> scoped(connectionId) {
                kavitaTools.stats().getOrNull()?.let(ServerToolsMapping::kavitaStats).orEmpty()
            }
            BookSource.AUDIOBOOKSHELF -> scoped(connectionId) {
                absPersonal.listeningStats().getOrThrow()?.let(ServerToolsMapping::absStats).orEmpty()
            }
            else -> emptyList()
        }

    override suspend fun achievements(connectionId: String): ServerAchievementSummary? =
        when (sourceOf(connectionId)) {
            BookSource.ENVE_LIBRARY, BookSource.BOOKORBIT -> bookOrbit.achievements(connectionId)
                ?.let(ServerToolsMapping::bookOrbitAchievements)
                ?.takeIf { it.available > 0 }
            else -> null
        }

    override suspend fun readingGoal(connectionId: String): ServerReadingGoal? {
        if (sourceOf(connectionId) != BookSource.ENVE_LIBRARY) return null
        return scoped(connectionId) {
            val result = enveApi.readingGoal()
            if (result.code() == 404) throw ServerFeatureUnsupportedException()
            val goal = result.body() ?: error("Could not load the Enve Library reading goal")
            val user = enveApi.me().body() ?: error("Could not load the Enve Library account")
            ServerReadingGoal(goal.year, goal.goalBooks, goal.completedBooks, user.id, user.settings.yearlyReadingGoals)
        }
    }

    override suspend fun saveReadingGoal(connectionId: String, goal: ServerReadingGoal, target: Int?): Boolean {
        if (sourceOf(connectionId) != BookSource.ENVE_LIBRARY) throw ServerFeatureUnsupportedException()
        return scoped(connectionId) {
            val year = goal.year.toString()
            val next = if (target == null) goal.yearlyGoals - year else goal.yearlyGoals + (year to target)
            val request = EnveReadingGoalUpdate(goal.accountId, goal.yearlyGoals, EnveGoalSettingsDto(next))
            val response = enveApi.updateReadingGoal(request)
            if (response.code() == 409) return@scoped false
            check(response.isSuccessful) { "Could not save the Enve Library reading goal" }
            true
        }
    }

    override suspend fun highlights(connectionId: String, limit: Int): List<ServerHighlight> =
        when (sourceOf(connectionId)) {
            BookSource.ENVE_LIBRARY, BookSource.BOOKORBIT -> bookOrbit.highlights(connectionId, BookOrbitHighlightQuery())
                ?.let(ServerToolsMapping::bookOrbitHighlights)
                .orEmpty()
                .take(limit)
            BookSource.GRIMMORY -> scoped(connectionId) {
                grimmoryTools.notes(limit).getOrThrow()?.let(ServerToolsMapping::grimmoryHighlights).orEmpty()
            }
            BookSource.KAVITA -> scoped(connectionId) {
                kavitaTools.annotations(limit).getOrNull()?.let(ServerToolsMapping::kavitaHighlights).orEmpty()
            }
            else -> emptyList()
        }

    override suspend fun bookmarks(connectionId: String, limit: Int): List<ServerBookmark> =
        when (sourceOf(connectionId)) {
            BookSource.AUDIOBOOKSHELF -> scoped(connectionId) {
                val bookmarks = absPersonal.bookmarks().getOrNull().orEmpty().take(limit)
                val titles = bookmarks
                    .map { it.libraryItemId }
                    .distinct()
                    .mapNotNull { itemId ->
                        bookCache.getByIdAndConnection(itemId, connectionId)?.let { itemId to it.title }
                    }
                    .toMap()
                ServerToolsMapping.absBookmarks(bookmarks, titles)
            }
            else -> emptyList()
        }

    override suspend fun history(connectionId: String, limit: Int): List<ServerHistoryEntry> =
        when (sourceOf(connectionId)) {
            BookSource.SILO -> scoped(connectionId) {
                siloPersonal.history(limit).getOrNull()?.let(ServerToolsMapping::siloHistory).orEmpty()
            }
            else -> emptyList()
        }

    override suspend fun relatedBooks(book: Book, limit: Int): List<Book> {
        val connectionId = book.connectionId ?: return emptyList()
        val ids = when (book.source) {
            BookSource.GRIMMORY -> scoped(connectionId) {
                grimmoryTools.recommendedBookIds(book.id, limit).getOrNull()
            }
            BookSource.SILO -> scoped(connectionId) {
                siloPersonal.similar(book.id, limit).getOrNull()?.map { it.contentId }
            }
            else -> null
        }.orEmpty()
        return ids
            .mapNotNull { id -> bookCache.getByIdAndConnection(id, connectionId)?.toBook() }
            .filterNot { it.uniqueKey == book.uniqueKey }
            .take(limit)
    }

    private fun sourceOf(connectionId: String): BookSource? =
        connectionRegistry.getConnectionsSync().firstOrNull { it.id == connectionId }?.source

    private suspend fun <T> scoped(connectionId: String, block: suspend () -> T): T =
        withContext(ConnectionScope.asContextElement(connectionId)) { block() }

    private fun featuresFor(source: BookSource): Set<ServerFeature> = when (source) {
        BookSource.ENVE_LIBRARY -> setOf(ServerFeature.STATS, ServerFeature.ACHIEVEMENTS, ServerFeature.HIGHLIGHTS, ServerFeature.READING_GOAL)
        BookSource.BOOKORBIT -> setOf(ServerFeature.STATS, ServerFeature.ACHIEVEMENTS, ServerFeature.HIGHLIGHTS)
        BookSource.GRIMMORY -> setOf(ServerFeature.STATS, ServerFeature.HIGHLIGHTS, ServerFeature.RECOMMENDATIONS)
        BookSource.KAVITA -> setOf(ServerFeature.STATS, ServerFeature.HIGHLIGHTS)
        BookSource.AUDIOBOOKSHELF -> setOf(ServerFeature.STATS, ServerFeature.BOOKMARKS)
        BookSource.SILO -> setOf(ServerFeature.HISTORY, ServerFeature.RECOMMENDATIONS)
        else -> emptySet()
    }
}
