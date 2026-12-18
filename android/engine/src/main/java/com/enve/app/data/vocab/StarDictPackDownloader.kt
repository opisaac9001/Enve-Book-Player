package com.enve.app.data.vocab

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class StarDictPackDownloader(private val client: OkHttpClient) {

    suspend fun download(
        url: String,
        expectedSha256: String,
        maxBytes: Long,
        approximateBytes: Long,
        destination: File,
        onProgress: (Float) -> Unit,
    ): Unit = withContext(Dispatchers.IO) {
        val call = client.newCall(Request.Builder().url(url).build())
        val canceller = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            runInterruptible {
                transfer(call, expectedSha256, maxBytes, approximateBytes, destination, onProgress)
            }
        } catch (e: IOException) {
            ensureActive()
            throw e
        } finally {
            canceller.cancel()
        }
    }

    private fun transfer(
        call: Call,
        expectedSha256: String,
        maxBytes: Long,
        approximateBytes: Long,
        destination: File,
        onProgress: (Float) -> Unit,
    ) {
        call.execute().use { response ->
            if (!response.isSuccessful) {
                throw InstalledDictionariesStore.InstallException("Download failed (HTTP ${response.code}).")
            }
            val body = response.body
                ?: throw InstalledDictionariesStore.InstallException("The download was empty.")
            val declaredBytes = body.contentLength()
            if (declaredBytes > maxBytes) throw tooLarge()
            val expectedBytes = if (declaredBytes > 0) declaredBytes else approximateBytes
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(BUFFER_SIZE)
            var received = 0L
            var reportedPercent = -1
            body.byteStream().use { input ->
                destination.outputStream().use { output ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        received += read
                        if (received > maxBytes) throw tooLarge()
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                        val percent = (received * 100 / expectedBytes).toInt().coerceAtMost(99)
                        if (percent != reportedPercent) {
                            reportedPercent = percent
                            onProgress(percent / 100f)
                        }
                    }
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actual.equals(expectedSha256, ignoreCase = true)) {
                throw InstalledDictionariesStore.InstallException("The download failed verification. Try again later.")
            }
            onProgress(1f)
        }
    }

    private fun tooLarge() =
        InstalledDictionariesStore.InstallException("The download is larger than expected and was stopped.")

    private companion object {
        const val BUFFER_SIZE = 64 * 1024
    }
}
