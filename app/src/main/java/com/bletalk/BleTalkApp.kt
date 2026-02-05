package com.bletalk

import android.app.Application
import android.bluetooth.BluetoothManager
import android.content.Context
import android.net.wifi.p2p.WifiP2pManager
import com.bletalk.audio.AudioCapturer
import com.bletalk.audio.AudioPipeline
import com.bletalk.audio.AudioPlayer
import com.bletalk.audio.OpusCodec
import com.bletalk.audio.PingPlayer
import com.bletalk.ble.BleAdvertiser
import com.bletalk.ble.BleGattClient
import com.bletalk.ble.BleGattServer
import com.bletalk.ble.BleScanner
import com.bletalk.ble.GroupManager
import com.bletalk.hub.AudioForwarder
import com.bletalk.hub.HubElection
import com.bletalk.hub.LinkQualityMonitor
import com.bletalk.hub.PeerRegistry
import com.bletalk.state.IntercomStateMachine
import com.bletalk.state.ModeSwitcher
import com.bletalk.wifi.SocketManager
import com.bletalk.wifi.WifiDirectManager

class BleTalkApp : Application() {

    lateinit var bluetoothManager: BluetoothManager
    lateinit var bleAdvertiser: BleAdvertiser
    lateinit var bleScanner: BleScanner
    lateinit var bleGattServer: BleGattServer
    lateinit var bleGattClient: BleGattClient
    lateinit var groupManager: GroupManager
    lateinit var hubElection: HubElection
    lateinit var peerRegistry: PeerRegistry
    lateinit var intercomStateMachine: IntercomStateMachine
    lateinit var wifiDirectManager: WifiDirectManager
    lateinit var socketManager: SocketManager
    lateinit var opusCodec: OpusCodec
    lateinit var audioCapturer: AudioCapturer
    lateinit var audioPlayer: AudioPlayer
    lateinit var audioPipeline: AudioPipeline
    lateinit var audioForwarder: AudioForwarder
    lateinit var linkQualityMonitor: LinkQualityMonitor
    lateinit var modeSwitcher: ModeSwitcher
    lateinit var pingPlayer: PingPlayer

    override fun onCreate() {
        super.onCreate()
        instance = this
        initDependencies()
    }

    private fun initDependencies() {
        bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager

        // BLE layer
        bleAdvertiser = BleAdvertiser(bluetoothManager)
        bleScanner = BleScanner(bluetoothManager)
        peerRegistry = PeerRegistry()
        bleGattServer = BleGattServer(this, bluetoothManager, peerRegistry)
        bleGattClient = BleGattClient(this)
        hubElection = HubElection()
        groupManager = GroupManager(bleGattServer, bleGattClient, peerRegistry, bleAdvertiser)

        // State machine
        intercomStateMachine = IntercomStateMachine()

        // Wi-Fi Direct
        val wifiP2pManager = getSystemService(Context.WIFI_P2P_SERVICE) as WifiP2pManager
        wifiDirectManager = WifiDirectManager(this, wifiP2pManager)
        socketManager = SocketManager()

        // Audio
        opusCodec = OpusCodec()
        audioCapturer = AudioCapturer()
        audioPlayer = AudioPlayer()
        audioPipeline = AudioPipeline(audioCapturer, audioPlayer, opusCodec, socketManager)
        val forwarderCodec = OpusCodec()
        audioForwarder = AudioForwarder(forwarderCodec, socketManager, peerRegistry)
        audioPipeline.audioForwarder = audioForwarder

        // Link quality
        linkQualityMonitor = LinkQualityMonitor(socketManager)
        modeSwitcher = ModeSwitcher(linkQualityMonitor, intercomStateMachine)

        // Pings
        pingPlayer = PingPlayer(this)
    }

    companion object {
        lateinit var instance: BleTalkApp
            private set
    }
}
