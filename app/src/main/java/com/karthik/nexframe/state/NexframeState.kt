package com.karthik.nexframe.state

import android.content.Context
import android.content.SharedPreferences
import android.graphics.drawable.Drawable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

enum class FpsMultiplier(val factor: Int, val targetFps: Int, val label: String, val subtitle: String) {
    X1(1, 60, "1x", "60 FPS Target • Buttery Smooth"),
    X2(2, 120, "2x", "120 FPS Target • Ultra Smooth"),
    X3(3, 144, "3x", "144 FPS Target • Extreme Smooth")
}

enum class GhostingProtection(val level: Int, val label: String, val description: String) {
    LOW(0, "Low", "Allows wider motion interpolation on rapid turns"),
    MEDIUM(1, "Medium", "Balanced occlusion guard & fast-turn skip"),
    ULTRA(2, "Ultra", "Strict anti-ghosting: skips fast cuts, zero ghosting")
}

enum class FlowQuality(val level: Int, val shortSidePx: Int, val label: String) {
    PERFORMANCE(0, 416, "Performance"),
    BALANCED(1, 544, "Balanced"),
    ULTRA_QUALITY(2, 720, "Ultra Quality")
}

enum class RadixColorMode(val id: Int, val label: String) {
    OFF(0, "Original"),
    COLORFUL(1, "Colorful"),
    VIVID(2, "Vivid"),
    AMOLED_BLACK(3, "AMOLED Black"),
    HDR_BOOST(4, "HDR Boost")
}

enum class VoicePreset(val id: Int, val label: String) {
    NORMAL(0, "Normal"),
    DEEP(1, "Deep Voice"),
    ROBOT(2, "Robot"),
    GIRL(3, "Girl Voice"),
    KID(4, "Kid Voice"),
    MONSTER(5, "Monster"),
    ECHO(6, "Echo"),
    RADIO(7, "Radio")
}

enum class PerformanceMode(val label: String, val description: String) {
    BALANCED("Balanced", "Optimal thermal & frame pacing balance"),
    PERFORMANCE("Performance", "High priority frame interpolation & boost"),
    ULTRA("Ultra Performance", "Max optical flow precision & 144Hz pacing"),
    BATTERY_SAVER("Battery Saver", "Low power adaptive interpolation")
}

enum class EqPreset(val label: String, val bandsDb: IntArray) {
    FLAT("Flat", intArrayOf(0, 0, 0, 0, 0)),
    FPS_FOOTSTEPS("Footsteps", intArrayOf(-200, 0, 300, 900, 700)),
    BASS_BOOST("Bass Boost", intArrayOf(900, 600, 0, 0, 200)),
    CINEMATIC("3D Arena", intArrayOf(500, 200, -100, 400, 600)),
    COMPETITIVE("Competitive", intArrayOf(-300, 100, 500, 800, 500))
}

data class GameAppInfo(
    val packageName: String,
    val appName: String,
    val icon: Drawable? = null,
    val profile: GameProfile = GameProfile()
)

data class GameProfile(
    val fpsMode: FpsMultiplier = FpsMultiplier.X2,
    val colorMode: RadixColorMode = RadixColorMode.OFF,
    val voicePreset: VoicePreset = VoicePreset.NORMAL,
    val crosshairEnabled: Boolean = false,
    val crosshairStyle: Int = 0,
    val brightnessLock: Boolean = false,
    val dndEnabled: Boolean = false
)

data class BackgroundAppInfo(
    val packageName: String,
    val appName: String,
    val ramMb: Long
)

data class SoundboardClip(
    val id: String,
    val name: String,
    val uriString: String
)

data class PermissionStatus(
    val overlayGranted: Boolean = false,
    val mediaProjectionGranted: Boolean = false,
    val micGranted: Boolean = false,
    val notificationsGranted: Boolean = false,
    val usageAccessGranted: Boolean = false,
    val dndAccessGranted: Boolean = false
)

