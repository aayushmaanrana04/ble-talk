package com.bletalk.state

import android.util.Log
import com.bletalk.hub.LinkQualityMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Auto-switches between LIVE and DELAYED based on link quality with hysteresis.
 *
 * Degrade: RTT_p90 > 150ms OR loss > 5%, sustained for 3s → LinkDegraded
 * Restore: RTT_p90 < 80ms AND loss < 1%, sustained for 5s → LinkRestored
 */
class ModeSwitcher(
    private val linkQualityMonitor: LinkQualityMonitor,
    private val stateMachine: IntercomStateMachine
) {

    companion object {
        private const val TAG = "ModeSwitcher"
        const val DEGRADE_RTT_THRESHOLD = 150
        const val DEGRADE_LOSS_THRESHOLD = 5f
        const val DEGRADE_SUSTAIN_MS = 3000L

        const val RESTORE_RTT_THRESHOLD = 80
        const val RESTORE_LOSS_THRESHOLD = 1f
        const val RESTORE_SUSTAIN_MS = 5000L

        const val CHECK_INTERVAL_MS = 500L
    }

    private val scope = CoroutineScope(Dispatchers.IO)
    private var monitorJob: Job? = null

    private var degradedSince: Long = 0
    private var restoredSince: Long = 0

    fun start() {
        monitorJob = scope.launch {
            while (true) {
                delay(CHECK_INTERVAL_MS)
                evaluate()
            }
        }
        Log.d(TAG, "Mode switcher started")
    }

    private fun evaluate() {
        val quality = linkQualityMonitor.quality.value
        val now = System.currentTimeMillis()
        val currentState = stateMachine.state.value

        val isDegraded = quality.rttP90Ms > DEGRADE_RTT_THRESHOLD ||
                quality.packetLossPercent > DEGRADE_LOSS_THRESHOLD
        val isRestored = quality.rttP90Ms < RESTORE_RTT_THRESHOLD &&
                quality.packetLossPercent < RESTORE_LOSS_THRESHOLD

        when (currentState) {
            is IntercomState.ConnectedLive -> {
                if (isDegraded) {
                    if (degradedSince == 0L) degradedSince = now
                    if (now - degradedSince >= DEGRADE_SUSTAIN_MS) {
                        Log.d(TAG, "Link degraded for ${DEGRADE_SUSTAIN_MS}ms, switching to delayed")
                        stateMachine.dispatch(IntercomEvent.LinkDegraded)
                        degradedSince = 0
                    }
                } else {
                    degradedSince = 0
                }
            }

            is IntercomState.ConnectedDelayed -> {
                if (isRestored) {
                    if (restoredSince == 0L) restoredSince = now
                    if (now - restoredSince >= RESTORE_SUSTAIN_MS) {
                        Log.d(TAG, "Link restored for ${RESTORE_SUSTAIN_MS}ms, switching to live")
                        stateMachine.dispatch(IntercomEvent.LinkRestored)
                        restoredSince = 0
                    }
                } else {
                    restoredSince = 0
                }
            }

            else -> {
                degradedSince = 0
                restoredSince = 0
            }
        }
    }

    fun stop() {
        monitorJob?.cancel()
        degradedSince = 0
        restoredSince = 0
        Log.d(TAG, "Mode switcher stopped")
    }
}
