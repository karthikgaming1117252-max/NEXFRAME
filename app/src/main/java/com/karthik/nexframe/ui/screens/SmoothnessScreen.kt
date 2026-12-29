package com.karthik.nexframe.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.karthik.nexframe.state.NexframeRepository
import com.karthik.nexframe.state.NexframeUiState
import com.karthik.nexframe.ui.components.*
import com.karthik.nexframe.ui.theme.*

@Composable
fun SmoothnessScreen(state: NexframeUiState) {
    val scroll = rememberScrollState()
    val t = state.telemetry

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(NexBlack)
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SectionHeader("FPS SMOOTHNESS ENGINE", "Optical Flow, Frame Pacing & Latency")

        GlassCard(highlighted = t.isRunning) {
            Text("COMPUTE PIPELINE", color = NexCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(4.dp))
            Text(t.activeBackendLabel, color = NexTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(
                text = "Vulkan: ${if (t.vulkanSupported) "Supported" else "CPU/GL Fallback"} • NEON SIMD: ${if (t.neonSupported) "Active" else "Portable"} • Mode: ${t.adaptiveQualityLabel}",
                color = NexTextSecondary,
                fontSize = 11.sp
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Optical Flow: ${String.format("%.2f", t.opticalFlowMs)} ms", color = NexTextPrimary, fontSize = 12.sp)
                Text("Interpolation: ${String.format("%.2f", t.interpMs)} ms", color = NexCyan, fontSize = 12.sp)
            }
        }

        GlassCard {
            SectionHeader("LIVE FRAME TIME GRAPH (ms)", "Flat line = zero micro-stutter")
            Spacer(modifier = Modifier.height(8.dp))
            LiveLineGraph(
                values = if (t.frameTimeHistoryMs.size >= 2) t.frameTimeHistoryMs else listOf(16.6f, 16.6f),
                minVal = 4f,
                maxVal = 40f,
                lineColor = NexCyan
            )
        }

        GlassCard {
            SectionHeader("SMOOTHNESS CONTROLS", "Toggle only what you want active")
            Spacer(modifier = Modifier.height(4.dp))
            PremiumToggleRow(
                title = "Frame Pacing Engine",
                subtitle = "Aligns interpolated frames to display vsync intervals",
                checked = state.framePacingEnabled,
                onCheckedChange = { v -> NexframeRepository.update { it.copy(framePacingEnabled = v) } }
            )
            PremiumToggleRow(
                title = "Low Latency Mode",
                subtitle = "Tightens optical flow search window for minimal input delay",
                checked = state.lowLatencyMode,
                onCheckedChange = { v -> NexframeRepository.update { it.copy(lowLatencyMode = v) } }
            )
            PremiumToggleRow(
                title = "Adaptive Quality",
                subtitle = "Balances optical flow precision to prevent frame drops",
                checked = state.adaptiveQualityEnabled,
                onCheckedChange = { v -> NexframeRepository.update { it.copy(adaptiveQualityEnabled = v) } }
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
    }
}
