package com.karthik.nexframe.state

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class FpsMultiplier(val factor: Int, val targetFps: Int, val label: String, val subtitle: String) {
    X1(1, 60, "1x", "60 FPS Target • Smooth"),
    X2(2, 120, "2x", "120 FPS Target • Ultra Smooth"),
    X3(3, 144, "3x", "144 FPS Target • Extreme Smooth")
}

data class BackgroundAppInfo(
    val packageName: String,
    val appName: String,
    val sizeMb: Long
)

data class PermissionStatus(
    val overlayGranted: Boolean = false,
    val mediaProjectionGranted: Boolean = false,
    val notificationsGranted: Boolean = false
)

data class EngineTelemetry(
    val isRunning: Boolean = false,
    val nativeFps: Float = 0f,
    val generatedFps: Float = 0f,
    val inputLatencyMs: Float = 0f,
    val opticalFlowMs: Float = 0f,
    val interpMs: Float = 0f,
    val frameTimeHistoryMs: List<Float> = emptyList(),
    val vulkanSupported: Boolean = false,
    val neonSupported: Boolean = false,
    val activeBackendLabel: String = "Ready",
    val adaptiveQualityLabel: String = "Standard"
)

data class RamStats(
    val ramUsedMb: Long = 0L,
    val ramFreeMb: Long = 0L,
    val ramTotalMb: Long = 0L
)

data class NexframeUiState(
    // Frame Generation (everything starts OFF — user controls what turns on)
    val fpsMultiplier: FpsMultiplier = FpsMultiplier.X2,
    val proofModeEnabled: Boolean = false,
    val proofColorHex: Int = 0x00F5FF,
    val telemetry: EngineTelemetry = EngineTelemetry(),

    // FPS Smoothness
    val framePacingEnabled: Boolean = false,
    val lowLatencyMode: Boolean = false,
    val adaptiveQualityEnabled: Boolean = false,

    // Minimal Overlay HUD (never auto-started)
    val overlayActive: Boolean = false,
    val overlayFpsHudEnabled: Boolean = true,
    val overlayOpacity: Float = 0.88f,

    // RAM Clearing
    val ramStats: RamStats = RamStats(),
    val backgroundApps: List<BackgroundAppInfo> = emptyList(),
    val lastBoostFreedMb: Long = 0L,
    val isClearingRam: Boolean = false,

    // Permissions
    val permissions: PermissionStatus = PermissionStatus()
)

object NexframeRepository {
    private const val PREFS_NAME = "nexframe_clean_prefs"
    private var prefs: SharedPreferences? = null

    private val _state = MutableStateFlow(NexframeUiState())
    val state: StateFlow<NexframeUiState> = _state.asStateFlow()

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = p
        loadFromPrefs(p)
    }

    fun update(transform: (NexframeUiState) -> NexframeUiState) {
        _state.update(transform)
        saveToPrefs()
    }

    fun updateTelemetry(transform: (EngineTelemetry) -> EngineTelemetry) {
        _state.update { it.copy(telemetry = transform(it.telemetry)) }
    }

    fun updateRamStats(stats: RamStats) {
        _state.update { it.copy(ramStats = stats) }
    }

    fun updatePermissions(perms: PermissionStatus) {
        _state.update { it.copy(permissions = perms) }
    }

    private fun loadFromPrefs(p: SharedPreferences) {
        val fpsName = p.getString("fpsMultiplier", FpsMultiplier.X2.name) ?: FpsMultiplier.X2.name
        _state.update { st ->
            st.copy(
                fpsMultiplier = runCatching { FpsMultiplier.valueOf(fpsName) }.getOrDefault(FpsMultiplier.X2),
                framePacingEnabled = p.getBoolean("framePacingEnabled", false),
                lowLatencyMode = p.getBoolean("lowLatencyMode", false),
                adaptiveQualityEnabled = p.getBoolean("adaptiveQualityEnabled", false),
                proofModeEnabled = p.getBoolean("proofModeEnabled", false),
                overlayFpsHudEnabled = p.getBoolean("overlayFpsHudEnabled", true),
                overlayOpacity = p.getFloat("overlayOpacity", 0.88f)
            )
        }
    }

    private fun saveToPrefs() {
        val p = prefs ?: return
        val st = _state.value
        p.edit()
            .putString("fpsMultiplier", st.fpsMultiplier.name)
            .putBoolean("framePacingEnabled", st.framePacingEnabled)
            .putBoolean("lowLatencyMode", st.lowLatencyMode)
            .putBoolean("adaptiveQualityEnabled", st.adaptiveQualityEnabled)
            .putBoolean("proofModeEnabled", st.proofModeEnabled)
            .putBoolean("overlayFpsHudEnabled", st.overlayFpsHudEnabled)
            .putFloat("overlayOpacity", st.overlayOpacity)
            .apply()
    }
}
