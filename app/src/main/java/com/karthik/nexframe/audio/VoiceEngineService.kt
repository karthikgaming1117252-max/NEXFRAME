package com.karthik.nexframe.audio

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.karthik.nexframe.MainActivity
import com.karthik.nexframe.NexframeApp
import com.karthik.nexframe.R
import com.karthik.nexframe.state.NexframeRepository

class VoiceEngineService : Service() {

    companion object {
        const val ACTION_START_VOICE = "com.karthik.nexframe.action.START_VOICE"
        const val ACTION_STOP_VOICE = "com.karthik.nexframe.action.STOP_VOICE"
        const val ACTION_APPLY_AUDIO_ENHANCER = "com.karthik.nexframe.action.APPLY_AUDIO_ENHANCER"
        const val ACTION_PLAY_CLIP = "com.karthik.nexframe.action.PLAY_CLIP"
        const val EXTRA_CLIP_URI = "clip_uri"
        private const val NOTIF_ID = 1003

        fun startVoice(context: Context) {
            val intent = Intent(context, VoiceEngineService::class.java).apply {
                action = ACTION_START_VOICE
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopVoice(context: Context) {
            val intent = Intent(context, VoiceEngineService::class.java).apply {
                action = ACTION_STOP_VOICE
            }
            context.startService(intent)
        }

        fun syncAudioEnhancer(context: Context) {
            val intent = Intent(context, VoiceEngineService::class.java).apply {
                action = ACTION_APPLY_AUDIO_ENHANCER
            }
            context.startService(intent)
        }

        fun playClip(context: Context, uriString: String) {
            val intent = Intent(context, VoiceEngineService::class.java).apply {
                action = ACTION_PLAY_CLIP
                putExtra(EXTRA_CLIP_URI, uriString)
            }
            context.startService(intent)
        }
    }

    private var voiceEngine: VoiceEngine? = null

    override fun onCreate() {
        super.onCreate()
        voiceEngine = VoiceEngine(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_VOICE -> {
                startForegroundCompat()
                voiceEngine?.startVoiceChanger()
            }
            ACTION_STOP_VOICE -> {
                voiceEngine?.stopVoiceChanger()
                if (!NexframeRepository.state.value.gameAudioEnhancerActive) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
            ACTION_APPLY_AUDIO_ENHANCER -> {
                val st = NexframeRepository.state.value
                voiceEngine?.applyGameAudioEnhancer(
                    enabled = st.gameAudioEnhancerActive,
                    bassLevel = st.bassBoostLevel,
                    surroundLevel = st.surround3dLevel,
                    footstepEnhancer = st.footstepEnhancerEnabled,
                    preset = st.eqPreset
                )
            }
            ACTION_PLAY_CLIP -> {
                val uri = intent.getStringExtra(EXTRA_CLIP_URI)
                if (!uri.isNullOrEmpty()) {
                    voiceEngine?.playSoundboardClip(uri)
                }
            }
        }
        return START_STICKY
    }

    private fun startForegroundCompat() {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingOpen = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, VoiceEngineService::class.java).apply {
            action = ACTION_STOP_VOICE
        }
        val pendingStop = PendingIntent.getService(
            this, 2, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif: Notification = NotificationCompat.Builder(this, NexframeApp.CHANNEL_VOICE)
            .setContentTitle("NEXFRAME Voice Changer Active")
            .setContentText("Preset: ${NexframeRepository.state.value.voicePreset.label}")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(pendingOpen)
            .addAction(0, "STOP", pendingStop)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    override fun onDestroy() {
        voiceEngine?.releaseAll()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
