package com.bletalk.wifi

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * TCP audio transport for delayed (PTT) mode.
 *
 * Frame format:
 * [0-3]   magic: 0xBE 0xTA 0x4C 0x4B (0xBE544C4B)
 * [4-7]   length (4 bytes, big-endian)
 * [8]     type: 0x01=audio_chunk
 * [9]     senderID
 * [10-13] timestamp (4 bytes)
 * [14..]  opus frames concatenated
 */
class TcpAudioSocket {

    companion object {
        private const val TAG = "TcpAudioSocket"
        val MAGIC = byteArrayOf(0xBE.toByte(), 0x54, 0x4C, 0x4B)
        const val TYPE_AUDIO_CHUNK: Byte = 0x01
        const val SOCKET_BUFFER_SIZE = 65536
    }

    // Server (hub) side
    private var serverSocket: ServerSocket? = null
    private val clientSockets = mutableMapOf<Int, Socket>() // riderId -> socket

    // Client (spoke) side
    private var clientSocket: Socket? = null

    private val _incomingChunks = MutableSharedFlow<TcpAudioChunk>(extraBufferCapacity = 16)
    val incomingChunks: SharedFlow<TcpAudioChunk> = _incomingChunks

    // --- Server methods ---

    fun startServer(port: Int) {
        serverSocket = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(port))
            receiveBufferSize = SOCKET_BUFFER_SIZE
        }
        Log.d(TAG, "TCP server started on port $port")
    }

    suspend fun acceptLoop() = withContext(Dispatchers.IO) {
        val server = serverSocket ?: return@withContext
        val scope = CoroutineScope(coroutineContext)
        while (isActive && !server.isClosed) {
            try {
                val socket = server.accept()
                socket.tcpNoDelay = true
                socket.sendBufferSize = SOCKET_BUFFER_SIZE
                socket.receiveBufferSize = SOCKET_BUFFER_SIZE
                Log.d(TAG, "Client connected: ${socket.remoteSocketAddress}")

                // Read in a new coroutine
                scope.launch {
                    readFromSocket(socket)
                }
            } catch (e: Exception) {
                if (server.isClosed) break
                Log.w(TAG, "Accept error: ${e.message}")
            }
        }
    }

    fun registerClient(riderId: Int, socket: Socket) {
        clientSockets[riderId] = socket
    }

    fun sendToClient(riderId: Int, chunk: TcpAudioChunk) {
        val socket = clientSockets[riderId] ?: return
        sendChunk(socket, chunk)
    }

    fun sendToAllClients(chunk: TcpAudioChunk, excludeRiderId: Int = -1) {
        for ((riderId, socket) in clientSockets) {
            if (riderId == excludeRiderId) continue
            sendChunk(socket, chunk)
        }
    }

    fun stopServer() {
        clientSockets.values.forEach { it.close() }
        clientSockets.clear()
        serverSocket?.close()
        serverSocket = null
        Log.d(TAG, "TCP server stopped")
    }

    // --- Client methods ---

    suspend fun connectToServer(address: InetAddress, port: Int): Boolean = withContext(Dispatchers.IO) {
        try {
            clientSocket = Socket().apply {
                tcpNoDelay = true
                sendBufferSize = SOCKET_BUFFER_SIZE
                receiveBufferSize = SOCKET_BUFFER_SIZE
                connect(InetSocketAddress(address, port), 10_000)
            }
            Log.d(TAG, "Connected to TCP server")
            true
        } catch (e: Exception) {
            Log.e(TAG, "TCP connect failed: ${e.message}")
            false
        }
    }

    suspend fun clientReceiveLoop() = withContext(Dispatchers.IO) {
        val socket = clientSocket ?: return@withContext
        readFromSocket(socket)
    }

    fun sendToServer(chunk: TcpAudioChunk) {
        val socket = clientSocket ?: return
        sendChunk(socket, chunk)
    }

    fun disconnectClient() {
        clientSocket?.close()
        clientSocket = null
        Log.d(TAG, "TCP client disconnected")
    }

    // --- Common ---

    private fun sendChunk(socket: Socket, chunk: TcpAudioChunk) {
        try {
            val out = DataOutputStream(socket.getOutputStream())
            val payload = chunk.encode()
            out.write(MAGIC)
            out.writeInt(payload.size)
            out.write(payload)
            out.flush()
        } catch (e: Exception) {
            Log.w(TAG, "TCP send failed: ${e.message}")
        }
    }

    private suspend fun readFromSocket(socket: Socket) {
        try {
            val input = DataInputStream(socket.getInputStream())
            val magicBuf = ByteArray(4)

            while (!socket.isClosed) {
                // Read magic
                input.readFully(magicBuf)
                if (!magicBuf.contentEquals(MAGIC)) {
                    Log.w(TAG, "Invalid magic, skipping byte")
                    continue
                }

                // Read length
                val length = input.readInt()
                if (length <= 0 || length > 1_000_000) {
                    Log.w(TAG, "Invalid length: $length")
                    continue
                }

                // Read payload
                val payload = ByteArray(length)
                input.readFully(payload)

                val chunk = TcpAudioChunk.decode(payload)
                if (chunk != null) {
                    _incomingChunks.tryEmit(chunk)
                }
            }
        } catch (e: Exception) {
            if (!socket.isClosed) {
                Log.w(TAG, "TCP read error: ${e.message}")
            }
        }
    }
}

