package com.karthik.nexframe.ui.screens

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.karthik.nexframe.ui.components.NexframeLogoMark
import com.karthik.nexframe.ui.theme.NexBlack
import com.karthik.nexframe.ui.theme.NexCyan
import com.karthik.nexframe.ui.theme.NexTextPrimary
import com.karthik.nexframe.ui.theme.NexTextSecondary
import kotlinx.coroutines.delay

@Composable
fun SplashScreen(onFinished: () -> Unit) {
    var started by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (started) 1f else 0.72f,
        animationSpec = tween(durationMillis = 750, easing = FastOutSlowInEasing),
        label = "splash_scale"
    )
    val alpha by animateFloatAsState(
        targetValue = if (started) 1f else 0f,
        animationSpec = tween(durationMillis = 750),
        label = "splash_alpha"
    )

    LaunchedEffect(Unit) {
        started = true
        delay(1650L)
        onFinished()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(NexBlack),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .scale(scale)
                .alpha(alpha)
                .padding(24.dp)
        ) {
            NexframeLogoMark(size = 96.dp)
            Spacer(modifier = Modifier.height(20.dp))
            Text(
                text = "NEXFRAME",
                color = NexTextPrimary,
                fontSize = 32.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 5.sp
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "FRAMES DON'T DROP. THEY EVOLVE.",
                color = NexTextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.6.sp
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "CRAFTED BY K A R T H I K",
                color = NexCyan,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 3.2.sp
            )
        }
    }
}
