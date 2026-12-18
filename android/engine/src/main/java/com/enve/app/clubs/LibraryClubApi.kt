package com.enve.app.clubs

import com.enve.core.data.model.LibraryClub
import com.enve.core.data.model.LibraryClubAgenda
import com.enve.core.data.model.LibraryClubArchive
import com.enve.core.data.model.LibraryClubBook
import com.enve.core.data.model.LibraryClubPosts
import com.enve.core.data.model.LibraryClubRead
import com.enve.core.data.model.LibraryClubRoom
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

internal interface LibraryClubApi {
    @GET("api/v1/clubs")
    suspend fun clubs(): List<LibraryClub>

    @GET("api/v1/clubs/reading/{book}")
    suspend fun reading(@Path("book") book: Int): List<LibraryClub>

    @GET("api/v1/clubs/agenda")
    suspend fun agenda(): List<LibraryClubAgenda>

    @GET("api/v1/clubs/{id}")
    suspend fun room(@Path("id") id: Int): LibraryClubRoom

    @GET("api/v1/clubs/{id}/archive")
    suspend fun archive(@Path("id") id: Int, @Query("before") before: Int?): LibraryClubArchive

    @GET("api/v1/clubs/{id}/archive/{pick}")
    suspend fun past(@Path("id") id: Int, @Path("pick") pick: Int): LibraryClubRead

    @GET("api/v1/clubs/{id}/reads/{pick}/posts")
    suspend fun posts(
        @Path("id") id: Int,
        @Path("pick") pick: Int,
        @Query("checkpoint") checkpoint: Int,
        @Query("before") before: Int,
    ): LibraryClubPosts

    @GET("api/v1/search?limit=10")
    suspend fun search(@Query("q") query: String): Search

    @POST("api/v1/clubs")
    suspend fun create(@Body body: JsonObject): Membership

    @POST("api/v1/clubs/join")
    suspend fun join(@Body body: JsonObject): Membership

    @POST("api/v1/clubs/{id}/invite")
    suspend fun invite(@Path("id") id: Int, @Body body: JsonObject): Invitation

    @POST("api/v1/clubs/{id}/{action}")
    suspend fun update(@Path("id") id: Int, @Path("action") action: String, @Body body: JsonObject)

    @Serializable
    data class Membership(val id: Int)

    @Serializable
    class Invitation(val code: String)

    @Serializable
    data class Search(val books: SearchBooks)

    @Serializable
    data class SearchBooks(val items: List<SearchHit>)

    @Serializable
    data class SearchHit(val item: LibraryClubBook)
}
