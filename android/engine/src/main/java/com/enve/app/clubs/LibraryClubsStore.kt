package com.enve.app.clubs

import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.remote.ConnectionScope
import com.enve.envelibrary.EnveLibraryRepository
import com.enve.engine.clubs.LibraryClubAccount
import com.enve.engine.clubs.LibraryClubException
import com.enve.engine.clubs.LibraryClubSession
import com.enve.engine.clubs.LibraryClubsFacade
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import retrofit2.HttpException
import retrofit2.Retrofit

internal fun ProviderConnection.clubAccount(): LibraryClubAccount? =
    if (enabled && !needsReauth && source == BookSource.ENVE_LIBRARY) {
        LibraryClubAccount(id, name.ifBlank { source.displayName }, username, createdAt, serverUrl)
    } else null

@Singleton
class LibraryClubsStore @Inject constructor(
    private val registry: ConnectionRegistry,
    private val catalog: EnveLibraryRepository,
    retrofit: Retrofit,
) : LibraryClubsFacade {
    private val api = retrofit.create(LibraryClubApi::class.java)

    override val accounts = registry.connections
        .map { sources -> sources.mapNotNull { it.clubAccount() } }
        .distinctUntilChanged()
        .flowOn(Dispatchers.IO)

    override fun session(account: LibraryClubAccount): LibraryClubSession =
        LibraryClubSessionImpl(account, api, registry::getScopedConnectionSync) { _, id ->
            catalog.getBook(id.toString(), fallbackLibraryId = null).getOrNull()
        }
}

internal class LibraryClubSessionImpl(
    private val account: LibraryClubAccount,
    private val api: LibraryClubApi,
    private val connection: () -> ProviderConnection?,
    private val resolveBook: suspend (String, Int) -> Book?,
) : LibraryClubSession {
    private fun checkAccount() {
        if (connection()?.clubAccount() != account) throw LibraryClubException("This library account is no longer connected.", accessChanged = true)
    }

    private suspend fun <T> scoped(block: suspend () -> T): T =
        withContext(Dispatchers.IO + ConnectionScope.asContextElement(account.id)) {
            checkAccount()
            try {
                block().also { checkAccount() }
            } catch (error: HttpException) {
                throw LibraryClubException(
                    when (error.code()) {
                        400 -> "Check the details and try again."
                        401 -> "Sign in to Enve Library again."
                        403 -> "You don’t have access to this action. Refresh the club to check your progress."
                        404 -> "This club, book or invitation is unavailable."
                        409 -> "The club changed or this choice already exists. Refresh and try again."
                        429 -> "Too many requests. Try again in a moment."
                        else -> "Enve Library couldn’t complete this request."
                    },
                    accessChanged = error.code() in setOf(401, 403, 404),
                )
            }
        }

    override suspend fun clubs() = scoped { api.clubs() }
    override suspend fun reading(book: Int) = scoped { api.reading(book) }
    override suspend fun agenda() = scoped { api.agenda() }
    override suspend fun room(id: Int) = scoped { api.room(id) }
    override suspend fun archive(id: Int, before: Int?) = scoped { api.archive(id, before) }
    override suspend fun past(id: Int, pick: Int) = scoped { api.past(id, pick) }
    override suspend fun posts(id: Int, pick: Int, checkpoint: Int, before: Int) =
        scoped { api.posts(id, pick, checkpoint, before) }

    override suspend fun search(query: String) = scoped { api.search(query.trim()).books.items.map { it.item } }
    override suspend fun book(id: Int) = scoped {
        resolveBook(account.id, id)?.takeIf {
            it.source == BookSource.ENVE_LIBRARY && it.connectionId == account.id && it.id == id.toString()
        } ?: throw LibraryClubException("This book is no longer available in your library.")
    }

    override suspend fun create(name: String) = scoped { api.create(buildJsonObject { put("name", name.trim()) }).id }
    override suspend fun join(code: String) = scoped { api.join(buildJsonObject { put("code", code.trim().lowercase()) }).id }
    override suspend fun invite(id: Int) = scoped { api.invite(id, buildJsonObject {}).code }

    private suspend fun change(id: Int, action: String, pick: Int? = null, body: JsonObjectBuilder.() -> Unit = {}) = scoped {
        api.update(id, action, buildJsonObject {
            if (pick != null) put("pickId", pick)
            body()
        })
    }

    override suspend fun leave(id: Int) = change(id, "leave")
    override suspend fun nominate(id: Int, book: Int) = change(id, "nominate") { put("bookId", book) }
    override suspend fun vote(id: Int, pick: Int) = change(id, "vote", pick)
    override suspend fun start(id: Int, pick: Int, finishBy: Instant?) = change(id, "start", pick) {
        if (finishBy != null) put("finishBy", finishBy.toString())
    }
    override suspend fun finish(id: Int, pick: Int) = change(id, "finish", pick)
    override suspend fun checkpoint(id: Int, pick: Int, point: Int) = change(id, "checkpoint", pick) {
        put("checkpoint", point)
    }
    override suspend fun discuss(id: Int, pick: Int, point: Int, body: String) = change(id, "discuss", pick) {
        put("checkpoint", point)
        put("body", body.trim())
    }
    override suspend fun removePost(id: Int, pick: Int, message: Int) = change(id, "remove-post", pick) {
        put("messageId", message)
    }
    override suspend fun meeting(id: Int, pick: Int, point: Int, startsAt: Instant) = change(id, "meeting", pick) {
        put("checkpoint", point)
        put("startsAt", startsAt.toString())
    }
    override suspend fun attend(id: Int, pick: Int, meeting: Int, attending: Boolean) = change(id, "attend", pick) {
        put("meetingId", meeting)
        put("attending", attending)
    }
    override suspend fun cancel(id: Int, pick: Int, meeting: Int) = change(id, "cancel", pick) { put("meetingId", meeting) }
}
