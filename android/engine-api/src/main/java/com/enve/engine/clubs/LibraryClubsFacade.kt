package com.enve.engine.clubs

import com.enve.core.data.model.Book
import com.enve.core.data.model.LibraryClub
import com.enve.core.data.model.LibraryClubAgenda
import com.enve.core.data.model.LibraryClubArchive
import com.enve.core.data.model.LibraryClubBook
import com.enve.core.data.model.LibraryClubPosts
import com.enve.core.data.model.LibraryClubRead
import com.enve.core.data.model.LibraryClubRoom
import kotlinx.coroutines.flow.Flow
import java.time.Instant

data class LibraryClubAccount(val id: String, val name: String, val username: String, val createdAt: Long, private val server: String)

interface LibraryClubsFacade {
    val accounts: Flow<List<LibraryClubAccount>>
    fun session(account: LibraryClubAccount): LibraryClubSession
}

interface LibraryClubSession {
    suspend fun clubs(): List<LibraryClub>
    suspend fun reading(book: Int): List<LibraryClub>
    suspend fun agenda(): List<LibraryClubAgenda>
    suspend fun room(id: Int): LibraryClubRoom
    suspend fun archive(id: Int, before: Int?): LibraryClubArchive
    suspend fun past(id: Int, pick: Int): LibraryClubRead
    suspend fun posts(id: Int, pick: Int, checkpoint: Int, before: Int): LibraryClubPosts
    suspend fun search(query: String): List<LibraryClubBook>
    suspend fun book(id: Int): Book
    suspend fun create(name: String): Int
    suspend fun join(code: String): Int
    suspend fun invite(id: Int): String
    suspend fun leave(id: Int)
    suspend fun nominate(id: Int, book: Int)
    suspend fun vote(id: Int, pick: Int)
    suspend fun start(id: Int, pick: Int, finishBy: Instant?)
    suspend fun finish(id: Int, pick: Int)
    suspend fun checkpoint(id: Int, pick: Int, point: Int)
    suspend fun discuss(id: Int, pick: Int, point: Int, body: String)
    suspend fun removePost(id: Int, pick: Int, message: Int)
    suspend fun meeting(id: Int, pick: Int, point: Int, startsAt: Instant)
    suspend fun attend(id: Int, pick: Int, meeting: Int, attending: Boolean)
    suspend fun cancel(id: Int, pick: Int, meeting: Int)
}

class LibraryClubException(message: String, val accessChanged: Boolean = false) : Exception(message)
