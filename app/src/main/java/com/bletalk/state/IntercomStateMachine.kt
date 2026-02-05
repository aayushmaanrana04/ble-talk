package com.bletalk.state

import android.util.Log
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

class IntercomStateMachine {

    companion object {
        private const val TAG = "IntercomStateMachine"
    }

    private val _state = MutableStateFlow<IntercomState>(IntercomState.Idle)
    val state: StateFlow<IntercomState> = _state

    private val _sideEffects = MutableSharedFlow<SideEffect>(extraBufferCapacity = 16)
    val sideEffects: SharedFlow<SideEffect> = _sideEffects

    fun dispatch(event: IntercomEvent) {
        val current = _state.value
        val (next, effects) = transition(current, event)
        if (next != current) {
            Log.d(TAG, "Transition: ${current::class.simpleName} + ${event::class.simpleName} -> ${next::class.simpleName}")
            _state.value = next
        }
        effects.forEach { _sideEffects.tryEmit(it) }
    }

    private fun transition(
        state: IntercomState,
        event: IntercomEvent
    ): Pair<IntercomState, List<SideEffect>> {
        return when (state) {
            is IntercomState.Idle -> when (event) {
                is IntercomEvent.StartDiscovery -> IntercomState.Discovering to listOf(SideEffect.StartBleDiscovery)
                is IntercomEvent.GroupCreated -> IntercomState.Connecting to listOf(SideEffect.StartGattServer)
                else -> state to emptyList()
            }

            is IntercomState.Discovering -> when (event) {
                is IntercomEvent.StopDiscovery -> IntercomState.Idle to listOf(SideEffect.StopBleDiscovery)
                is IntercomEvent.GroupCreated -> IntercomState.Connecting to listOf(SideEffect.StartGattServer)
                is IntercomEvent.GroupJoined -> IntercomState.Connecting to listOf(SideEffect.ConnectGatt)
                else -> state to emptyList()
            }

            is IntercomState.Connecting -> when (event) {
                is IntercomEvent.WifiConnected -> IntercomState.Connecting to listOf(SideEffect.OpenSockets)
                is IntercomEvent.StartCall -> IntercomState.ConnectedLive to listOf(
                    SideEffect.StartAudioPipeline,
                    SideEffect.PlayPing(PingType.MODE_LIVE)
                )
                is IntercomEvent.EndCall -> IntercomState.Idle to listOf(SideEffect.Cleanup)
                is IntercomEvent.MemberJoined -> state to listOf(
                    SideEffect.PlayPing(PingType.RIDER_JOINED)
                )
                is IntercomEvent.MemberLeft -> state to listOf(
                    SideEffect.PlayPing(PingType.RIDER_LEFT)
                )
                else -> state to emptyList()
            }

            is IntercomState.ConnectedLive -> when (event) {
                is IntercomEvent.LinkDegraded -> IntercomState.ConnectedDelayed to listOf(
                    SideEffect.SwitchToDelayed,
                    SideEffect.PlayPing(PingType.MODE_DELAYED)
                )
                is IntercomEvent.ConnectionLost -> IntercomState.Repairing to listOf(
                    SideEffect.StopAudioPipeline,
                    SideEffect.StartRepair,
                    SideEffect.PlayPing(PingType.CONNECTION_LOST)
                )
                is IntercomEvent.EndCall -> IntercomState.Idle to listOf(SideEffect.Cleanup)
                is IntercomEvent.MemberJoined -> state to listOf(
                    SideEffect.PlayPing(PingType.RIDER_JOINED)
                )
                is IntercomEvent.MemberLeft -> state to listOf(
                    SideEffect.PlayPing(PingType.RIDER_LEFT)
                )
                else -> state to emptyList()
            }

            is IntercomState.ConnectedDelayed -> when (event) {
                is IntercomEvent.LinkRestored -> IntercomState.ConnectedLive to listOf(
                    SideEffect.SwitchToLive,
                    SideEffect.PlayPing(PingType.MODE_LIVE)
                )
                is IntercomEvent.ConnectionLost -> IntercomState.Repairing to listOf(
                    SideEffect.StopAudioPipeline,
                    SideEffect.StartRepair,
                    SideEffect.PlayPing(PingType.CONNECTION_LOST)
                )
                is IntercomEvent.EndCall -> IntercomState.Idle to listOf(SideEffect.Cleanup)
                is IntercomEvent.MemberJoined -> state to listOf(
                    SideEffect.PlayPing(PingType.RIDER_JOINED)
                )
                is IntercomEvent.MemberLeft -> state to listOf(
                    SideEffect.PlayPing(PingType.RIDER_LEFT)
                )
                else -> state to emptyList()
            }

            is IntercomState.Repairing -> when (event) {
                is IntercomEvent.RepairSucceeded -> IntercomState.ConnectedLive to listOf(
                    SideEffect.StartAudioPipeline,
                    SideEffect.PlayPing(PingType.RECONNECTING)
                )
                is IntercomEvent.RepairFailed -> IntercomState.Discovering to listOf(
                    SideEffect.Cleanup,
                    SideEffect.StartBleDiscovery,
                    SideEffect.PlayPing(PingType.CONNECTION_LOST)
                )
                is IntercomEvent.EndCall -> IntercomState.Idle to listOf(SideEffect.Cleanup)
                else -> state to emptyList()
            }
        }
    }
}

sealed class SideEffect {
    data object StartBleDiscovery : SideEffect()
    data object StopBleDiscovery : SideEffect()
    data object StartGattServer : SideEffect()
    data object ConnectGatt : SideEffect()
    data object OpenSockets : SideEffect()
    data object StartAudioPipeline : SideEffect()
    data object StopAudioPipeline : SideEffect()
    data object SwitchToLive : SideEffect()
    data object SwitchToDelayed : SideEffect()
    data object StartRepair : SideEffect()
    data object Cleanup : SideEffect()
    data class PlayPing(val type: PingType) : SideEffect()
}

enum class PingType {
    RIDER_JOINED,
    RIDER_LEFT,
    MODE_LIVE,
    MODE_DELAYED,
    CONNECTION_LOST,
    RECONNECTING
}
