package com.bletalk.hub

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class HubElection {

    private val _isHub = MutableStateFlow(false)
    val isHub: StateFlow<Boolean> = _isHub

    fun electSelfAsHub() {
        _isHub.value = true
    }

    fun setAsSpoke() {
        _isHub.value = false
    }

    fun reset() {
        _isHub.value = false
    }
}
