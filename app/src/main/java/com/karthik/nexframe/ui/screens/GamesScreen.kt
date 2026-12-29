package com.karthik.nexframe.ui.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.karthik.nexframe.booster.BoosterEngine
import com.karthik.nexframe.overlay.OverlayService
import com.karthik.nexframe.state.*
import com.karthik.nexframe.ui.components.*
import com.karthik.nexframe.ui.theme.*
import kotlinx.coroutines.launch

@Composable
fun GamesScreen(state: NexframeUiState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    var editingGame by remember { mutableStateOf<GameAppInfo?>(null) }

    LaunchedEffect(Unit) {
        if (state.installedGames.isEmpty()) {
            BoosterEngine.loadInstalledGames(context)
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
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SectionHeader("GAME LIBRARY", "${state.installedGames.size} games detected")
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(NexSurfaceElevated)
                    .border(1.dp, NexCyan, RoundedCornerShape(10.dp))
                    .clickable { scope.launch { BoosterEngine.loadInstalledGames(context) } }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text("RESCAN", color = NexCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }

        if (state.installedGames.isEmpty()) {
            GlassCard {
                Text(
                    text = "No games detected yet on this device. Tap RESCAN after installing games.",
                    color = NexTextSecondary,
                    fontSize = 13.sp
                )
            }
        } else {
            state.installedGames.forEach { game ->
                GlassCard(highlighted = state.activeGamePackage == game.packageName) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val iconBmp = remember(game.packageName) { drawableToBitmap(game.icon) }
                        if (iconBmp != null) {
                            Image(
                                bitmap = iconBmp.asImageBitmap(),
                                contentDescription = game.appName,
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(12.dp))
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(game.appName, color = NexTextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                            Text(
                                text = "${game.profile.fpsMode.targetFps} FPS • ${game.profile.colorMode.label} • ${game.profile.voicePreset.label}",
                                color = NexCyan,
                                fontSize = 11.sp
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        GradientActionButton(
                            text = "LAUNCH WITH NEXFRAME",
                            modifier = Modifier.weight(1f),
                            onClick = {
                                NexframeRepository.applyGameProfile(game.packageName)
                                if (state.permissions.overlayGranted) {
                                    OverlayService.start(context)
                                }
                                val launch = context.packageManager.getLaunchIntentForPackage(game.packageName)
                                if (launch != null) context.startActivity(launch)
                            }
                        )
                        Box(
                            modifier = Modifier
                                .height(50.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(NexSurfaceElevated)
                                .border(1.dp, NexBorder, RoundedCornerShape(14.dp))
                                .clickable { editingGame = game }
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("PROFILE", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
    }

    editingGame?.let { target ->
        var draft by remember(target.packageName) { mutableStateOf(target.profile) }
        AlertDialog(
            onDismissRequest = { editingGame = null },
            containerColor = NexSurface,
            title = { Text("${target.appName} Profile", color = NexTextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("FPS Target", color = NexTextSecondary, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FpsMultiplier.entries.forEach { m ->
                            val sel = draft.fpsMode == m
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (sel) NexPurple else NexSurfaceElevated)
                                    .clickable { draft = draft.copy(fpsMode = m) }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text("${m.targetFps}", color = Color.White, fontSize = 12.sp)
                            }
                        }
                    }
                    Text("Color Filter", color = NexTextSecondary, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        RadixColorMode.entries.take(3).forEach { c ->
                            val sel = draft.colorMode == c
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (sel) NexCyan else NexSurfaceElevated)
                                    .clickable { draft = draft.copy(colorMode = c) }
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Text(c.label, color = if (sel) Color.Black else Color.White, fontSize = 11.sp)
                            }
                        }
                    }
                    PremiumToggleRow(
                        title = "Crosshair",
                        checked = draft.crosshairEnabled,
                        onCheckedChange = { draft = draft.copy(crosshairEnabled = it) }
                    )
                    PremiumToggleRow(
                        title = "Brightness Lock",
                        checked = draft.brightnessLock,
                        onCheckedChange = { draft = draft.copy(brightnessLock = it) }
                    )
                    PremiumToggleRow(
                        title = "DND Mode",
                        checked = draft.dndEnabled,
                        onCheckedChange = { draft = draft.copy(dndEnabled = it) }
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    NexframeRepository.saveGameProfile(target.packageName, draft)
                    editingGame = null
                }) {
                    Text("SAVE PROFILE", color = NexCyan, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { editingGame = null }) {
                    Text("CANCEL", color = NexTextSecondary)
                }
            }
        )
    }
}

private fun drawableToBitmap(drawable: Drawable?): Bitmap? {
    if (drawable == null) return null
    val w = drawable.intrinsicWidth.coerceAtLeast(64)
    val h = drawable.intrinsicHeight.coerceAtLeast(64)
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    drawable.setBounds(0, 0, canvas.width, canvas.height)
    drawable.draw(canvas)
    return bmp
}
