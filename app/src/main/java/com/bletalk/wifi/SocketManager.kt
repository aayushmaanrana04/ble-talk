package com.bletalk.wifi

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class SocketManager {

    companion object {
        private const val TAG = "SocketManager"
    }

    val udpSocket = UdpAudioSocket()
    val tcpSocket = TcpAudioSocket()

    private val scope = CoroutineScope(Dispatchers.IO)
    private var udpReceiveJob: Job? = null
    private var tcpAcceptJob: Job? = null
    private var tcpClientReceiveJob: Job? = null

    fun openUdp(port: Int) {
        udpSocket.open(port)
        udpReceiveJob = scope.launch {
            udpSocket.receiveLoop()
        }
        Log.d(TAG, "UDP opened on port $port")
    }

    fun startTcpServer(port: Int) {
        tcpSocket.startServer(port)
        tcpAcceptJob = scope.launch {
            tcpSocket.acceptLoop()
        }
        Log.d(TAG, "TCP server started on port $port")
    }

    fun startTcpClientReceive() {
        tcpClientReceiveJob = scope.launch {
            tcpSocket.clientReceiveLoop()
        }
    }

    fun closeAll() {
        udpReceiveJob?.cancel()
        tcpAcceptJob?.cancel()
        tcpClientReceiveJob?.cancel()
        udpSocket.close()
        tcpSocket.stopServer()
        tcpSocket.disconnectClient()
        Log.d(TAG, "All sockets closed")
    }
}
