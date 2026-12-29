package com.karthik.nexframe.ui.screens

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.karthik.nexframe.BuildConfig
import com.karthik.nexframe.booster.BoosterEngine
import com.karthik.nexframe.engine.MediaProjectionRequestActivity
import com.karthik.nexframe.state.NexframeRepository
import com.karthik.nexframe.state.NexframeUiState
import com.karthik.nexframe.ui.components.*
import com.karthik.nexframe.ui.theme.*

@Composable
fun SettingsScreen(state: NexframeUiState) {
    val context = LocalContext.current
    val scroll = rememberScrollState()
    val perms = state.permissions

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { BoosterEngine.refreshPermissions(context) }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { BoosterEngine.refreshPermissions(context) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(NexBlack)
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Developer & About Card prominently at top (never hidden at bottom)
        GlassCard(highlighted = true) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    NexframeLogoMark(size = 38.dp)
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text("NEXFRAME v${BuildConfig.VERSION_NAME}", color = NexTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                        Text("FRAMES DON'T DROP. THEY EVOLVE.", color = NexTextSecondary, fontSize = 10.sp)
                    }
                }
                KarthikBadge()
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "ABOUT NEXFRAME • CRAFTED BY K A R T H I K",
                color = NexCyan,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Rootless NDK C++ NEON/Vulkan frame interpolation, optical flow, Radix AI upscaling, real-time voice changer, and game booster engineered for Android 8 through Android 17.",
                color = NexTextSecondary,
                fontSize = 12.sp
            )
        }

        // Step-by-Step Permissions Center
        GlassCard {
            SectionHeader("PERMISSIONS CENTER", "Real-time system permission status")
            Spacer(modifier = Modifier.height(8.dp))

            PermissionRow(
                title = "Display Over Other Apps",
                description = "Required for Floating Overlay Bubble, FPS HUD & Crosshair",
                granted = perms.overlayGranted,
                onAction = { BoosterEngine.openOverlayPermissionSettings(context) }
            )
            PermissionRow(
                title = "MediaProjection Screen Capture",
                description = "Required for real-time Frame Generation & 60/120 FPS Recording",
                granted = perms.mediaProjectionGranted,
                onAction = { MediaProjectionRequestActivity.launch(context) }
            )
            PermissionRow(
                title = "Microphone Access",
                description = "Required for real-time Voice Changer DSP",
                granted = perms.micGranted,
                onAction = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }
            )
            PermissionRow(
                title = "Notifications",
                description = "Required on Android 13+ for continuous Foreground Service",
                granted = perms.notificationsGranted,
                onAction = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            )
            PermissionRow(
                title = "Usage Access",
                description = "Required for Auto-Start on Game Launch detection",
                granted = perms.usageAccessGranted,
                onAction = { BoosterEngine.openUsageAccessSettings(context) }
            )
            PermissionRow(
                title = "Do Not Disturb Policy",
                description = "Required for DND Gaming Mode call/notification blocking",
                granted = perms.dndAccessGranted,
                onAction = {
                    context.startActivity(
                        Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    )
                }
            )
        }

        // Overlay Customization
        GlassCard {
            SectionHeader("OVERLAY CUSTOMIZATION", "Live adjustments for floating bubble & panel")
            PremiumToggleRow(
                title = "Show Live FPS Meter HUD",
                subtitle = "Displays real Native & Generated FPS over games",
                checked = state.overlayFpsHudEnabled,
                onCheckedChange = { v -> NexframeRepository.update { it.copy(overlayFpsHudEnabled = v) } }
            )
            PremiumSlider(
                label = "Overlay Opacity",
                value = state.overlayOpacity * 100f,
                valueRange = 20f..100f,
                valueSuffix = "%",
                onValueChange = { v -> NexframeRepository.update { it.copy(overlayOpacity = v / 100f) } }
            )
            PremiumSlider(
                label = "Overlay Panel Scale",
                value = state.overlayScale * 100f,
                valueRange = 70f..130f,
                valueSuffix = "%",
                onValueChange = { v -> NexframeRepository.update { it.copy(overlayScale = v / 100f) } }
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun PermissionRow(
    title: String,
    description: String,
    granted: Boolean,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(NexSurfaceElevated)
            .border(1.dp, if (granted) NexGreen.copy(alpha = 0.45f) else NexBorder, RoundedCornerShape(12.dp))
            .padding(12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, color = NexTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Text(description, color = NexTextSecondary, fontSize = 11.sp)
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = if (granted) "Granted" else "Not Granted",
                color = if (granted) NexGreen else NexAmber,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(if (granted) Color(0xFF132A20) else NexPurple)
                .clickable(onClick = onAction)
                .padding(horizontal = 12.dp, vertical = 7.dp)
        ) {
            Text(
                text = if (granted) "OK" else "GRANT",
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
