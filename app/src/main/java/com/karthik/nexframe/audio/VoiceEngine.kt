package com.karthik.nexframe.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer
import android.net.Uri
import android.os.Process
import com.karthik.nexframe.nativebridge.NativeBridge
import com.karthik.nexframe.state.EqPreset
import com.karthik.nexframe.state.NexframeRepository
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.max

@Suppress("DEPRECATION")
class VoiceEngine(private val context: Context) {

    private val voiceRunning = AtomicBoolean(false)
    private var voiceThread: Thread? = null
    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null

    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var virtualizer: Virtualizer? = null
    private var soundboardPlayer: MediaPlayer? = null

    @SuppressLint("MissingPermission")
    fun startVoiceChanger() {
        if (voiceRunning.getAndSet(true)) return

        val sampleRate = 48000
        val minRecBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val minPlayBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufBytes = max(1024, max(minRecBuf, minPlayBuf))

        try {
            val rec = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufBytes
            )
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                track.release()
                voiceRunning.set(false)
                return
            }

            audioRecord = rec
            audioTrack = track
            rec.startRecording()
            track.play()

            NexframeRepository.update { it.copy(voiceChangerActive = true) }

            voiceThread = thread(start = true, name = "NexframeVoiceDSP") {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
                val shortBuf = ShortArray(512)
                while (voiceRunning.get()) {
                    val st = NexframeRepository.state.value
                    NativeBridge.nativeSetVoiceConfig(
                        preset = st.voicePreset.id,
                        pitch = st.voicePitch,
                        speed = st.voiceSpeed,
                        echo = st.voiceEcho,
                        bass = st.voiceBass,
                        sampleRate = sampleRate
                    )
                    val read = rec.read(shortBuf, 0, shortBuf.size)
                    if (read > 0) {
                        NativeBridge.nativeProcessVoicePcm16(shortBuf, read)
                        track.write(shortBuf, 0, read)
                    }
                }
            }
        } catch (_: Throwable) {
            stopVoiceChanger()
        }
    }

    fun stopVoiceChanger() {
        voiceRunning.set(false)
        try {
            voiceThread?.join(300)
        } catch (_: Throwable) {}
        voiceThread = null

        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (_: Throwable) {}
        audioRecord = null

        try {
            audioTrack?.stop()
            audioTrack?.release()
        } catch (_: Throwable) {}
        audioTrack = null

        NexframeRepository.update { it.copy(voiceChangerActive = false) }
    }

    fun applyGameAudioEnhancer(
        enabled: Boolean,
        bassLevel: Float,
        surroundLevel: Float,
        footstepEnhancer: Boolean,
        preset: EqPreset
    ) {
        if (!enabled) {
            releaseAudioEffects()
            NexframeRepository.update { it.copy(gameAudioEnhancerActive = false) }
            return
        }

        try {
            val sessionId = 0 // Global output mix
            if (equalizer == null) {
                equalizer = Equalizer(100, sessionId).apply { this.enabled = true }
            }
            if (bassBoost == null) {
                bassBoost = BassBoost(100, sessionId).apply { this.enabled = true }
            }
            if (virtualizer == null) {
                virtualizer = Virtualizer(100, sessionId).apply { this.enabled = true }
            }

            bassBoost?.let { bb ->
                if (bb.strengthSupported) {
                    bb.setStrength(((bassLevel / 100f) * 1000f).toInt().coerceIn(0, 1000).toShort())
                }
            }

            virtualizer?.let { vz ->
                if (vz.strengthSupported) {
                    vz.setStrength(((surroundLevel / 100f) * 1000f).toInt().coerceIn(0, 1000).toShort())
                }
            }

            equalizer?.let { eq ->
                val numBands = eq.numberOfBands.toInt()
                val range = eq.bandLevelRange
                val minDb = range[0].toInt()
                val maxDb = range[1].toInt()
                val targetBands = if (footstepEnhancer) EqPreset.FPS_FOOTSTEPS.bandsDb else preset.bandsDb

                for (b in 0 until numBands) {
                    val idx = (b * targetBands.size) / max(1, numBands)
                    val level = targetBands[idx.coerceIn(0, targetBands.size - 1)].coerceIn(minDb, maxDb)
                    eq.setBandLevel(b.toShort(), level.toShort())
                }
            }

            NexframeRepository.update { it.copy(gameAudioEnhancerActive = true) }
        } catch (_: Throwable) {
            // Some OEMs restrict session 0; still update state cleanly without crashing
            NexframeRepository.update { it.copy(gameAudioEnhancerActive = enabled) }
        }
    }

    fun playSoundboardClip(uriString: String) {
        try {
            soundboardPlayer?.release()
            soundboardPlayer = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(context, Uri.parse(uriString))
                setOnCompletionListener { mp ->
                    mp.release()
                    if (soundboardPlayer == mp) soundboardPlayer = null
                }
                prepareAsync()
                setOnPreparedListener { it.start() }
            }
        } catch (_: Throwable) {}
    }

    fun releaseAudioEffects() {
        try { equalizer?.release() } catch (_: Throwable) {}
        try { bassBoost?.release() } catch (_: Throwable) {}
        try { virtualizer?.release() } catch (_: Throwable) {}
        equalizer = null
        bassBoost = null
        virtualizer = null
    }

    fun releaseAll() {
        stopVoiceChanger()
        releaseAudioEffects()
        try { soundboardPlayer?.release() } catch (_: Throwable) {}
        soundboardPlayer = null
    }
}
