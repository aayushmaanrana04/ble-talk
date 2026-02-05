package com.bletalk.ble

import android.bluetooth.BluetoothDevice
import android.util.Log
import com.bletalk.hub.PeerRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class GroupManager(
    private val gattServer: BleGattServer,
    private val gattClient: BleGattClient,
    private val peerRegistry: PeerRegistry,
    private val bleAdvertiser: BleAdvertiser
) {

    companion object {
        private const val TAG = "GroupManager"
        private const val KEEPALIVE_INTERVAL_MS = 5_000L
        private const val KEEPALIVE_TIMEOUT_MS = 15_000L
    }

    private val scope = CoroutineScope(Dispatchers.IO)

    private val _isHub = MutableStateFlow(false)
    val isHub: StateFlow<Boolean> = _isHub

    private val _groupId = MutableStateFlow(0)
    val groupId: StateFlow<Int> = _groupId

    private val _memberJoined = MutableSharedFlow<PeerInfo>(extraBufferCapacity = 16)
    val memberJoined: SharedFlow<PeerInfo> = _memberJoined

    private val _memberLeft = MutableSharedFlow<PeerInfo>(extraBufferCapacity = 16)
    val memberLeft: SharedFlow<PeerInfo> = _memberLeft

    private var keepAliveJob: Job? = null
    private var monitorJob: Job? = null

    fun createGroup(selfName: String) {
        _isHub.value = true
        _groupId.value = (System.currentTimeMillis() % 65535).toInt()

        // Hub is rider 0
        peerRegistry.setSelfRiderId(0)
        peerRegistry.addPeer(PeerInfo(
            name = selfName,
            riderId = 0,
            groupId = _groupId.value
        ))

        // Start GATT server
        gattServer.start()

        // Listen for joins
        scope.launch {
            gattServer.joinEvents.collect { peer ->
                _memberJoined.emit(peer)
            }
        }

        // Start keepalive monitor (hub side)
        startKeepAliveMonitor()

        // Update advertising with group info
        bleAdvertiser.startAdvertising(PeerInfo(
            name = selfName,
            riderId = 0,
            groupId = _groupId.value
        ))

        Log.d(TAG, "Group created: ${_groupId.value}")
    }

    suspend fun joinGroup(hubDevice: BluetoothDevice, selfName: String): Boolean {
        _isHub.value = false

        val connected = gattClient.connect(hubDevice)
        if (!connected) {
            Log.e(TAG, "Failed to connect to hub GATT")
            return false
        }

        // 1. Subscribe to member list BEFORE sending join (so we don't miss the notification)
        gattClient.subscribeToMemberList()
        // Give the descriptor write time to complete
        delay(500)

        // 2. Send join request
        val riderId = gattClient.sendJoinRequest(selfName)
        if (riderId < 0) {
            Log.e(TAG, "Join request failed")
            gattClient.disconnect()
            return false
        }

        peerRegistry.setSelfRiderId(riderId)

        // 3. Add self to local peer registry
        peerRegistry.addPeer(PeerInfo(
            name = selfName,
            riderId = riderId
        ))

        Log.d(TAG, "Joined group as rider $riderId")

        // 4. Read current member list from hub to get existing members
        val currentMembers = gattClient.readGroupInfo()
        for (member in currentMembers) {
            if (member.riderId != riderId) {
                peerRegistry.addPeer(member)
            }
        }
        Log.d(TAG, "Read ${currentMembers.size} existing members from hub")

        // 5. Listen for future member updates
        scope.launch {
            gattClient.memberList.collect { members ->
                for (member in members) {
                    if (member.riderId != riderId) {
                        peerRegistry.addPeer(member)
                    }
                }
            }
        }

        // 6. Start keepalive (spoke side) — after all GATT setup is done
        startKeepAlive(riderId)

        // 7. Listen for disconnection
        scope.launch {
            gattClient.disconnected.collect {
                Log.w(TAG, "Disconnected from hub")
            }
        }

        return true
    }

    fun leaveGroup() {
        if (_isHub.value) {
            gattServer.stop()
        } else {
            gattClient.disconnect()
        }
        keepAliveJob?.cancel()
        monitorJob?.cancel()
        peerRegistry.clear()
        _isHub.value = false
        _groupId.value = 0
    }

    private fun startKeepAlive(riderId: Int) {
        keepAliveJob?.cancel()
        keepAliveJob = scope.launch {
            while (true) {
                delay(KEEPALIVE_INTERVAL_MS)
                try {
                    gattClient.sendKeepAlive(riderId)
                    Log.v(TAG, "Keepalive sent for rider $riderId")
                } catch (e: Exception) {
                    Log.w(TAG, "Keepalive send failed: ${e.message}")
                }
            }
        }
    }

    private fun startKeepAliveMonitor() {
        monitorJob?.cancel()
        monitorJob = scope.launch {
            while (true) {
                delay(KEEPALIVE_INTERVAL_MS)
                val now = System.currentTimeMillis()
                val peers = peerRegistry.peers.value
                for ((riderId, peer) in peers) {
                    if (riderId == peerRegistry.selfRiderId.value) continue // Skip self
                    if (now - peer.lastKeepAlive > KEEPALIVE_TIMEOUT_MS) {
                        Log.w(TAG, "Rider $riderId timed out (last keepalive ${now - peer.lastKeepAlive}ms ago)")
                        peerRegistry.removePeer(riderId)
                        _memberLeft.emit(peer.info)
                        gattServer.notifyMemberListChanged()
                    }
                }
            }
        }
    }
}
