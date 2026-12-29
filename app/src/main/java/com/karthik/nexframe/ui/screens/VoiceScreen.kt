package com.karthik.nexframe.ui.screens

import android.Manifest
import android.content.Intent
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import com.karthik.nexframe.audio.VoiceEngineService
import com.karthik.nexframe.booster.BoosterEngine
import com.karthik.nexframe.state.*
import com.karthik.nexframe.ui.components.*
import com.karthik.nexframe.ui.theme.*
import java.util.UUID

@Composable
fun VoiceScreen(state: NexframeUiState) {
    val context = LocalContext.current
    val scroll = rememberScrollState()

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        BoosterEngine.refreshPermissions(context)
        if (granted) {
            VoiceEngineService.startVoice(context)
        }
    }

    val audioPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            var displayName = "Sound Clip"
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) {
                    displayName = cursor.getString(idx) ?: displayName
                }
            }
            val clip = SoundboardClip(
                id = UUID.randomUUID().toString(),
                name = displayName.substringBeforeLast('.'),
                uriString = uri.toString()
            )
            NexframeRepository.update { it.copy(soundboardClips = it.soundboardClips + clip) }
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
        SectionHeader("VOICE CHANGER & AUDIO", "Real-Time Native DSP + Game Audio Enhancer")

        // Real-Time Voice Changer
        GlassCard(highlighted = state.voiceChangerActive) {
            SectionHeader("IN-GAME VOICE CHANGER", "Real-time pitch & formant shift")
            Spacer(modifier = Modifier.height(10.dp))
            GradientActionButton(
                text = if (state.voiceChangerActive) {
                    "STOP VOICE CHANGER"
                } else if (!state.permissions.micGranted) {
                    "GRANT MIC & START VOICE CHANGER"
                } else {
                    "START VOICE CHANGER"
                },
                isActive = state.voiceChangerActive,
                onClick = {
                    if (state.voiceChangerActive) {
                        VoiceEngineService.stopVoice(context)
                    } else if (!state.permissions.micGranted) {
                        micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    } else {
                        VoiceEngineService.startVoice(context)
                    }
                }
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text("VOICE PRESETS", color = NexTextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                VoicePreset.entries.forEach { preset ->
                    val selected = state.voicePreset == preset
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) NexPurple else NexSurfaceElevated)
                            .border(1.dp, if (selected) NexCyan else NexBorder, RoundedCornerShape(12.dp))
                            .clickable { NexframeRepository.update { it.copy(voicePreset = preset) } }
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = preset.label,
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            PremiumSlider(
                label = "Pitch",
                value = state.voicePitch,
                valueRange = 0.5f..2.0f,
                valueSuffix = "x",
                decimals = 2,
                onValueChange = { v -> NexframeRepository.update { it.copy(voicePitch = v) } }
            )
            PremiumSlider(
                label = "Speed",
                value = state.voiceSpeed,
                valueRange = 0.7f..1.5f,
                valueSuffix = "x",
                decimals = 2,
                onValueChange = { v -> NexframeRepository.update { it.copy(voiceSpeed = v) } }
            )
            PremiumSlider(
                label = "Echo",
                value = state.voiceEcho * 100f,
                valueRange = 0f..100f,
                valueSuffix = "%",
                onValueChange = { v -> NexframeRepository.update { it.copy(voiceEcho = v / 100f) } }
            )
            PremiumSlider(
                label = "Voice Bass",
                value = state.voiceBass * 100f,
                valueRange = 0f..100f,
                valueSuffix = "%",
                onValueChange = { v -> NexframeRepository.update { it.copy(voiceBass = v / 100f) } }
            )
        }

        // Game Audio Enhancer
        GlassCard(highlighted = state.gameAudioEnhancerActive) {
            SectionHeader("GAME AUDIO ENHANCER", "PUBG / BGMI / Free Fire spatial clarity")
            PremiumToggleRow(
                title = "Enable Game Audio Enhancer",
                subtitle = "Applies live EQ, BassBoost & 3D Virtualizer",
                checked = state.gameAudioEnhancerActive,
                onCheckedChange = { v ->
                    NexframeRepository.update { it.copy(gameAudioEnhancerActive = v) }
                    VoiceEngineService.syncAudioEnhancer(context)
                }
            )
            PremiumToggleRow(
                title = "Footstep Enhancer",
                subtitle = "Boosts 2kHz–6kHz tactical audio cues",
                checked = state.footstepEnhancerEnabled,
                onCheckedChange = { v ->
                    NexframeRepository.update { it.copy(footstepEnhancerEnabled = v) }
                    VoiceEngineService.syncAudioEnhancer(context)
                }
            )
            PremiumSlider(
                label = "Bass Boost",
                value = state.bassBoostLevel,
                valueRange = 0f..100f,
                valueSuffix = "%",
                onValueChange = { v ->
                    NexframeRepository.update { it.copy(bassBoostLevel = v) }
                    VoiceEngineService.syncAudioEnhancer(context)
                }
            )
            PremiumSlider(
                label = "3D Surround",
                value = state.surround3dLevel,
                valueRange = 0f..100f,
                valueSuffix = "%",
                onValueChange = { v ->
                    NexframeRepository.update { it.copy(surround3dLevel = v) }
                    VoiceEngineService.syncAudioEnhancer(context)
                }
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text("EQUALIZER PRESETS", color = NexTextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                EqPreset.entries.forEach { eq ->
                    val selected = state.eqPreset == eq
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (selected) NexCyan else NexSurfaceElevated)
                            .clickable {
                                NexframeRepository.update { it.copy(eqPreset = eq) }
                                VoiceEngineService.syncAudioEnhancer(context)
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    ) {
                        Text(
                            text = eq.label,
                            color = if (selected) Color.Black else Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        // Soundboard
        GlassCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SectionHeader("SOUNDBOARD", "Play custom sounds over game")
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(NexAccentGradient)
                        .clickable { audioPicker.launch(arrayOf("audio/*")) }
                        .padding(horizontal = 12.dp, vertical = 7.dp)
                ) {
                    Text("+ ADD SOUND", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            if (state.soundboardClips.isEmpty()) {
                Text(
                    text = "No clips added yet. Tap + ADD SOUND to pick any audio file.",
                    color = NexTextSecondary,
                    fontSize = 12.sp
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.soundboardClips.forEach { clip ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(NexSurfaceElevated)
                                .border(1.dp, NexBorder, RoundedCornerShape(10.dp))
                                .clickable { VoiceEngineService.playClip(context, clip.uriString) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(clip.name, color = NexTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text("PLAY", color = NexCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
    }
}
