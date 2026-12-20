package com.enve.silo

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.provider.RemoteCatalogFilterOptions
import com.enve.core.data.provider.RemoteCatalogStatus
import com.enve.core.data.provider.RemoteCatalogFacet
import com.enve.core.data.provider.RemoteCatalogFacetValues
import com.enve.core.data.provider.RemoteCatalogRequest
import com.enve.core.data.provider.RemoteCatalogSort
import com.enve.silo.api.SiloApi
import com.enve.silo.dto.SiloCatalogItemDto
import com.enve.silo.dto.SiloCatalogQueryGroup
import com.enve.silo.dto.SiloCatalogQueryRequest
import com.enve.silo.dto.SiloCatalogQueryRule
import com.enve.silo.dto.SiloPageInfo
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

private const val NAME_GROUP_PAGE_SIZE = 200
private const val NAME_SEARCH_LIMIT = 50
private const val NAME_VOCABULARY_CAP = 1000
private const val UNSUPPORTED_LIBRARY_TYPE = "Silo did not return a supported library type"

internal data class SiloRemoteCatalogPage(
    val items: List<SiloCatalogItemDto>,
    val page: SiloPageInfo?,
    val startsOver: Boolean = false,
)

internal suspend fun SiloApi.remoteCatalogBookCount(profileId: String): Int {
    val libraries = libraries(profileId).siloBody("Silo libraries failed").items
    var total = 0
    for (library in libraries) {
        val type = siloLibraryCatalogType(library.type) ?: continue
        val count = catalogCount(profileId, library.id, type).siloBody("Silo book count failed")
        require(count.total >= 0 && count.totalExact != false) { "Silo did not return an exact book total" }
        total += count.total
    }
    return total
}

internal suspend fun SiloApi.remoteCatalogPage(
    profileId: String,
    libraryId: String,
    request: RemoteCatalogRequest,
    cursor: String?,
    limit: Int,
): SiloRemoteCatalogPage {
    val statusMedia = when (request.status) {
        RemoteCatalogStatus.LISTENING -> AppMediaType.AUDIOBOOK
        RemoteCatalogStatus.READING -> AppMediaType.EBOOK
        else -> null
    }
    if (statusMedia != null && request.mediaType != null && statusMedia != request.mediaType) {
        return SiloRemoteCatalogPage(emptyList(), null)
    }
    if (request.narrators.isNotEmpty() && (statusMedia == AppMediaType.EBOOK || request.mediaType == AppMediaType.EBOOK)) {
        return SiloRemoteCatalogPage(emptyList(), null)
    }
    val narratorMedia = AppMediaType.AUDIOBOOK.takeIf { request.narrators.isNotEmpty() }
    val type = (statusMedia ?: request.mediaType ?: narratorMedia)?.siloCatalogType() ?: if (
        request.status == RemoteCatalogStatus.IN_PROGRESS || request.seriesNames.isNotEmpty()
    ) libraryCatalogType(profileId, libraryId) else null
    val search = request.search.trim().takeIf(String::isNotEmpty)
    val recent = request.sort == RemoteCatalogSort.RECENTLY_ADDED
    val groups = listOf(
        "genre" to request.genres, "original_language" to request.languages,
        "author" to request.authors, "narrator" to request.narrators, "series" to request.seriesNames,
    ).filter { it.second.isNotEmpty() }.map { (field, values) ->
        SiloCatalogQueryGroup(values.sorted().map { SiloCatalogQueryRule(field, JsonPrimitive(it), if (field == "genre") "contains" else "is") })
    }.toMutableList()
    if (request.status != RemoteCatalogStatus.ALL) {
        groups += SiloCatalogQueryGroup(listOf(SiloCatalogQueryRule("watched", JsonPrimitive(request.status == RemoteCatalogStatus.FINISHED))))
        if (request.status in setOf(RemoteCatalogStatus.IN_PROGRESS, RemoteCatalogStatus.LISTENING, RemoteCatalogStatus.READING)) {
            groups += SiloCatalogQueryGroup(listOf(SiloCatalogQueryRule("in_progress", JsonPrimitive(true))))
        }
    }
    val response = if (groups.isEmpty()) {
        catalog(profileId, libraryId, if (recent) "-added_at" else "title", cursor, limit.coerceIn(1, 200), search = search, type = type)
    } else {
        catalogQuery(profileId, SiloCatalogQueryRequest(
            libraryId = libraryId, type = type, q = search,
            sort = when {
                request.groupBySeries -> "series"
                recent -> "added_at"
                else -> "title"
            },
            order = if (recent) "desc" else "asc",
            limit = limit.coerceIn(1, 100), cursor = cursor, groups = groups,
        ))
    }
    if (!response.isSuccessful) {
        val problem = response.siloProblem()
        if (cursor != null && problem?.id == "invalid_cursor") {
            return remoteCatalogPage(profileId, libraryId, request, null, limit).copy(startsOver = true)
        }
        siloFailure("Silo search failed", response, problem)
    }
    val result = response.siloBody("Silo search failed")
    require(result.items.all { it.contentId.isNotBlank() && it.title.isNotBlank() }) { "Silo returned an incomplete catalog card" }
    val page = result.page
    val next = page?.nextCursor
    val invalidCursor = (next != null && (next.isBlank() || next == cursor)) ||
        (page?.hasMore == true && next == null) || (page?.hasMore == false && next != null)
    if (invalidCursor && cursor != null) {
        return remoteCatalogPage(profileId, libraryId, request, null, limit).copy(startsOver = true)
    }
    require(!invalidCursor) { "Silo could not restart these results. Refresh to try again." }
    return SiloRemoteCatalogPage(result.items, result.page)
}

