package com.bletalk.state

sealed class IntercomEvent {
    data object StartDiscovery : IntercomEvent()
    data object StopDiscovery : IntercomEvent()
    data object GroupCreated : IntercomEvent()
    data object GroupJoined : IntercomEvent()
    data object WifiConnected : IntercomEvent()
    data object StartCall : IntercomEvent()
    data object EndCall : IntercomEvent()
    data object LinkDegraded : IntercomEvent()
    data object LinkRestored : IntercomEvent()
    data object ConnectionLost : IntercomEvent()
    data object RepairSucceeded : IntercomEvent()
    data object RepairFailed : IntercomEvent()
    data class MemberJoined(val name: String) : IntercomEvent()
    data class MemberLeft(val name: String) : IntercomEvent()
}
