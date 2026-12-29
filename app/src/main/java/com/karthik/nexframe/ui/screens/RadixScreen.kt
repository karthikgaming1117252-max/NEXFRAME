package com.karthik.nexframe.ui.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.karthik.nexframe.engine.RadixEngine
import com.karthik.nexframe.state.NexframeRepository
import com.karthik.nexframe.state.NexframeUiState
import com.karthik.nexframe.state.RadixColorMode
import com.karthik.nexframe.ui.components.*
import com.karthik.nexframe.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun RadixScreen(state: NexframeUiState) {
    val scroll = rememberScrollState()
    val baseBitmap = remember { createPreviewSceneBitmap() }
    var previewBitmap by remember { mutableStateOf(baseBitmap) }

    LaunchedEffect(
        state.radixAiUpscale,
        state.radixAntiAliasing,
        state.radixTextureBoost,
        state.radixColorMode,
        state.radixMotionBlur,
        state.radixSharpness,
        state.radixSaturation,
        state.radixContrast,
        state.radixGamma,
        state.eyeProtectionLevel,
        state.nightModeEnabled
    ) {
        val processed = withContext(Dispatchers.Default) {
            RadixEngine.processPreviewBitmap(baseBitmap, state)
        }
        previewBitmap = processed
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(NexBlack)
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SectionHeader("RADIX VISUAL ENGINE", "Live C++ NDK Post-Processing & Upscaling")

        // Live NDK Preview
        GlassCard(highlighted = true) {
            Text("LIVE RADIX NDK PREVIEW", color = NexCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(8.dp))
            Image(
                bitmap = previewBitmap.asImageBitmap(),
                contentDescription = "Radix Live Preview",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(150.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, NexBorder, RoundedCornerShape(12.dp))
            )
        }

        // Core Radix Toggles
        GlassCard {
            SectionHeader("RADIX ENHANCERS", "Real-time edge & texture reconstruction")
            PremiumToggleRow(
                title = "Radix AI Upscaling",
                subtitle = "Edge-directed sharpening & detail reconstruction in NDK",
                checked = state.radixAiUpscale,
                onCheckedChange = { v -> NexframeRepository.update { it.copy(radixAiUpscale = v) } }
            )
            PremiumToggleRow(
                title = "Radix Anti-Aliasing",
                subtitle = "Smooths jagged polygon edges in real-time",
                checked = state.radixAntiAliasing,
                onCheckedChange = { v -> NexframeRepository.update { it.copy(radixAntiAliasing = v) } }
            )
            PremiumToggleRow(
                title = "Radix Texture Boost",
                subtitle = "Enhances micro-contrast and surface clarity",
                checked = state.radixTextureBoost,
                onCheckedChange = { v -> NexframeRepository.update { it.copy(radixTextureBoost = v) } }
            )
        }

        // Radix Color Engine
        GlassCard {
            SectionHeader("RADIX COLOR ENGINE", "Select color grading profile")
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                RadixColorMode.entries.forEach { mode ->
                    val selected = state.radixColorMode == mode
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) NexPurple else NexSurfaceElevated)
                            .border(1.dp, if (selected) NexCyan else NexBorder, RoundedCornerShape(12.dp))
                            .clickable { NexframeRepository.update { it.copy(radixColorMode = mode) } }
                            .padding(horizontal = 14.dp, vertical = 9.dp)
                    ) {
                        Text(
                            text = mode.label,
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        )
                    }
                }
            }
        }

        // Live Sliders
        GlassCard {
            SectionHeader("TUNING SLIDERS", "All sliders apply live in NDK")
            PremiumSlider(
                label = "Radix Motion Blur",
                value = state.radixMotionBlur,
                valueRange = 0f..100f,
                valueSuffix = "%",
                onValueChange = { v -> NexframeRepository.update { it.copy(radixMotionBlur = v) } }
            )
            PremiumSlider(
                label = "Sharpness",
                value = state.radixSharpness,
                valueRange = 0f..100f,
                valueSuffix = "%",
                onValueChange = { v -> NexframeRepository.update { it.copy(radixSharpness = v) } }
            )
            PremiumSlider(
                label = "Saturation",
                value = state.radixSaturation,
                valueRange = 0f..100f,
                valueSuffix = "%",
                onValueChange = { v -> NexframeRepository.update { it.copy(radixSaturation = v) } }
            )
            PremiumSlider(
                label = "Contrast",
                value = state.radixContrast,
                valueRange = 0f..100f,
                valueSuffix = "%",
                onValueChange = { v -> NexframeRepository.update { it.copy(radixContrast = v) } }
            )
            PremiumSlider(
                label = "Gamma",
                value = state.radixGamma,
                valueRange = 0f..100f,
                valueSuffix = "%",
                onValueChange = { v -> NexframeRepository.update { it.copy(radixGamma = v) } }
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
    }
}

private fun createPreviewSceneBitmap(): Bitmap {
    val w = 360
    val h = 180
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)

    // Atmospheric sky gradient
    val sky = Paint().apply {
        shader = LinearGradient(
            0f, 0f, 0f, h * 0.65f,
            intArrayOf(0xFF0F172A.toInt(), 0xFF312E81.toInt(), 0xFF0EA5E9.toInt()),
            null,
            Shader.TileMode.CLAMP
        )
    }
    c.drawRect(0f, 0f, w.toFloat(), h * 0.65f, sky)

    // Sun / bloom orb
    val sun = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFDE047.toInt() }
    c.drawCircle(w * 0.76f, h * 0.28f, 22f, sun)

    // Terrain & diagonal architecture for AA/Sharpness/Texture visibility
    val ground = Paint().apply {
        shader = LinearGradient(
            0f, h * 0.62f, 0f, h.toFloat(),
            intArrayOf(0xFF1E293B.toInt(), 0xFF090D16.toInt()),
            null,
            Shader.TileMode.CLAMP
        )
    }
    c.drawRect(0f, h * 0.62f, w.toFloat(), h.toFloat(), ground)

    val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF38BDF8.toInt()
        strokeWidth = 2f
    }
    for (i in 0..8) {
        c.drawLine(w * 0.5f, h * 0.62f, (i * 45).toFloat(), h.toFloat(), gridPaint)
    }

    val boxPaint = Paint().apply { color = 0xFF8B5CF6.toInt() }
    c.drawRect(36f, 68f, 118f, 134f, boxPaint)
    val accentPaint = Paint().apply { color = 0xFF22D3EE.toInt() }
    c.drawRect(46f, 78f, 108f, 96f, accentPaint)

    val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textSize = 14f
        isFakeBoldText = true
    }
    c.drawText("RADIX ENGINE TEST", 146f, 116f, textPaint)
    return bmp
}
