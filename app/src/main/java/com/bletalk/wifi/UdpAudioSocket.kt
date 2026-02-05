package com.bletalk.wifi

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * UDP audio transport with 12-byte header.
 *
 * Header format:
 * [0]     version (1 byte): 0x01
 * [1]     type (1 byte): 0x01=audio, 0x02=ping, 0x03=pong
 * [2-3]   sequence (2 bytes, LE)
 * [4-7]   timestamp (4 bytes, LE, ms)
 * [8]     senderID (1 byte)
 * [9]     frameCount (1 byte)
 * [10-11] payloadLen (2 bytes, LE)
 * [12..]  payload (opus data)
 */
class UdpAudioSocket {

    companion object {
        private const val TAG = "UdpAudioSocket"
        const val HEADER_SIZE = 12
        const val MAX_PACKET_SIZE = 512
        const val VERSION: Byte = 0x01
        const val TYPE_AUDIO: Byte = 0x01
        const val TYPE_PING: Byte = 0x02
        const val TYPE_PONG: Byte = 0x03
    }

    private var socket: DatagramSocket? = null
    private var sequence: Short = 0

    private val _incomingPackets = MutableSharedFlow<AudioPacket>(extraBufferCapacity = 64)
    val incomingPackets: SharedFlow<AudioPacket> = _incomingPackets

    private val _pingResponses = MutableSharedFlow<PingResponse>(extraBufferCapacity = 16)
    val pingResponses: SharedFlow<PingResponse> = _pingResponses

    fun open(port: Int) {
        if (socket != null) return
        socket = DatagramSocket(null).apply {
            reuseAddress = true
            bind(InetSocketAddress(port))
            soTimeout = 0 // blocking
        }
        Log.d(TAG, "UDP socket opened on port $port")
    }

    fun close() {
        socket?.close()
        socket = null
        sequence = 0
        Log.d(TAG, "UDP socket closed")
    }

    fun isOpen(): Boolean = socket != null && !socket!!.isClosed

    fun sendAudioPacket(
        data: ByteArray,
        senderId: Int,
        destAddress: InetAddress,
        destPort: Int
    ) {
        val socket = socket ?: return
        val header = ByteBuffer.allocate(HEADER_SIZE + data.size).order(ByteOrder.LITTLE_ENDIAN)
        header.put(VERSION)
        header.put(TYPE_AUDIO)
        header.putShort(sequence++)
        header.putInt((System.currentTimeMillis() and 0xFFFFFFFFL).toInt())
        header.put(senderId.toByte())
        header.put(1.toByte()) // frameCount
        header.putShort(data.size.toShort())
        header.put(data)

        val packet = DatagramPacket(header.array(), header.array().size, destAddress, destPort)
        try {
            socket.send(packet)
        } catch (e: Exception) {
            Log.w(TAG, "Send failed: ${e.message}")
        }
    }

    fun sendPing(destAddress: InetAddress, destPort: Int, senderId: Int) {
        val socket = socket ?: return
        val buf = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(VERSION)
        buf.put(TYPE_PING)
        buf.putShort(sequence++)
        buf.putInt((System.currentTimeMillis() and 0xFFFFFFFFL).toInt())
        buf.put(senderId.toByte())
        buf.put(0.toByte())
        buf.putShort(0.toShort())

        val packet = DatagramPacket(buf.array(), buf.array().size, destAddress, destPort)
        try {
            socket.send(packet)
        } catch (e: Exception) {
            Log.w(TAG, "Ping send failed: ${e.message}")
        }
    }

    fun sendPong(destAddress: InetAddress, destPort: Int, senderId: Int, pingTimestamp: Int) {
        val socket = socket ?: return
        val buf = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(VERSION)
        buf.put(TYPE_PONG)
        buf.putShort(sequence++)
        buf.putInt(pingTimestamp) // Echo back the ping timestamp
        buf.put(senderId.toByte())
        buf.put(0.toByte())
        buf.putShort(0.toShort())

        val packet = DatagramPacket(buf.array(), buf.array().size, destAddress, destPort)
        try {
            socket.send(packet)
        } catch (e: Exception) {
            Log.w(TAG, "Pong send failed: ${e.message}")
        }
    }

    suspend fun receiveLoop() = withContext(Dispatchers.IO) {
        val buffer = ByteArray(MAX_PACKET_SIZE)
        val s = socket ?: return@withContext

        while (isActive && !s.isClosed) {
            try {
                val packet = DatagramPacket(buffer, buffer.size)
                s.receive(packet)

                if (packet.length < HEADER_SIZE) continue

                val buf = ByteBuffer.wrap(packet.data, packet.offset, packet.length)
                    .order(ByteOrder.LITTLE_ENDIAN)

                val version = buf.get()
                if (version != VERSION) continue

                val type = buf.get()
                val seq = buf.getShort().toInt() and 0xFFFF
                val timestamp = buf.getInt()
                val senderId = buf.get().toInt() and 0xFF
                val frameCount = buf.get().toInt() and 0xFF
                val payloadLen = buf.getShort().toInt() and 0xFFFF

                when (type) {
                    TYPE_AUDIO -> {
                        if (payloadLen > 0 && buf.remaining() >= payloadLen) {
                            val audioData = ByteArray(payloadLen)
                            buf.get(audioData)
                            _incomingPackets.tryEmit(AudioPacket(
                                sequence = seq,
                                timestamp = timestamp,
                                senderId = senderId,
                                frameCount = frameCount,
                                data = audioData,
                                senderAddress = packet.address
                            ))
                        }
                    }
                    TYPE_PING -> {
                        // Auto-respond with pong
                        sendPong(packet.address, packet.port, senderId, timestamp)
                    }
                    TYPE_PONG -> {
                        val rtt = ((System.currentTimeMillis() and 0xFFFFFFFFL).toInt() - timestamp)
                        _pingResponses.tryEmit(PingResponse(
                            senderId = senderId,
                            rttMs = if (rtt >= 0) rtt else rtt + Int.MAX_VALUE,
                            sequence = seq
                        ))
                    }
                }
            } catch (e: Exception) {
                if (s.isClosed) break
                Log.w(TAG, "Receive error: ${e.message}")
            }
        }
    }
}

data class AudioPacket(
    val sequence: Int,
    val timestamp: Int,
    val senderId: Int,
    val frameCount: Int,
    val data: ByteArray,
    val senderAddress: InetAddress? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioPacket) return false
        return sequence == other.sequence && senderId == other.senderId
    }

    override fun hashCode(): Int = sequence * 31 + senderId
}

data class PingResponse(
    val senderId: Int,
    val rttMs: Int,
    val sequence: Int
)
