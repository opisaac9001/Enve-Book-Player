package com.enve.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class NetworkStateProvider @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val cm get() = context.getSystemService(ConnectivityManager::class.java)

    fun hasActiveNetwork(): Boolean = activeCapabilities() != null

    @Suppress("DEPRECATION")
    private fun activeCapabilities(): NetworkCapabilities? {
        val manager = cm ?: return null
        val active = manager.getNetworkCapabilities(manager.activeNetwork) ?: return null
        if (!active.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return active
        val hasTransport = manager.allNetworks.any { network ->
            manager.getNetworkCapabilities(network)?.let { capabilities ->
                !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            } == true
        }
        return active.takeIf { hasTransport }
    }

    fun canDownload(allowCellular: Boolean): Boolean {
        val caps = activeCapabilities() ?: return false
        return allowCellular || caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    fun downloadAvailability(allowCellular: Boolean): Flow<Boolean> = callbackFlow {
        val manager = cm ?: run {
            trySend(false)
            close()
            return@callbackFlow
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                trySend(canDownload(allowCellular))
            }

            override fun onLost(network: Network) {
                trySend(false)
            }
        }
        manager.registerDefaultNetworkCallback(callback)
        trySend(canDownload(allowCellular))
        awaitClose { manager.unregisterNetworkCallback(callback) }
    }.distinctUntilChanged()
}
