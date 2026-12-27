package com.enve.app.webimport

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Canvas
import com.enve.core.data.util.runSuspendCatching
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.Dns
import okhttp3.HttpUrl

internal fun publicStoryImageAddress(address: InetAddress): Boolean {
    if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isSiteLocalAddress ||
        address.isLinkLocalAddress || address.isMulticastAddress
    ) return false
    val bytes = address.address.map { it.toInt() and 255 }
    if (bytes.size == 16) return bytes[0] in 0x20..0x3f && bytes.take(2) != listOf(0x20, 0x02)
    return bytes[0] in 1..223 && !(bytes[0] == 100 && bytes[1] in 64..127) &&
        !(bytes[0] == 198 && bytes[1] in 18..19) && !(bytes[0] == 192 && bytes[1] == 0)
}

internal class StoryImageCollector {
    private val attempted = mutableSetOf<HttpUrl>()
    private var storedBytes = 0L
    private val budget = WebFetchBudget(limits)
    private val fetcher = WebPageFetcher(client, limits)

    suspend fun collect(body: String, save: (HttpUrl, ByteArray) -> Unit) {
        if (attempted.size >= 24 || storedBytes >= MAX_TOTAL) return
        for (url in StoryLinks.images(body)) {
            currentCoroutineContext().ensureActive()
            if (attempted.size >= 24 || storedBytes >= MAX_TOTAL) break
            if (!eligible(url) || !attempted.add(url)) continue
            val bytes = runSuspendCatching { compress(fetcher.fetchImage(url, budget, MAX_FILE).bytes) }.getOrNull() ?: continue
            currentCoroutineContext().ensureActive()
            if (storedBytes + bytes.size > MAX_TOTAL) continue
            save(url, bytes)
            storedBytes += bytes.size
        }
    }

    private fun compress(bytes: ByteArray): ByteArray? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth !in 3..16000 || options.outHeight !in 3..16000 ||
            options.outWidth.toLong() * options.outHeight > 40_000_000
        ) return null
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) > 1600 * options.inSampleSize) options.inSampleSize *= 2
        val original = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        val bitmap = if (original.hasAlpha()) {
            Bitmap.createBitmap(original.width, original.height, Bitmap.Config.ARGB_8888).also {
                Canvas(it).apply {
                    drawColor(Color.WHITE)
                    drawBitmap(original, 0f, 0f, null)
                }
                original.recycle()
            }
        } else original
        return try {
            val output = ByteArrayOutputStream()
            if (bitmap.compress(Bitmap.CompressFormat.JPEG, 83, output) && output.size() in 1..MAX_FILE) output.toByteArray() else null
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        const val MAX_TOTAL = 24L * 1024 * 1024
        const val MAX_FILE = 4L * 1024 * 1024
        val limits = WebStoryLimits(maxTotalBytes = MAX_TOTAL, maxResponses = 48, maxRedirects = 3)
        fun eligible(url: HttpUrl) = url.isHttps && url.port == 443 && url.username.isEmpty() &&
            url.password.isEmpty() && '.' in url.host && !url.host.all { it.isDigit() || it == '.' }
        val client by lazy {
            WebPageFetcher.defaultClient().newBuilder()
                .proxy(java.net.Proxy.NO_PROXY)
                .dns(object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> =
                        Dns.SYSTEM.lookup(hostname).filter(::publicStoryImageAddress).ifEmpty { throw UnknownHostException() }
                })
                .addInterceptor { chain ->
                    val request = chain.request()
                    if (!eligible(request.url)) throw IOException("Invalid image address")
                    chain.proceed(request)
                }
                .callTimeout(12, TimeUnit.SECONDS)
                .build()
        }
    }
}