data class TcpAudioChunk(
    val senderId: Int,
    val timestamp: Int,
    val opusFrames: List<ByteArray>
) {
    fun encode(): ByteArray {
        // type(1) + senderId(1) + timestamp(4) + frameCount(2) + [frameLen(2) + frameData]...
        var size = 8
        for (frame in opusFrames) {
            size += 2 + frame.size
        }
        val buf = ByteArray(size)
        var pos = 0
        buf[pos++] = TcpAudioSocket.TYPE_AUDIO_CHUNK
        buf[pos++] = senderId.toByte()
        buf[pos++] = (timestamp shr 24).toByte()
        buf[pos++] = (timestamp shr 16).toByte()
        buf[pos++] = (timestamp shr 8).toByte()
        buf[pos++] = timestamp.toByte()
        buf[pos++] = (opusFrames.size shr 8).toByte()
        buf[pos++] = opusFrames.size.toByte()
        for (frame in opusFrames) {
            buf[pos++] = (frame.size shr 8).toByte()
            buf[pos++] = frame.size.toByte()
            System.arraycopy(frame, 0, buf, pos, frame.size)
            pos += frame.size
        }
        return buf
    }

    companion object {
        fun decode(data: ByteArray): TcpAudioChunk? {
            if (data.size < 8) return null
            var pos = 0
            val type = data[pos++]
            if (type != TcpAudioSocket.TYPE_AUDIO_CHUNK) return null
            val senderId = data[pos++].toInt() and 0xFF
            val timestamp = ((data[pos++].toInt() and 0xFF) shl 24) or
                    ((data[pos++].toInt() and 0xFF) shl 16) or
                    ((data[pos++].toInt() and 0xFF) shl 8) or
                    (data[pos++].toInt() and 0xFF)
            val frameCount = ((data[pos++].toInt() and 0xFF) shl 8) or
                    (data[pos++].toInt() and 0xFF)

            val frames = mutableListOf<ByteArray>()
            repeat(frameCount) {
                if (pos + 2 > data.size) return@repeat
                val frameLen = ((data[pos++].toInt() and 0xFF) shl 8) or
                        (data[pos++].toInt() and 0xFF)
                if (pos + frameLen > data.size) return@repeat
                val frame = ByteArray(frameLen)
                System.arraycopy(data, pos, frame, 0, frameLen)
                pos += frameLen
                frames.add(frame)
            }
            return TcpAudioChunk(senderId, timestamp, frames)
        }
    }
}
