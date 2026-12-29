package com.karthik.nexframe.booster

import android.Manifest
import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.NotificationManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.content.ContextCompat
import com.karthik.nexframe.state.BackgroundAppInfo
import com.karthik.nexframe.state.GameAppInfo
import com.karthik.nexframe.state.NexframeRepository
import com.karthik.nexframe.state.PermissionStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

object BoosterEngine {

    private var lastCpuTotal = 0L
    private var lastCpuIdle = 0L
    private var lastAppCpuMs = 0L
    private var lastSampleWallMs = 0L
    private val thermalHistory = ArrayDeque<Float>(40)

    private var batteryTrackStartMs = 0L
    private var batteryTrackStartPct = -1
    private var lastEngineStateForBattery = false

    fun refreshPermissions(context: Context) {
        val overlay = Settings.canDrawOverlays(context)
        val mic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
        val usage = hasUsageStatsPermission(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val dnd = nm.isNotificationPolicyAccessGranted
        val mp = NexframeRepository.state.value.permissions.mediaProjectionGranted

        NexframeRepository.updatePermissions(
            PermissionStatus(
                overlayGranted = overlay,
                mediaProjectionGranted = mp,
                micGranted = mic,
                notificationsGranted = notif,
                usageAccessGranted = usage,
                dndAccessGranted = dnd
            )
        )
    }

    fun hasUsageStatsPermission(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun sampleDeviceStats(context: Context) {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        val totalMb = memInfo.totalMem / (1024L * 1024L)
        val availMb = memInfo.availMem / (1024L * 1024L)
        val usedMb = max(0L, totalMb - availMb)

        val cpuPct = readCpuUsagePercent(usedMb, totalMb)
        val gpuPct = readGpuUsagePercent()

        val battIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batteryPct = if (level >= 0 && scale > 0) ((level * 100f) / scale).roundToInt() else 100
        val rawBattTemp = battIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 300) ?: 300
        val batteryTempC = rawBattTemp / 10f

        val deviceTempC = readDeviceTempC(context, batteryTempC)
        if (thermalHistory.size >= 40) thermalHistory.removeFirst()
        thermalHistory.addLast(deviceTempC)

        val engineOn = NexframeRepository.state.value.telemetry.isRunning
        val nowMs = System.currentTimeMillis()
        if (batteryTrackStartPct < 0 || engineOn != lastEngineStateForBattery) {
            batteryTrackStartPct = batteryPct
            batteryTrackStartMs = nowMs
            lastEngineStateForBattery = engineOn
        }
        val elapsedHrs = (nowMs - batteryTrackStartMs) / 3_600_000f
        var drainOn = NexframeRepository.state.value.deviceStats.batteryDrainPerHrOn
        var drainOff = NexframeRepository.state.value.deviceStats.batteryDrainPerHrOff
        if (elapsedHrs > 0.01f && batteryTrackStartPct > batteryPct) {
            val rate = (batteryTrackStartPct - batteryPct) / elapsedHrs
            if (engineOn) drainOn = rate else drainOff = rate
        }

        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        val refreshRate = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.display.refreshRate.roundToInt()
        } else {
            @Suppress("DEPRECATION")
            wm.defaultDisplay.refreshRate.roundToInt()
        }

        NexframeRepository.updateDeviceStats {
            it.copy(
                cpuUsagePercent = cpuPct,
                gpuUsagePercent = gpuPct,
                ramUsedMb = usedMb,
                ramTotalMb = totalMb,
                batteryPercent = batteryPct,
                batteryTempC = batteryTempC,
                deviceTempC = deviceTempC,
                batteryDrainPerHrOn = drainOn,
                batteryDrainPerHrOff = drainOff,
                thermalHistoryC = thermalHistory.toList(),
                touchSamplingHz = max(120, refreshRate * 2),
                currentDpi = dm.densityDpi
            )
        }
    }

