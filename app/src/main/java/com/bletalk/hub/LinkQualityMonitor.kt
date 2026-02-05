package com.bletalk.hub

import android.util.Log
import com.bletalk.wifi.SocketManager
import com.bletalk.wifi.WifiDirectManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.net.InetAddress

data class LinkQuality(
    val rttP90Ms: Int = 0,
    val packetLossPercent: Float = 0f,
    val lastUpdateMs: Long = 0
)

class LinkQualityMonitor(private val socketManager: SocketManager) {

    companion object {
        private const val TAG = "LinkQualityMonitor"
        const val PING_INTERVAL_MS = 500L
        const val RTT_WINDOW_SIZE = 10
        const val SEQ_WINDOW_SIZE = 100
    }

    private val scope = CoroutineScope(Dispatchers.IO)
    private var pingJob: Job? = null
    private var collectJob: Job? = null

    private val _quality = MutableStateFlow(LinkQuality())
    val quality: StateFlow<LinkQuality> = _quality

    private val rttHistory = ArrayDeque<Int>(RTT_WINDOW_SIZE)
    private var lastSeenSeq = -1
    private var expectedPackets = 0
    private var receivedPackets = 0

    var selfRiderId = 0
    var targetAddress: InetAddress? = null

    fun start() {
        // Send pings
        pingJob = scope.launch {
            while (true) {
                targetAddress?.let { addr ->
                    socketManager.udpSocket.sendPing(addr, WifiDirectManager.UDP_PORT, selfRiderId)
                    expectedPackets++
                }
                delay(PING_INTERVAL_MS)
            }
        }

        // Collect pong responses
        collectJob = scope.launch {
            socketManager.udpSocket.pingResponses.collect { response ->
                receivedPackets++

                // Update RTT history
                synchronized(rttHistory) {
                    if (rttHistory.size >= RTT_WINDOW_SIZE) {
                        rttHistory.removeFirst()
                    }
                    rttHistory.addLast(response.rttMs)
                }

                // Calculate P90 RTT
                val sortedRtt = synchronized(rttHistory) { rttHistory.sorted() }
                val p90Index = (sortedRtt.size * 0.9).toInt().coerceIn(0, sortedRtt.lastIndex)
                val rttP90 = sortedRtt[p90Index]

                // Calculate packet loss
                val loss = if (expectedPackets > 0) {
                    val windowExpected = minOf(expectedPackets, SEQ_WINDOW_SIZE)
                    val windowReceived = minOf(receivedPackets, SEQ_WINDOW_SIZE)
                    ((windowExpected - windowReceived).toFloat() / windowExpected * 100f)
                        .coerceIn(0f, 100f)
                } else 0f

                _quality.value = LinkQuality(
                    rttP90Ms = rttP90,
                    packetLossPercent = loss,
                    lastUpdateMs = System.currentTimeMillis()
                )
            }
        }

        Log.d(TAG, "Link quality monitoring started")
    }

    fun stop() {
        pingJob?.cancel()
        collectJob?.cancel()
        rttHistory.clear()
        expectedPackets = 0
        receivedPackets = 0
        _quality.value = LinkQuality()
        Log.d(TAG, "Link quality monitoring stopped")
    }

    fun reset() {
        rttHistory.clear()
        expectedPackets = 0
        receivedPackets = 0
    }
}
