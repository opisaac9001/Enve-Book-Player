package com.enve.envelibrary.api

import com.enve.envelibrary.dto.EnveBookDetailDto
import com.enve.envelibrary.dto.EnveBooksPageDto
import com.enve.envelibrary.dto.EnveBooksPageRequest
import com.enve.envelibrary.dto.EnveLibraryDto
import com.enve.envelibrary.dto.EnveRatingRequest
import com.enve.envelibrary.dto.EnveReadingGoalDto
import com.enve.envelibrary.dto.EnveReadingGoalUpdate
import com.enve.envelibrary.dto.EnveSpokenPageDto
import com.enve.envelibrary.dto.EnveStatusRequest
import com.enve.envelibrary.dto.EnveUserDto
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

interface EnveLibraryApi {
    @GET("api/v1/auth/me")
    suspend fun me(): Response<EnveUserDto>

    @GET("api/v1/dashboard/widgets/reading-goal")
    suspend fun readingGoal(): Response<EnveReadingGoalDto>

    @PATCH("api/v1/users/me/settings")
    suspend fun updateReadingGoal(@Body request: EnveReadingGoalUpdate): Response<Unit>

    @GET("api/v1/libraries")
    suspend fun libraries(): Response<List<EnveLibraryDto>>

    @POST("api/v1/libraries/{libraryId}/books")
    suspend fun books(
        @Path("libraryId") libraryId: Int,
        @Body request: EnveBooksPageRequest,
    ): Response<EnveBooksPageDto>

    @GET("api/v1/books/{bookId}")
    suspend fun book(@Path("bookId") bookId: Int): Response<EnveBookDetailDto>

    @PATCH("api/v1/books/{bookId}/personal-rating")
    suspend fun updatePersonalRating(
        @Path("bookId") bookId: Int,
        @Body request: EnveRatingRequest,
    ): Response<EnveBookDetailDto>

    @PATCH("api/v1/books/{bookId}/status")
    suspend fun updateStatus(
        @Path("bookId") bookId: Int,
        @Body request: EnveStatusRequest,
    ): Response<Unit>

    @GET("api/v1/enve/spoken")
    suspend fun spoken(
        @Query("q") query: String,
        @Query("after") after: Long?,
    ): Response<EnveSpokenPageDto>
}
