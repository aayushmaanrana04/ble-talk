package com.bletalk.audio

import android.util.Log
import com.bletalk.hub.AudioForwarder
import com.bletalk.wifi.SocketManager
import com.bletalk.wifi.TcpAudioChunk
import com.bletalk.wifi.WifiDirectManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.net.InetAddress

class AudioPipeline(
    private val capturer: AudioCapturer,
    private val player: AudioPlayer,
    private val codec: OpusCodec,
    private val socketManager: SocketManager
) {

    companion object {
        private const val TAG = "AudioPipeline"
    }

    private val scope = CoroutineScope(Dispatchers.IO)
    private var captureJob: Job? = null
    private var receiveJob: Job? = null
    private var pttFrames = mutableListOf<ByteArray>()

    var audioForwarder: AudioForwarder? = null

    @Volatile
    var isHub = false

    @Volatile
    var selfRiderId = 0

    @Volatile
    var hubAddress: InetAddress? = null

    enum class Mode { LIVE, DELAYED }

    @Volatile
    var mode: Mode = Mode.LIVE

    @Volatile
    var isRecordingPtt = false

    fun startLive() {
        mode = Mode.LIVE
        codec.init()
        capturer.start()
        player.start()

        // Capture → encode → send via UDP
        captureJob = scope.launch {
            capturer.captureLoop()
        }

        scope.launch {
            capturer.frames.collect { pcm ->
                val encoded = codec.encode(pcm)
                if (isHub) {
                    audioForwarder?.handleHubMicFrame(encoded, selfRiderId)
                } else {
                    // Spoke: send to hub
                    hubAddress?.let { addr ->
                        socketManager.udpSocket.sendAudioPacket(
                            encoded, selfRiderId, addr, WifiDirectManager.UDP_PORT
                        )
                    }
                }
            }
        }

        // Receive → decode → play (spoke only; hub playback is handled by AudioForwarder)
        if (!isHub) {
            receiveJob = scope.launch {
                socketManager.udpSocket.incomingPackets.collect { packet ->
                    if (packet.senderId != selfRiderId) {
                        val pcm = codec.decode(packet.data)
                        player.enqueue(packet.sequence, pcm)
                    }
                }
            }
        }

        Log.d(TAG, "Live pipeline started (hub=$isHub, id=$selfRiderId)")
    }

    fun startDelayed() {
        mode = Mode.DELAYED
        codec.init()
        capturer.start()
        player.start()

        // Capture loop (frames buffered during PTT recording)
        captureJob = scope.launch {
            capturer.captureLoop()
        }

        scope.launch {
            capturer.frames.collect { pcm ->
                if (isRecordingPtt) {
                    val encoded = codec.encode(pcm)
                    pttFrames.add(encoded)
                }
            }
        }

        // Receive TCP chunks → decode → play
        receiveJob = scope.launch {
            socketManager.tcpSocket.incomingChunks.collect { chunk ->
                if (chunk.senderId != selfRiderId) {
                    for (frame in chunk.opusFrames) {
                        val pcm = codec.decode(frame)
                        player.playImmediate(pcm)
                    }
                }
            }
        }

        Log.d(TAG, "Delayed pipeline started (hub=$isHub, id=$selfRiderId)")
    }

    fun startPttRecording() {
        pttFrames.clear()
        isRecordingPtt = true
        Log.d(TAG, "PTT recording started")
    }

    fun stopPttRecording() {
        isRecordingPtt = false
        val frames = pttFrames.toList()
        pttFrames.clear()
        Log.d(TAG, "PTT recording stopped: ${frames.size} frames")

        // Send as TCP chunk
        val chunk = TcpAudioChunk(
            senderId = selfRiderId,
            timestamp = (System.currentTimeMillis() / 1000).toInt(),
            opusFrames = frames
        )

        scope.launch {
            if (isHub) {
                // Hub forwards to all spokes
                socketManager.tcpSocket.sendToAllClients(chunk, excludeRiderId = selfRiderId)
            } else {
                socketManager.tcpSocket.sendToServer(chunk)
            }
        }
    }

    fun switchToLive() {
        stop()
        startLive()
    }

    fun switchToDelayed() {
        stop()
        startDelayed()
    }

    fun stop() {
        captureJob?.cancel()
        receiveJob?.cancel()
        capturer.stop()
        player.stop()
        codec.release()
        pttFrames.clear()
        isRecordingPtt = false
        Log.d(TAG, "Pipeline stopped")
    }
}
