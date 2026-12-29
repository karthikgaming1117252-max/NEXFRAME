package com.karthik.nexframe.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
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
import com.karthik.nexframe.booster.BoosterEngine
import com.karthik.nexframe.state.NexframeUiState
import com.karthik.nexframe.ui.components.*
import com.karthik.nexframe.ui.theme.*
import kotlinx.coroutines.launch

@Composable
fun RamCleanerScreen(state: NexframeUiState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    val ram = state.ramStats

    LaunchedEffect(Unit) {
        BoosterEngine.sampleRamStats(context)
        if (state.backgroundApps.isEmpty()) {
            BoosterEngine.scanBackgroundApps(context)
        }
    }

    val usedRatio = if (ram.ramTotalMb > 0) {
        (ram.ramUsedMb.toFloat() / ram.ramTotalMb.toFloat()).coerceIn(0f, 1f)
    } else 0f

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(NexBlack)
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SectionHeader("RAM CLEARING", "Rootless Background Process Cleaner")

        GlassCard(highlighted = state.lastBoostFreedMb > 0) {
            Text("MEMORY STATUS", color = NexCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                RamBox("USED", "${ram.ramUsedMb} MB", NexPurple, Modifier.weight(1f))
                Spacer(modifier = Modifier.width(8.dp))
                RamBox("FREE", "${ram.ramFreeMb} MB", NexGreen, Modifier.weight(1f))
                Spacer(modifier = Modifier.width(8.dp))
                RamBox("TOTAL", "${ram.ramTotalMb} MB", NexTextPrimary, Modifier.weight(1f))
            }
            Spacer(modifier = Modifier.height(12.dp))
            LinearProgressIndicator(
                progress = { usedRatio },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp)),
                color = NexCyan,
                trackColor = Color(0xFF1F2233)
            )
            Spacer(modifier = Modifier.height(14.dp))
            GradientActionButton(
                text = when {
                    state.isClearingRam -> "CLEARING RAM..."
                    state.lastBoostFreedMb > 0 -> "CLEAR RAM AGAIN (LAST FREED ${state.lastBoostFreedMb} MB)"
                    else -> "CLEAR RAM NOW"
                },
                onClick = {
                    if (!state.isClearingRam) {
                        scope.launch { BoosterEngine.clearRam(context) }
                    }
                }
            )
        }

        GlassCard {
            SectionHeader("BACKGROUND APPS (${state.backgroundApps.size})", "Active user apps cleared on boost")
            Spacer(modifier = Modifier.height(8.dp))
            if (state.backgroundApps.isEmpty()) {
                Text("No active background user apps detected.", color = NexTextSecondary, fontSize = 12.sp)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    state.backgroundApps.forEach { app ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(NexSurfaceElevated)
                                .border(1.dp, NexBorder, RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(app.appName, color = NexTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                Text(app.packageName, color = NexTextSecondary, fontSize = 10.sp, maxLines = 1)
                            }
                            Text("READY", color = NexCyan, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun RamBox(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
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
        Text(value, color = color, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold)
    }
}
