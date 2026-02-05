package com.bletalk.wifi

import android.content.Context
import android.content.IntentFilter
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress

class WifiDirectManager(
    private val context: Context,
    private val wifiP2pManager: WifiP2pManager
) {

    companion object {
        private const val TAG = "WifiDirectManager"
        const val UDP_PORT = 5000
        const val TCP_PORT = 5001
        const val HUB_IP = "192.168.49.1"
    }

    private val channel: WifiP2pManager.Channel =
        wifiP2pManager.initialize(context, context.mainLooper, null)

    private var broadcastReceiver: WifiDirectBroadcastReceiver? = null

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected

    private val _isGroupOwner = MutableStateFlow(false)
    val isGroupOwner: StateFlow<Boolean> = _isGroupOwner

    private val _groupInfo = MutableStateFlow<WifiP2pGroup?>(null)
    val groupInfo: StateFlow<WifiP2pGroup?> = _groupInfo

    private val _connectionInfo = MutableStateFlow<WifiP2pInfo?>(null)
    val connectionInfo: StateFlow<WifiP2pInfo?> = _connectionInfo

    fun registerReceiver() {
        broadcastReceiver = WifiDirectBroadcastReceiver(
            manager = wifiP2pManager,
            channel = channel,
            onStateChanged = { enabled ->
                Log.d(TAG, "P2P enabled: $enabled")
            },
            onConnectionChanged = { connected ->
                _isConnected.value = connected
                if (connected) {
                    requestConnectionInfo()
                    requestGroupInfo()
                }
            },
            onPeersChanged = {}
        )

        val intentFilter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
        }
        context.registerReceiver(broadcastReceiver, intentFilter)
    }

    fun unregisterReceiver() {
        broadcastReceiver?.let {
            try {
                context.unregisterReceiver(it)
            } catch (_: Exception) {}
            broadcastReceiver = null
        }
    }

    suspend fun createGroup(): Pair<String, String>? {
        val deferred = CompletableDeferred<Boolean>()

        wifiP2pManager.createGroup(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                Log.d(TAG, "Group created")
                _isGroupOwner.value = true
                deferred.complete(true)
            }

            override fun onFailure(reason: Int) {
                Log.e(TAG, "Create group failed: $reason")
                deferred.complete(false)
            }
        })

        val success = withTimeoutOrNull(10_000) { deferred.await() } ?: false
        if (!success) return null

        // Wait for group info
        var retries = 10
        while (retries > 0) {
            val info = requestGroupInfoAsync()
            if (info != null && info.networkName.isNotEmpty()) {
                _groupInfo.value = info
                val ssid = info.networkName
                val passphrase = info.passphrase
                Log.d(TAG, "Group SSID: $ssid")
                return ssid to passphrase
            }
            kotlinx.coroutines.delay(500)
            retries--
        }
        return null
    }

    suspend fun connectToGroup(ssid: String, passphrase: String): Boolean {
        val config = WifiP2pConfig.Builder()
            .setNetworkName(ssid)
            .setPassphrase(passphrase)
            .build()

        val deferred = CompletableDeferred<Boolean>()
        wifiP2pManager.connect(channel, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                Log.d(TAG, "P2P connect to group initiated: $ssid")
                deferred.complete(true)
            }

            override fun onFailure(reason: Int) {
                Log.e(TAG, "P2P connect to group failed: $reason")
                deferred.complete(false)
            }
        })

        return withTimeoutOrNull(15_000) { deferred.await() } ?: false
    }

    fun getHubAddress(): InetAddress {
        return InetAddress.getByName(HUB_IP)
    }

    fun removeGroup() {
        wifiP2pManager.removeGroup(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                Log.d(TAG, "Group removed")
                _isGroupOwner.value = false
                _isConnected.value = false
                _groupInfo.value = null
            }

            override fun onFailure(reason: Int) {
                Log.e(TAG, "Remove group failed: $reason")
            }
        })
    }

    private fun requestConnectionInfo() {
        wifiP2pManager.requestConnectionInfo(channel) { info ->
            _connectionInfo.value = info
            Log.d(TAG, "Connection info: groupOwner=${info?.isGroupOwner}, address=${info?.groupOwnerAddress}")
        }
    }

    private fun requestGroupInfo() {
        wifiP2pManager.requestGroupInfo(channel) { group ->
            _groupInfo.value = group
        }
    }

    private suspend fun requestGroupInfoAsync(): WifiP2pGroup? {
        val deferred = CompletableDeferred<WifiP2pGroup?>()
        wifiP2pManager.requestGroupInfo(channel) { group ->
            deferred.complete(group)
        }
        return withTimeoutOrNull(5000) { deferred.await() }
    }
}
