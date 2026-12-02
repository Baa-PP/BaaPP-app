package com.agrotech.oviapp.android.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Observa en tiempo real la conectividad del dispositivo para el indicador de estado (APP-24).
 */
object NetworkConnectivityMonitor {

    fun currentIsOnline(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        return currentIsOnline(cm)
    }

    fun observeIsOnline(context: Context): Flow<Boolean> = callbackFlow {
        val appContext = context.applicationContext
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm == null) {
            trySend(false)
            close()
            return@callbackFlow
        }

        trySend(currentIsOnline(cm))

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val online = runCatching {
                    isNetworkOnline(cm.getNetworkCapabilities(network)) || currentIsOnline(cm)
                }.getOrDefault(false)
                trySend(online)
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                trySend(isNetworkOnline(networkCapabilities))
            }

            override fun onLost(network: Network) {
                trySend(currentIsOnline(cm))
            }

            override fun onUnavailable() {
                trySend(currentIsOnline(cm))
            }
        }

        val registered = runCatching {
            cm.registerDefaultNetworkCallback(callback)
        }.isSuccess

        awaitClose {
            if (registered) {
                runCatching { cm.unregisterNetworkCallback(callback) }
            }
        }
    }.distinctUntilChanged()

    private fun currentIsOnline(cm: ConnectivityManager): Boolean =
        runCatching {
            val active = cm.activeNetwork ?: return@runCatching false
            isNetworkOnline(cm.getNetworkCapabilities(active))
        }.getOrDefault(false)

    internal fun isNetworkOnline(capabilities: NetworkCapabilities?): Boolean =
        capabilities != null &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}