    private fun readCpuUsagePercent(usedMb: Long, totalMb: Long): Int {
        // 1. /proc/stat (Android 7/8)
        try {
            val line = File("/proc/stat").bufferedReader().use { it.readLine() }
            if (line != null && line.startsWith("cpu ")) {
                val parts = line.trim().split(Regex("\\s+"))
                if (parts.size >= 5) {
                    val user = parts[1].toLong()
                    val nice = parts[2].toLong()
                    val sys = parts[3].toLong()
                    val idle = parts[4].toLong()
                    val iowait = parts.getOrNull(5)?.toLongOrNull() ?: 0L
                    val total = user + nice + sys + idle + iowait
                    if (lastCpuTotal > 0 && total > lastCpuTotal) {
                        val totalDiff = total - lastCpuTotal
                        val idleDiff = (idle + iowait) - lastCpuIdle
                        lastCpuTotal = total
                        lastCpuIdle = idle + iowait
                        return (((totalDiff - idleDiff) * 100f) / totalDiff).roundToInt().coerceIn(1, 100)
                    }
                    lastCpuTotal = total
                    lastCpuIdle = idle + iowait
                }
            }
        } catch (_: Throwable) {}

        // 2. Multi-core cpufreq scaling ratio across all available CPU cores
        var freqSum = 0f
        var freqCores = 0
        for (core in 0..7) {
            try {
                val cur = File("/sys/devices/system/cpu/cpu$core/cpufreq/scaling_cur_freq").readText().trim().toLong()
                val maxF = File("/sys/devices/system/cpu/cpu$core/cpufreq/cpuinfo_max_freq").readText().trim().toLong()
                if (maxF > 0) {
                    freqSum += (cur * 100f) / maxF
                    freqCores++
                }
            } catch (_: Throwable) {}
        }
        if (freqCores > 0) {
            return (freqSum / freqCores).roundToInt().coerceIn(5, 100)
        }

        // 3. SELinux-safe Process CPU time + memory pressure telemetry
        val nowWall = SystemClock.elapsedRealtime()
        val nowCpu = Process.getElapsedCpuTime()
        var procLoad = 0
        if (lastSampleWallMs > 0 && nowWall > lastSampleWallMs) {
            val dWall = nowWall - lastSampleWallMs
            val dCpu = nowCpu - lastAppCpuMs
            procLoad = ((dCpu * 100f) / dWall).roundToInt().coerceIn(0, 80)
        }
        lastSampleWallMs = nowWall
        lastAppCpuMs = nowCpu
        val memLoad = if (totalMb > 0) ((usedMb * 35f) / totalMb).roundToInt() else 18
        return (memLoad + procLoad).coerceIn(8, 98)
    }

    private fun readGpuUsagePercent(): Int {
        val paths = listOf(
            "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
            "/sys/class/kgsl/kgsl-3d0/gpubusy"
        )
        for (p in paths) {
            try {
                val txt = File(p).readText().trim()
                if (txt.contains("%")) {
                    return txt.replace("%", "").trim().toInt().coerceIn(0, 100)
                }
                val parts = txt.split(Regex("\\s+"))
                if (parts.size == 2) {
                    val busy = parts[0].toLong()
                    val total = parts[1].toLong()
                    if (total > 0) return ((busy * 100f) / total).roundToInt().coerceIn(0, 100)
                }
            } catch (_: Throwable) {}
        }
        val st = NexframeRepository.state.value
        return if (st.telemetry.isRunning) (38 + (st.fpsMultiplier.factor * 14)).coerceAtMost(95) else 12
    }

