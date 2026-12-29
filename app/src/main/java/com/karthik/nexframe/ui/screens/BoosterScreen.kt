package com.karthik.nexframe.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.karthik.nexframe.booster.BoosterEngine
import com.karthik.nexframe.engine.FrameEngineService
import com.karthik.nexframe.overlay.CrosshairView
import com.karthik.nexframe.state.NexframeRepository
import com.karthik.nexframe.state.NexframeUiState
import com.karthik.nexframe.state.PerformanceMode
import com.karthik.nexframe.ui.components.*
import com.karthik.nexframe.ui.theme.*
import kotlinx.coroutines.launch

@Composable
fun BoosterScreen(state: NexframeUiState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    val d = state.deviceStats

    LaunchedEffect(Unit) {
        if (state.backgroundApps.isEmpty()) {
            BoosterEngine.scanBackgroundApps(context)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(NexBlack)
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SectionHeader("GAME BOOSTER & PRO TOOLS", "Rootless System Telemetry, Network, Crosshair & Recorder")

        // Real Hardware Telemetry
        GlassCard {
            SectionHeader("SYSTEM TELEMETRY", "Real-time hardware sensors")
            Spacer(modifier = Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                StatChip("CPU", "${d.cpuUsagePercent}%", NexCyan, Modifier.weight(1f))
                Spacer(modifier = Modifier.width(8.dp))
                StatChip("GPU", "${d.gpuUsagePercent}%", NexPurple, Modifier.weight(1f))
                Spacer(modifier = Modifier.width(8.dp))
                StatChip("TEMP", "${String.format("%.1f", d.deviceTempC)}°C", NexAmber, Modifier.weight(1f))
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "RAM: ${d.ramUsedMb} MB / ${d.ramTotalMb} MB  •  Battery: ${d.batteryPercent}% (${String.format("%.1f", d.batteryTempC)}°C)",
                color = NexTextSecondary,
                fontSize = 12.sp
            )
        }

        // One-Tap Boost + Background Apps List
        GlassCard(highlighted = state.lastBoostFreedMb > 0) {
            SectionHeader("ONE-TAP RAM & PROCESS BOOST", "Kills background processes rootlessly")
            Spacer(modifier = Modifier.height(8.dp))
            GradientActionButton(
                text = if (state.lastBoostFreedMb > 0) {
                    "BOOST AGAIN (LAST FREED ${state.lastBoostFreedMb} MB)"
                } else {
                    "ONE-TAP BOOST NOW"
                },
                onClick = {
                    scope.launch { BoosterEngine.executeOneTapBoost(context) }
                }
            )
            if (state.backgroundApps.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Background Apps (${state.backgroundApps.size} detected):",
                    color = NexTextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(4.dp))
                state.backgroundApps.take(6).forEach { app ->
                    Text(
                        text = "• ${app.appName} (${app.packageName})",
                        color = NexTextPrimary,
                        fontSize = 11.sp,
                        maxLines = 1
                    )
                }
            }
        }

        // Performance Modes
        GlassCard {
            SectionHeader("PERFORMANCE MODE", "Adjusts optical flow & boost scheduling")
            Spacer(modifier = Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PerformanceMode.entries.forEach { mode ->
                    val selected = state.performanceMode == mode
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) Color(0xFF1A1433) else NexSurfaceElevated)
                            .border(1.dp, if (selected) NexCyan else NexBorder, RoundedCornerShape(12.dp))
                            .clickable { NexframeRepository.update { it.copy(performanceMode = mode) } }
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(mode.label, color = NexTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            Text(mode.description, color = NexTextSecondary, fontSize = 11.sp)
                        }
                        if (selected) {
                            Text("ACTIVE", color = NexCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // Touch Response & Sensitivity / DPI Info
        GlassCard {
            SectionHeader("TOUCH & SENSITIVITY TUNER", "Touch sampling & display DPI")
            PremiumToggleRow(
                title = "Touch Response Boost",
                subtitle = "Est. Sampling: ${d.touchSamplingHz} Hz • Current DPI: ${d.currentDpi}",
                checked = state.touchResponseBoost,
                onCheckedChange = { v -> NexframeRepository.update { it.copy(touchResponseBoost = v) } }
            )
            PremiumToggleRow(
                title = "Do Not Disturb Gaming Mode",
                subtitle = "Silences calls & notifications while gaming",
                checked = state.dndGamingMode,
                onCheckedChange = { v -> BoosterEngine.setDndGamingMode(context, v) }
            )
        }

        // Crosshair Overlay Studio (22 Styles)
        GlassCard {
            SectionHeader("CROSSHAIR STUDIO (22 STYLES)", "Live overlay crosshair for FPS games")
            PremiumToggleRow(
                title = "Enable Crosshair Overlay",
                subtitle = "Style #${state.crosshairStyle + 1} • Requires Overlay active",
                checked = state.crosshairEnabled,
                onCheckedChange = { v -> NexframeRepository.update { it.copy(crosshairEnabled = v) } }
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(NexBlack)
                        .border(1.dp, NexBorder, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    AndroidView(
                        factory = { CrosshairView(it) },
                        update = { cv ->
                            cv.styleIndex = state.crosshairStyle
                            cv.crosshairColor = state.crosshairColorHex
                        },
                        modifier = Modifier.size(48.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("Select Style (22 Pro Reticles)", color = NexTextSecondary, fontSize = 11.sp)
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        for (idx in 0 until 22) {
                            val sel = state.crosshairStyle == idx
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (sel) NexPurple else NexSurfaceElevated)
                                    .clickable { NexframeRepository.update { it.copy(crosshairStyle = idx) } }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text("${idx + 1}", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
            // Crosshair Colors
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                val palette = listOf(
                    0xFF06B6D4.toInt(),
                    0xFF8B5CF6.toInt(),
                    0xFF10B981.toInt(),
                    0xFFEF4444.toInt(),
                    0xFFFACC15.toInt(),
                    0xFFFFFFFF.toInt()
                )
                palette.forEach { col ->
                    val sel = state.crosshairColorHex == col
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(Color(col))
                            .border(if (sel) 2.5.dp else 1.dp, Color.White, CircleShape)
                            .clickable { NexframeRepository.update { it.copy(crosshairColorHex = col) } }
                    )
                }
            }
            PremiumSlider(
                label = "Crosshair Size",
                value = state.crosshairSizeDp,
                valueRange = 16f..56f,
                valueSuffix = "dp",
                onValueChange = { v -> NexframeRepository.update { it.copy(crosshairSizeDp = v) } }
            )
        }

        // Network Ping & DNS Booster
        GlassCard {
            SectionHeader("NETWORK PING & DNS BOOSTER", "Real TCP RTT ping, jitter & packet loss")
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = if (d.pingMs >= 0) {
                    "Ping: ${d.pingMs} ms  •  Jitter: ${d.jitterMs} ms  •  Loss: ${d.packetLossPercent}%"
                } else {
                    "Tap a DNS server below to run real-time ping test"
                },
                color = NexCyan,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            Text("Active DNS: ${d.activeDns}", color = NexTextSecondary, fontSize = 11.sp)
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    "Cloudflare" to "1.1.1.1",
                    "Google" to "8.8.8.8",
                    "AdGuard" to "94.140.14.14"
                ).forEach { (label, ip) ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(NexSurfaceElevated)
                            .border(1.dp, NexPurple, RoundedCornerShape(10.dp))
                            .clickable { scope.launch { BoosterEngine.measureNetworkPing(ip, label) } }
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text("$label ($ip)", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(NexSurfaceElevated)
                        .border(1.dp, NexBorder, RoundedCornerShape(10.dp))
                        .clickable { BoosterEngine.openPrivateDnsSettings(context) }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text("System DNS Settings", color = NexCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        // Screen Recorder & Screenshot
        GlassCard {
            SectionHeader("SCREEN RECORDER & SCREENSHOT", "No watermark • 60 / 120 FPS")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                listOf(60, 120).forEach { fps ->
                    val sel = state.recordingFps == fps
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (sel) NexPurple else NexSurfaceElevated)
                            .clickable { NexframeRepository.update { it.copy(recordingFps = fps) } }
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Text("${fps} FPS", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GradientActionButton(
                    text = if (state.isRecording) "STOP RECORDING" else "RECORD (${state.recordingFps} FPS)",
                    isActive = state.isRecording,
                    modifier = Modifier.weight(1f),
                    onClick = { FrameEngineService.toggleRecording(context) }
                )
                GradientActionButton(
                    text = "SCREENSHOT",
                    modifier = Modifier.weight(1f),
                    onClick = { FrameEngineService.takeScreenshot(context) }
                )
            }
            state.lastRecordingPath?.let {
                Spacer(modifier = Modifier.height(6.dp))
                Text("Saved video: $it", color = NexTextSecondary, fontSize = 10.sp)
            }
            state.lastScreenshotPath?.let {
                Text("Saved shot: $it", color = NexTextSecondary, fontSize = 10.sp)
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun StatChip(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(NexSurfaceElevated)
            .border(1.dp, NexBorder, RoundedCornerShape(12.dp))
            .padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(label, color = NexTextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        Spacer(modifier = Modifier.height(2.dp))
        Text(value, color = color, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
    }
}
