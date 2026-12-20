package com.enve.app.data.backup

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.enve.core.data.local.ProfilePreferences
import com.enve.engine.backup.WebDavBackupStatus
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID
import javax.inject.Inject

private val ACTIVITY_SYNC = booleanPreferencesKey("enve.webdav.activity.v1")
private val CONNECTION = stringPreferencesKey("enve.webdav.backup.connection.v1")
private val AUTOMATIC = booleanPreferencesKey("enve.webdav.backup.automatic.v1")
private val DEVICE = stringPreferencesKey("enve.webdav.backup.device.v1")
private val LAST_SUCCESS = longPreferencesKey("enve.webdav.backup.lastSuccess.v1")
private val LAST_ATTEMPT_DAY = stringPreferencesKey("enve.webdav.backup.lastAttemptDay.v1")
private val LAST_FAILED = booleanPreferencesKey("enve.webdav.backup.lastFailed.v1")

class WebDavSettingsBackupStore internal constructor(private val preferences: DataStore<Preferences>) {
    @Inject constructor(@ApplicationContext context: Context) : this(ProfilePreferences.owner(context).enve)

    val activitySync: Flow<Boolean> = preferences.data.map { it[ACTIVITY_SYNC] == true }

    fun status(hasPassphrase: () -> Boolean): Flow<WebDavBackupStatus> = preferences.data.map {
        WebDavBackupStatus(
            destinationId = it[CONNECTION],
            automatic = it[AUTOMATIC] == true,
            hasPassphrase = hasPassphrase(),
            lastBackupAtMillis = it[LAST_SUCCESS],
            lastAttemptFailed = it[LAST_FAILED] == true,
        )
    }

    suspend fun connectionId(): String? = preferences.data.first()[CONNECTION]

    suspend fun automatic(): Boolean = preferences.data.first()[AUTOMATIC] == true

    suspend fun lastAttemptDay(): String? = preferences.data.first()[LAST_ATTEMPT_DAY]

    suspend fun setActivitySync(enabled: Boolean) {
        preferences.edit { it[ACTIVITY_SYNC] = enabled }
    }

    suspend fun configure(connectionId: String, automatic: Boolean) {
        preferences.edit {
            if (it[CONNECTION] != connectionId) {
                it.remove(LAST_ATTEMPT_DAY)
                it.remove(LAST_FAILED)
            }
            it[CONNECTION] = connectionId
            it[AUTOMATIC] = automatic
        }
    }

    suspend fun forget() {
        preferences.edit {
            it.remove(CONNECTION)
            it.remove(AUTOMATIC)
            it.remove(LAST_ATTEMPT_DAY)
            it.remove(LAST_FAILED)
        }
    }

    suspend fun deviceId(): String {
        var id = ""
        preferences.edit { prefs ->
            id = prefs[DEVICE] ?: UUID.randomUUID().toString().replace("-", "").take(12).also { prefs[DEVICE] = it }
        }
        return id
    }

    suspend fun recordAttempt(day: String) {
        preferences.edit { it[LAST_ATTEMPT_DAY] = day }
    }

    suspend fun recordResult(succeededAtMillis: Long?) {
        preferences.edit {
            it[LAST_FAILED] = succeededAtMillis == null
            if (succeededAtMillis != null) it[LAST_SUCCESS] = succeededAtMillis
        }
    }
}
