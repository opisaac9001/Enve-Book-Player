package com.enve.app.widgets

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.enve.app.profiles.ActiveProfileRuntime
import com.enve.app.profiles.ProfileActivityBinding
import com.enve.app.profiles.ProfileSwitchCoordinator
import com.enve.core.di.ApplicationScope
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class BookWidgetCommandReceiver : BroadcastReceiver() {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface PlaybackEntryPoint {
        fun profiles(): ProfileSwitchCoordinator

        @ApplicationScope
        fun scope(): CoroutineScope
    }

    override fun onReceive(context: Context, intent: Intent) {
        val expectedKey = intent.getStringExtra(EXTRA_BOOK_KEY) ?: return
        val entry = EntryPointAccessors.fromApplication(context.applicationContext, PlaybackEntryPoint::class.java)
        val coordinator = entry.profiles()
        val pending = goAsync()
        entry.scope().launch(Dispatchers.Main.immediate) {
            try {
                val warm = coordinator.activeRuntime.value != null
                if (!warm) coordinator.initialize()
                val runtime = coordinator.activeRuntime.value ?: return@launch
                if (accepts(coordinator, runtime, intent, warm)) execute(coordinator, runtime, intent, expectedKey, warm)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
            } finally {
                pending.finish()
            }
        }
    }

    private fun accepts(coordinator: ProfileSwitchCoordinator, runtime: ActiveProfileRuntime, intent: Intent, warm: Boolean): Boolean {
        val state = coordinator.state.value
        if (state.locked || state.switching) return false
        if (!state.enabled) return intent.getStringExtra(ProfileActivityBinding.EXTRA_PROFILE_ID)?.let { it == runtime.profileId } ?: true
        if (intent.getStringExtra(ProfileActivityBinding.EXTRA_PROFILE_ID) != runtime.profileId) return false
        return !warm || intent.getLongExtra(ProfileActivityBinding.EXTRA_GENERATION, -1L) == runtime.generation
    }

    private suspend fun execute(coordinator: ProfileSwitchCoordinator, runtime: ActiveProfileRuntime, intent: Intent, expectedKey: String, warm: Boolean) {
        val playback = runtime.component.playback()
        val command = intent.getStringExtra(EXTRA_COMMAND)
        intent.getStringExtra(EXTRA_READ_ALONG_SESSION)?.let { sessionId ->
            val readAloud = runtime.component.readAloud()
            val state = readAloud.state.value
            if (command == COMMAND_TOGGLE && state.sessionId == sessionId && state.matchesBook(expectedKey)) {
                if (state.isPlaying) readAloud.pause(sessionId) else readAloud.play(sessionId)
            }
            return
        }
        if (playback.nowPlaying.value?.bookKey == expectedKey && playback.transport.value.hasMedia) {
            when (command) {
                COMMAND_BACK -> playback.skipBackward()
                COMMAND_TOGGLE -> playback.togglePlayPause()
                COMMAND_FORWARD -> playback.skipForward()
            }
        } else if (command == COMMAND_TOGGLE) {
            val book = runtime.component.library().bookByKeyFlow(expectedKey).first()
                ?.takeIf { it.supportsListening() } ?: return
            if (coordinator.activeRuntime.value !== runtime || !accepts(coordinator, runtime, intent, warm)) return
            if (playback.queue.value.any { it.book.uniqueKey == expectedKey }) {
                playback.playQueued(expectedKey)
            } else {
                playback.open(book)
            }
        }
    }

    companion object {
        internal const val EXTRA_COMMAND = "command"
        internal const val EXTRA_BOOK_KEY = "book_key"
        internal const val EXTRA_READ_ALONG_SESSION = "read_along_session"
        internal const val COMMAND_TOGGLE = "toggle"
        internal const val COMMAND_BACK = "back"
        internal const val COMMAND_FORWARD = "forward"

        internal fun intent(
            context: Context,
            command: String,
            bookKey: String,
            readAlongSessionId: String?,
            profileId: String?,
            generation: Long,
        ): Intent = Intent(context, BookWidgetCommandReceiver::class.java)
            .putExtra(EXTRA_COMMAND, command)
            .putExtra(EXTRA_BOOK_KEY, bookKey)
            .putExtra(EXTRA_READ_ALONG_SESSION, readAlongSessionId)
            .putExtra(ProfileActivityBinding.EXTRA_PROFILE_ID, profileId)
            .putExtra(ProfileActivityBinding.EXTRA_GENERATION, generation)
    }
}
