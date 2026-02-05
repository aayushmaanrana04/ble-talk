package com.bletalk.state

sealed class IntercomState {
    data object Idle : IntercomState()
    data object Discovering : IntercomState()
    data object Connecting : IntercomState()
    data object ConnectedLive : IntercomState()
    data object ConnectedDelayed : IntercomState()
    data object Repairing : IntercomState()

    val displayName: String
        get() = when (this) {
            is Idle -> "Idle"
            is Discovering -> "Discovering"
            is Connecting -> "Connecting"
            is ConnectedLive -> "Live"
            is ConnectedDelayed -> "Walkie-Talkie"
            is Repairing -> "Repairing"
        }
}
