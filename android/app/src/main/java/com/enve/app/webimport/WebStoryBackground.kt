package com.enve.app.webimport

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.enve.app.data.fileimport.WebStoryFollow
import com.enve.app.profiles.ProfileRuntimeRegistry
import com.enve.core.data.local.ProfileStorageLocations
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

@Serializable
data class WebStoryBackgroundSettings(val periodic: Boolean = false, val notify: Boolean = false)

internal class WebStoryBackground(context: Context, private val locations: ProfileStorageLocations) {
    private val context = context.applicationContext
    private val file = File(locations.filesDirectory, "web-story-background.json")
    private val _settings = MutableStateFlow<WebStoryBackgroundSettings?>(null)
    val settings: StateFlow<WebStoryBackgroundSettings?> = _settings.asStateFlow()

    suspend fun load(): WebStoryBackgroundSettings = withContext(Dispatchers.IO) {
        val loaded = try {
            if (file.isFile) json.decodeFromString(WebStoryBackgroundSettings.serializer(), file.readText()) else WebStoryBackgroundSettings()
        } catch (_: SerializationException) {
            WebStoryBackgroundSettings()
        } catch (_: IllegalArgumentException) {
            WebStoryBackgroundSettings()
        }
        _settings.value = loaded
        loaded
    }

    suspend fun update(transform: (WebStoryBackgroundSettings) -> WebStoryBackgroundSettings) {
        val next = transform(_settings.value ?: load())
        withContext(Dispatchers.IO) {
            val staging = File(file.parentFile, "${file.name}.tmp")
            staging.writeText(json.encodeToString(WebStoryBackgroundSettings.serializer(), next))
            check(staging.renameTo(file)) { SAVE_FAILED }
        }
        _settings.value = next
        schedule(next)
    }

    fun notificationsAllowed(): Boolean =
        (Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun notifyUpdates(stories: List<Pair<String, Int>>) {
        if (stories.isEmpty() || !notificationsAllowed()) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Followed story updates", NotificationManager.IMPORTANCE_DEFAULT))
        val chapters = stories.sumOf { it.second }
        val title = if (stories.size == 1) stories.single().first else "${stories.size} followed stories updated"
        val text = if (chapters == 1) "1 new chapter is ready to read." else "$chapters new chapters are ready to read."
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(stories.joinToString("\n") { it.first }))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(launch)
            .setAutoCancel(true)
            .build()
        manager.notify(workName(locations.profileId).hashCode(), notification)
    }

    private fun schedule(settings: WebStoryBackgroundSettings) {
        val work = WorkManager.getInstance(context)
        val name = workName(locations.profileId)
        if (!settings.periodic) {
            work.cancelUniqueWork(name)
            return
        }
        val request = PeriodicWorkRequestBuilder<WebStoryCheckWorker>(PERIOD_HOURS, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build())
            .setInputData(workDataOf(WebStoryCheckWorker.KEY_PROFILE_ID to locations.profileId))
            .build()
        work.enqueueUniquePeriodicWork(name, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    private companion object {
        const val CHANNEL = "enve_web_story_updates"
        const val PERIOD_HOURS = 4L
        const val SAVE_FAILED = "Enve couldn't save the update settings. Try again."
        val json = Json { ignoreUnknownKeys = true }
        fun workName(profileId: String) = "web-story-checks-$profileId"
    }
}

@HiltWorker
class WebStoryCheckWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted parameters: WorkerParameters,
    private val runtimes: ProfileRuntimeRegistry,
) : CoroutineWorker(context, parameters) {

    override suspend fun doWork(): Result {
        val profileId = inputData.getString(KEY_PROFILE_ID) ?: return Result.failure()
        return try {
            runtimes.withProfile(profileId) { component ->
                val service = WebStoryProfileUpdates.service(component)
                val background = checkNotNull(service.background)
                val settings = background.load()
                if (settings.periodic) {
                    val updated = mutableListOf<Pair<WebStoryFollow, Int>>()
                    service.checkDue { follow, result -> if (result.added > 0) updated += follow to result.added }
                    val archived = StoryArchiveLookup.of(component.storageLocations()).refresh()
                    if (settings.notify) background.notifyUpdates(updated.filter { it.first.bookId !in archived }.map { it.first.title to it.second })
                }
            }
            Result.success()
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
            Result.success()
        } catch (_: IOException) {
            Result.retry()
        } catch (_: IllegalStateException) {
            Result.success()
        }
    }

    companion object {
        const val KEY_PROFILE_ID = "profileId"
    }
}
