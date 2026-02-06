package com.bletalk.audio

import android.util.Log
import com.theeasiestway.opus.Constants
import com.theeasiestway.opus.Opus

/**
 * Wrapper around theeasiestway/android-opus-codec library.
 *
 * Library API (com.theeasiestway.opus.Opus):
 *   - encoderInit(sampleRate, channels, application)
 *   - decoderInit(sampleRate, channels)
 *   - encode(frame: ShortArray, frameSize): ByteArray?
 *   - decode(data: ByteArray, frameSize): ShortArray?
 *   - encoderRelease() / decoderRelease()
 *
 * Config: 16kHz mono, VOIP application, 24kbps, 20ms frames (320 samples).
 */
class OpusCodec {

    companion object {
        private const val TAG = "OpusCodec"
        const val SAMPLE_RATE = 16000
        const val CHANNELS = 1
        const val FRAME_SIZE = 320 // 20ms at 16kHz
        const val BITRATE = 48000
        const val FRAME_DURATION_MS = 20
    }

    private var opus: Opus? = null
    private var initialized = false

    fun init() {
        try {
            opus = Opus().also { codec ->
                codec.encoderInit(
                    Constants.SampleRate._16000(),
                    Constants.Channels.mono(),
                    Constants.Application.voip()
                )
                codec.encoderSetBitrate(Constants.Bitrate.instance(BITRATE))
                codec.decoderInit(
                    Constants.SampleRate._16000(),
                    Constants.Channels.mono()
                )
            }
            initialized = true
            Log.d(TAG, "Opus codec initialized (native, 16kHz mono VOIP ${BITRATE}bps)")
        } catch (e: Exception) {
            Log.e(TAG, "Opus init failed, using PCM passthrough: ${e.message}")
            opus = null
            initialized = false
        }
    }

    /**
     * Encode PCM ShortArray → Opus ByteArray.
     * Uses encode(short[], FrameSize) → short[] then converts to byte[].
     */
    fun encode(pcm: ShortArray): ByteArray {
        val codec = opus
        if (codec != null) {
            try {
                val fs = Constants.FrameSize._320()
                val encodedShorts: ShortArray? = codec.encode(pcm, fs)
                if (encodedShorts != null) {
                    val bytes = codec.convert(encodedShorts) ?: return shortArrayToByteArray(pcm)
                    return bytes
                }
            } catch (e: Exception) {
                Log.w(TAG, "Encode failed: ${e.message}")
            }
        }
        return shortArrayToByteArray(pcm)
    }

    /**
     * Decode Opus ByteArray → PCM ShortArray.
     * Uses decode(byte[], FrameSize) → byte[] then converts to short[].
     */
    fun decode(opusData: ByteArray): ShortArray {
        val codec = opus
        if (codec != null) {
            try {
                val fs = Constants.FrameSize._320()
                val decodedBytes: ByteArray? = codec.decode(opusData, fs)
                if (decodedBytes != null) {
                    val shorts = codec.convert(decodedBytes) ?: return byteArrayToShortArray(opusData)
                    return shorts
                }
            } catch (e: Exception) {
                Log.w(TAG, "Decode failed: ${e.message}")
            }
        }
        return byteArrayToShortArray(opusData)
    }

    fun decodePlc(): ShortArray {
        return ShortArray(FRAME_SIZE)
    }

    fun release() {
        try {
            opus?.encoderRelease()
            opus?.decoderRelease()
        } catch (e: Exception) {
            Log.w(TAG, "Release failed: ${e.message}")
        }
        opus = null
        initialized = false
    }

    private fun shortArrayToByteArray(shorts: ShortArray): ByteArray {
        val bytes = ByteArray(shorts.size * 2)
        for (i in shorts.indices) {
            bytes[i * 2] = (shorts[i].toInt() and 0xFF).toByte()
            bytes[i * 2 + 1] = (shorts[i].toInt() shr 8).toByte()
        }
        return bytes
    }

    private fun byteArrayToShortArray(bytes: ByteArray): ShortArray {
        val shorts = ShortArray(bytes.size / 2)
        for (i in shorts.indices) {
            shorts[i] = ((bytes[i * 2].toInt() and 0xFF) or
                    (bytes[i * 2 + 1].toInt() shl 8)).toShort()
        }
        return shorts
    }
}
