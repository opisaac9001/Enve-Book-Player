package com.enve.core.data.vocab

import com.enve.core.data.model.VocabEntry
import java.util.Calendar

class VocabStudyPlan(
    entries: List<VocabEntry>,
    dailyNewLimit: Int,
    now: Long = System.currentTimeMillis(),
) {
    private val today = Calendar.getInstance().apply {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    private val introduced = entries.count { (it.firstReviewedAt ?: Long.MIN_VALUE) >= today }
    val reviewedToday = entries.count { (it.lastReviewedAt ?: Long.MIN_VALUE) >= today }
    val due = entries.filter { !it.isNew && it.isDue(now) }.sortedBy { it.nextReviewAt }
    val fresh = entries.filter { it.isNew }.sortedBy { it.lookedUpAt }
        .take((dailyNewLimit - introduced).coerceAtLeast(0))
    val sessionSize = minOf(20, due.size + fresh.size)

    fun queue(shuffle: Boolean): List<VocabEntry> {
        val reviews = due.take(sessionSize)
        val introductions = fresh.take(sessionSize - reviews.size)
        return if (shuffle) reviews.shuffled() + introductions.shuffled() else reviews + introductions
    }
}
