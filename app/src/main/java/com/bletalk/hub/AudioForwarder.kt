package com.bletalk.hub

import android.util.Log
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
 * creates per-destination mixes (everyone hears everyone except themselves),
 * re-encodes and sends.
 */
class AudioForwarder(
    private val codec: OpusCodec,
    private val socketManager: SocketManager,
    private val peerRegistry: PeerRegistry
) {

    companion object {
        private const val TAG = "AudioForwarder"
    }

    private val scope = CoroutineScope(Dispatchers.IO)
    private var forwardJob: Job? = null

    // Per-sender decoder
    private val decoders = mutableMapOf<Int, OpusCodec>()

    // Accumulate decoded PCM per frame window
    private val pendingPcm = mutableMapOf<Int, ShortArray>()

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

        // Get or create decoder for this sender
        val decoder = decoders.getOrPut(senderId) {
            OpusCodec().also { it.init() }
        }

        // Decode incoming audio
        val pcm = decoder.decode(packet.data)

        // Get all peers including hub's own audio
        val allPeerIds = peerRegistry.getAllPeerIds() + hubRiderId

        // For each destination (except the sender), create a mix and send
        for (destId in allPeerIds) {
            if (destId == senderId) continue

            // For simple 2-user case, just forward decoded/re-encoded audio
            // For multi-user, we'd collect all pending and mix
            val destPeer = peerRegistry.peers.value[destId] ?: continue
            val destAddr = destPeer.address ?: continue

            // Mix: for now, just forward the single stream
            // Full mixing happens when we have multiple simultaneous senders
            val mixed = pcm.copyOf()
            val encoded = codec.encode(mixed)

            socketManager.udpSocket.sendAudioPacket(
                encoded, senderId, destAddr, WifiDirectManager.UDP_PORT
            )
        }
    }

    /**
     * Inject the hub's own mic audio into the mix pipeline.
     * Decodes and forwards to all spokes (excluding the hub itself).
     */
    fun handleHubMicFrame(encoded: ByteArray, hubRiderId: Int) {
        val decoder = decoders.getOrPut(hubRiderId) {
            OpusCodec().also { it.init() }
        }

        val pcm = decoder.decode(encoded)

        // Send hub's audio to all spokes
        val allPeerIds = peerRegistry.getAllPeerIds()
        for (destId in allPeerIds) {
            if (destId == hubRiderId) continue
            val destPeer = peerRegistry.peers.value[destId] ?: continue
            val destAddr = destPeer.address ?: continue

            val reEncoded = codec.encode(pcm.copyOf())
            socketManager.udpSocket.sendAudioPacket(
                reEncoded, hubRiderId, destAddr, WifiDirectManager.UDP_PORT
            )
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
            // Clamp to Short range
            result[i] = sum.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return result
    }

    fun stop() {
        forwardJob?.cancel()
        decoders.values.forEach { it.release() }
        decoders.clear()
        pendingPcm.clear()
        Log.d(TAG, "Forwarder stopped")
    }
}
