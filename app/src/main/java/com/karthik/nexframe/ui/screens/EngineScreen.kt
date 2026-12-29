package com.karthik.nexframe.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.karthik.nexframe.state.*
import com.karthik.nexframe.ui.components.*
import com.karthik.nexframe.ui.theme.*

@Composable
fun EngineScreen(state: NexframeUiState) {
    val scroll = rememberScrollState()
    val t = state.telemetry
    val d = state.deviceStats

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(NexBlack)
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SectionHeader("OPTICAL FLOW & WARP ENGINE", "3-Level Pyramid NDK C++ + HUD Guard")

        // Backend & Pipeline Timing
        GlassCard(highlighted = t.isRunning) {
            Text("ACTIVE COMPUTE BACKEND", color = NexCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(4.dp))
            Text(t.activeBackendLabel, color = NexTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(
                text = "Vulkan: ${if (t.vulkanSupported) "Supported" else "Fallback"} • NEON SIMD: ${if (t.neonSupported) "Active" else "Portable"} • ${t.adaptiveQualityLabel}",
                color = NexTextSecondary,
                fontSize = 11.sp
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Flow: ${String.format("%.2f", t.opticalFlowMs)} ms", color = NexTextPrimary, fontSize = 12.sp)
                Text("Warp: ${String.format("%.2f", t.interpMs)} ms", color = NexCyan, fontSize = 12.sp)
                Text("Motion: ${String.format("%.1f", t.globalMotionPx)} px", color = NexPurple, fontSize = 12.sp)
            }
            if (t.isRunning) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Scene: ${t.sceneModeLabel} • Fast-turn/cut skips: ${t.framesSkippedCount}",
                    color = NexGreen,
                    fontSize = 11.sp
                )
            }
        }

        // Ghosting Protection Slider / Selector (Low / Medium / Ultra)
        GlassCard {
            SectionHeader("GHOSTING PROTECTION", "Ultra = skips sudden cuts & fast turns for zero ghosting")
            Spacer(modifier = Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GhostingProtection.entries.forEach { gp ->
                    val sel = state.ghostingProtection == gp
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (sel) NexPurple else NexSurfaceElevated)
                            .border(1.dp, if (sel) NexCyan else NexBorder, RoundedCornerShape(10.dp))
                            .clickable { NexframeRepository.update { it.copy(ghostingProtection = gp) } }
                            .padding(vertical = 10.dp),
                        contentAlignment = androidx.compose.ui.Alignment.Center
                    ) {
                        Text(gp.label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(state.ghostingProtection.description, color = NexTextSecondary, fontSize = 11.sp)
        }

        // Optical Flow Quality Selector (Performance / Balanced / Ultra Quality)
        GlassCard {
            SectionHeader("OPTICAL FLOW QUALITY", "Resolution for hierarchical pyramid & pixel warp")
            Spacer(modifier = Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowQuality.entries.forEach { fq ->
                    val sel = state.flowQuality == fq
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (sel) NexCyan else NexSurfaceElevated)
                            .border(1.dp, if (sel) Color.White else NexBorder, RoundedCornerShape(10.dp))
                            .clickable { NexframeRepository.update { it.copy(flowQuality = fq) } }
                            .padding(vertical = 10.dp),
                        contentAlignment = androidx.compose.ui.Alignment.Center
                    ) {
                        Text(
                            text = fq.label,
                            color = if (sel) Color.Black else Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text("Internal Capture/Warp: ${state.flowQuality.shortSidePx}p • 4x->2x->1x Pyramid", color = NexTextSecondary, fontSize = 11.sp)
        }

        // Frame Time Graph
        GlassCard {
            SectionHeader("FRAME TIME GRAPH (ms)", "Flat line = buttery smooth frame pacing")
            Spacer(modifier = Modifier.height(8.dp))
            LiveLineGraph(
                values = if (t.frameTimeHistoryMs.size >= 2) t.frameTimeHistoryMs else listOf(16.6f, 16.6f),
                minVal = 4f,
                maxVal = 40f,
                lineColor = NexCyan
            )
        }

        // Thermal Monitor Graph
        GlassCard(highlighted = t.thermalWarning) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                SectionHeader("THERMAL MONITOR", "Live SoC & Battery temperature")
                Text(
                    text = "${String.format("%.1f", d.deviceTempC)}°C",
                    color = if (t.thermalWarning) NexAmber else NexGreen,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }
            if (t.thermalWarning) {
                Text(
                    text = "High temperature detected — Adaptive Quality active (generation stays ON)",
                    color = NexAmber,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            LiveLineGraph(
                values = if (d.thermalHistoryC.size >= 2) d.thermalHistoryC else listOf(d.deviceTempC, d.deviceTempC),
                minVal = 20f,
                maxVal = 65f,
                lineColor = if (t.thermalWarning) NexAmber else NexPurple
            )
        }

        // Battery Drain Stats
        GlassCard {
            SectionHeader("BATTERY ANALYTICS", "Real drain rate per hour")
            Spacer(modifier = Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Level: ${d.batteryPercent}%", color = NexTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text("Temp: ${String.format("%.1f", d.batteryTempC)}°C", color = NexTextSecondary, fontSize = 13.sp)
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Drain (Engine ON): ${String.format("%.1f", d.batteryDrainPerHrOn)}%/hr  |  Drain (OFF): ${String.format("%.1f", d.batteryDrainPerHrOff)}%/hr",
                color = NexCyan,
                fontSize = 12.sp
            )
        }

        // Engine Protection & Eye Care
        GlassCard {
            SectionHeader("ADAPTIVE & DISPLAY GUARD", "Thermal safety & eye comfort")
            PremiumToggleRow(
                title = "Adaptive Quality",
                subtitle = "Automatically scales protection under thermal load",
                checked = state.adaptiveQualityEnabled,
                onCheckedChange = { v -> NexframeRepository.update { it.copy(adaptiveQualityEnabled = v) } }
            )
            PremiumToggleRow(
                title = "Auto-Start on Game Launch",
                subtitle = "Detects foreground game via Usage Access",
                checked = state.autoStartOnGameLaunch,
                onCheckedChange = { v -> NexframeRepository.update { it.copy(autoStartOnGameLaunch = v) } }
            )
            PremiumToggleRow(
                title = "Brightness Lock (Max)",
                subtitle = "Locks maximum screen brightness while overlay is active",
                checked = state.brightnessLockEnabled,
                onCheckedChange = { v -> NexframeRepository.update { it.copy(brightnessLockEnabled = v) } }
            )
            PremiumToggleRow(
                title = "Night Mode Dimmer",
                subtitle = "Reduces harsh glare in dark rooms",
                checked = state.nightModeEnabled,
                onCheckedChange = { v -> NexframeRepository.update { it.copy(nightModeEnabled = v) } }
            )
            PremiumSlider(
                label = "Eye Protection (Blue Light Filter)",
                value = state.eyeProtectionLevel,
                valueRange = 0f..100f,
                valueSuffix = "%",
                onValueChange = { v -> NexframeRepository.update { it.copy(eyeProtectionLevel = v) } }
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
    }
}
