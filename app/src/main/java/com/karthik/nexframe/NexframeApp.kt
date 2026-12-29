package com.karthik.nexframe

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.karthik.nexframe.nativebridge.NativeBridge
import com.karthik.nexframe.state.NexframeRepository

class NexframeApp : Application() {

    companion object {
        const val CHANNEL_ENGINE = "nexframe_engine_channel"
        const val CHANNEL_OVERLAY = "nexframe_overlay_channel"
        const val CHANNEL_VOICE = "nexframe_voice_channel"
    }

    override fun onCreate() {
        super.onCreate()
        NexframeRepository.init(this)
        createNotificationChannels()

        try {
            val info = NativeBridge.nativeInit()
            val vulkanSupported = info.getOrElse(0) { 0 } == 1
            val neonSupported = info.getOrElse(1) { 0 } == 1
            val backend = info.getOrElse(2) { 0 }
            val backendLabel = when (backend) {
                2 -> "Vulkan Compute + NEON"
                1 -> "OpenGL ES Fallback"
                else -> if (neonSupported) "CPU NEON SIMD" else "CPU Portable"
            }
            NexframeRepository.updateTelemetry {
                it.copy(
                    vulkanSupported = vulkanSupported,
                    neonSupported = neonSupported,
                    activeBackendLabel = backendLabel
                )
            }
        } catch (_: Throwable) {
            NexframeRepository.updateTelemetry {
                it.copy(activeBackendLabel = "CPU Fallback")
            }
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val engineChannel = NotificationChannel(
                CHANNEL_ENGINE,
                "NEXFRAME Frame Engine",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Real-time frame interpolation & screen recording"
            }
            val overlayChannel = NotificationChannel(
                CHANNEL_OVERLAY,
                "NEXFRAME Gaming Overlay",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Floating control bubble, crosshair and FPS HUD"
            }
            val voiceChannel = NotificationChannel(
                CHANNEL_VOICE,
                "NEXFRAME Voice Engine",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Real-time voice changer and game audio enhancer"
            }
            nm.createNotificationChannel(engineChannel)
            nm.createNotificationChannel(overlayChannel)
            nm.createNotificationChannel(voiceChannel)
        }
    }
}