data class EngineTelemetry(
    val isRunning: Boolean = false,
    val nativeFps: Float = 0f,
    val generatedFps: Float = 0f,
    val inputLatencyMs: Float = 0f,
    val opticalFlowMs: Float = 0f,
    val interpMs: Float = 0f,
    val radixMs: Float = 0f,
    val frameTimeHistoryMs: List<Float> = emptyList(),
    val vulkanSupported: Boolean = false,
    val neonSupported: Boolean = false,
    val activeBackendLabel: String = "Initializing...",
    val adaptiveQualityLabel: String = "Balanced",
    val thermalWarning: Boolean = false,
    val globalMotionPx: Float = 0f,
    val sceneModeLabel: String = "Standby",
    val framesSkippedCount: Int = 0
)

data class DeviceStats(
    val cpuUsagePercent: Int = 0,
    val gpuUsagePercent: Int = 0,
    val ramUsedMb: Long = 0L,
    val ramTotalMb: Long = 0L,
    val batteryPercent: Int = 100,
    val batteryTempC: Float = 30.0f,
    val deviceTempC: Float = 32.0f,
    val batteryDrainPerHrOn: Float = 0f,
    val batteryDrainPerHrOff: Float = 0f,
    val thermalHistoryC: List<Float> = emptyList(),
    val pingMs: Int = -1,
    val jitterMs: Int = 0,
    val packetLossPercent: Int = 0,
    val activeDns: String = "Auto (ISP)",
    val touchSamplingHz: Int = 120,
    val currentDpi: Int = 420
)

data class NexframeUiState(
    // Engine Core (all toggles default OFF unless user enables)
    val fpsMultiplier: FpsMultiplier = FpsMultiplier.X2,
    val ghostingProtection: GhostingProtection = GhostingProtection.MEDIUM,
    val flowQuality: FlowQuality = FlowQuality.BALANCED,
    val framePacingEnabled: Boolean = true,
    val lowLatencyMode: Boolean = true,
    val adaptiveQualityEnabled: Boolean = true,
    val proofModeEnabled: Boolean = false,
    val proofColorHex: Int = 0x4ADE80, // Light green tint on generated warped frames
    val ghostingTestVectorsEnabled: Boolean = false,
    val beforeAfterBypass: Boolean = false,
    val autoStartOnGameLaunch: Boolean = false,
    val telemetry: EngineTelemetry = EngineTelemetry(),

    // Overlay & Crosshair & Eye Protection
    val overlayActive: Boolean = false,
    val overlayFpsHudEnabled: Boolean = true,
    val overlayOpacity: Float = 0.90f,
    val overlayScale: Float = 1.0f,
    val crosshairEnabled: Boolean = false,
    val crosshairStyle: Int = 0,
    val crosshairColorHex: Int = 0xFF06B6D4.toInt(),
    val crosshairSizeDp: Float = 28f,
    val brightnessLockEnabled: Boolean = false,
    val eyeProtectionLevel: Float = 0f,
    val nightModeEnabled: Boolean = false,

    // Radix Engine (defaults OFF so nothing modifies image unless chosen)
    val radixAiUpscale: Boolean = false,
    val radixAntiAliasing: Boolean = false,
    val radixTextureBoost: Boolean = false,
    val radixColorMode: RadixColorMode = RadixColorMode.OFF,
    val radixMotionBlur: Float = 0f,
    val radixSharpness: Float = 20f,
    val radixSaturation: Float = 50f,
    val radixContrast: Float = 50f,
    val radixGamma: Float = 50f,

    // Voice & Audio
    val voiceChangerActive: Boolean = false,
    val voicePreset: VoicePreset = VoicePreset.NORMAL,
    val voicePitch: Float = 1.0f,
    val voiceSpeed: Float = 1.0f,
    val voiceEcho: Float = 0f,
    val voiceBass: Float = 0f,
    val gameAudioEnhancerActive: Boolean = false,
    val bassBoostLevel: Float = 0f,
    val surround3dLevel: Float = 0f,
    val footstepEnhancerEnabled: Boolean = false,
    val eqPreset: EqPreset = EqPreset.FLAT,
    val soundboardClips: List<SoundboardClip> = emptyList(),

    // Booster & Recorder & Network
    val performanceMode: PerformanceMode = PerformanceMode.BALANCED,
    val touchResponseBoost: Boolean = false,
    val dndGamingMode: Boolean = false,
    val isRecording: Boolean = false,
    val recordingFps: Int = 60,
    val recordInternalAudio: Boolean = true,
    val lastScreenshotPath: String? = null,
    val lastRecordingPath: String? = null,
    val backgroundApps: List<BackgroundAppInfo> = emptyList(),
    val lastBoostFreedMb: Long = 0L,
    val isClearingRam: Boolean = false,
    val deviceStats: DeviceStats = DeviceStats(),

    // Games & Profiles
    val installedGames: List<GameAppInfo> = emptyList(),
    val activeGamePackage: String? = null,

    // Permissions
    val permissions: PermissionStatus = PermissionStatus()
)

