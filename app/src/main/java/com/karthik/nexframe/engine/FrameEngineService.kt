package com.karthik.nexframe.engine

import android.app.Activity
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.karthik.nexframe.MainActivity
import com.karthik.nexframe.NexframeApp
import com.karthik.nexframe.R
import com.karthik.nexframe.overlay.OverlayService
import com.karthik.nexframe.state.NexframeRepository

class FrameEngineService : Service() {

    companion object {
        const val ACTION_START_ENGINE = "com.karthik.nexframe.action.START_ENGINE"
        const val ACTION_STOP_ENGINE = "com.karthik.nexframe.action.STOP_ENGINE"
        const val ACTION_START_WITH_RECORDING = "com.karthik.nexframe.action.START_WITH_RECORDING"
        const val ACTION_START_RECORDING = "com.karthik.nexframe.action.START_RECORDING"
        const val ACTION_STOP_RECORDING = "com.karthik.nexframe.action.STOP_RECORDING"
        const val ACTION_SCREENSHOT = "com.karthik.nexframe.action.SCREENSHOT"

        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "result_data"
        private const val NOTIF_ID = 1001

        fun stop(context: Context) {
            context.stopService(Intent(context, FrameEngineService::class.java))
        }

        fun takeScreenshot(context: Context) {
            if (!NexframeRepository.state.value.telemetry.isRunning) return
            val intent = Intent(context, FrameEngineService::class.java).apply {
                action = ACTION_SCREENSHOT
            }
            context.startService(intent)
        }

        fun toggleRecording(context: Context) {
            val st = NexframeRepository.state.value
            if (!st.telemetry.isRunning) {
                MediaProjectionRequestActivity.launch(context, startRecording = true)
                return
            }
            val intent = Intent(context, FrameEngineService::class.java).apply {
                action = if (st.isRecording) ACTION_STOP_RECORDING else ACTION_START_RECORDING
            }
            context.startService(intent)
        }
    }

    private var frameEngine: FrameEngine? = null

    override fun onCreate() {
        super.onCreate()
        frameEngine = FrameEngine(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_ENGINE, ACTION_START_WITH_RECORDING -> {
                startForegroundCompat()
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                @Suppress("DEPRECATION")
                val data: Intent? = intent.getParcelableExtra(EXTRA_DATA)
                if (resultCode == Activity.RESULT_OK && data != null) {
                    val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    val projection = mpm.getMediaProjection(resultCode, data)
                    if (projection != null) {
                        if (Settings.canDrawOverlays(this) && !NexframeRepository.state.value.overlayActive) {
                            OverlayService.start(this)
                        }
                        frameEngine?.start(projection)
                        NexframeRepository.updatePermissions(
                            NexframeRepository.state.value.permissions.copy(mediaProjectionGranted = true)
                        )
                        if (intent.action == ACTION_START_WITH_RECORDING) {
                            frameEngine?.startRecording(NexframeRepository.state.value.recordingFps)
                        }
                    } else {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                } else {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
            ACTION_START_RECORDING -> {
                frameEngine?.startRecording(NexframeRepository.state.value.recordingFps)
            }
            ACTION_STOP_RECORDING -> {
                frameEngine?.stopRecording()
            }
            ACTION_SCREENSHOT -> {
                frameEngine?.requestScreenshot()
            }
            ACTION_STOP_ENGINE -> {
                frameEngine?.stop()
                OverlayService.stop(this)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundCompat() {
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingOpen = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, FrameEngineService::class.java).apply {
            action = ACTION_STOP_ENGINE
        }
        val pendingStop = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val st = NexframeRepository.state.value
        return NotificationCompat.Builder(this, NexframeApp.CHANNEL_ENGINE)
            .setContentTitle("NEXFRAME Engine Active (${st.fpsMultiplier.targetFps} FPS)")
            .setContentText("CRAFTED BY K A R T H I K • Motion-Compensated Warping")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(pendingOpen)
            .addAction(0, "STOP", pendingStop)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        frameEngine?.stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
