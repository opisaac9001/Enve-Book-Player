package com.enve.app.hearth

import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.remote.ConnectionScope
import com.enve.engine.library.NarrationSearchFacade
import com.enve.engine.library.NarrationSearchFailure
import com.enve.engine.library.NarrationSearchHit
import com.enve.engine.library.NarrationSearchPage
import com.enve.engine.library.NarrationSearchServer
import com.enve.envelibrary.EnveLibraryRepository
import com.enve.envelibrary.EnveLibrarySpoken
import com.enve.envelibrary.EnveSpokenSearchException
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

@Singleton
class NarrationSearchFacadeImpl @Inject constructor(
    private val connections: ConnectionRegistry,
    private val spoken: EnveLibrarySpoken,
    private val catalog: EnveLibraryRepository,
) : NarrationSearchFacade {
    override val servers: Flow<List<NarrationSearchServer>> = connections.connections.map { list ->
        list.filter(::searchable).sortedBy { it.id }.map { NarrationSearchServer(it.id, serverLabel(it)) }
    }.distinctUntilChanged()

    override suspend fun search(connectionId: String, query: String, after: Long?): NarrationSearchPage {
        val connection = connection(connectionId) ?: return NarrationSearchPage(failure = NarrationSearchFailure.UNAVAILABLE)
        val result = withContext(ConnectionScope.asContextElement(connection.id)) { spoken.search(query, after) }
        val page = result.getOrElse { return NarrationSearchPage(failure = narrationFailure(it)) }
        return NarrationSearchPage(
            hits = page.items.map {
                NarrationSearchHit(connection.id, it.id, it.book.toString(), it.title, it.media, it.version, it.text, it.startMs, it.endMs)
            },
            next = page.next,
        )
    }

    override suspend fun isCurrent(hit: NarrationSearchHit): Boolean {
        val connection = connection(hit.connectionId) ?: return false
        return withContext(ConnectionScope.asContextElement(connection.id)) {
            spoken.isCurrent(hit.bookId.toInt(), hit.media, hit.startMs)
        }
    }

    override suspend fun book(hit: NarrationSearchHit): Book? {
        val connection = connection(hit.connectionId) ?: return null
        return withContext(ConnectionScope.asContextElement(connection.id)) {
            catalog.getBook(hit.bookId, null).getOrNull()
        }?.takeIf { it.connectionId == connection.id && it.source == BookSource.ENVE_LIBRARY }
    }

    private fun connection(id: String): ProviderConnection? =
        connections.getConnectionsSync().firstOrNull { it.id == id && searchable(it) }

    private fun searchable(connection: ProviderConnection): Boolean =
        connection.enabled && connection.source == BookSource.ENVE_LIBRARY
}

internal fun narrationFailure(error: Throwable): NarrationSearchFailure = when {
    error is IllegalArgumentException -> NarrationSearchFailure.INVALID
    error is EnveSpokenSearchException && error.code in setOf(401, 403) -> NarrationSearchFailure.DENIED
    error is EnveSpokenSearchException && error.code in setOf(404, 405, 501) -> NarrationSearchFailure.UNSUPPORTED
    else -> NarrationSearchFailure.UNAVAILABLE
}

private fun serverLabel(connection: ProviderConnection): String =
    connection.name.trim().ifBlank { runCatching { URI(connection.serverUrl).host }.getOrNull() ?: BookSource.ENVE_LIBRARY.displayName }

@Module
@InstallIn(SingletonComponent::class)
abstract class NarrationSearchModule {
    @Binds
    @Singleton
    abstract fun bindNarrationSearchFacade(impl: NarrationSearchFacadeImpl): NarrationSearchFacade
}
