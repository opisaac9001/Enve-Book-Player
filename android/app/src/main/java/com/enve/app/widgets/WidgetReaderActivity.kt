package com.enve.app.widgets

import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.enve.app.profiles.ProfileActivityBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import android.content.Intent
import android.os.Bundle
import com.enve.app.MainActivity
import com.enve.app.ui.screens.ComicReaderActivity
import com.enve.app.ui.screens.EbookReaderActivity
import com.enve.app.ui.screens.PdfReaderActivity

class WidgetReaderActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val key = intent.getStringExtra(EXTRA_KEY)
        if (key != null) {
            lifecycleScope.launch {
                try {
                    openBook(key)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    startActivity(Intent(this@WidgetReaderActivity, MainActivity::class.java))
                } finally {
                    finish()
                }
            }
            return
        }
        val readerClass = intent.getStringExtra(EXTRA_READER_CLASS)
        if (readerClass != null && readerClass in setOf(
                EbookReaderActivity::class.java.name,
                PdfReaderActivity::class.java.name,
                ComicReaderActivity::class.java.name,
            )) {
            val readerIntent = Intent().setClassName(this, readerClass)
                .putExtras(intent).apply { removeExtra(EXTRA_READER_CLASS) }
            startActivities(arrayOf(Intent(this, MainActivity::class.java), readerIntent))
        }
        finish()
    }

    private suspend fun openBook(key: String) {
        val profiles = widgetProfiles()
        val cold = profiles.activeRuntime.value == null
        if (cold) profiles.initialize()
        val runtime = profiles.activeRuntime.value ?: return
        if (runtime.profileId != intent.getStringExtra(ProfileActivityBinding.EXTRA_PROFILE_ID) ||
            (!cold && runtime.generation != intent.getLongExtra(ProfileActivityBinding.EXTRA_GENERATION, -1L)) ||
            profiles.state.value.locked || profiles.state.value.switching) return
        val book = runtime.component.library().bookByKeyFlow(key).first()?.takeIf { it.supportsReading() } ?: return
        if (profiles.activeRuntime.value !== runtime || profiles.state.value.locked || profiles.state.value.switching) return
        startActivities(arrayOf(Intent(this, MainActivity::class.java), readerIntentFor(book)))
    }

    companion object {
        internal const val EXTRA_KEY = "widget_reader_key"
        internal const val EXTRA_READER_CLASS = "widget_reader_class"
    }
}
