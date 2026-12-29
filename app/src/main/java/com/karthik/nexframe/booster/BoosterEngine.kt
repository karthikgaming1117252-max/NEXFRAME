package com.karthik.nexframe.booster

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.karthik.nexframe.state.BackgroundAppInfo
import com.karthik.nexframe.state.NexframeRepository
import com.karthik.nexframe.state.PermissionStatus
import com.karthik.nexframe.state.RamStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

object BoosterEngine {

    fun refreshPermissions(context: Context) {
        val overlay = Settings.canDrawOverlays(context)
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
        val mp = NexframeRepository.state.value.permissions.mediaProjectionGranted

        NexframeRepository.updatePermissions(
            PermissionStatus(
                overlayGranted = overlay,
                mediaProjectionGranted = mp,
                notificationsGranted = notif
            )
        )
    }

    fun sampleRamStats(context: Context): RamStats {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        val totalMb = memInfo.totalMem / (1024L * 1024L)
        val freeMb = memInfo.availMem / (1024L * 1024L)
        val usedMb = max(0L, totalMb - freeMb)
        val stats = RamStats(ramUsedMb = usedMb, ramFreeMb = freeMb, ramTotalMb = totalMb)
        NexframeRepository.updateRamStats(stats)
        return stats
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
                    val sizeMb = max(12L, (File(app.sourceDir).length() / (1024L * 1024L)).coerceAtMost(250L))
                    list.add(BackgroundAppInfo(app.packageName, label, sizeMb))
                }
            }
        } catch (_: Throwable) {}
        val sorted = list.sortedByDescending { it.sizeMb }.take(25)
        NexframeRepository.update { it.copy(backgroundApps = sorted) }
        sorted
    }

    suspend fun clearRam(context: Context): Long = withContext(Dispatchers.IO) {
        NexframeRepository.update { it.copy(isClearingRam = true) }
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val beforeAvail = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem

        val apps = scanBackgroundApps(context)
        for (app in apps) {
            runCatching { am.killBackgroundProcesses(app.packageName) }
        }
        System.gc()

        // Allow kernel LMKD 350ms to reclaim terminated background pages before measuring
        delay(350L)

        val afterAvail = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem
        val freedMb = max(0L, (afterAvail - beforeAvail) / (1024L * 1024L))
        sampleRamStats(context)
        scanBackgroundApps(context)
        NexframeRepository.update {
            it.copy(
                lastBoostFreedMb = freedMb,
                isClearingRam = false
            )
        }
        freedMb
    }

    fun openOverlayPermissionSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        context.startActivity(intent)
    }
}
