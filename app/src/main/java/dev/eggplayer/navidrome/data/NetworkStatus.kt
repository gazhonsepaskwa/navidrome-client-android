package dev.eggplayer.navidrome.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class NetworkStatus(context: Context) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private val _connected = MutableStateFlow(manager.activeNetwork != null)
    val connected = _connected.asStateFlow()

    init {
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                _connected.value = true
            }

            override fun onLost(network: Network) {
                _connected.value = manager.activeNetwork?.let { it != network } == true
            }
        })
    }
}