internal suspend fun SiloApi.remoteCatalogFacetValues(
    profileId: String,
    libraryId: String,
    mediaType: AppMediaType?,
    facet: RemoteCatalogFacet,
    search: String,
    cursor: String? = null,
): RemoteCatalogFacetValues {
    if (mediaType == AppMediaType.PODCAST || (mediaType == AppMediaType.EBOOK && facet == RemoteCatalogFacet.NARRATOR)) {
        return RemoteCatalogFacetValues()
    }
    val query = search.trim()
    val libraryType = if (cursor != null) "audiobook" else knownLibraryCatalogType(profileId, libraryId)
    if (libraryType == "audiobook") {
        return if (mediaType == AppMediaType.EBOOK) RemoteCatalogFacetValues()
        else audiobookGroupNames(profileId, libraryId, facet, query, cursor)
    }
    if (libraryType == "ebook" && (mediaType == AppMediaType.AUDIOBOOK || facet == RemoteCatalogFacet.NARRATOR)) {
        return RemoteCatalogFacetValues()
    }
    val type = libraryType ?: mediaType?.siloCatalogType() ?: when (facet) {
        RemoteCatalogFacet.NARRATOR -> "audiobook"
        RemoteCatalogFacet.SERIES -> error(UNSUPPORTED_LIBRARY_TYPE)
        RemoteCatalogFacet.AUTHOR -> null
    }
    return nameVocabularyValues(profileId, libraryId, type, facet, query)
}

private suspend fun SiloApi.nameVocabularyValues(
    profileId: String,
    libraryId: String,
    type: String?,
    facet: RemoteCatalogFacet,
    query: String,
): RemoteCatalogFacetValues {
    if (query.isEmpty()) {
        val vocabulary = catalogFilterVocabulary(profileId, libraryId, type).siloBody("Silo name filters failed")
        val values = when (facet) {
            RemoteCatalogFacet.AUTHOR -> vocabulary.authors
            RemoteCatalogFacet.NARRATOR -> vocabulary.narrators
            RemoteCatalogFacet.SERIES -> vocabulary.series
        }
        return RemoteCatalogFacetValues(values, values.size >= NAME_VOCABULARY_CAP)
    }
    requireFacetSearch(profileId)
    val values = catalogFilterSearch(profileId, libraryId, type, query, facet.wireName, NAME_SEARCH_LIMIT)
        .siloBody("Silo name search failed")
    return RemoteCatalogFacetValues(values.values.map { it.value }, values.valuesHasMore)
}

