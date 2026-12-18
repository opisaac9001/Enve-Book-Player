package com.enve.app.webimport

import com.enve.app.data.fileimport.WebStoryFollow
import java.util.concurrent.TimeUnit

internal object WebStoryCheckSchedule {
    private val HOUR = TimeUnit.HOURS.toMillis(1)
    private val DAY = TimeUnit.DAYS.toMillis(1)

    data class Pace(val lastPublishedAt: Long?, val gapMs: Long?)

    fun pace(times: List<Long>): Pace {
        val recent = times.filter { it > 0 }.distinct().sortedDescending().take(10)
        if (recent.isEmpty()) return Pace(null, null)
        val gaps = recent.zipWithNext { newer, older -> newer - older }.sorted()
        return Pace(recent.first(), gaps.getOrNull(gaps.size / 2))
    }

    fun nextDelay(now: Long, lastPublishedAt: Long?, gapMs: Long?, failures: Int): Long {
        if (failures > 0) return minOf(DAY, HOUR shl minOf(failures - 1, 5))
        if (lastPublishedAt == null || lastPublishedAt <= 0 || lastPublishedAt > now) return 12 * HOUR
        val basis = maxOf(gapMs ?: 0L, now - lastPublishedAt)
        return (basis / 4).coerceIn(3 * HOUR, 30 * DAY)
    }

    fun isDue(follow: WebStoryFollow, now: Long): Boolean =
        follow.autoCheck && !follow.locked && (follow.nextAt ?: 0L) <= now

    fun succeeded(follow: WebStoryFollow, now: Long, pace: Pace = Pace(null, null)): WebStoryFollow {
        val lastPublishedAt = listOfNotNull(pace.lastPublishedAt, follow.lastPublishedAt).filter { it in 1..now }.maxOrNull()
        val gapMs = pace.gapMs ?: follow.gapMs
        return follow.copy(
            checkedAt = now,
            failures = 0,
            error = null,
            lastPublishedAt = lastPublishedAt,
            gapMs = gapMs,
            nextAt = if (follow.locked) null else now + nextDelay(now, lastPublishedAt, gapMs, failures = 0),
        )
    }

    fun failed(follow: WebStoryFollow, message: String, now: Long): WebStoryFollow {
        val failures = follow.failures + 1
        return follow.copy(
            checkedAt = now,
            failures = failures,
            error = message,
            nextAt = now + nextDelay(now, follow.lastPublishedAt, follow.gapMs, failures),
        )
    }
}
