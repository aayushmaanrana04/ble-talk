package com.bletalk.ui.active

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.bletalk.BleTalkApp
import com.bletalk.ble.PeerInfo
import com.bletalk.service.IntercomService
import com.bletalk.state.IntercomEvent
import com.bletalk.state.IntercomState
import com.bletalk.wifi.WifiDirectManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ActiveCallUiState(
    val mode: CallMode = CallMode.LIVE,
    val members: List<PeerInfo> = emptyList(),
    val selfRiderId: Int = 0,
    val isHub: Boolean = false,
    val pttState: PttState = PttState.IDLE,
    val rttMs: Int = 0,
    val packetLoss: Float = 0f,
    val connectionState: String = "Connected"
)

enum class CallMode { LIVE, DELAYED }
enum class PttState { IDLE, RECORDING, SENDING, RECEIVING }

class ActiveCallViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as BleTalkApp
    private val stateMachine = app.intercomStateMachine
    private val peerRegistry = app.peerRegistry
    private val audioPipeline = app.audioPipeline
    private val audioForwarder = app.audioForwarder
    private val linkQualityMonitor = app.linkQualityMonitor
    private val modeSwitcher = app.modeSwitcher
    private val socketManager = app.socketManager
    private val groupManager = app.groupManager
    private val pingPlayer = app.pingPlayer

    private val _state = MutableStateFlow(ActiveCallUiState())
    val state: StateFlow<ActiveCallUiState> = _state

    fun startCall() {
        val isHub = groupManager.isHub.value
        val selfId = peerRegistry.selfRiderId.value

        _state.update {
            it.copy(
                isHub = isHub,
                selfRiderId = selfId
            )
        }

        // Start foreground service
        val intent = Intent(app, IntercomService::class.java)
        app.startForegroundService(intent)

        // Open sockets
        socketManager.openUdp(WifiDirectManager.UDP_PORT)
        if (isHub) {
            socketManager.startTcpServer(WifiDirectManager.TCP_PORT)
        }

        // Configure pipeline
        audioPipeline.isHub = isHub
        audioPipeline.selfRiderId = selfId
        if (!isHub) {
            audioPipeline.hubAddress = app.wifiDirectManager.getHubAddress()
        }

        // Start live audio
        audioPipeline.startLive()

        // Hub: start audio forwarder
        if (isHub) {
            audioForwarder.start(selfId)
        }

        // Start link quality monitoring
        linkQualityMonitor.selfRiderId = selfId
        if (!isHub) {
            linkQualityMonitor.targetAddress = app.wifiDirectManager.getHubAddress()
        }
        linkQualityMonitor.start()
        modeSwitcher.start()

        // Initialize ping player
        pingPlayer.init()

        // Dispatch state machine event
        stateMachine.dispatch(IntercomEvent.StartCall)

        // Observe state changes
        observeState()
    }

    private fun observeState() {
        viewModelScope.launch {
            stateMachine.state.collect { intercomState ->
                _state.update {
                    it.copy(
                        mode = when (intercomState) {
                            is IntercomState.ConnectedDelayed -> CallMode.DELAYED
                            else -> CallMode.LIVE
                        },
                        connectionState = intercomState.displayName
                    )
                }
            }
        }

        viewModelScope.launch {
            peerRegistry.peers.collect { peers ->
                _state.update {
                    it.copy(members = peers.values.map { p -> p.info })
                }
            }
        }

        viewModelScope.launch {
            linkQualityMonitor.quality.collect { quality ->
                _state.update {
                    it.copy(
                        rttMs = quality.rttP90Ms,
                        packetLoss = quality.packetLossPercent
                    )
                }
            }
        }

        viewModelScope.launch {
            stateMachine.sideEffects.collect { effect ->
                handleSideEffect(effect)
            }
        }
    }

    private fun handleSideEffect(effect: com.bletalk.state.SideEffect) {
        when (effect) {
            is com.bletalk.state.SideEffect.SwitchToDelayed -> audioPipeline.switchToDelayed()
            is com.bletalk.state.SideEffect.SwitchToLive -> audioPipeline.switchToLive()
            is com.bletalk.state.SideEffect.PlayPing -> pingPlayer.playPing(effect.type)
            is com.bletalk.state.SideEffect.StopAudioPipeline -> audioPipeline.stop()
            is com.bletalk.state.SideEffect.StartAudioPipeline -> audioPipeline.startLive()
            else -> {}
        }
    }

    fun onPttPressed() {
        _state.update { it.copy(pttState = PttState.RECORDING) }
        audioPipeline.startPttRecording()
    }

    fun onPttReleased() {
        _state.update { it.copy(pttState = PttState.SENDING) }
        audioPipeline.stopPttRecording()
        _state.update { it.copy(pttState = PttState.IDLE) }
    }

    fun endCall() {
        stateMachine.dispatch(IntercomEvent.EndCall)
        audioPipeline.stop()
        audioForwarder.stop()
        linkQualityMonitor.stop()
        modeSwitcher.stop()
        socketManager.closeAll()
        pingPlayer.release()

        val intent = Intent(app, IntercomService::class.java)
        app.stopService(intent)
    }
}
