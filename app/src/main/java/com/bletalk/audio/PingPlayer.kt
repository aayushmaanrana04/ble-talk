package com.bletalk.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.speech.tts.TextToSpeech
import android.util.Log
import com.bletalk.state.PingType
import java.util.Locale

class PingPlayer(private val context: Context) : TextToSpeech.OnInitListener {

    companion object {
        private const val TAG = "PingPlayer"
    }

    private var soundPool: SoundPool? = null
    private val soundIds = mutableMapOf<PingType, Int>()
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    fun init() {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        soundPool = SoundPool.Builder()
            .setMaxStreams(3)
            .setAudioAttributes(attrs)
            .build()

        // Load sound resources if available
        loadSounds()

        // Initialize TTS
        tts = TextToSpeech(context, this)

        Log.d(TAG, "PingPlayer initialized")
    }

    private fun loadSounds() {
        val pool = soundPool ?: return
        // Sound files in res/raw/ — if they exist
        for (pingType in PingType.entries) {
            val resName = "ping_${pingType.name.lowercase()}"
            val resId = context.resources.getIdentifier(resName, "raw", context.packageName)
            if (resId != 0) {
                soundIds[pingType] = pool.load(context, resId, 1)
            }
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale.US
            ttsReady = true
            Log.d(TAG, "TTS initialized")
        } else {
            Log.w(TAG, "TTS init failed: $status")
        }
    }

    fun playPing(type: PingType) {
        val soundId = soundIds[type]
        if (soundId != null) {
            soundPool?.play(soundId, 1f, 1f, 1, 0, 1f)
        } else {
            // Fallback to TTS
            speakForPingType(type)
        }
    }

    fun speak(text: String) {
        if (ttsReady) {
            tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "ping_${System.currentTimeMillis()}")
        }
    }

    fun announceRiderJoined(name: String) {
        playPing(PingType.RIDER_JOINED)
        speak("$name joined")
    }

    fun announceRiderLeft(name: String) {
        playPing(PingType.RIDER_LEFT)
        speak("$name left")
    }

    fun announceModeChange(isLive: Boolean) {
        if (isLive) {
            playPing(PingType.MODE_LIVE)
            speak("Switching to live mode")
        } else {
            playPing(PingType.MODE_DELAYED)
            speak("Switching to walkie talkie mode")
        }
    }

    private fun speakForPingType(type: PingType) {
        val text = when (type) {
            PingType.RIDER_JOINED -> "Rider joined"
            PingType.RIDER_LEFT -> "Rider left"
            PingType.MODE_LIVE -> "Live mode"
            PingType.MODE_DELAYED -> "Walkie talkie mode"
            PingType.CONNECTION_LOST -> "Connection lost"
            PingType.RECONNECTING -> "Reconnecting"
        }
        speak(text)
    }

    fun release() {
        soundPool?.release()
        soundPool = null
        tts?.stop()
        tts?.shutdown()
        tts = null
        soundIds.clear()
        Log.d(TAG, "PingPlayer released")
    }
}
