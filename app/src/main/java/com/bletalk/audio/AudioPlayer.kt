package com.bletalk.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class AudioPlayer {

    companion object {
        private const val TAG = "AudioPlayer"
        const val SAMPLE_RATE = 16000
        const val CHANNEL_CONFIG = AudioFormat.CHANNEL_OUT_MONO
        const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        const val FRAME_SIZE = 320
        private const val QUEUE_CAPACITY = 10
        private const val INITIAL_BUFFER_FRAMES = 2
        private const val POLL_TIMEOUT_MS = 25L
    }

    private var audioTrack: AudioTrack? = null
    private val queue = LinkedBlockingQueue<ShortArray>(QUEUE_CAPACITY)
    private var playbackThread: Thread? = null
    private val silenceFrame = ShortArray(FRAME_SIZE)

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
            // Initial buffering: wait for INITIAL_BUFFER_FRAMES before starting to drain
            while (running && queue.size < INITIAL_BUFFER_FRAMES) {
                try {
                    Thread.sleep(5)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }

            while (running) {
                val frame = queue.poll(POLL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                if (frame != null) {
                    audioTrack?.write(frame, 0, frame.size)
                } else {
                    // Write silence to keep the stream flowing
                    audioTrack?.write(silenceFrame, 0, silenceFrame.size)
                }
            }
        }, "AudioPlayback")
        playbackThread?.start()

        Log.d(TAG, "Playback started")
    }

    fun enqueue(pcm: ShortArray) {
        if (!running) return
        // Drop oldest if queue is full to bound latency
        if (!queue.offer(pcm)) {
            queue.poll()
            queue.offer(pcm)
        }
    }

    fun playImmediate(pcm: ShortArray) {
        audioTrack?.write(pcm, 0, pcm.size)
    }

    fun stop() {
        running = false
        playbackThread?.join(500)
        playbackThread = null
        queue.clear()
        audioTrack?.stop()
        audioTrack?.release()
        audioTrack = null
        Log.d(TAG, "Playback stopped")
    }
}
