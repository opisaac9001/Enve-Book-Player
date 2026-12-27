package com.enve.app.data.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.app.profiles.ProfileRuntimeComponent
import com.enve.app.profiles.ProfileRuntimeRegistry
import com.enve.core.auth.CredentialVault
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ConnectionAuthMode
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.model.UrlScheme
import com.enve.core.data.remote.ConnectionScope
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AbsLegacyTokenTest {
    private val access = CredentialVault.accessTokenKey("abs")
    private val refresh = CredentialVault.refreshTokenKey("abs")
    private val password = CredentialVault.passwordKey("abs")

    private fun withAccount(
        mode: ConnectionAuthMode = ConnectionAuthMode.USERNAME_PASSWORD,
        block: suspend (ProfileRuntimeComponent, MockWebServer) -> Unit,
    ) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val id = UUID.randomUUID().toString()
        val runtimes = ProfileRuntimeRegistry(context)
        val component = runtimes.open(id)
        val locations = component.storageLocations()
        try {
            MockWebServer().use { server ->
                val account = ProviderConnection(
                    "abs", BookSource.AUDIOBOOKSHELF, "Fixture", server.url("/abs").toString(), "reader",
                    authMode = mode, urlScheme = UrlScheme.HTTP,
                )
                component.connections().upsert(account)
                component.vault().put(access, "retired")
                component.connections().upsert(account.copy(id = "other", username = "other"))
                component.vault().put(CredentialVault.accessTokenKey("other"), "unrelated")
                component.preferences().setActiveConnectionId("other")
                withContext(ConnectionScope.asContextElement(account.id)) { block(component, server) }
                assertEquals("unrelated", component.vault().get(CredentialVault.accessTokenKey("other")))
                assertFalse(component.connections().getConnectionsSync().single { it.id == "other" }.needsReauth)
            }
        } finally {
            component.vault().clearAll()
            runtimes.close(id)
            locations.filesDirectory.deleteRecursively()
            locations.cacheDirectory.deleteRecursively()
            locations.readerDatabaseFile.parentFile!!.deleteRecursively()
        }
    }

    private fun MockWebServer.reply(code: Int, json: String = "{}") {
        enqueue(MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(json))
    }

    private fun ProfileRuntimeComponent.needsSignIn() =
        connections().getConnectionsSync().single { it.id == "abs" }.needsReauth

    @Test fun legacyPasswordConnectionRecoversUsingRegisteredUsername() = withAccount { app, server ->
        app.vault().put(password, "fixture")
        server.reply(401)
        server.reply(200, """{"user":{"accessToken":"modern","refreshToken":"next"}}""")
        server.reply(200, """{"libraries":[]}""")
        app.audiobookshelfRepository().getLibraries().getOrThrow()
        assertEquals(3, server.requestCount)
        assertEquals("Bearer retired", server.takeRequest().getHeader("Authorization"))
        val login = server.takeRequest()
        assertEquals("/abs/login", login.path)
        assertEquals("true", login.getHeader("x-return-tokens"))
        assertEquals("reader", org.json.JSONObject(login.body.readUtf8()).getString("username"))
        assertEquals("Bearer modern", server.takeRequest().getHeader("Authorization"))
        assertEquals("modern", app.vault().get(access))
        assertEquals("next", app.vault().get(refresh))
        assertFalse(app.needsSignIn())
    }

    @Test fun refreshPrefersModernTokensAndRetriesOnce() = withAccount { app, server ->
        app.vault().put(refresh, "previous")
        server.reply(401)
        server.reply(200, """{"user":{"token":"retired"},"accessToken":"modern","refreshToken":"next"}""")
        server.reply(200, """{"libraries":[]}""")
        app.audiobookshelfRepository().getLibraries().getOrThrow()
        assertEquals(3, server.requestCount)
        server.takeRequest()
        val exchange = server.takeRequest()
        assertEquals("/abs/auth/refresh", exchange.path)
        assertEquals("previous", exchange.getHeader("x-refresh-token"))
        assertEquals("Bearer modern", server.takeRequest().getHeader("Authorization"))
        assertEquals("next", app.vault().get(refresh))
        assertFalse(app.needsSignIn())
    }

    @Test fun rejectedTokenOnlyAccountNeedsSignIn() = withAccount(ConnectionAuthMode.TOKEN) { app, server ->
        server.reply(401)
        assertTrue(app.audiobookshelfRepository().getLibraries().isFailure)
        assertEquals(1, server.requestCount)
        assertTrue(app.needsSignIn())
    }

    @Test fun rejectedPasswordIsNotRetriedOnEveryRequest() = withAccount { app, server ->
        app.vault().put(password, "outdated")
        app.vault().put(CredentialVault.usernameKey("abs"), "reader")
        repeat(4) { server.reply(401) }
        repeat(2) { assertTrue(app.audiobookshelfRepository().getLibraries().isFailure) }
        assertEquals(3, server.requestCount)
        assertTrue(app.needsSignIn())
    }

    @Test fun forbiddenLibraryDoesNotTriggerLogin() = withAccount { app, server ->
        app.vault().put(password, "fixture")
        server.reply(403)
        assertTrue(app.audiobookshelfRepository().getLibraries().isFailure)
        assertEquals(1, server.requestCount)
        assertFalse(app.needsSignIn())
    }

    @Test fun expiredRefreshFallsBackToPasswordAndClearsExpiredRefresh() = withAccount { app, server ->
        app.vault().put(refresh, "expired")
        app.vault().put(password, "fixture")
        server.reply(401)
        server.reply(401)
        server.reply(200, """{"user":{"accessToken":"modern","token":"retired"}}""")
        server.reply(200, """{"libraries":[]}""")
        app.audiobookshelfRepository().getLibraries().getOrThrow()
        assertEquals(4, server.requestCount)
        assertEquals("modern", app.vault().get(access))
        assertNull(app.vault().get(refresh))
        assertFalse(app.needsSignIn())
    }

    @Test fun failedRefreshDoesNotSendAnOldPasswordForSso() = withAccount(ConnectionAuthMode.SSO) { app, server ->
        app.vault().put(refresh, "expired")
        app.vault().put(CredentialVault.usernameKey("abs"), "reader")
        app.vault().put(password, "stale")
        server.reply(401)
        server.reply(401)
        server.reply(401)
        assertTrue(app.audiobookshelfRepository().getLibraries().isFailure)
        assertEquals(2, server.requestCount)
        assertTrue(app.needsSignIn())
    }

    @Test fun transientRefreshFailureDoesNotInvalidateAccount() = withAccount { app, server ->
        app.vault().put(refresh, "previous")
        app.vault().put(CredentialVault.usernameKey("abs"), "reader")
        app.vault().put(password, "fixture")
        server.reply(401)
        server.reply(503)
        server.reply(503)
        assertTrue(app.audiobookshelfRepository().getLibraries().isFailure)
        assertEquals(2, server.requestCount)
        assertEquals("previous", app.vault().get(refresh))
        assertFalse(app.needsSignIn())
    }
}