object NexframeRepository {
    private const val PREFS_NAME = "nexframe_prefs"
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

    fun updateDeviceStats(transform: (DeviceStats) -> DeviceStats) {
        _state.update { it.copy(deviceStats = transform(it.deviceStats)) }
    }

    fun updatePermissions(perms: PermissionStatus) {
        _state.update { it.copy(permissions = perms) }
    }

    fun saveGameProfile(packageName: String, profile: GameProfile) {
        val p = prefs ?: return
        val obj = JSONObject().apply {
            put("fps", profile.fpsMode.name)
            put("color", profile.colorMode.name)
            put("voice", profile.voicePreset.name)
            put("crosshair", profile.crosshairEnabled)
            put("crosshairStyle", profile.crosshairStyle)
            put("brightness", profile.brightnessLock)
            put("dnd", profile.dndEnabled)
        }
        p.edit().putString("profile_$packageName", obj.toString()).apply()
        _state.update { st ->
            st.copy(
                installedGames = st.installedGames.map { g ->
                    if (g.packageName == packageName) g.copy(profile = profile) else g
                }
            )
        }
    }

    fun loadGameProfile(packageName: String): GameProfile {
        val p = prefs ?: return GameProfile()
        val raw = p.getString("profile_$packageName", null) ?: return GameProfile()
        return try {
            val obj = JSONObject(raw)
            GameProfile(
                fpsMode = FpsMultiplier.valueOf(obj.optString("fps", FpsMultiplier.X2.name)),
                colorMode = RadixColorMode.valueOf(obj.optString("color", RadixColorMode.OFF.name)),
                voicePreset = VoicePreset.valueOf(obj.optString("voice", VoicePreset.NORMAL.name)),
                crosshairEnabled = obj.optBoolean("crosshair", false),
                crosshairStyle = obj.optInt("crosshairStyle", 0),
                brightnessLock = obj.optBoolean("brightness", false),
                dndEnabled = obj.optBoolean("dnd", false)
            )
        } catch (_: Exception) {
            GameProfile()
        }
    }

    fun applyGameProfile(packageName: String) {
        val profile = loadGameProfile(packageName)
        update { st ->
            st.copy(
                activeGamePackage = packageName,
                fpsMultiplier = profile.fpsMode,
                radixColorMode = profile.colorMode,
                voicePreset = profile.voicePreset,
                crosshairEnabled = profile.crosshairEnabled,
                crosshairStyle = profile.crosshairStyle,
                brightnessLockEnabled = profile.brightnessLock,
                dndGamingMode = profile.dndEnabled
            )
        }
    }

