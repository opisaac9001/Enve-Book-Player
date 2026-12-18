package com.enve.app.viewmodel

import android.os.Parcelable
import com.enve.core.data.model.VocabEntry
import kotlinx.parcelize.Parcelize

enum class VocabStageFilter(val label: String) {
    ALL("All"),
    NEW("New"),
    LEARNING("Learning"),
    REVIEWING("Reviewing"),
    MASTERED("Mastered");

    fun matches(entry: VocabEntry): Boolean = when (this) {
        ALL -> true
        NEW -> entry.isNew
        LEARNING -> !entry.isNew && entry.studyBox <= 1
        REVIEWING -> !entry.isMastered && entry.studyBox >= 2
        MASTERED -> entry.isMastered
    }
}

@Parcelize
data class VocabSelection(
    val query: String = "",
    val stage: VocabStageFilter = VocabStageFilter.ALL,
    val language: String? = null,
    val bookId: String? = null,
    val entryIds: Set<String>? = null,
) : Parcelable {
    fun matches(entry: VocabEntry): Boolean {
        if (entryIds != null) return entry.id in entryIds
        if (bookId != null && entry.bookStableId != bookId) return false
        if (language != null && !language.equals(entry.sourceLanguage, ignoreCase = true)) return false
        if (!stage.matches(entry)) return false
        return query.isEmpty() || entry.word.contains(query, true) || entry.sentence.contains(query, true) ||
            entry.definitionSnapshot?.contains(query, true) == true || entry.userNote?.contains(query, true) == true
    }
}
