package com.karthik.nexframe

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.karthik.nexframe.booster.BoosterEngine
import com.karthik.nexframe.state.NexframeRepository
import com.karthik.nexframe.ui.screens.*
import com.karthik.nexframe.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BoosterEngine.refreshPermissions(this)
        BoosterEngine.sampleDeviceStats(this)

        setContent {
            NexframeTheme {
                var showSplash by remember { mutableStateOf(true) }
                if (showSplash) {
                    SplashScreen(onFinished = { showSplash = false })
                } else {
                    NexframeMainShell()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        BoosterEngine.refreshPermissions(this)
        BoosterEngine.sampleDeviceStats(this)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NexframeMainShell() {
    val context = LocalContext.current
    val state by NexframeRepository.state.collectAsState()
    val tabs = listOf("Home", "Engine", "Radix", "Voice", "Booster", "Games", "Settings")
    val pagerState = rememberPagerState(pageCount = { tabs.size })
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        while (true) {
            BoosterEngine.sampleDeviceStats(context)
            BoosterEngine.refreshPermissions(context)
            delay(2000L)
        }
    }

    Scaffold(
        containerColor = NexBlack,
        bottomBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(NexSurface)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                tabs.forEachIndexed { index, title ->
                    val selected = pagerState.currentPage == index
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) NexAccentGradient else SolidColor(NexSurfaceElevated))
                            .clickable { scope.launch { pagerState.animateScrollToPage(index) } }
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = title,
                            color = if (selected) Color.White else NexTextSecondary,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(NexBlack)
        ) { page ->
            when (page) {
                0 -> HomeScreen(state)
                1 -> EngineScreen(state)
                2 -> RadixScreen(state)
                3 -> VoiceScreen(state)
                4 -> BoosterScreen(state)
                5 -> GamesScreen(state)
                else -> SettingsScreen(state)
            }
        }
    }
}
