package com.enve.app.ui.screens.reader

import com.enve.app.data.reader.ReaderPreferences
import com.enve.core.data.model.ReaderAnnotation
import com.enve.core.reader.EpubBridgeCheckpoint
import com.enve.core.reader.ReaderEngineKind
import org.readium.r2.shared.publication.Locator

data class ReaderEngineTocItem(
    val title: String,
    val href: String,
    val depth: Int,
    val progression: Double?,
)

data class ReaderEngineLocation(
    val checkpoint: EpubBridgeCheckpoint,
    val locator: Locator,
    val currentPage: Int,
    val totalPages: Int,
    val sectionTitle: String,
    val userInitiated: Boolean,
)

interface ReaderEngineNavigator {
    var onAnnotationResolution: ((Map<String, Boolean>) -> Unit)?
    val kind: ReaderEngineKind
    val readingOrder: List<String>
    val language: String?
    val currentLocator: Locator?
    val currentSelection: Locator?
    val currentSelectionBounds: ReaderSelectionBounds?

    fun goForward()
    fun goBackward()
    fun goToProgress(fraction: Float)
    fun goToHref(href: String)
    fun goToCfi(cfi: String)
    fun goToLocator(locator: Locator)
    fun applyPreferences(preferences: ReaderPreferences)
    fun applyAnnotations(annotations: List<ReaderAnnotation>)
    fun applySpeechHighlight(locator: Locator?, colorHex: String, follow: Boolean = false, highlight: Boolean = true)
    fun clearSelection()
    fun clearSearch()
    fun autoScrollStep(distance: Float)
    suspend fun currentPageText(): String?
    suspend fun readingAnchor(): Locator?
    suspend fun search(query: String, limit: Int, wholeWords: Boolean): List<Locator>
    fun close()
}
