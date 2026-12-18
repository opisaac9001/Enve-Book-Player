package com.enve.app.data.hardcover

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HardcoverInsightsSocialTest {
    private fun rows(text: String): List<JsonObject> = Json.parseToJsonElement(text).jsonArray.map { it.jsonObject }

    @Test
    fun keepsOneYearlyBookGoalPerYearIncludingArchived() {
        val goals = hardcoverGoalRecords(
            rows(
                """
                [
                  {"id": 1, "goal": 30, "metric": "book", "progress": 31, "start_date": "2024-01-01", "end_date": "2024-12-31", "archived": true},
                  {"id": 2, "goal": 40, "metric": "book", "progress": "12", "start_date": "2026-01-01", "end_date": "2026-12-31", "archived": true},
                  {"id": 3, "goal": 45, "metric": "book", "progress": 12.0, "start_date": "2026-01-01", "end_date": "2026-12-31", "archived": false},
                  {"id": 4, "goal": 10, "metric": "book", "progress": 2, "start_date": "2025-06-01", "end_date": "2025-08-31", "archived": false},
                  {"id": 5, "goal": 5000, "metric": "page", "progress": 2, "start_date": "2025-01-01", "end_date": "2025-12-31", "archived": false}
                ]
                """,
            ),
        )

        assertEquals(listOf(2026, 2024), goals.map { it.year })
        assertEquals(3, goals.first().id)
        assertFalse(goals.first().archived)
        assertTrue(goals.last().archived)
        assertTrue(goals.last().reached)
    }

    @Test
    fun followsOnlyPublicProfiles() {
        val followed = hardcoverFollowedUsers(
            rows(
                """
                [
                  {"followed_user": {"id": 7, "username": "ana", "account_privacy_setting_id": 1}},
                  {"followed_user": {"id": 8, "username": "ben", "account_privacy_setting_id": 2}},
                  {"followed_user": {"id": 7, "username": "ana", "account_privacy_setting_id": 1}},
                  {"followed_user": null}
                ]
                """,
            ),
        )

        assertEquals(listOf(HardcoverFollowedUser(7, "ana")), followed)
    }

    @Test
    fun keepsOnlyPublicHighRatingsFromFollowedUsers() {
        val followed = mapOf(7 to HardcoverFollowedUser(7, "ana"), 9 to HardcoverFollowedUser(9, "cy"))
        val ratings = hardcoverFriendRatings(
            rows(
                """
                [
                  {"id": 1, "book_id": 100, "user_id": 7, "rating": 4.5, "privacy_setting_id": 1},
                  {"id": 2, "book_id": 100, "user_id": 7, "rating": 5, "privacy_setting_id": 1},
                  {"id": 3, "book_id": 101, "user_id": 9, "rating": 3.5, "privacy_setting_id": 1},
                  {"id": 4, "book_id": 102, "user_id": 9, "rating": 5, "privacy_setting_id": 2},
                  {"id": 5, "book_id": 103, "user_id": 42, "rating": 5, "privacy_setting_id": 1},
                  {"id": 6, "book_id": 104, "user_id": 9, "rating": 4, "privacy_setting_id": 1}
                ]
                """,
            ),
            followed,
        )

        assertEquals(listOf(100 to 7, 104 to 9), ratings.map { it.bookId to it.userId })
        assertEquals("ana", ratings.first().username)
    }
}
