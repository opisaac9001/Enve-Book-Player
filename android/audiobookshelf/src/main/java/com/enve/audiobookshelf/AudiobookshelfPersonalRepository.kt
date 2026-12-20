package com.enve.audiobookshelf

import com.enve.audiobookshelf.api.AudiobookshelfApi
import com.enve.audiobookshelf.dto.AbsListeningSessionDto
import com.enve.audiobookshelf.dto.AbsListeningStatsDto
import com.enve.core.data.util.runSuspendCatching
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToLong

data class AbsListeningStats(
    val totalSeconds: Long,
    val todaySeconds: Long,
    val activeDays: Int,
    val bestDay: String?,
    val bestDaySeconds: Long,
    val busiestWeekday: String?,
)

data class AbsBookmark(
    val libraryItemId: String,
    val title: String,
    val timeSeconds: Long,
    val createdAtMs: Long?,
)

data class AbsItemListeningSession(
    val id: String,
    val startTimeSeconds: Double,
    val currentTimeSeconds: Double,
    val startedAtMs: Long?,
    val updatedAtMs: Long?,
    val device: String?,
)

private const val ITEM_SESSIONS_PAGE_SIZE = 50

internal fun AbsListeningSessionDto.toItemListeningSession(): AbsItemListeningSession? {
    val sessionId = id?.takeIf { it.isNotBlank() } ?: return null
    return AbsItemListeningSession(
        id = sessionId,
        startTimeSeconds = startTime.coerceAtLeast(0.0),
        currentTimeSeconds = currentTime.coerceAtLeast(0.0),
        startedAtMs = startedAt?.takeIf { it > 0L },
        updatedAtMs = updatedAt?.takeIf { it > 0L },
        device = deviceInfo?.deviceName?.trim()?.takeIf { it.isNotEmpty() }
            ?: deviceInfo?.clientName?.trim()?.takeIf { it.isNotEmpty() },
    )
}

@Singleton
class AudiobookshelfPersonalRepository @Inject constructor(
    private val api: AudiobookshelfApi,
) {
    suspend fun listeningStats(): Result<AbsListeningStats?> = runSuspendCatching {
        val response = api.getListeningStats()
        if (response.code() == 404) return@runSuspendCatching null
        if (!response.isSuccessful) error("Audiobookshelf listening stats failed: HTTP ${response.code()}")
        response.body()?.toStats()
    }

    suspend fun bookmarks(): Result<List<AbsBookmark>> = runSuspendCatching {
        val response = api.getMe()
        if (!response.isSuccessful) error("Audiobookshelf profile failed: HTTP ${response.code()}")
        response.body()?.bookmarks.orEmpty()
            .mapNotNull { bookmark ->
                val itemId = bookmark.libraryItemId?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                AbsBookmark(
                    libraryItemId = itemId,
                    title = bookmark.title.takeIf { it.isNotBlank() } ?: "Bookmark",
                    timeSeconds = bookmark.time.roundToLong().coerceAtLeast(0L),
                    createdAtMs = bookmark.createdAt?.takeIf { it > 0L },
                )
            }
            .sortedByDescending { it.createdAtMs ?: 0L }
    }

    suspend fun itemListeningSessions(libraryItemId: String, episodeId: String?): Result<List<AbsItemListeningSession>> =
        runSuspendCatching {
            val response = if (episodeId != null) {
                api.getEpisodeListeningSessions(libraryItemId, episodeId, ITEM_SESSIONS_PAGE_SIZE)
            } else {
                api.getItemListeningSessions(libraryItemId, ITEM_SESSIONS_PAGE_SIZE)
            }
            if (response.code() == 404) return@runSuspendCatching emptyList()
            if (!response.isSuccessful) error("Audiobookshelf listening sessions failed: HTTP ${response.code()}")
            response.body()?.sessions.orEmpty().mapNotNull { session ->
                if (session.libraryItemId != null && session.libraryItemId != libraryItemId) return@mapNotNull null
                if (session.episodeId != episodeId) return@mapNotNull null
                session.toItemListeningSession()
            }
        }

    private fun AbsListeningStatsDto.toStats(): AbsListeningStats {
        val activeDays = days.filterValues { it > 0.0 }
        val best = activeDays.maxByOrNull { it.value }
        return AbsListeningStats(
            totalSeconds = totalTime.roundToLong().coerceAtLeast(0L),
            todaySeconds = today.roundToLong().coerceAtLeast(0L),
            activeDays = activeDays.size,
            bestDay = best?.key,
            bestDaySeconds = best?.value?.roundToLong()?.coerceAtLeast(0L) ?: 0L,
            busiestWeekday = dayOfWeek.filterValues { it > 0.0 }.maxByOrNull { it.value }?.key,
        )
    }
}