    private fun loadFromPrefs(p: SharedPreferences) {
        val fpsName = p.getString("fpsMultiplier", FpsMultiplier.X2.name) ?: FpsMultiplier.X2.name
        val ghostName = p.getString("ghostingProtection", GhostingProtection.MEDIUM.name) ?: GhostingProtection.MEDIUM.name
        val qualName = p.getString("flowQuality", FlowQuality.BALANCED.name) ?: FlowQuality.BALANCED.name
        val colorName = p.getString("radixColorMode", RadixColorMode.OFF.name) ?: RadixColorMode.OFF.name
        val voiceName = p.getString("voicePreset", VoicePreset.NORMAL.name) ?: VoicePreset.NORMAL.name
        val perfName = p.getString("performanceMode", PerformanceMode.BALANCED.name) ?: PerformanceMode.BALANCED.name
        val eqName = p.getString("eqPreset", EqPreset.FLAT.name) ?: EqPreset.FLAT.name

        val clips = mutableListOf<SoundboardClip>()
        val rawClips = p.getString("soundboardClips", null)
        if (!rawClips.isNullOrEmpty()) {
            try {
                val arr = JSONArray(rawClips)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    clips.add(SoundboardClip(o.getString("id"), o.getString("name"), o.getString("uri")))
                }
            } catch (_: Exception) {}
        }

