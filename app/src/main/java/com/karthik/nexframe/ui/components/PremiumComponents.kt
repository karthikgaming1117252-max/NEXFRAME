package com.karthik.nexframe.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.karthik.nexframe.ui.theme.*
import kotlin.math.roundToInt

@Composable
fun KarthikBadge(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(Color(0xFF12121D))
            .border(1.dp, NexAccentGradient, RoundedCornerShape(50))
            .padding(horizontal = 12.dp, vertical = 5.dp)
    ) {
        Text(
            text = "CRAFTED BY K A R T H I K",
            color = NexCyan,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.4.sp
        )
    }
}

@Composable
fun NexframeLogoMark(size: Dp = 36.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val hex = Path().apply {
            moveTo(w * 0.5f, h * 0.06f)
            lineTo(w * 0.9f, h * 0.28f)
            lineTo(w * 0.9f, h * 0.72f)
            lineTo(w * 0.5f, h * 0.94f)
            lineTo(w * 0.1f, h * 0.72f)
            lineTo(w * 0.1f, h * 0.28f)
            close()
        }
        drawPath(hex, brush = NexAccentGradient, style = Stroke(width = w * 0.07f))
        val nPath = Path().apply {
            moveTo(w * 0.32f, h * 0.70f)
            lineTo(w * 0.32f, h * 0.30f)
            lineTo(w * 0.68f, h * 0.70f)
            lineTo(w * 0.68f, h * 0.30f)
        }
        drawPath(nPath, brush = NexAccentGradient, style = Stroke(width = w * 0.09f, cap = StrokeCap.Round))
    }
}

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(18.dp)
    val baseMod = modifier
        .fillMaxWidth()
        .shadow(if (highlighted) 12.dp else 4.dp, shape, ambientColor = NexPurple, spotColor = NexCyan)
        .clip(shape)
        .background(if (highlighted) Color(0xFF121022) else NexSurface)
        .then(
            if (highlighted) Modifier.border(1.5.dp, NexAccentGradient, shape)
            else Modifier.border(1.dp, NexBorder, shape)
        )
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
        .padding(16.dp)

    Column(modifier = baseMod, content = content)
}

@Composable
fun SectionHeader(title: String, subtitle: String? = null) {
    Column(modifier = Modifier.padding(vertical = 4.dp)) {
        Text(
            text = title,
            color = NexTextPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold
        )
        if (subtitle != null) {
            Text(
                text = subtitle,
                color = NexTextSecondary,
                fontSize = 12.sp
            )
        }
    }
}

@Composable
fun PremiumSlider(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    valueSuffix: String = "",
    decimals: Int = 0,
    onValueChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = label, color = NexTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            val formatted = if (decimals == 0) {
                "${value.roundToInt()}$valueSuffix"
            } else {
                String.format("%.${decimals}f%s", value, valueSuffix)
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(NexSurfaceElevated)
                    .border(1.dp, NexBorder, RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            ) {
                Text(text = formatted, color = NexCyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = NexCyan,
                activeTrackColor = NexPurple,
                inactiveTrackColor = Color(0xFF1F2233)
            )
        )
    }
}

@Composable
fun PremiumToggleRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, color = NexTextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            if (subtitle != null) {
                Text(text = subtitle, color = NexTextSecondary, fontSize = 11.sp)
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = NexPurple,
                uncheckedThumbColor = NexTextSecondary,
                uncheckedTrackColor = Color(0xFF1E1E2C)
            )
        )
    }
}

@Composable
fun GradientActionButton(
    text: String,
    modifier: Modifier = Modifier,
    isActive: Boolean = false,
    onClick: () -> Unit
) {
    val brush = if (isActive) {
        Brush.horizontalGradient(listOf(NexRed, Color(0xFFDC2626)))
    } else {
        NexAccentGradient
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(50.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(brush)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = Color.White,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp
        )
    }
}

@Composable
fun LiveLineGraph(
    values: List<Float>,
    minVal: Float,
    maxVal: Float,
    lineColor: Color,
    modifier: Modifier = Modifier
) {
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(100.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF07070C))
            .border(1.dp, NexBorder, RoundedCornerShape(12.dp))
            .padding(8.dp)
    ) {
        if (values.size < 2) return@Canvas
        val w = size.width
        val h = size.height
        val range = (maxVal - minVal).coerceAtLeast(1f)
        val path = Path()
        values.forEachIndexed { idx, v ->
            val x = (idx.toFloat() / (values.size - 1).coerceAtLeast(1)) * w
            val norm = ((v - minVal) / range).coerceIn(0f, 1f)
            val y = h - (norm * h)
            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color = lineColor, style = Stroke(width = 3.5f, cap = StrokeCap.Round))
    }
}
