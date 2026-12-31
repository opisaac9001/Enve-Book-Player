package com.enve.app.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.enve.core.data.local.ProfilePreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

private const val REQUEST_KEY_PREFIX = "enve.roomDelivery.request."
private const val DESTINATION_KEY_PREFIX = "enve.roomDelivery.destination."

data class RoomDeliveryItem(val bookId: Int, val fileId: Int)

@Singleton
class RoomDeliveryStore(
    private val dataStore: DataStore<Preferences>,
    private val newKey: () -> String = { UUID.randomUUID().toString() },
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(ProfilePreferences.owner(context).enve)

    suspend fun requestKeys(
        connectionId: String,
        destinationId: Int,
        items: List<RoomDeliveryItem>,
    ): Map<RoomDeliveryItem, String> {
        val keys = mutableMapOf<RoomDeliveryItem, String>()
        dataStore.edit { preferences ->
            for (item in items) {
                val preference = requestKey(connectionId, destinationId, item)
                keys[item] = preferences[preference] ?: newKey().also { preferences[preference] = it }
            }
        }
        return keys
    }

    suspend fun settle(connectionId: String, destinationId: Int, items: List<RoomDeliveryItem>) {
        if (items.isEmpty()) return
        dataStore.edit { preferences ->
            for (item in items) preferences.remove(requestKey(connectionId, destinationId, item))
        }
    }

    suspend fun lastDestination(connectionId: String): Int? =
        dataStore.data.first()[destinationKey(connectionId)]

    suspend fun rememberDestination(connectionId: String, destinationId: Int) {
        dataStore.edit { it[destinationKey(connectionId)] = destinationId }
    }

    private fun requestKey(connectionId: String, destinationId: Int, item: RoomDeliveryItem) =
        stringPreferencesKey("$REQUEST_KEY_PREFIX$connectionId.$destinationId.${item.bookId}.${item.fileId}")

    private fun destinationKey(connectionId: String) = intPreferencesKey("$DESTINATION_KEY_PREFIX$connectionId")
}
