package com.bletalk.hub

import android.util.Log
import com.bletalk.audio.AudioPlayer
import com.bletalk.audio.OpusCodec
import com.bletalk.wifi.AudioPacket
import com.bletalk.wifi.SocketManager
import com.bletalk.wifi.WifiDirectManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Hub audio forwarder: receives audio from all spokes,
 * forwards raw opus bytes to other spokes (no transcode),
 * decodes for hub's local playback.
 */
class AudioForwarder(
    private val audioPlayer: AudioPlayer,
    private val socketManager: SocketManager,
    private val peerRegistry: PeerRegistry
) {

    companion object {
        private const val TAG = "AudioForwarder"
    }

    private val scope = CoroutineScope(Dispatchers.IO)
    private var forwardJob: Job? = null

    // Per-sender decoder — only used for hub's local playback
    private val decoders = mutableMapOf<Int, OpusCodec>()

    fun start(hubRiderId: Int) {
        forwardJob = scope.launch {
            socketManager.udpSocket.incomingPackets.collect { packet ->
                handleIncomingPacket(packet, hubRiderId)
            }
        }
        Log.d(TAG, "Forwarder started")
    }

    private fun handleIncomingPacket(packet: AudioPacket, hubRiderId: Int) {
        val senderId = packet.senderId

        // Learn the sender's IP address from the packet
        packet.senderAddress?.let { addr ->
            peerRegistry.updatePeerAddress(senderId, addr)
        }

        // 1. Forward raw opus bytes to all other spokes (no decode/re-encode!)
        val allPeerIds = peerRegistry.getAllPeerIds()
        for (destId in allPeerIds) {
            if (destId == senderId || destId == hubRiderId) continue
            val destPeer = peerRegistry.peers.value[destId] ?: continue
            val destAddr = destPeer.address ?: continue
            // Non-blocking send
            scope.launch {
                socketManager.udpSocket.sendAudioPacket(
                    packet.data, senderId, destAddr, WifiDirectManager.UDP_PORT
                )
            }
        }

        // 2. Decode for hub's local playback
        val decoder = decoders.getOrPut(senderId) {
            OpusCodec().also { it.init() }
        }
        val pcm = decoder.decode(packet.data)
        audioPlayer.enqueue(packet.sequence, pcm)
    }

    /**
     * Send hub's own mic audio to all spokes.
     * Audio is already opus-encoded by AudioPipeline — forward raw bytes, no transcode.
     */
    fun handleHubMicFrame(encoded: ByteArray, hubRiderId: Int) {
        val allPeerIds = peerRegistry.getAllPeerIds()
        for (destId in allPeerIds) {
            if (destId == hubRiderId) continue
            val destPeer = peerRegistry.peers.value[destId] ?: continue
            val destAddr = destPeer.address ?: continue
            scope.launch {
                socketManager.udpSocket.sendAudioPacket(
                    encoded, hubRiderId, destAddr, WifiDirectManager.UDP_PORT
                )
            }
        }
    }

    /**
     * Mix multiple PCM frames together with clamping.
     */
    fun mixPcm(frames: List<ShortArray>): ShortArray {
        if (frames.isEmpty()) return ShortArray(OpusCodec.FRAME_SIZE)
        if (frames.size == 1) return frames[0].copyOf()

        val result = ShortArray(OpusCodec.FRAME_SIZE)
        for (i in result.indices) {
            var sum = 0
            for (frame in frames) {
                if (i < frame.size) {
                    sum += frame[i].toInt()
                }
            }
            result[i] = sum.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return result
    }

    fun stop() {
        forwardJob?.cancel()
        decoders.values.forEach { it.release() }
        decoders.clear()
        Log.d(TAG, "Forwarder stopped")
    }
}
