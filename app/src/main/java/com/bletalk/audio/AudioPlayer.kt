package com.bletalk.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import java.util.TreeMap
import java.util.concurrent.locks.ReentrantLock

class AudioPlayer {

    companion object {
        private const val TAG = "AudioPlayer"
        const val SAMPLE_RATE = 16000
        const val CHANNEL_CONFIG = AudioFormat.CHANNEL_OUT_MONO
        const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        const val FRAME_SIZE = 320
        private const val JITTER_DEPTH = 3       // 60ms initial buffer before playback starts
        private const val MAX_JITTER_FRAMES = 15  // cap to prevent unbounded growth
    }

    private var audioTrack: AudioTrack? = null
    private var playbackThread: Thread? = null
    private val silenceFrame = ShortArray(FRAME_SIZE)

    // Jitter buffer: sequence → PCM frame
    private val jitterBuffer = TreeMap<Int, ShortArray>()
    private val jitterLock = ReentrantLock()
    private var nextPlaybackSeq = -1
    @Volatile
    private var jitterReady = false

    // Auto-incrementing sequence for non-sequenced callers
    private var autoSeq = 0

    @Volatile
    private var running = false

    fun start() {
        if (running) return

        val bufferSize = maxOf(
            AudioTrack.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT),
            FRAME_SIZE * 2 * 4
        )

        audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setEncoding(AUDIO_FORMAT)
                    .setChannelMask(CHANNEL_CONFIG)
                    .build()
            )
            .setBufferSizeInBytes(bufferSize)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        audioTrack?.play()
        running = true

        playbackThread = Thread({
            // Wait for jitter buffer to fill to JITTER_DEPTH
            while (running && !jitterReady) {
                try {
                    Thread.sleep(5)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }

            // Steady playback loop — AudioTrack.write() naturally paces at ~20ms per frame
            while (running) {
                val frame = getNextFrame()
                val track = audioTrack ?: break
                if (frame != null) {
                    track.write(frame, 0, frame.size)
                } else {
                    track.write(silenceFrame, 0, silenceFrame.size)
                }
            }
        }, "AudioPlayback")
        playbackThread?.start()

        Log.d(TAG, "Playback started")
    }

    /**
     * Enqueue a frame with a known sequence number (from UDP packet).
     * Frames are reordered and played back in sequence order.
     */
    fun enqueue(seq: Int, pcm: ShortArray) {
        if (!running) return
        jitterLock.lock()
        try {
            if (nextPlaybackSeq < 0) {
                nextPlaybackSeq = seq
            }
            // Discard frames that are too old
            if (seq < nextPlaybackSeq) return
            jitterBuffer[seq] = pcm
            // Cap buffer size — drop oldest if too large
            while (jitterBuffer.size > MAX_JITTER_FRAMES) {
                val oldest = jitterBuffer.pollFirstEntry() ?: break
                if (oldest.key >= nextPlaybackSeq) {
                    nextPlaybackSeq = oldest.key + 1
                }
            }
            if (jitterBuffer.size >= JITTER_DEPTH) {
                jitterReady = true
            }
        } finally {
            jitterLock.unlock()
        }
    }

    /**
     * Enqueue a frame without a sequence number (auto-assigned).
     */
    fun enqueue(pcm: ShortArray) {
        enqueue(autoSeq++, pcm)
    }

    /**
     * Write directly to AudioTrack, bypassing the jitter buffer.
     * Used for delayed/PTT playback where frames arrive in bulk.
     */
    fun playImmediate(pcm: ShortArray) {
        audioTrack?.write(pcm, 0, pcm.size)
    }

    private fun getNextFrame(): ShortArray? {
        jitterLock.lock()
        try {
            if (nextPlaybackSeq < 0 || jitterBuffer.isEmpty()) return null

            // Handle sequence discontinuity (wrap-around at 65535 or sender restart)
            val firstAvailable = jitterBuffer.firstKey()
            val gap = firstAvailable - nextPlaybackSeq
            if (gap > MAX_JITTER_FRAMES || gap < -MAX_JITTER_FRAMES) {
                nextPlaybackSeq = firstAvailable
            }

            val frame = jitterBuffer.remove(nextPlaybackSeq)
            nextPlaybackSeq++
            return frame // null = gap → caller writes silence (simple PLC)
        } finally {
            jitterLock.unlock()
        }
    }

    fun stop() {
        running = false
        playbackThread?.join(500)
        playbackThread = null
        jitterLock.lock()
        try {
            jitterBuffer.clear()
            nextPlaybackSeq = -1
            jitterReady = false
            autoSeq = 0
        } finally {
            jitterLock.unlock()
        }
        audioTrack?.stop()
        audioTrack?.release()
        audioTrack = null
        Log.d(TAG, "Playback stopped")
    }
}
