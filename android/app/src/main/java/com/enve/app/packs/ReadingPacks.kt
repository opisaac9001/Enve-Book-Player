package com.enve.app.packs

import android.content.Context
import android.content.Intent
import android.content.IntentSender
import com.enve.app.BuildConfig
import com.enve.app.data.insights.InsightLexicon
import com.google.android.play.core.common.IntentSenderForResultStarter
import com.google.android.play.core.splitcompat.SplitCompat
import com.google.android.play.core.splitinstall.SplitInstallHelper
import com.google.android.play.core.splitinstall.SplitInstallManagerFactory
import com.google.android.play.core.splitinstall.SplitInstallRequest
import com.google.android.play.core.splitinstall.SplitInstallStateUpdatedListener
import com.google.android.play.core.splitinstall.model.SplitInstallSessionStatus as Status
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class PackUnavailable(name: String) : IOException(
    "Couldn’t load $name. Connect to Google Play and try again. Once downloaded, it works offline."
)

internal object ReadingPacks {
    private val installLock = Mutex()

    suspend fun lexicon(context: Context, language: String): InsightLexicon = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        if (language in InsightLexicon.languages) {
            ensure(app, "words_$language", "$language word frequencies")
        }
        InsightLexicon.load(app.assets, language)
    }

    suspend fun translation(context: Context) = ensure(
        context.applicationContext, "translation", "bilingual reading", "language_id_l2c_jni", "translate_jni"
    )

    suspend fun recognition(context: Context) = ensure(
        context.applicationContext, "recognition", "PDF text recognition", "mlkit_google_ocr_pipeline"
    )

    private suspend fun ensure(app: Context, module: String, label: String, vararg libraries: String) {
        if (!BuildConfig.PLAY_DELIVERY) return
        withContext(Dispatchers.IO) {
            installLock.withLock {
                val manager = SplitInstallManagerFactory.create(app)
                if (module !in manager.installedModules) {
                    val result = CompletableDeferred<Boolean>()
                    val listener = SplitInstallStateUpdatedListener { state ->
                        if (module in state.moduleNames()) {
                            when (state.status()) {
                                Status.INSTALLED -> result.complete(true)
                                Status.UNKNOWN, Status.FAILED, Status.CANCELED -> result.complete(false)
                                Status.PENDING, Status.DOWNLOADING, Status.DOWNLOADED,
                                Status.INSTALLING, Status.CANCELING -> Unit
                                Status.REQUIRES_USER_CONFIRMATION -> try {
                                    val starter = IntentSenderForResultStarter { sender, _, intent, mask, flags, extra, options ->
                                        app.startIntentSender(sender, intent, mask or Intent.FLAG_ACTIVITY_NEW_TASK,
                                            flags or Intent.FLAG_ACTIVITY_NEW_TASK, extra, options)
                                    }
                                    if (!manager.startConfirmationDialogForResult(state, starter, 0)) result.complete(false)
                                } catch (_: IntentSender.SendIntentException) {
                                    result.complete(false)
                                }
                            }
                        }
                    }
                    manager.registerListener(listener)
                    try {
                        val request = SplitInstallRequest.newBuilder().addModule(module).build()
                        manager.startInstall(request)
                            .addOnSuccessListener { id -> if (id == 0) result.complete(true) }
                            .addOnFailureListener { result.complete(false) }
                        if (withTimeoutOrNull(180_000) { result.await() } != true) throw PackUnavailable(label)
                    } finally {
                        manager.unregisterListener(listener)
                    }
                }
                // A cold launch can replace the asset manager after attachBaseContext.
                SplitCompat.install(app)
                try {
                    libraries.forEach { SplitInstallHelper.loadLibrary(app, it) }
                } catch (_: UnsatisfiedLinkError) {
                    throw PackUnavailable(label)
                }
            }
        }
    }
}
