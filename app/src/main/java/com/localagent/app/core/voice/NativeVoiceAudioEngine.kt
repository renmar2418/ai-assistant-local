package com.localagent.app.core.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

data class VoiceAudioTelemetry(
    val active: Boolean = false,
    val muted: Boolean = false,
    val speakerOn: Boolean = true,
    val headsetConnected: Boolean = false,
    val hardwareAecAttached: Boolean = false,
    val hardwareNsAttached: Boolean = false,
    val inputLevel: Float = 0f,
    val audioRouteLabel: String = "Speaker"
)

/**
 * Full-duplex Android Live Voice audio session controller:
 * - Switches `AudioManager` into `MODE_IN_COMMUNICATION` for hardware echo cancellation
 * - Automatically routes to Bluetooth / wired headset when connected, else Speakerphone
 * - Opens 16 kHz mono PCM16 `AudioRecord` with `VOICE_COMMUNICATION` source and attaches
 *   hardware `AcousticEchoCanceler` and `NoiseSuppressor` when available
 * - Publishes normalized real-time RMS microphone energy ([telemetry]) for live UI feedback
 * - Provides `VOICE_COMMUNICATION` [AudioAttributes] for TTS playback to prevent speaker echo loops
 */
class NativeVoiceAudioEngine(private val context: Context) {

    private val _telemetry = MutableStateFlow(VoiceAudioTelemetry())
    val telemetry: StateFlow<VoiceAudioTelemetry> = _telemetry.asStateFlow()

    private val running = AtomicBoolean(false)
    private var previousAudioMode: Int = AudioManager.MODE_NORMAL
    private var previousSpeakerOn: Boolean = false
    private var audioRecord: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private var captureThread: Thread? = null

    fun createVoicePlaybackAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    @SuppressLint("MissingPermission")
    fun startSession(preferSpeaker: Boolean = true): Result<VoiceAudioTelemetry> = runCatching {
        if (running.get()) return@runCatching _telemetry.value

        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val headset = am != null && detectHeadsetConnected(am)
        if (am != null) {
            previousAudioMode = am.mode
            @Suppress("DEPRECATION")
            previousSpeakerOn = am.isSpeakerphoneOn
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            applyAudioRoute(am, useSpeaker = preferSpeaker && !headset)
        }

        val sampleRate = 16_000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(2048)

        var aecAttached = false
        var nsAttached = false
        val rec = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
        }.getOrNull()

        if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) {
            audioRecord = rec
            val sessionId = rec.audioSessionId
            if (AcousticEchoCanceler.isAvailable()) {
                runCatching {
                    aec = AcousticEchoCanceler.create(sessionId)?.apply {
                        enabled = true
                        aecAttached = enabled
                    }
                }
            }
            if (NoiseSuppressor.isAvailable()) {
                runCatching {
                    ns = NoiseSuppressor.create(sessionId)?.apply {
                        enabled = true
                        nsAttached = enabled
                    }
                }
            }
            running.set(true)
            rec.startRecording()
            captureThread = Thread({
                val buf = ShortArray(640)
                while (running.get()) {
                    val read = runCatching { rec.read(buf, 0, buf.size) }.getOrDefault(-1)
                    if (read > 0) {
                        val level = if (_telemetry.value.muted) 0f else computeNormalizedRms(buf, read)
                        _telemetry.value = _telemetry.value.copy(inputLevel = level)
                    } else {
                        break
                    }
                }
            }, "NativeVoiceAudioMeter").apply {
                isDaemon = true
                start()
            }
        } else {
            running.set(true)
            runCatching { rec?.release() }
        }

        val speakerActive = preferSpeaker && !headset
        val next = VoiceAudioTelemetry(
            active = true,
            muted = false,
            speakerOn = speakerActive,
            headsetConnected = headset,
            hardwareAecAttached = aecAttached,
            hardwareNsAttached = nsAttached,
            inputLevel = 0f,
            audioRouteLabel = when {
                headset -> "Headset / BT"
                speakerActive -> "Speaker"
                else -> "Earpiece"
            }
        )
        _telemetry.value = next
        next
    }

    fun setMuted(muted: Boolean) {
        _telemetry.value = _telemetry.value.copy(
            muted = muted,
            inputLevel = if (muted) 0f else _telemetry.value.inputLevel
        )
    }

    fun setSpeakerEnabled(enabled: Boolean) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val headset = am != null && detectHeadsetConnected(am)
        if (am != null) {
            applyAudioRoute(am, useSpeaker = enabled && !headset)
        }
        val effectiveSpeaker = enabled && !headset
        _telemetry.value = _telemetry.value.copy(
            speakerOn = effectiveSpeaker,
            headsetConnected = headset,
            audioRouteLabel = when {
                headset -> "Headset / BT"
                effectiveSpeaker -> "Speaker"
                else -> "Earpiece"
            }
        )
    }

    fun stopSession() {
        running.set(false)
        runCatching { captureThread?.interrupt() }
        captureThread = null
        runCatching { aec?.release() }
        aec = null
        runCatching { ns?.release() }
        ns = null
        runCatching {
            audioRecord?.stop()
            audioRecord?.release()
        }
        audioRecord = null

        val am = runCatching { context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }.getOrNull()
        if (am != null) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    am.clearCommunicationDevice()
                }
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = previousSpeakerOn
                am.mode = previousAudioMode
            }
        }
        _telemetry.value = VoiceAudioTelemetry()
    }

    private fun detectHeadsetConnected(am: AudioManager): Boolean {
        val outputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull()
            ?: return false
        return outputs.any { dev ->
            dev.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                dev.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                dev.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
    }

    private fun applyAudioRoute(am: AudioManager, useSpeaker: Boolean) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val targetType = if (useSpeaker) {
                    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                } else {
                    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                }
                val device = am.availableCommunicationDevices.firstOrNull { it.type == targetType }
                if (device != null) {
                    am.setCommunicationDevice(device)
                    return
                }
            }
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = useSpeaker
        }
    }

    companion object {
        fun computeNormalizedRms(samples: ShortArray, count: Int): Float {
            if (count <= 0) return 0f
            var sumSq = 0.0
            for (i in 0 until count.coerceAtMost(samples.size)) {
                val v = samples[i].toDouble() / 32768.0
                sumSq += v * v
            }
            val rms = sqrt(sumSq / count)
            return (rms * 4.5).toFloat().coerceIn(0f, 1f)
        }
    }
}
