package com.enve.app.webimport

data class WebStoryChapterChange(
    val kind: Kind,
    val title: String,
    val position: Int,
    val previousPosition: Int?,
    val before: String,
    val after: String,
) {
    enum class Kind { ADDED, REVISED, MOVED }
}

data class WebStoryEditPreview(
    val token: String,
    val bookId: String,
    val title: String,
    val summary: String,
    val order: List<String>,
    val changes: List<WebStoryChapterChange>,
    val kept: List<String>,
)

internal object WebStoryRevisionPreview {
    private const val SAMPLE = 320
    private const val LEAD = 80

    class Details(
        val order: List<String>,
        val changes: List<WebStoryChapterChange>,
        val previous: List<WebStoryChapterRevision>,
    )

    fun details(pkg: WebStoryPackage, saved: List<WebStoryRevision.Saved>, plan: WebStoryRevision.Plan, now: Long): Details {
        val positions = saved.withIndex().associate { it.value.chapter.href to it.index }
        val texts = saved.associate { it.chapter.href to it.text }
        val changes = plan.steps.mapIndexedNotNull { index, step ->
            when (step) {
                is WebStoryRevision.Step.Add ->
                    WebStoryChapterChange(WebStoryChapterChange.Kind.ADDED, step.remote.title, index, null, "", step.remote.text.take(SAMPLE))
                is WebStoryRevision.Step.Replace -> {
                    val (before, after) = sample(texts[step.href].orEmpty(), step.remote.text)
                    WebStoryChapterChange(WebStoryChapterChange.Kind.REVISED, step.remote.title, index, positions[step.href], before, after)
                }
                is WebStoryRevision.Step.Keep -> positions[step.href]?.takeIf { plan.reordered && it != index }?.let { previous ->
                    WebStoryChapterChange(WebStoryChapterChange.Kind.MOVED, step.saved.title, index, previous, "", "")
                }
            }
        }
        val order = plan.steps.map { step ->
            when (step) {
                is WebStoryRevision.Step.Keep -> step.saved.title
                is WebStoryRevision.Step.Replace -> step.remote.title
                is WebStoryRevision.Step.Add -> step.remote.title
            }
        }
        val previous = plan.steps.filterIsInstance<WebStoryRevision.Step.Replace>().map { step ->
            WebStoryChapterRevision(step.href, step.saved.title, now, WebStoryHistory.readable(pkg.chapterText(step.saved)))
        }
        return Details(order, changes, previous)
    }

    fun sample(before: String, after: String): Pair<String, String> {
        val start = (before.commonPrefixWith(after).length - LEAD).coerceAtLeast(0)
        val from = before.lastIndexOf(' ', start).let { if (it < 0) 0 else it + 1 }.coerceAtMost(start)
        return before.substring(from).take(SAMPLE) to after.substring(from).take(SAMPLE)
    }
}
