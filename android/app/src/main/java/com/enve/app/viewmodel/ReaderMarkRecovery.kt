package com.enve.app.viewmodel

import com.enve.app.data.reader.ReaderPlacesStore
import com.enve.core.data.model.AnnotationKind
import com.enve.core.data.model.ReaderAnnotation
import java.io.IOException
import java.text.Normalizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.Search
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.search.SearchService
import org.readium.r2.shared.publication.services.search.search
import org.readium.r2.shared.util.getOrElse

internal class ReaderMarkRecovery(
    scope: CoroutineScope,
    places: ReaderPlacesStore,
    bookKey: String,
    private val publication: Publication,
    private val revision: String?,
    readOnly: Boolean,
) {
    private val original = scope.async {
        try {
            revision?.let { places.originalMarkRevision(bookKey, it, readOnly) }
        } catch (_: IOException) {
            null
        }
    }
    private val hrefs = publication.readingOrder.mapNotNull { normalizeSearchHref(it.url().toString()) }.toSet()
    private val matches = mutableMapOf<Locator.Text, Locator?>()

    fun stamp(locator: Locator): Locator {
        val value = revision ?: return locator
        return locator.copy(locations = locator.locations.copy(
            otherLocations = locator.locations.otherLocations + (REVISION to value),
        ))
    }

    suspend fun needsRecovery(json: String?): Boolean = needsRecovery(parse(json))

    private suspend fun needsRecovery(locator: Locator?): Boolean {
        val stamp = locator?.locations?.otherLocations?.get(REVISION) as? String
        return needsMarkRecovery(locator?.href?.toString(), hrefs, revision, stamp ?: original.await())
    }

    suspend fun resolve(annotation: ReaderAnnotation): Locator? = resolve(annotation.locatorJson, annotation)

    suspend fun resolve(json: String?, annotation: ReaderAnnotation? = null): Locator? {
        val locator = parse(json)
        if (!needsRecovery(locator)) return locator
        val quote = locator?.text?.highlight?.takeIf { it.isNotBlank() }
            ?: annotation?.textQuoteExact?.takeIf { it.isNotBlank() }
            ?: annotation?.takeIf { AnnotationKind.parse(it.kind) == AnnotationKind.HIGHLIGHT }?.selectedText
            ?: return null
        val text = Locator.Text(
            highlight = quote,
            before = locator?.text?.before ?: annotation?.textQuotePrefix,
            after = locator?.text?.after ?: annotation?.textQuoteSuffix,
        )
        if (text in matches) return matches[text]
        return findUnique(publication, text).also { matches[text] = it }
    }

    private fun parse(json: String?) = json?.let { runCatching { Locator.fromJSON(JSONObject(it)) }.getOrNull() }

    companion object {
        private const val REVISION = "enveMarkRevision"

        @OptIn(ExperimentalReadiumApi::class, Search::class)
        suspend fun findUnique(publication: Publication, text: Locator.Text): Locator? = withContext(Dispatchers.IO) {
            val quote = ReaderMarkQuote(text.highlight.orEmpty(), text.before, text.after)
            if (!quote.searchable) return@withContext null
            try {
                val iterator = publication.search(
                    quote.query,
                    SearchService.Options(caseSensitive = true, diacriticSensitive = true),
                ) ?: return@withContext null
                try {
                    var result: Locator? = null
                    while (true) {
                        ensureActive()
                        val page = iterator.next().getOrElse { throw IOException(it.message) } ?: break
                        for (candidate in page.locators) {
                            val found = candidate.text
                            if (!quote.matches(found.highlight, found.before, found.after)) continue
                            if (result != null) return@withContext null
                            result = candidate
                        }
                    }
                    result
                } finally {
                    iterator.close()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
    }
}

internal fun needsMarkRecovery(href: String?, hrefs: Set<String>, current: String?, saved: String?): Boolean {
    val path = normalizeSearchHref(href) ?: return true
    return path !in hrefs || (saved != null && current != null && saved != current)
}

internal class ReaderMarkQuote(highlight: String, before: String?, after: String?) {
    val query = normalized(highlight)
    private val left = normalized(before).takeLast(24)
    private val right = normalized(after).take(24)
    val searchable = query.isNotBlank() && (query.length >= 8 || left.length + right.length >= 8)

    fun matches(highlight: String?, before: String?, after: String?): Boolean =
        searchable && normalized(highlight) == query &&
            normalized(before).endsWith(left) && normalized(after).startsWith(right)

    private fun normalized(text: String?) = Normalizer.normalize(text.orEmpty(), Normalizer.Form.NFC)
        .trim().replace(WHITESPACE, " ")

    companion object {
        private val WHITESPACE = Regex("[\\s\\p{Z}]+")
    }
}
