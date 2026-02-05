package com.bletalk.ui.group

import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.bletalk.BleTalkApp
import com.bletalk.ble.PeerInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class GroupUiState(
    val isHub: Boolean = false,
    val groupId: Int = 0,
    val members: List<PeerInfo> = emptyList(),
    val selfRiderId: Int = -1,
    val isConnecting: Boolean = false,
    val isReady: Boolean = false,
    val error: String? = null
)

class GroupViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as BleTalkApp
    private val groupManager = app.groupManager
    private val peerRegistry = app.peerRegistry
    private val hubElection = app.hubElection
    private val wifiDirectManager = app.wifiDirectManager
    private val bleGattServer = app.bleGattServer

    private val _state = MutableStateFlow(GroupUiState())
    val state: StateFlow<GroupUiState> = _state

    fun createGroup(selfName: String) {
        viewModelScope.launch {
            _state.update { it.copy(isConnecting = true) }

            hubElection.electSelfAsHub()
            groupManager.createGroup(selfName)

            _state.update {
                it.copy(
                    isHub = true,
                    groupId = groupManager.groupId.value,
                    selfRiderId = 0,
                    isConnecting = false
                )
            }

            // Create Wi-Fi Direct group
            val credentials = wifiDirectManager.createGroup()
            if (credentials != null) {
                bleGattServer.setWifiCredentials(credentials.first, credentials.second)
                _state.update { it.copy(isReady = true) }
            }

            // Observe members
            observeMembers()
        }
    }

    fun joinGroup(peerAddress: String, selfName: String) {
        viewModelScope.launch {
            _state.update { it.copy(isConnecting = true) }

            hubElection.setAsSpoke()
            val adapter = app.bluetoothManager.adapter ?: run {
                _state.update { it.copy(isConnecting = false, error = "Bluetooth not available") }
                return@launch
            }
            val device: BluetoothDevice = adapter.getRemoteDevice(peerAddress)

            val joined = groupManager.joinGroup(device, selfName)
            if (!joined) {
                _state.update { it.copy(isConnecting = false, error = "Failed to join group") }
                return@launch
            }

            val riderId = peerRegistry.selfRiderId.value
            _state.update {
                it.copy(
                    isHub = false,
                    selfRiderId = riderId,
                    isConnecting = false
                )
            }

            // Read Wi-Fi credentials and connect
            val creds = app.bleGattClient.readWifiCredentials()
            if (creds != null) {
                val connected = wifiDirectManager.connectToGroup(creds.first, creds.second)
                _state.update { it.copy(isReady = connected) }
            }

            observeMembers()
        }
    }

    private fun observeMembers() {
        viewModelScope.launch {
            peerRegistry.peers.collect { peers ->
                _state.update {
                    it.copy(members = peers.values.map { p -> p.info })
                }
            }
        }

        viewModelScope.launch {
            groupManager.memberJoined.collect { peer ->
                app.intercomStateMachine.dispatch(
                    com.bletalk.state.IntercomEvent.MemberJoined(peer.name)
                )
            }
        }

        viewModelScope.launch {
            groupManager.memberLeft.collect { peer ->
                app.intercomStateMachine.dispatch(
                    com.bletalk.state.IntercomEvent.MemberLeft(peer.name)
                )
            }
        }
    }

    fun leaveGroup() {
        groupManager.leaveGroup()
        wifiDirectManager.removeGroup()
        _state.value = GroupUiState()
    }
}
