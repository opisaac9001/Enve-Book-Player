package com.enve.app.data.hardcover

import android.content.Context
import android.content.SharedPreferences
import com.enve.core.data.local.DEFAULT_ADULT_PROFILE_ID
import com.enve.core.data.local.ProfileStorageLocations
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

private const val KEY_SETTINGS = "settings"
private const val KEY_REJECTED = "rejected"
private const val HISTORY_PREFIX = "history."

@Singleton
class HardcoverReconciliationStore internal constructor(private val prefs: SharedPreferences) {
    @Inject
    constructor(@ApplicationContext context: Context, locations: ProfileStorageLocations) : this(
        context.getSharedPreferences(
            if (locations.profileId == DEFAULT_ADULT_PROFILE_ID) "hardcover_reconciliation"
            else "hardcover_reconciliation_${locations.profileId}",
            Context.MODE_PRIVATE,
        ),
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val historySerializer = ListSerializer(HardcoverReconciliationRecord.serializer())

    @Synchronized
    fun settings(accountKey: String): HardcoverReconciliationSettings =
        prefs.getString("$KEY_SETTINGS.$accountKey", null)
            ?.let { runCatching { json.decodeFromString(HardcoverReconciliationSettings.serializer(), it) }.getOrNull() }
            ?: HardcoverReconciliationSettings()

    @Synchronized
    fun saveSettings(accountKey: String, settings: HardcoverReconciliationSettings) {
        prefs.edit().putString("$KEY_SETTINGS.$accountKey", json.encodeToString(HardcoverReconciliationSettings.serializer(), settings)).apply()
    }

    @Synchronized
    fun rejected(accountKey: String): Set<String> = prefs.getStringSet("$KEY_REJECTED.$accountKey", null).orEmpty().toSet()

    @Synchronized
    fun reject(accountKey: String, token: String): Set<String> = updateRejected(accountKey) { it + token }

    @Synchronized
    fun restore(accountKey: String, token: String): Set<String> = updateRejected(accountKey) { it - token }

    @Synchronized
    fun history(accountKey: String): List<HardcoverReconciliationRecord> =
        prefs.getString(HISTORY_PREFIX + accountKey, null)
            ?.let { runCatching { json.decodeFromString(historySerializer, it) }.getOrNull() }
            .orEmpty()

    @Synchronized
    fun record(accountKey: String, updates: List<HardcoverReconciliationRecord>): List<HardcoverReconciliationRecord> {
        val merged = hardcoverHistory(history(accountKey), updates)
        prefs.edit().putString(HISTORY_PREFIX + accountKey, json.encodeToString(historySerializer, merged)).commit()
        return merged
    }

    private fun updateRejected(accountKey: String, transform: (Set<String>) -> Set<String>): Set<String> {
        val updated = transform(rejected(accountKey))
        prefs.edit().putStringSet("$KEY_REJECTED.$accountKey", updated).commit()
        return updated
    }
}
