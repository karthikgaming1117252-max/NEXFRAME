package com.karthik.nexframe.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.karthik.nexframe.booster.BoosterEngine
import com.karthik.nexframe.engine.FrameEngineService
import com.karthik.nexframe.engine.MediaProjectionRequestActivity
import com.karthik.nexframe.overlay.OverlayService
import com.karthik.nexframe.state.FpsMultiplier
import com.karthik.nexframe.state.NexframeRepository
import com.karthik.nexframe.state.NexframeUiState
import com.karthik.nexframe.ui.components.*
import com.karthik.nexframe.ui.theme.*
import kotlin.math.roundToInt

@Composable
fun HomeScreen(state: NexframeUiState) {
    val context = LocalContext.current
    val scroll = rememberScrollState()

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        BoosterEngine.refreshPermissions(context)
        if (!state.permissions.overlayGranted) {
            BoosterEngine.openOverlayPermissionSettings(context)
        } else {
            if (!state.overlayActive) OverlayService.start(context)
            MediaProjectionRequestActivity.launch(context)
        }
    }

    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = if (state.telemetry.isRunning) 1.015f else 1.03f,
        animationSpec = infiniteRepeatable(
            animation = tween(1100, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "btn_pulse"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(NexBlack)
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Top Header with NEXFRAME logo + CRAFTED BY K A R T H I K badge
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                NexframeLogoMark(size = 34.dp)
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text(
                        text = "NEXFRAME",
                        color = NexTextPrimary,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 2.sp
                    )
                    Text(
                        text = "FRAMES DON'T DROP. THEY EVOLVE.",
                        color = NexTextSecondary,
                        fontSize = 9.sp,
                        letterSpacing = 0.8.sp
                    )
                }
            }
            KarthikBadge()
        }

        // Big START / STOP ENGINE Button with pulse
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .scale(pulseScale)
                .shadow(18.dp, RoundedCornerShape(18.dp), ambientColor = NexPurple, spotColor = NexCyan)
                .clip(RoundedCornerShape(18.dp))
                .background(
                    if (state.telemetry.isRunning) {
                        Brush.horizontalGradient(listOf(NexRed, Color(0xFF991B1B)))
                    } else {
                        NexAccentGradient
                    }
                )
                .clickable {
                    if (state.telemetry.isRunning) {
                        FrameEngineService.stop(context)
                    } else {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !state.permissions.notificationsGranted) {
                            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else if (!state.permissions.overlayGranted) {
                            BoosterEngine.openOverlayPermissionSettings(context)
                        } else {
                            if (!state.overlayActive) OverlayService.start(context)
                            MediaProjectionRequestActivity.launch(context)
                        }
                    }
                }
                .padding(vertical = 18.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = if (state.telemetry.isRunning) "STOP ENGINE" else "START ENGINE",
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 2.sp
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = if (state.telemetry.isRunning) {
                        "ACTIVE • ${state.telemetry.activeBackendLabel}"
                    } else if (!state.permissions.overlayGranted) {
                        "Tap to grant Overlay permission first"
                    } else {
                        "Starts OpenGL Overlay + ${state.fpsMultiplier.targetFps} FPS Generation"
                    },
                    color = Color.White.copy(alpha = 0.88f),
                    fontSize = 11.sp
                )
            }
        }

        // Real FPS Meter: Native FPS AND Generated FPS separately
        GlassCard(highlighted = state.telemetry.isRunning) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("REAL-TIME FPS TELEMETRY", color = NexCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                Text(
                    text = if (state.telemetry.isRunning) "LIVE" else "STANDBY",
                    color = if (state.telemetry.isRunning) NexGreen else NexTextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                FpsMetricBox(
                    label = "NATIVE FPS",
                    value = state.telemetry.nativeFps.roundToInt().toString(),
                    accent = NexTextPrimary,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(10.dp))
                FpsMetricBox(
                    label = "GENERATED FPS",
                    value = state.telemetry.generatedFps.roundToInt().toString(),
                    accent = NexCyan,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(10.dp))
                FpsMetricBox(
                    label = "LATENCY",
                    value = "${String.format("%.1f", state.telemetry.inputLatencyMs)}ms",
                    accent = NexPurple,
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "NEXFRAME interpolates & renders extra frames onto the 120/144Hz OpenGL overlay. In-game FPS counters only read the game's own engine; use Proof Mode below to verify cyan-tinted generated frames live.",
                color = NexTextSecondary,
                fontSize = 10.sp,
                lineHeight = 14.sp
            )
        }

        // Big FPS Mode Selector Cards: 60 / 120 / 144 with glow when selected
        SectionHeader("FRAME GENERATION MODE", "One-tap instant apply")
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FpsMultiplier.entries.forEach { mode ->
                val selected = state.fpsMultiplier == mode
                GlassCard(
                    highlighted = selected,
                    onClick = {
                        NexframeRepository.update { it.copy(fpsMultiplier = mode) }
                    }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "${mode.label} Mode • ${mode.targetFps} FPS Target",
                                color = if (selected) NexCyan else NexTextPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = mode.subtitle,
                                color = NexTextSecondary,
                                fontSize = 12.sp
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) NexAccentGradient else Brush.horizontalGradient(listOf(NexSurfaceElevated, NexSurfaceElevated)))
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "${mode.targetFps} FPS",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }

        // Quick Core Toggles (Proof Mode, Overlay Bubble, Frame Pacing, Low Latency)
        GlassCard {
            SectionHeader("QUICK CONTROLS", "Real-time hardware & overlay switches")
            Spacer(modifier = Modifier.height(6.dp))
            PremiumToggleRow(
                title = "Floating Overlay Bubble",
                subtitle = "Control panel, FPS HUD, OpenGL presenter & crosshair over any game",
                checked = state.overlayActive,
                onCheckedChange = { enable ->
                    if (enable) {
                        if (state.permissions.overlayGranted) {
                            OverlayService.start(context)
                        } else {
                            BoosterEngine.openOverlayPermissionSettings(context)
                        }
                    } else {
                        OverlayService.stop(context)
                    }
                }
            )
            PremiumToggleRow(
                title = "Proof Mode (Colorful Filter Test)",
                subtitle = "Tints ONLY generated frames cyan to prove real interpolation",
                checked = state.proofModeEnabled,
                onCheckedChange = { v -> NexframeRepository.update { it.copy(proofModeEnabled = v) } }
            )
            PremiumToggleRow(
                title = "Frame Pacing Engine",
                subtitle = "Stabilizes frame delivery & eliminates micro-stutter",
                checked = state.framePacingEnabled,
                onCheckedChange = { v -> NexframeRepository.update { it.copy(framePacingEnabled = v) } }
            )
            PremiumToggleRow(
                title = "Low Latency Mode",
                subtitle = "Minimizes optical flow search latency",
                checked = state.lowLatencyMode,
                onCheckedChange = { v -> NexframeRepository.update { it.copy(lowLatencyMode = v) } }
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun FpsMetricBox(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(NexSurfaceElevated)
            .border(1.dp, NexBorder, RoundedCornerShape(12.dp))
            .padding(vertical = 10.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(text = label, color = NexTextSecondary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
        Spacer(modifier = Modifier.height(4.dp))
        Text(text = value, color = accent, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
    }
}
