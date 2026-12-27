package com.enve.app.webimport

import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.delay
import okhttp3.HttpUrl

internal class WebImportRun(
    val pages: WebStoryPageCache? = null,
    private val onWait: (Int?) -> Unit = {},
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<WebImportRun>

    private var remaining = 300

    fun retrySeconds(url: HttpUrl, header: String?, attempt: Int, now: Instant = Instant.now()): Int? {
        val ao3 = url.host == "archiveofourown.org"
        val fallback = if (ao3) {
            if (url.query != "view_full_work=true" || attempt != 0) return null
            60
        } else {
            when (attempt) {
                0 -> 15
                1 -> 30
                2 -> 60
                else -> return null
            }
        }
        val value = header?.trim()?.takeIf { it.isNotEmpty() }
        val requested = when {
            value == null -> fallback.toLong()
            value.all { it in '0'..'9' } -> value.toLongOrNull() ?: return null
            else -> try {
                ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond() - now.epochSecond
            } catch (_: DateTimeParseException) {
                fallback.toLong()
            }
        }
        val seconds = maxOf(requested, if (ao3) 60L else 2L)
        if (seconds > remaining) return null
        remaining -= seconds.toInt()
        return seconds.toInt()
    }

    suspend fun pause(seconds: Int) {
        onWait(seconds)
        try {
            delay(seconds * 1_000L)
        } finally {
            onWait(null)
        }
    }
}
