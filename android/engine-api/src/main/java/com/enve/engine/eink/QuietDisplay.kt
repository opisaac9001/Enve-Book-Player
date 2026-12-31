package com.enve.engine.eink

enum class QuietIdleContent(val label: String) {
    ART("Art"),
    CALENDAR("Calendar"),
    PASSAGE("Passage"),
}

data class QuietPassage(
    val text: String,
    val attribution: String,
    val connectionId: String? = null,
)

data class QuietDisplayPreferences(
    val showHighlights: Boolean = false,
    val idleScreenEnabled: Boolean = false,
    val idleContent: QuietIdleContent = QuietIdleContent.CALENDAR,
    val idleDelayMinutes: Int = DEFAULT_IDLE_DELAY_MINUTES,
    val passage: QuietPassage? = null,
) {
    companion object {
        const val DEFAULT_IDLE_DELAY_MINUTES = 5
        const val MAX_PASSAGE_LENGTH = 600
        val IDLE_DELAY_MINUTES = listOf(1, 2, 5, 10)
    }
}