        _state.update { st ->
            st.copy(
                fpsMultiplier = runCatching { FpsMultiplier.valueOf(fpsName) }.getOrDefault(FpsMultiplier.X2),
                ghostingProtection = runCatching { GhostingProtection.valueOf(ghostName) }.getOrDefault(GhostingProtection.MEDIUM),
                flowQuality = runCatching { FlowQuality.valueOf(qualName) }.getOrDefault(FlowQuality.BALANCED),
                framePacingEnabled = p.getBoolean("framePacingEnabled", true),
                lowLatencyMode = p.getBoolean("lowLatencyMode", true),
                adaptiveQualityEnabled = p.getBoolean("adaptiveQualityEnabled", true),
                proofModeEnabled = p.getBoolean("proofModeEnabled", false),
                ghostingTestVectorsEnabled = p.getBoolean("ghostingTestVectorsEnabled", false),
                autoStartOnGameLaunch = p.getBoolean("autoStartOnGameLaunch", false),
                overlayFpsHudEnabled = p.getBoolean("overlayFpsHudEnabled", true),
                overlayOpacity = p.getFloat("overlayOpacity", 0.90f),
                overlayScale = p.getFloat("overlayScale", 1.0f),
                crosshairEnabled = p.getBoolean("crosshairEnabled", false),
                crosshairStyle = p.getInt("crosshairStyle", 0),
                crosshairColorHex = p.getInt("crosshairColorHex", 0xFF06B6D4.toInt()),
                crosshairSizeDp = p.getFloat("crosshairSizeDp", 28f),
                brightnessLockEnabled = p.getBoolean("brightnessLockEnabled", false),
                eyeProtectionLevel = p.getFloat("eyeProtectionLevel", 0f),
                nightModeEnabled = p.getBoolean("nightModeEnabled", false),
                radixAiUpscale = p.getBoolean("radixAiUpscale", false),
                radixAntiAliasing = p.getBoolean("radixAntiAliasing", false),
                radixTextureBoost = p.getBoolean("radixTextureBoost", false),
                radixColorMode = runCatching { RadixColorMode.valueOf(colorName) }.getOrDefault(RadixColorMode.OFF),
                radixMotionBlur = p.getFloat("radixMotionBlur", 0f),
                radixSharpness = p.getFloat("radixSharpness", 20f),
                radixSaturation = p.getFloat("radixSaturation", 50f),
                radixContrast = p.getFloat("radixContrast", 50f),
                radixGamma = p.getFloat("radixGamma", 50f),
                voicePreset = runCatching { VoicePreset.valueOf(voiceName) }.getOrDefault(VoicePreset.NORMAL),
                voicePitch = p.getFloat("voicePitch", 1.0f),
                voiceSpeed = p.getFloat("voiceSpeed", 1.0f),
                voiceEcho = p.getFloat("voiceEcho", 0f),
                voiceBass = p.getFloat("voiceBass", 0f),
                bassBoostLevel = p.getFloat("bassBoostLevel", 0f),
                surround3dLevel = p.getFloat("surround3dLevel", 0f),
                footstepEnhancerEnabled = p.getBoolean("footstepEnhancerEnabled", false),
                eqPreset = runCatching { EqPreset.valueOf(eqName) }.getOrDefault(EqPreset.FLAT),
                performanceMode = runCatching { PerformanceMode.valueOf(perfName) }.getOrDefault(PerformanceMode.BALANCED),
                touchResponseBoost = p.getBoolean("touchResponseBoost", false),
                dndGamingMode = p.getBoolean("dndGamingMode", false),
                recordingFps = p.getInt("recordingFps", 60),
                recordInternalAudio = p.getBoolean("recordInternalAudio", true),
                soundboardClips = clips
            )
        }
    }

    private fun saveToPrefs() {
        val p = prefs ?: return
        val st = _state.value
        val arr = JSONArray()
        st.soundboardClips.forEach { clip ->
            arr.put(JSONObject().apply {
                put("id", clip.id)
                put("name", clip.name)
                put("uri", clip.uriString)
            })
        }
        p.edit()
            .putString("fpsMultiplier", st.fpsMultiplier.name)
            .putString("ghostingProtection", st.ghostingProtection.name)
            .putString("flowQuality", st.flowQuality.name)
            .putBoolean("framePacingEnabled", st.framePacingEnabled)
            .putBoolean("lowLatencyMode", st.lowLatencyMode)
            .putBoolean("adaptiveQualityEnabled", st.adaptiveQualityEnabled)
            .putBoolean("proofModeEnabled", st.proofModeEnabled)
            .putBoolean("ghostingTestVectorsEnabled", st.ghostingTestVectorsEnabled)
            .putBoolean("autoStartOnGameLaunch", st.autoStartOnGameLaunch)
            .putBoolean("overlayFpsHudEnabled", st.overlayFpsHudEnabled)
            .putFloat("overlayOpacity", st.overlayOpacity)
            .putFloat("overlayScale", st.overlayScale)
            .putBoolean("crosshairEnabled", st.crosshairEnabled)
            .putInt("crosshairStyle", st.crosshairStyle)
            .putInt("crosshairColorHex", st.crosshairColorHex)
            .putFloat("crosshairSizeDp", st.crosshairSizeDp)
            .putBoolean("brightnessLockEnabled", st.brightnessLockEnabled)
            .putFloat("eyeProtectionLevel", st.eyeProtectionLevel)
            .putBoolean("nightModeEnabled", st.nightModeEnabled)
            .putBoolean("radixAiUpscale", st.radixAiUpscale)
            .putBoolean("radixAntiAliasing", st.radixAntiAliasing)
            .putBoolean("radixTextureBoost", st.radixTextureBoost)
            .putString("radixColorMode", st.radixColorMode.name)
            .putFloat("radixMotionBlur", st.radixMotionBlur)
            .putFloat("radixSharpness", st.radixSharpness)
            .putFloat("radixSaturation", st.radixSaturation)
            .putFloat("radixContrast", st.radixContrast)
            .putFloat("radixGamma", st.radixGamma)
            .putString("voicePreset", st.voicePreset.name)
            .putFloat("voicePitch", st.voicePitch)
            .putFloat("voiceSpeed", st.voiceSpeed)
            .putFloat("voiceEcho", st.voiceEcho)
            .putFloat("voiceBass", st.voiceBass)
            .putFloat("bassBoostLevel", st.bassBoostLevel)
            .putFloat("surround3dLevel", st.surround3dLevel)
            .putBoolean("footstepEnhancerEnabled", st.footstepEnhancerEnabled)
            .putString("eqPreset", st.eqPreset.name)
            .putString("performanceMode", st.performanceMode.name)
            .putBoolean("touchResponseBoost", st.touchResponseBoost)
            .putBoolean("dndGamingMode", st.dndGamingMode)
            .putInt("recordingFps", st.recordingFps)
            .putBoolean("recordInternalAudio", st.recordInternalAudio)
            .putString("soundboardClips", arr.toString())
            .apply()
    }
}
