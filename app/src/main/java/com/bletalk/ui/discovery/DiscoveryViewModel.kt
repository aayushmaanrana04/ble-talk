package com.bletalk.ui.discovery

import android.app.Application
import android.bluetooth.BluetoothManager
import android.content.Context
import android.net.wifi.WifiManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.bletalk.BleTalkApp
import com.bletalk.ble.PeerInfo
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DiscoveryUiState(
    val isScanning: Boolean = false,
    val peers: Map<String, PeerInfo> = emptyMap(),
    val deviceName: String = "",
    val nameSet: Boolean = false,
    val showNameDialog: Boolean = false,
    val permissionsGranted: Boolean = false,
    val bluetoothEnabled: Boolean = false,
    val wifiEnabled: Boolean = false
)

class DiscoveryViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val PREFS_NAME = "ble_talk_prefs"
        private const val KEY_USERNAME = "username"
    }

    private val app = application as BleTalkApp
    private val bleScanner = app.bleScanner
    private val bluetoothManager = application.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val wifiManager = application.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val prefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(DiscoveryUiState())
    val state: StateFlow<DiscoveryUiState> = _state

    private var scanJob: Job? = null
    private var statusJob: Job? = null

    init {
        val saved = prefs.getString(KEY_USERNAME, null)
        if (saved.isNullOrBlank()) {
            _state.update { it.copy(showNameDialog = true) }
        } else {
            _state.update { it.copy(deviceName = saved, nameSet = true) }
        }
        updateConnectivityStatus()
        startStatusMonitor()
    }

    fun onPermissionsGranted() {
        _state.update { it.copy(permissionsGranted = true) }
        updateConnectivityStatus()
        viewModelScope.launch {
            bleScanner.isScanning.collect { scanning ->
                _state.update { it.copy(isScanning = scanning) }
            }
        }
    }

    fun saveName(name: String) {
        val trimmed = name.trim()
        if (trimmed.isBlank()) return
        prefs.edit().putString(KEY_USERNAME, trimmed).apply()
        _state.update { it.copy(deviceName = trimmed, nameSet = true, showNameDialog = false) }
    }

    fun showChangeNameDialog() {
        _state.update { it.copy(showNameDialog = true) }
    }

    fun dismissNameDialog() {
        if (_state.value.nameSet) {
            _state.update { it.copy(showNameDialog = false) }
        }
    }

    fun searchForGroups() {
        if (!_state.value.permissionsGranted) return

        _state.update { it.copy(peers = emptyMap()) }

        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            bleScanner.scan().collect { peer ->
                // Only show HUBs with active groups (groupId > 0)
                if (peer.groupId > 0) {
                    _state.update { state ->
                        state.copy(peers = state.peers + (peer.address to peer))
                    }
                }
            }
        }
    }

    fun stopSearching() {
        scanJob?.cancel()
        scanJob = null
        _state.update { it.copy(peers = emptyMap(), isScanning = false) }
    }

    private fun updateConnectivityStatus() {
        val btEnabled = bluetoothManager.adapter?.isEnabled == true
        val wifiEnabled = wifiManager.isWifiEnabled
        _state.update { it.copy(bluetoothEnabled = btEnabled, wifiEnabled = wifiEnabled) }
    }

    private fun startStatusMonitor() {
        statusJob?.cancel()
        statusJob = viewModelScope.launch {
            while (true) {
                delay(2000)
                updateConnectivityStatus()
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        stopSearching()
        statusJob?.cancel()
    }
}