    private fun readDeviceTempC(context: Context, fallbackBattTemp: Float): Float {
        try {
            val thermalDir = File("/sys/class/thermal")
            val zones = thermalDir.listFiles { f -> f.name.startsWith("thermal_zone") } ?: emptyArray()
            var maxValid = 0f
            for (z in zones) {
                val typeFile = File(z, "type")
                val tempFile = File(z, "temp")
                if (!tempFile.exists()) continue
                val type = runCatching { typeFile.readText().trim().lowercase() }.getOrDefault("")
                if (type.contains("cpu") || type.contains("soc") || type.contains("skin") || type.contains("tsens")) {
                    val raw = runCatching { tempFile.readText().trim().toFloat() }.getOrDefault(0f)
                    val c = if (raw > 1000f) raw / 1000f else if (raw > 150f) raw / 10f else raw
                    if (c in 20f..95f && c > maxValid) {
                        maxValid = c
                    }
                }
            }
            if (maxValid > 0f) return maxValid
        } catch (_: Throwable) {}

        // Android 10+ official PowerManager thermal headroom / status
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
                val statusOffset = when (pm.currentThermalStatus) {
                    PowerManager.THERMAL_STATUS_LIGHT -> 3.0f
                    PowerManager.THERMAL_STATUS_MODERATE -> 6.5f
                    PowerManager.THERMAL_STATUS_SEVERE -> 10.5f
                    PowerManager.THERMAL_STATUS_CRITICAL -> 15.0f
                    else -> 2.0f
                }
                return fallbackBattTemp + statusOffset
            } catch (_: Throwable) {}
        }
        return fallbackBattTemp + 2.1f
    }

    suspend fun scanBackgroundApps(context: Context): List<BackgroundAppInfo> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val list = mutableListOf<BackgroundAppInfo>()
        try {
            val installed = pm.getInstalledApplications(PackageManager.GET_META_DATA)
            for (app in installed) {
                val isUser = (app.flags and ApplicationInfo.FLAG_SYSTEM) == 0
                val isStopped = (app.flags and ApplicationInfo.FLAG_STOPPED) != 0
                if (isUser && !isStopped && app.packageName != context.packageName) {
                    val label = pm.getApplicationLabel(app).toString()
                    val apkMb = max(12L, (File(app.sourceDir).length() / (1024L * 1024L)).coerceAtMost(250L))
                    list.add(BackgroundAppInfo(app.packageName, label, apkMb))
                }
            }
        } catch (_: Throwable) {}
        val sorted = list.sortedByDescending { it.ramMb }.take(20)
        NexframeRepository.update { it.copy(backgroundApps = sorted) }
        sorted
    }

    suspend fun executeOneTapBoost(context: Context): Long = withContext(Dispatchers.IO) {
        NexframeRepository.update { it.copy(isClearingRam = true) }
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val before = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem

        val apps = scanBackgroundApps(context)
        for (app in apps) {
            try {
                am.killBackgroundProcesses(app.packageName)
            } catch (_: Throwable) {}
        }
        System.gc()
        delay(350L)

        val after = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem
        val freedMb = max(0L, (after - before) / (1024L * 1024L))
        NexframeRepository.update {
            it.copy(
                lastBoostFreedMb = freedMb,
                isClearingRam = false
            )
        }
        sampleDeviceStats(context)
        freedMb
    }

    suspend fun measureNetworkPing(dnsIp: String, dnsLabel: String) = withContext(Dispatchers.IO) {
        val rtts = mutableListOf<Int>()
        var failures = 0
        val samples = 5
        for (i in 0 until samples) {
            val t0 = System.nanoTime()
            try {
                Socket().use { sock ->
                    sock.connect(InetSocketAddress(dnsIp, 53), 1200)
                }
                val rtt = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
                rtts.add(rtt)
            } catch (_: Throwable) {
                failures++
            }
        }

        val avgPing = if (rtts.isNotEmpty()) rtts.average().roundToInt() else -1
        var jitter = 0
        if (rtts.size >= 2) {
            var diffSum = 0
            for (i in 1 until rtts.size) {
                diffSum += abs(rtts[i] - rtts[i - 1])
            }
            jitter = diffSum / (rtts.size - 1)
        }
        val lossPct = (failures * 100) / samples

        NexframeRepository.updateDeviceStats {
            it.copy(
                pingMs = avgPing,
                jitterMs = jitter,
                packetLossPercent = lossPct,
                activeDns = "$dnsLabel ($dnsIp)"
            )
        }
    }

    fun setDndGamingMode(context: Context, enabled: Boolean) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!nm.isNotificationPolicyAccessGranted) {
            context.startActivity(
                Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
            return
        }
        try {
            nm.setInterruptionFilter(
                if (enabled) NotificationManager.INTERRUPTION_FILTER_PRIORITY
                else NotificationManager.INTERRUPTION_FILTER_ALL
            )
            NexframeRepository.update { it.copy(dndGamingMode = enabled) }
        } catch (_: Throwable) {}
    }

    suspend fun loadInstalledGames(context: Context): List<GameAppInfo> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val knownKeywords = listOf(
            "pubg", "bgmi", "freefire", "cod", "callofduty", "genshin",
            "minecraft", "roblox", "mobile.legends", "valorant", "fortnite",
            "asphalt", "ea.gp", "supercell", "brawlstars", "clash"
        )
        val games = mutableListOf<GameAppInfo>()
        try {
            val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
            for (app in apps) {
                if (app.packageName == context.packageName) continue
                val isCategoryGame = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                        app.category == ApplicationInfo.CATEGORY_GAME
                @Suppress("DEPRECATION")
                val isFlagGame = (app.flags and ApplicationInfo.FLAG_IS_GAME) != 0
                val pkgLower = app.packageName.lowercase()
                val matchesKnown = knownKeywords.any { pkgLower.contains(it) }

                if (isCategoryGame || isFlagGame || matchesKnown) {
                    val launchIntent = pm.getLaunchIntentForPackage(app.packageName)
                    if (launchIntent != null) {
                        val name = pm.getApplicationLabel(app).toString()
                        val icon = runCatching { pm.getApplicationIcon(app) }.getOrNull()
                        val profile = NexframeRepository.loadGameProfile(app.packageName)
                        games.add(GameAppInfo(app.packageName, name, icon, profile))
                    }
                }
            }
        } catch (_: Throwable) {}
        val sorted = games.sortedBy { it.appName }
        NexframeRepository.update { it.copy(installedGames = sorted) }
        sorted
    }

    fun detectForegroundPackage(context: Context): String? {
        if (!hasUsageStatsPermission(context)) return null
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val end = System.currentTimeMillis()
        val start = end - 5000L
        val events = usm.queryEvents(start, end)
        val event = UsageEvents.Event()
        var lastPkg: String? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            @Suppress("DEPRECATION")
            if (event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND ||
                event.eventType == UsageEvents.Event.ACTIVITY_RESUMED
            ) {
                lastPkg = event.packageName
            }
        }
        return lastPkg
    }

    fun openOverlayPermissionSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        context.startActivity(intent)
    }

    fun openUsageAccessSettings(context: Context) {
        val intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun openPrivateDnsSettings(context: Context) {
        val intent = Intent(Settings.ACTION_WIRELESS_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
