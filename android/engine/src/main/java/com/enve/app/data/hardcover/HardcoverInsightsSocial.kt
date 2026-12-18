package com.enve.app.data.hardcover

import com.enve.core.data.util.optArray
import com.enve.core.data.util.optBoolean
import com.enve.core.data.util.optDouble
import com.enve.core.data.util.optInt
import com.enve.core.data.util.optObject
import com.enve.core.data.util.optString
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class HardcoverGoalRecord(
    val id: Int,
    val year: Int,
    val target: Int,
    val progress: Int,
    val archived: Boolean = false,
    val completedAt: String? = null,
) {
    val reached: Boolean get() = target > 0 && progress >= target
}

@Serializable
data class HardcoverFriendRating(val bookId: Int, val userId: Int, val username: String, val rating: Double)

internal data class HardcoverFollowedUser(val id: Int, val username: String)

internal const val HARDCOVER_PUBLIC_PRIVACY_SETTING = 1
internal const val HARDCOVER_FRIEND_RATING = 4.0
private const val SOCIAL_PAGE = 250
private const val ID_CHUNK = 200
private const val FOLLOW_LIMIT = 2_000

private val GOALS_QUERY = """
    query HardcoverInsightsGoals(${'$'}limit: Int!, ${'$'}offset: Int!) {
        me {
            id
            goals(where: {metric: {_eq: "book"}}, order_by: {id: asc}, limit: ${'$'}limit, offset: ${'$'}offset) {
                id goal metric progress start_date end_date archived completed_at
            }
        }
    }
""".trimIndent()

private val FOLLOWING_QUERY = """
    query HardcoverInsightsFollowing(${'$'}limit: Int!, ${'$'}offset: Int!) {
        me {
            id
            followed_users(order_by: {id: asc}, limit: ${'$'}limit, offset: ${'$'}offset) {
                followed_user { id username account_privacy_setting_id }
            }
        }
    }
""".trimIndent()

private val FRIEND_RATINGS_QUERY = """
    query HardcoverInsightsFriendRatings(${'$'}users: [Int!]!, ${'$'}books: [Int!]!, ${'$'}min: numeric!, ${'$'}privacy: Int!, ${'$'}limit: Int!, ${'$'}offset: Int!) {
        user_books(
            where: {user_id: {_in: ${'$'}users}, book_id: {_in: ${'$'}books}, rating: {_gte: ${'$'}min}, privacy_setting_id: {_eq: ${'$'}privacy}},
            order_by: {id: asc},
            limit: ${'$'}limit,
            offset: ${'$'}offset
        ) { id book_id user_id rating privacy_setting_id }
    }
""".trimIndent()

internal fun hardcoverGoalRecords(rows: List<JsonObject>): List<HardcoverGoalRecord> =
    rows.mapNotNull { goal ->
        val start = goal.optString("start_date") ?: return@mapNotNull null
        val year = start.take(4).toIntOrNull() ?: return@mapNotNull null
        if (goal.optString("metric") != "book" || start != "$year-01-01" || goal.optString("end_date") != "$year-12-31") return@mapNotNull null
        HardcoverGoalRecord(
            id = goal.optInt("id") ?: return@mapNotNull null,
            year = year,
            target = goal.optInt("goal") ?: return@mapNotNull null,
            progress = goal.optDouble("progress")?.toInt() ?: 0,
            archived = goal.optBoolean("archived") == true,
            completedAt = goal.optString("completed_at"),
        )
    }
        .groupBy { it.year }
        .map { (_, goals) -> goals.minWith(compareBy<HardcoverGoalRecord> { it.archived }.thenByDescending { it.id }) }
        .sortedByDescending { it.year }

internal fun hardcoverFollowedUsers(rows: List<JsonObject>): List<HardcoverFollowedUser> =
    rows.mapNotNull { row ->
        val user = row.optObject("followed_user") ?: return@mapNotNull null
        if (user.optInt("account_privacy_setting_id") != HARDCOVER_PUBLIC_PRIVACY_SETTING) return@mapNotNull null
        HardcoverFollowedUser(user.optInt("id") ?: return@mapNotNull null, user.optString("username").orEmpty())
    }.distinctBy { it.id }

internal fun hardcoverFriendRatings(rows: List<JsonObject>, followed: Map<Int, HardcoverFollowedUser>): List<HardcoverFriendRating> =
    rows.mapNotNull { row ->
        if (row.optInt("privacy_setting_id") != HARDCOVER_PUBLIC_PRIVACY_SETTING) return@mapNotNull null
        val user = row.optInt("user_id")?.let(followed::get) ?: return@mapNotNull null
        val rating = row.optDouble("rating")?.takeIf { it >= HARDCOVER_FRIEND_RATING } ?: return@mapNotNull null
        HardcoverFriendRating(row.optInt("book_id") ?: return@mapNotNull null, user.id, user.username, rating)
    }.distinctBy { it.bookId to it.userId }

@Singleton
class HardcoverInsightsSocial @Inject constructor(private val service: HardcoverService) {
    suspend fun goals(session: HardcoverSession): List<HardcoverGoalRecord> =
        hardcoverGoalRecords(accountPages(session, GOALS_QUERY, "goals", Int.MAX_VALUE))

    suspend fun friendRatings(session: HardcoverSession, bookIds: Set<Int>): List<HardcoverFriendRating> {
        if (bookIds.isEmpty()) return emptyList()
        val followed = hardcoverFollowedUsers(accountPages(session, FOLLOWING_QUERY, "followed_users", FOLLOW_LIMIT))
            .take(FOLLOW_LIMIT)
            .associateBy { it.id }
        if (followed.isEmpty()) return emptyList()
        val rows = mutableListOf<JsonObject>()
        val books = bookIds.sorted().chunked(ID_CHUNK)
        followed.keys.sorted().chunked(ID_CHUNK).forEach { users ->
            books.forEach { chunk ->
                var offset = 0
                do {
                    val data = service.performQuery(
                        FRIEND_RATINGS_QUERY,
                        session.token,
                        buildJsonObject {
                            put("users", JsonArray(users.map(::JsonPrimitive)))
                            put("books", JsonArray(chunk.map(::JsonPrimitive)))
                            put("min", HARDCOVER_FRIEND_RATING)
                            put("privacy", HARDCOVER_PUBLIC_PRIVACY_SETTING)
                            put("limit", SOCIAL_PAGE)
                            put("offset", offset)
                        },
                    )
                    val page = data.optArray("user_books").orEmpty().map { it.jsonObject }
                    rows += page
                    offset += SOCIAL_PAGE
                } while (page.size == SOCIAL_PAGE)
            }
        }
        return hardcoverFriendRatings(rows, followed)
    }

    private suspend fun accountPages(session: HardcoverSession, query: String, field: String, cap: Int): List<JsonObject> {
        val rows = mutableListOf<JsonObject>()
        do {
            val data = service.performQuery(
                query,
                session.token,
                buildJsonObject {
                    put("limit", SOCIAL_PAGE)
                    put("offset", rows.size)
                },
            )
            val me = data.optArray("me")?.firstOrNull()?.jsonObject ?: throw HardcoverException("Hardcover account not found.")
            if (me.optInt("id") != session.userId) throw HardcoverAccountChangedException()
            val page = me.optArray(field).orEmpty().map { it.jsonObject }
            rows += page
        } while (page.size == SOCIAL_PAGE && rows.size < cap)
        return rows
    }
}
