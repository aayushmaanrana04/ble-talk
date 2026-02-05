package com.bletalk.audio

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

class AudioCapturer {

    companion object {
        private const val TAG = "AudioCapturer"
        const val SAMPLE_RATE = 16000
        const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        const val FRAME_SIZE = 320 // 20ms at 16kHz
    }

    private var audioRecord: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null

    private val _frames = MutableSharedFlow<ShortArray>(extraBufferCapacity = 32)
    val frames: Flow<ShortArray> = _frames

    @Volatile
    private var isCapturing = false

    fun start() {
        if (isCapturing) return

        val bufferSize = maxOf(
            AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT),
            FRAME_SIZE * 2 * 4
        )

        audioRecord = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            SAMPLE_RATE,
            CHANNEL_CONFIG,
            AUDIO_FORMAT,
            bufferSize
        ).also { record ->
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord failed to initialize")
                return
            }

            // Enable AEC
            if (AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(record.audioSessionId)?.also {
                    it.enabled = true
                    Log.d(TAG, "AEC enabled")
                }
            }

            // Enable noise suppressor
            if (NoiseSuppressor.isAvailable()) {
                ns = NoiseSuppressor.create(record.audioSessionId)?.also {
                    it.enabled = true
                    Log.d(TAG, "Noise suppressor enabled")
                }
            }

            record.startRecording()
            isCapturing = true
            Log.d(TAG, "Capture started")
        }
    }

    suspend fun captureLoop() = withContext(Dispatchers.IO) {
        val buffer = ShortArray(FRAME_SIZE)
        val record = audioRecord ?: return@withContext

        while (isActive && isCapturing) {
            val read = record.read(buffer, 0, FRAME_SIZE)
            if (read == FRAME_SIZE) {
                _frames.tryEmit(buffer.copyOf())
            } else if (read < 0) {
                Log.e(TAG, "AudioRecord read error: $read")
                break
            }
        }
    }

    fun stop() {
        isCapturing = false
        aec?.release()
        aec = null
        ns?.release()
        ns = null
        audioRecord?.stop()
        audioRecord?.release()
        audioRecord = null
        Log.d(TAG, "Capture stopped")
    }
}
