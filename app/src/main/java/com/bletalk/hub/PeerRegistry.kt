package com.bletalk.hub

import com.bletalk.ble.PeerInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger

data class ConnectedPeer(
    val info: PeerInfo,
    val address: InetAddress? = null,
    val lastKeepAlive: Long = System.currentTimeMillis()
)

class PeerRegistry {

    private val _peers = MutableStateFlow<Map<Int, ConnectedPeer>>(emptyMap())
    val peers: StateFlow<Map<Int, ConnectedPeer>> = _peers

    private val _selfRiderId = MutableStateFlow(-1)
    val selfRiderId: StateFlow<Int> = _selfRiderId

    private val nextRiderId = AtomicInteger(1)

    fun setSelfRiderId(id: Int) {
        _selfRiderId.value = id
    }

    fun addPeer(peer: PeerInfo): Int {
        val riderId = if (peer.riderId >= 0) peer.riderId else nextRiderId.getAndIncrement()
        val updated = peer.copy(riderId = riderId)
        _peers.update { it + (riderId to ConnectedPeer(info = updated)) }
        return riderId
    }

    fun removePeer(riderId: Int) {
        _peers.update { it - riderId }
    }

    fun updatePeerAddress(riderId: Int, address: InetAddress) {
        _peers.update { map ->
            val existing = map[riderId] ?: return@update map
            map + (riderId to existing.copy(address = address))
        }
    }

    fun updateKeepAlive(riderId: Int) {
        _peers.update { map ->
            val existing = map[riderId] ?: return@update map
            map + (riderId to existing.copy(lastKeepAlive = System.currentTimeMillis()))
        }
    }

    fun getPeerByAddress(address: InetAddress): ConnectedPeer? {
        return _peers.value.values.find { it.address == address }
    }

    fun getAllPeerIds(): List<Int> {
        return _peers.value.keys.toList()
    }

    fun clear() {
        _peers.value = emptyMap()
        nextRiderId.set(1)
    }
}
