package com.bletalk.ui.discovery

import android.app.Application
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
    val isAdvertising: Boolean = false,
    val peers: Map<String, PeerInfo> = emptyMap(),
    val deviceName: String = "Rider",
    val permissionsGranted: Boolean = false
)

class DiscoveryViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as BleTalkApp
    private val bleScanner = app.bleScanner
    private val bleAdvertiser = app.bleAdvertiser

    private val _state = MutableStateFlow(DiscoveryUiState())
    val state: StateFlow<DiscoveryUiState> = _state

    private var scanJob: Job? = null
    private var peerTimeoutJob: Job? = null

    fun onPermissionsGranted() {
        _state.update { it.copy(permissionsGranted = true) }
        startDiscovery()
    }

    fun setDeviceName(name: String) {
        _state.update { it.copy(deviceName = name) }
    }

    fun startDiscovery() {
        if (!_state.value.permissionsGranted) return

        // Start advertising
        val selfInfo = PeerInfo(
            name = _state.value.deviceName,
            riderId = 0,
            groupId = 0
        )
        bleAdvertiser.startAdvertising(selfInfo)

        // Start scanning
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            bleScanner.scan().collect { peer ->
                _state.update { state ->
                    state.copy(peers = state.peers + (peer.address to peer))
                }
            }
        }

        // Start peer timeout cleanup (remove peers not seen in 10s)
        peerTimeoutJob?.cancel()
        peerTimeoutJob = viewModelScope.launch {
            while (true) {
                delay(5000)
                // For POC, we keep all seen peers
            }
        }

        viewModelScope.launch {
            bleScanner.isScanning.collect { scanning ->
                _state.update { it.copy(isScanning = scanning) }
            }
        }
        viewModelScope.launch {
            bleAdvertiser.isAdvertising.collect { advertising ->
                _state.update { it.copy(isAdvertising = advertising) }
            }
        }
    }

    fun stopDiscovery() {
        scanJob?.cancel()
        scanJob = null
        peerTimeoutJob?.cancel()
        peerTimeoutJob = null
        bleAdvertiser.stopAdvertising()
    }

    override fun onCleared() {
        super.onCleared()
        stopDiscovery()
    }
}
