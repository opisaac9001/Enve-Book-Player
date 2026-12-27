package com.enve.app.ui.screens.reader

import android.app.Application
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.AndroidViewModel
import com.enve.app.packs.ReadingPacks
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.MlKitException
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import java.text.Collator
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine

internal data class PackLanguage(val code: String, val name: String)

internal class BilingualSession(
    context: Context,
    private val preferences: DataStore<Preferences>,
) : AndroidViewModel(context.applicationContext as Application) {
    private val targetKey = stringPreferencesKey("bilingual_target_language")
    private val models get() = RemoteModelManager.getInstance()

    val languages: List<PackLanguage> by lazy {
        val collator = Collator.getInstance()
        TranslateLanguage.getAllLanguages().map { code ->
            PackLanguage(code, Locale.forLanguageTag(code).displayLanguage)
        }.sortedWith { a, b -> collator.compare(a.name, b.name) }
    }

    suspend fun preferredTarget(): String? =
        preferences.data.first()[targetKey]?.takeIf { code -> languages.any { it.code == code } }

    suspend fun rememberTarget(code: String) {
        preferences.edit { it[targetKey] = code }
    }

    private fun supportedCode(hint: String?): String? {
        if (hint.isNullOrBlank()) return null
        val code = Locale.forLanguageTag(hint.trim().replace('_', '-')).language
        return code.takeIf { it in TranslateLanguage.getAllLanguages() }
    }

    suspend fun detectSource(hint: String?, sentences: List<String>): String? {
        supportedCode(hint)?.let { return it }
        if (sentences.isEmpty()) return null
        ReadingPacks.translation(getApplication())
        val detector = LanguageIdentification.getClient()
        return try {
            val code = detector.identifyLanguage(sentences.take(8).joinToString(" ").take(1000)).awaitResult()
            supportedCode(code)
        } catch (_: MlKitException) {
            null
        } finally {
            detector.close()
        }
    }

    fun sourceCode(hint: String?, text: String): String {
        supportedCode(hint)?.let { return it }
        val sample = text.take(500)
        return when {
            sample.any { it in '\u3040'..'\u30ff' } -> "ja"
            sample.any { it in '\uac00'..'\ud7af' } -> "ko"
            sample.any { it in '\u4e00'..'\u9fff' } -> "zh"
            else -> TranslateLanguage.ENGLISH
        }
    }

    suspend fun installed(): Set<String> =
        models.getDownloadedModels(TranslateRemoteModel::class.java).awaitResult()
            .mapTo(mutableSetOf(TranslateLanguage.ENGLISH)) { it.language }

    suspend fun download(code: String, wifiOnly: Boolean) {
        if (code == TranslateLanguage.ENGLISH) return
        ReadingPacks.translation(getApplication())
        val conditions = DownloadConditions.Builder().apply {
            if (wifiOnly) requireWifi()
        }.build()
        models.download(TranslateRemoteModel.Builder(code).build(), conditions).awaitResult()
    }

    suspend fun remove(code: String) {
        if (code != TranslateLanguage.ENGLISH) {
            models.deleteDownloadedModel(TranslateRemoteModel.Builder(code).build()).awaitResult()
        }
    }

    suspend fun translate(source: String, target: String, sentences: List<String>, onResult: (Int, String) -> Unit) {
        require(source != target)
        val available = installed()
        check(source in available && target in available)
        ReadingPacks.translation(getApplication())
        val options = TranslatorOptions.Builder().setSourceLanguage(source).setTargetLanguage(target).build()
        val translator = Translation.getClient(options)
        try {
            sentences.forEachIndexed { index, sentence ->
                currentCoroutineContext().ensureActive()
                onResult(index, translator.translate(sentence).awaitResult())
            }
        } finally {
            translator.close()
        }
    }
}

private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
    addOnCompleteListener { task ->
        if (!continuation.isActive) return@addOnCompleteListener
        when {
            task.isCanceled -> continuation.cancel()
            task.isSuccessful -> continuation.resume(task.result)
            else -> continuation.resumeWithException(checkNotNull(task.exception))
        }
    }
}
