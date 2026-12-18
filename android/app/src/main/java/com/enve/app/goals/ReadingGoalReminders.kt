package com.enve.app.goals

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.enve.app.profiles.ProfileRuntimeRegistry
import com.enve.app.profiles.ProfileSwitchCoordinator
import com.enve.core.data.local.ReadingGoalTimeline
import com.enve.core.di.ApplicationScope
import com.enve.engine.impl.R
import com.enve.hearth.journal.ReadingGoalNudge
import com.enve.hearth.journal.ReadingGoalReminderPolicy
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ReadingGoalReminderScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    profiles: ProfileSwitchCoordinator,
    @ApplicationScope scope: CoroutineScope,
) {
    init {
        scope.launch {
            profiles.activeRuntime.collectLatest { runtime ->
                runtime ?: return@collectLatest
                val observing = runtime.component.resources().scope.launch {
                    runtime.component.readingGoalStore().timeline.collect { timeline ->
                        ReadingGoalReminders.schedule(context, runtime.profileId, timeline, ExistingWorkPolicy.REPLACE)
                    }
                }
                try {
                    observing.join()
                } finally {
                    observing.cancel()
                }
            }
        }
    }
}

internal object ReadingGoalReminders {
    const val KEY_PROFILE_ID = "profileId"
    const val KEY_DUE_AT = "dueAt"
    const val ACTION_PAUSE = "com.enve.app.goals.PAUSE_READING_REMINDERS"
    const val PAUSE_DAYS = 7L
    private const val CHANNEL = "reading_goal_reminders"
    private val LATE_LIMIT_MS = TimeUnit.HOURS.toMillis(2)

    fun schedule(
        context: Context,
        profileId: String,
        timeline: ReadingGoalTimeline,
        policy: ExistingWorkPolicy,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val work = WorkManager.getInstance(context)
        val name = workName(profileId)
        val dueAt = ReadingGoalReminderPolicy.nextAt(timeline, nowMs, ZoneId.systemDefault())
        if (dueAt == null) {
            work.cancelUniqueWork(name)
            return
        }
        val request = OneTimeWorkRequestBuilder<ReadingGoalReminderWorker>()
            .setInitialDelay(dueAt - nowMs, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(KEY_PROFILE_ID to profileId, KEY_DUE_AT to dueAt))
            .build()
        work.enqueueUniqueWork(name, policy, request)
    }

    fun onTime(dueAt: Long, nowMs: Long): Boolean = nowMs - dueAt <= LATE_LIMIT_MS

    fun notify(context: Context, profileId: String, nudge: ReadingGoalNudge) {
        val allowed = (Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        if (!allowed) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Reading goal reminders", NotificationManager.IMPORTANCE_DEFAULT))
        val id = notificationId(profileId)
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(context, id, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val pause = PendingIntent.getBroadcast(
            context,
            id,
            Intent(context, ReadingGoalReminderActionReceiver::class.java)
                .setAction(ACTION_PAUSE)
                .putExtra(KEY_PROFILE_ID, profileId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(nudge.title)
            .setContentText(nudge.text)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(open)
            .addAction(0, "Pause for a week", pause)
            .setAutoCancel(true)
            .build()
        manager.notify(id, notification)
    }

    fun cancelNotification(context: Context, profileId: String) {
        context.getSystemService(NotificationManager::class.java).cancel(notificationId(profileId))
    }

    private fun workName(profileId: String) = "reading-goal-reminder-$profileId"

    private fun notificationId(profileId: String) = workName(profileId).hashCode()
}

@HiltWorker
class ReadingGoalReminderWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted parameters: WorkerParameters,
    private val runtimes: ProfileRuntimeRegistry,
) : CoroutineWorker(context, parameters) {

    override suspend fun doWork(): Result {
        val profileId = inputData.getString(ReadingGoalReminders.KEY_PROFILE_ID) ?: return Result.failure()
        val dueAt = inputData.getLong(ReadingGoalReminders.KEY_DUE_AT, 0L)
        return try {
            runtimes.withProfile(profileId) { component ->
                val store = component.readingGoalStore()
                val timeline = store.timeline.first()
                val now = System.currentTimeMillis()
                if (ReadingGoalReminders.onTime(dueAt, now)) {
                    val sessions = component.library().historySessions.first()
                    ReadingGoalReminderPolicy.nudge(timeline, sessions, now, ZoneId.systemDefault())
                        ?.let { ReadingGoalReminders.notify(applicationContext, profileId, it) }
                }
                ReadingGoalReminders.schedule(applicationContext, profileId, timeline, ExistingWorkPolicy.APPEND_OR_REPLACE, now)
            }
            Result.success()
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
            Result.success()
        } catch (_: IllegalStateException) {
            Result.success()
        }
    }
}

@AndroidEntryPoint
class ReadingGoalReminderActionReceiver : BroadcastReceiver() {
    @Inject lateinit var runtimes: ProfileRuntimeRegistry

    @Inject @ApplicationScope lateinit var scope: CoroutineScope

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ReadingGoalReminders.ACTION_PAUSE) return
        val profileId = intent.getStringExtra(ReadingGoalReminders.KEY_PROFILE_ID) ?: return
        val application = context.applicationContext
        ReadingGoalReminders.cancelNotification(application, profileId)
        val pending = goAsync()
        scope.launch {
            try {
                runtimes.withProfile(profileId) { component ->
                    component.readingGoalStore().pauseReminders(LocalDate.now().plusDays(ReadingGoalReminders.PAUSE_DAYS - 1))
                }
            } catch (_: CancellationException) {
                currentCoroutineContext().ensureActive()
            } catch (_: IllegalStateException) {
            } finally {
                pending.finish()
            }
        }
    }
}
