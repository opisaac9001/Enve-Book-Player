package com.enve.engine.matching

import kotlinx.coroutines.flow.StateFlow

data class PendingMetadataMatch(
    val bookKey: String,
    val title: String,
    val candidateId: String,
    val sourceName: String,
    val confidence: Double,
)

interface BatchMatchingFacade {
    val pending: StateFlow<List<PendingMetadataMatch>>
    val preferGrimmoryTitles: StateFlow<Boolean>
    fun setPreferGrimmoryTitles(enabled: Boolean)
    val reviewAll: StateFlow<Boolean>
    fun setReviewAll(enabled: Boolean)
    val threshold: StateFlow<Int>
    suspend fun setThreshold(percent: Int)
    suspend fun queue(entry: PendingMetadataMatch)
    suspend fun remove(bookKey: String)
    suspend fun clear()
}
