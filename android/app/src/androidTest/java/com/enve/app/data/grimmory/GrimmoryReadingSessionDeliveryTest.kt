package com.enve.app.data.grimmory

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.app.data.remote.GrimmoryApi
import com.enve.app.data.remote.dto.ReadingSessionRequest
import com.enve.core.data.local.ProfileServerSyncStore
import com.enve.core.data.local.ProfileStorageLocations
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

@RunWith(AndroidJUnit4::class)
class GrimmoryReadingSessionDeliveryTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun lostResponseDoesNotPostTheSameSessionAgain() = verifyRetry(serverSaved = true)

    @Test
    fun missingSessionIsRetriedAfterTheServerCanConfirmItIsMissing() = verifyRetry(serverSaved = false)

    private fun verifyRetry(serverSaved: Boolean) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val profileId = UUID.randomUUID().toString()
        val locations = ProfileStorageLocations.forProfile(context, profileId)
        val sync = ProfileServerSyncStore(context, locations)
        sync.setEnabled(true)
        val start = Instant.now().plusSeconds(1)
        val end = start.plusSeconds(120)
        val session = ReadingSessionRequest(9, "EPUB", start.toString(), end.toString(), 120, "2m")
        val posts = AtomicInteger()
        val allowHistory = AtomicBoolean(false)
        try {
            MockWebServer().use { server ->
                server.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        if (request.method == "POST") {
                            return if (posts.incrementAndGet() == 1) {
                                MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                            } else MockResponse().setResponseCode(204)
                        }
                        if (!allowHistory.get()) return MockResponse().setResponseCode(503)
                        val history = if (serverSaved) {
                            """{"content":[{"bookType":"EPUB","startTime":"${Instant.ofEpochSecond(start.epochSecond)}","endTime":"${Instant.ofEpochSecond(end.epochSecond)}","durationSeconds":120}],"page":{"totalPages":1}}"""
                        } else """{"content":[]}"""
                        return MockResponse().setBody(history)
                    }
                }
                server.start()
                val api = Retrofit.Builder().baseUrl(server.url("/"))
                    .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                    .build().create(GrimmoryApi::class.java)
                assertTrue(GrimmoryReadingSessionUploader(context, api, locations, sync).upload(session).isFailure)

                val restarted = GrimmoryReadingSessionUploader(context, api, locations, sync)
                assertTrue(restarted.upload(session).isFailure)
                assertEquals(1, posts.get())

                allowHistory.set(true)
                assertTrue(restarted.upload(session).isSuccess)
                assertEquals(if (serverSaved) 1 else 2, posts.get())
                assertEquals(if (serverSaved) 3 else 4, server.requestCount)
            }
        } finally {
            context.deleteSharedPreferences("grimmory_pending_sessions_profile_$profileId")
            context.deleteSharedPreferences("profile_server_sync_$profileId")
        }
    }
}