private suspend fun SiloApi.audiobookGroupNames(
    profileId: String,
    libraryId: String,
    facet: RemoteCatalogFacet,
    query: String,
    cursor: String?,
): RemoteCatalogFacetValues {
    val response = audiobookGroups(profileId, libraryId, facet.wireName, query.takeIf(String::isNotEmpty), cursor, NAME_GROUP_PAGE_SIZE)
    if (!response.isSuccessful) {
        val problem = response.siloProblem()
        if (cursor == null && response.code() == 404 && problem?.id != "profile_verification_required") {
            return nameVocabularyValues(profileId, libraryId, "audiobook", facet, query)
        }
        if (cursor != null && problem?.id == "invalid_cursor") return RemoteCatalogFacetValues(hasMore = true)
        siloFailure("Silo names failed", response, problem)
    }
    val result = response.siloBody("Silo names failed")
    val names = result.items.map { it.name }
    val page = result.page
    val next = page?.nextCursor
    val brokenContinuation = (next != null && (next.isBlank() || next == cursor)) ||
        (page?.hasMore == true && next == null) || (page?.hasMore == false && next != null)
    return if (brokenContinuation) RemoteCatalogFacetValues(names, hasMore = true)
    else RemoteCatalogFacetValues(names, nextCursor = next)
}

private fun siloLibraryCatalogType(type: String?): String? = when (type?.lowercase()) {
    "ebooks", "ebook", "books" -> "ebook"
    "audiobooks", "audiobook" -> "audiobook"
    else -> null
}

private suspend fun SiloApi.knownLibraryCatalogType(profileId: String, libraryId: String): String? =
    siloLibraryCatalogType(libraries(profileId).siloBody("Silo libraries failed").items.firstOrNull { it.id == libraryId }?.type)

private suspend fun SiloApi.libraryCatalogType(profileId: String, libraryId: String): String =
    knownLibraryCatalogType(profileId, libraryId) ?: error(UNSUPPORTED_LIBRARY_TYPE)

private suspend fun SiloApi.requireFacetSearch(profileId: String) {
    val capabilities = catalogSearchCapabilities(profileId)
    if (capabilities.code() == 404 || capabilities.siloBody("Silo filter capabilities failed").facetValueSearch.not()) {
        throw UnsupportedOperationException("Update this Silo server to search catalog filters.")
    }
}

internal suspend fun SiloApi.remoteCatalogFilterOptions(
    profileId: String,
    libraryId: String,
    mediaType: AppMediaType?,
    search: String,
): RemoteCatalogFilterOptions = coroutineScope {
    requireFacetSearch(profileId)
    val type = mediaType?.siloCatalogType()
    val query = search.trim().takeIf(String::isNotEmpty)
    val genres = async { catalogFilterSearch(profileId, libraryId, type, query, "genre").siloBody("Silo genre search failed") }
    val languages = async { catalogFilterSearch(profileId, libraryId, type, query, "original_language").siloBody("Silo language search failed") }
    val genreValues = genres.await()
    val languageValues = languages.await()
    RemoteCatalogFilterOptions(
        genreValues.values.map { it.value },
        languageValues.values.map { it.value },
        genreValues.valuesHasMore || languageValues.valuesHasMore,
    )
}

private fun AppMediaType.siloCatalogType(): String = when (this) {
    AppMediaType.AUDIOBOOK -> "audiobook"
    AppMediaType.EBOOK -> "ebook"
    else -> error("Silo catalog browsing supports audiobooks and ebooks")
}
