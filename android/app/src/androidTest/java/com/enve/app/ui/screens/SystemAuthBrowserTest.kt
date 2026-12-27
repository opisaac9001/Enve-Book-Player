package com.enve.app.ui.screens

import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.os.Bundle
import androidx.compose.ui.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.enve.app.ui.components.openSystemAuthBrowser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemAuthBrowserTest {
    @Test fun plexKeepsPinAndCallbackInExternalBrowserOrReportsFailure() {
        val url = "https://app.plex.tv/auth#?code=TEST&forwardUrl=enve%3A%2F%2Fplex-return"
        val attempts = mutableListOf<Intent>()
        var available = true
        val context = object : ContextWrapper(ApplicationProvider.getApplicationContext()) {
            override fun startActivity(intent: Intent) = startActivity(intent, null)
            override fun startActivity(intent: Intent, options: Bundle?) {
                attempts.add(intent)
                if (!available) throw ActivityNotFoundException()
            }
        }
        assertTrue(openSystemAuthBrowser(context, url, Color.Black))
        assertEquals(1, attempts.size)
        available = false
        assertFalse(openSystemAuthBrowser(context, url, Color.Black))
        assertTrue(attempts.size >= 2)
        attempts.forEach {
            assertEquals(Intent.ACTION_VIEW, it.action)
            assertEquals(url, it.dataString)
            assertNull(it.component)
        }
    }
}
