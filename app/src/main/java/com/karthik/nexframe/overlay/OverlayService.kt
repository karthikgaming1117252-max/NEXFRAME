package com.karthik.nexframe.overlay

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.karthik.nexframe.MainActivity
import com.karthik.nexframe.NexframeApp
import com.karthik.nexframe.R
import com.karthik.nexframe.booster.BoosterEngine
import com.karthik.nexframe.engine.FrameEngineService
import com.karthik.nexframe.engine.MediaProjectionRequestActivity
import com.karthik.nexframe.state.FpsMultiplier
import com.karthik.nexframe.state.NexframeRepository
import com.karthik.nexframe.state.NexframeUiState
import com.karthik.nexframe.state.RadixColorMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

class OverlayService : Service() {

    companion object {
        const val ACTION_START = "com.karthik.nexframe.overlay.START"
        const val ACTION_STOP = "com.karthik.nexframe.overlay.STOP"
        private const val NOTIF_ID = 1002

        fun start(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            val intent = Intent(context, OverlayService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, OverlayService::class.java))
        }
    }

    private lateinit var wm: WindowManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var framePresenterView: FramePresenterView? = null
    private var framePresenterParams: WindowManager.LayoutParams? = null

    private var vectorOverlayView: VectorOverlayView? = null

    private var bubbleView: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    private var panelView: View? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var panelOpen = false

    private var fpsHudView: TextView? = null
    private var fpsHudParams: WindowManager.LayoutParams? = null

    private var crosshairView: CrosshairView? = null
    private var crosshairParams: WindowManager.LayoutParams? = null

    private var eyeFilterView: View? = null
    private var eyeFilterParams: WindowManager.LayoutParams? = null

    // Panel live widgets
    private var tvPanelEngineStatus: TextView? = null
    private var btnPanelEngineToggle: Button? = null
    private var btnPanelFps60: Button? = null
    private var btnPanelFps120: Button? = null
    private var btnPanelFps144: Button? = null
    private var btnPanelFilter: Button? = null
    private var btnPanelCrosshair: Button? = null
    private var btnPanelHud: Button? = null
    private var btnPanelProof: Button? = null
    private var btnPanelBeforeAfter: Button? = null
    private var btnPanelVectors: Button? = null
    private var btnPanelRecord: Button? = null
    private var btnPanelRamBoost: Button? = null

    private var lastAutoStartedPkg: String? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            removeAllViews()
            NexframeRepository.update { it.copy(overlayActive = false) }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundCompat()
        setupOverlays()
        NexframeRepository.update { it.copy(overlayActive = true) }

        scope.launch {
            NexframeRepository.state.collectLatest { st ->
                updateLiveOverlays(st)
            }
        }

        scope.launch {
            while (true) {
                val st = NexframeRepository.state.value
                if (st.ghostingTestVectorsEnabled && st.telemetry.isRunning) {
                    vectorOverlayView?.invalidate()
                }
                if (st.autoStartOnGameLaunch) {
                    val fg = BoosterEngine.detectForegroundPackage(this@OverlayService)
                    if (fg != null && fg != lastAutoStartedPkg && fg != packageName) {
                        val isGame = st.installedGames.any { it.packageName == fg }
                        if (isGame) {
                            lastAutoStartedPkg = fg
                            NexframeRepository.applyGameProfile(fg)
                            if (!st.telemetry.isRunning) {
                                MediaProjectionRequestActivity.launch(this@OverlayService)
                            }
                        }
                    }
                }
                delay(120L)
            }
        }

        return START_NOT_STICKY
    }

    private fun startForegroundCompat() {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingOpen = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, OverlayService::class.java).apply { action = ACTION_STOP }
        val pendingStop = PendingIntent.getService(
            this, 3, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif: Notification = NotificationCompat.Builder(this, NexframeApp.CHANNEL_OVERLAY)
            .setContentTitle("NEXFRAME Overlay Ready")
            .setContentText("Tap floating bubble over any game • CRAFTED BY K A R T H I K")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(pendingOpen)
            .addAction(0, "CLOSE", pendingStop)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun dp(value: Float): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics
    ).roundToInt()

    private fun findBestRefreshModeId(targetFps: Int): Int {
        return try {
            @Suppress("DEPRECATION")
            val display: Display? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display ?: wm.defaultDisplay
            } else {
                wm.defaultDisplay
            }
            val modes = display?.supportedModes ?: return 0
            val best = modes.filter { it.refreshRate >= targetFps - 5 }
                .minByOrNull { it.refreshRate }
                ?: modes.maxByOrNull { it.refreshRate }
            best?.modeId ?: 0
        } catch (_: Throwable) {
            0
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupOverlays() {
        if (bubbleView != null) return

        // 1. Eye Protection / Night Mode / Brightness Lock / Radix Ambient Filter
        eyeFilterView = View(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
        }
        eyeFilterParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        wm.addView(eyeFilterView, eyeFilterParams)

        // 2. Translucent TextureView OpenGL Frame Presentation Surface (zero hole-punch black screen)
        framePresenterView = FramePresenterView(this)
        framePresenterParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            val bestMode = findBestRefreshModeId(NexframeRepository.state.value.fpsMultiplier.targetFps)
            if (bestMode != 0) preferredDisplayModeId = bestMode
        }
        wm.addView(framePresenterView, framePresenterParams)

        // 3. Motion Vector Arrows Overlay (Ghosting Test Mode)
        vectorOverlayView = VectorOverlayView(this).apply {
            visibility = View.GONE
        }
        val vecParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        wm.addView(vectorOverlayView, vecParams)

        // 4. Centered Crosshair non-touchable overlay
        crosshairView = CrosshairView(this)
        val chSize = dp(NexframeRepository.state.value.crosshairSizeDp)
        crosshairParams = WindowManager.LayoutParams(
            chSize,
            chSize,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }
        wm.addView(crosshairView, crosshairParams)

        // 5. FPS Meter HUD
        fpsHudView = TextView(this).apply {
            text = "NAT 0 | GEN 0 FPS"
            textSize = 11f
            setTextColor(Color.WHITE)
            setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0xDD0D0D16.toInt(), 0xDD121222.toInt())
            ).apply {
                cornerRadius = dp(12f).toFloat()
                setStroke(dp(1f), 0xFF06B6D4.toInt())
            }
        }
        fpsHudParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16f)
            y = dp(42f)
        }
        wm.addView(fpsHudView, fpsHudParams)

        // 6. Draggable Bubble
        val bubbleText = TextView(this).apply {
            text = "NX"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF8B5CF6.toInt(), 0xFF06B6D4.toInt())
            ).apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(2f), Color.WHITE)
            }
        }
        val bSize = dp(48f)
        bubbleParams = WindowManager.LayoutParams(
            bSize,
            bSize,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(12f)
            y = dp(180f)
        }

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false

        bubbleText.setOnTouchListener { _, event ->
            val p = bubbleParams ?: return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = p.x
                    startY = p.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).roundToInt()
                    val dy = (event.rawY - downY).roundToInt()
                    if (abs(dx) > 8 || abs(dy) > 8) moved = true
                    p.x = startX + dx
                    p.y = startY + dy
                    wm.updateViewLayout(bubbleText, p)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) togglePanel()
                    true
                }
                else -> false
            }
        }
        bubbleView = bubbleText
        wm.addView(bubbleText, bubbleParams)

        // 7. Expandable Control Panel
        buildControlPanel()
    }

    private fun buildControlPanel() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(14f), dp(14f), dp(14f))
            background = GradientDrawable().apply {
                setColor(0xEE08080E.toInt())
                cornerRadius = dp(18f).toFloat()
                setStroke(dp(1.5f), 0xFF8B5CF6.toInt())
            }
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "NEXFRAME OVERLAY"
            textSize = 14f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeBtn = makePillButton("HIDE") { togglePanel() }
        headerRow.addView(title)
        headerRow.addView(closeBtn)
        root.addView(headerRow)

        val credit = TextView(this).apply {
            text = "CRAFTED BY K A R T H I K"
            textSize = 10f
            setTextColor(0xFF06B6D4.toInt())
            setPadding(0, dp(2f), 0, dp(6f))
        }
        root.addView(credit)

        tvPanelEngineStatus = TextView(this).apply {
            text = "Standby • NAT 0 | GEN 0 FPS"
            textSize = 11.5f
            setTextColor(0xFFE2E8F0.toInt())
            setPadding(0, 0, 0, dp(8f))
        }
        root.addView(tvPanelEngineStatus)

        btnPanelEngineToggle = makePillButton("START FRAME ENGINE") {
            val running = NexframeRepository.state.value.telemetry.isRunning
            if (running) {
                FrameEngineService.stop(this)
            } else {
                MediaProjectionRequestActivity.launch(this)
            }
        }
        root.addView(btnPanelEngineToggle)

        val fpsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8f), 0, dp(4f))
        }
        btnPanelFps60 = makePillButton("60 FPS") {
            NexframeRepository.update { it.copy(fpsMultiplier = FpsMultiplier.X1) }
        }.apply { layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) }
        btnPanelFps120 = makePillButton("120 FPS") {
            NexframeRepository.update { it.copy(fpsMultiplier = FpsMultiplier.X2) }
        }.apply { layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) }
        btnPanelFps144 = makePillButton("144 FPS") {
            NexframeRepository.update { it.copy(fpsMultiplier = FpsMultiplier.X3) }
        }.apply { layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) }
        fpsRow.addView(btnPanelFps60)
        fpsRow.addView(btnPanelFps120)
        fpsRow.addView(btnPanelFps144)
        root.addView(fpsRow)

        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4f), 0, dp(4f))
        }
        btnPanelFilter = makePillButton("Filter: Off") {
            val cur = NexframeRepository.state.value.radixColorMode
            val next = RadixColorMode.entries[(cur.ordinal + 1) % RadixColorMode.entries.size]
            NexframeRepository.update { it.copy(radixColorMode = next) }
        }.apply { layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) }
        btnPanelCrosshair = makePillButton("Crosshair") {
            val cur = NexframeRepository.state.value.crosshairEnabled
            NexframeRepository.update { it.copy(crosshairEnabled = !cur) }
        }.apply { layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) }
        row1.addView(btnPanelFilter)
        row1.addView(btnPanelCrosshair)
        root.addView(row1)

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4f), 0, dp(4f))
        }
        btnPanelHud = makePillButton("FPS HUD") {
            val cur = NexframeRepository.state.value.overlayFpsHudEnabled
            NexframeRepository.update { it.copy(overlayFpsHudEnabled = !cur) }
        }.apply { layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) }
        btnPanelProof = makePillButton("Green Proof") {
            val cur = NexframeRepository.state.value.proofModeEnabled
            NexframeRepository.update { it.copy(proofModeEnabled = !cur) }
        }.apply { layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) }
        row2.addView(btnPanelHud)
        row2.addView(btnPanelProof)
        root.addView(row2)

        val rowTest = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4f), 0, dp(4f))
        }
        btnPanelBeforeAfter = makePillButton("After (Active)") {
            val cur = NexframeRepository.state.value.beforeAfterBypass
            NexframeRepository.update { it.copy(beforeAfterBypass = !cur) }
        }.apply { layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) }
        btnPanelVectors = makePillButton("Vectors: OFF") {
            val cur = NexframeRepository.state.value.ghostingTestVectorsEnabled
            NexframeRepository.update { it.copy(ghostingTestVectorsEnabled = !cur) }
        }.apply { layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) }
        rowTest.addView(btnPanelBeforeAfter)
        rowTest.addView(btnPanelVectors)
        root.addView(rowTest)

        val row3 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4f), 0, dp(6f))
        }
        val btnShot = makePillButton("Screenshot") {
            FrameEngineService.takeScreenshot(this)
        }.apply { layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) }
        btnPanelRecord = makePillButton("Record") {
            FrameEngineService.toggleRecording(this)
        }.apply { layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) }
        row3.addView(btnShot)
        row3.addView(btnPanelRecord)
        root.addView(row3)

        btnPanelRamBoost = makePillButton("CLEAR RAM NOW") {
            scope.launch {
                val freed = BoosterEngine.executeOneTapBoost(this@OverlayService)
                btnPanelRamBoost?.text = "RAM CLEARED (+${freed} MB)"
            }
        }
        root.addView(btnPanelRamBoost)

        root.addView(makeLabel("Overlay Opacity"))
        root.addView(SeekBar(this).apply {
            max = 80
            progress = ((NexframeRepository.state.value.overlayOpacity - 0.2f) * 100f).roundToInt().coerceIn(0, 80)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) NexframeRepository.update { it.copy(overlayOpacity = 0.2f + p / 100f) }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })

        root.addView(makeLabel("Overlay Size"))
        root.addView(SeekBar(this).apply {
            max = 60
            progress = ((NexframeRepository.state.value.overlayScale - 0.7f) * 100f).roundToInt().coerceIn(0, 60)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) NexframeRepository.update { it.copy(overlayScale = 0.7f + p / 100f) }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })

        root.addView(makeLabel("Eye Filter / Dim"))
        root.addView(SeekBar(this).apply {
            max = 100
            progress = NexframeRepository.state.value.eyeProtectionLevel.roundToInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) NexframeRepository.update { it.copy(eyeProtectionLevel = p.toFloat()) }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })

        val closeBtnFooter = makePillButton("CLOSE OVERLAY") { stop(this) }.apply {
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(6f)
            layoutParams = lp
        }
        root.addView(closeBtnFooter)

        val scroll = ScrollView(this).apply {
            addView(root)
            visibility = View.GONE
        }
        panelView = scroll
        panelParams = WindowManager.LayoutParams(
            dp(290f),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }
        wm.addView(scroll, panelParams)
    }

    private fun makeLabel(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 11f
        setTextColor(0xFF94A3B8.toInt())
        setPadding(0, dp(4f), 0, 0)
    }

    private fun makePillButton(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        textSize = 11f
        isAllCaps = false
        setTextColor(Color.WHITE)
        setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
        stylePill(this, active = false)
        setOnClickListener { onClick() }
    }

    private fun stylePill(btn: Button?, active: Boolean) {
        btn?.background = GradientDrawable().apply {
            setColor(if (active) 0xFF6D28D9.toInt() else 0xFF1A1A28.toInt())
            cornerRadius = dp(10f).toFloat()
            setStroke(dp(1f), if (active) 0xFF06B6D4.toInt() else 0xFF334155.toInt())
        }
    }

    private fun togglePanel() {
        panelOpen = !panelOpen
        panelView?.visibility = if (panelOpen) View.VISIBLE else View.GONE
    }

    private fun updateLiveOverlays(st: NexframeUiState) {
        bubbleView?.alpha = st.overlayOpacity
        panelView?.alpha = st.overlayOpacity
        panelView?.scaleX = st.overlayScale
        panelView?.scaleY = st.overlayScale

        framePresenterView?.updateTargetFps(st.fpsMultiplier.targetFps.toFloat())
        framePresenterParams?.let { fp ->
            val bestMode = findBestRefreshModeId(st.fpsMultiplier.targetFps)
            if (bestMode != 0 && fp.preferredDisplayModeId != bestMode) {
                fp.preferredDisplayModeId = bestMode
                runCatching { wm.updateViewLayout(framePresenterView, fp) }
            }
        }

        vectorOverlayView?.visibility = if (st.ghostingTestVectorsEnabled && st.telemetry.isRunning) {
            View.VISIBLE
        } else {
            View.GONE
        }

        eyeFilterParams?.let { p ->
            p.screenBrightness = if (st.brightnessLockEnabled) 1.0f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            val eyeAlpha = ((st.eyeProtectionLevel / 100f) * 95f).roundToInt() + (if (st.nightModeEnabled) 55 else 0)
            val filterColor = when {
                eyeAlpha > 5 -> Color.argb(eyeAlpha.coerceIn(0, 160), 255, 165, 60)
                st.radixColorMode == RadixColorMode.VIVID -> Color.argb(18, 139, 92, 246)
                st.radixColorMode == RadixColorMode.COLORFUL -> Color.argb(18, 6, 182, 212)
                st.radixColorMode == RadixColorMode.AMOLED_BLACK -> Color.argb(42, 0, 0, 0)
                st.radixColorMode == RadixColorMode.HDR_BOOST -> Color.argb(16, 255, 255, 255)
                else -> Color.TRANSPARENT
            }
            eyeFilterView?.setBackgroundColor(filterColor)
            runCatching { wm.updateViewLayout(eyeFilterView, p) }
        }

        fpsHudView?.let { tv ->
            tv.visibility = if (st.overlayFpsHudEnabled) View.VISIBLE else View.GONE
            val nat = st.telemetry.nativeFps.roundToInt()
            val gen = st.telemetry.generatedFps.roundToInt()
            val lat = st.telemetry.inputLatencyMs.roundToInt()
            tv.text = if (st.telemetry.isRunning) {
                if (st.beforeAfterBypass) "BEFORE (RAW) • NAT $nat FPS"
                else "NAT $nat | GEN $gen FPS • ${lat}ms"
            } else {
                "NEXFRAME STANDBY • ${st.fpsMultiplier.targetFps} FPS"
            }
        }

        crosshairView?.let { cv ->
            cv.visibility = if (st.crosshairEnabled) View.VISIBLE else View.GONE
            cv.styleIndex = st.crosshairStyle
            cv.crosshairColor = st.crosshairColorHex
            val px = dp(st.crosshairSizeDp)
            crosshairParams?.let { cp ->
                if (cp.width != px) {
                    cp.width = px
                    cp.height = px
                    runCatching { wm.updateViewLayout(cv, cp) }
                }
            }
        }

        val nat = st.telemetry.nativeFps.roundToInt()
        val gen = st.telemetry.generatedFps.roundToInt()
        tvPanelEngineStatus?.text = if (st.telemetry.isRunning) {
            "${st.telemetry.sceneModeLabel} • NAT $nat | GEN $gen FPS"
        } else {
            "STANDBY • Target ${st.fpsMultiplier.targetFps} FPS"
        }
        btnPanelEngineToggle?.text = if (st.telemetry.isRunning) "STOP FRAME ENGINE" else "START FRAME ENGINE"
        stylePill(btnPanelEngineToggle, st.telemetry.isRunning)
        stylePill(btnPanelFps60, st.fpsMultiplier == FpsMultiplier.X1)
        stylePill(btnPanelFps120, st.fpsMultiplier == FpsMultiplier.X2)
        stylePill(btnPanelFps144, st.fpsMultiplier == FpsMultiplier.X3)

        btnPanelFilter?.text = "Filter: ${st.radixColorMode.label}"
        stylePill(btnPanelFilter, st.radixColorMode != RadixColorMode.OFF)
        btnPanelCrosshair?.text = if (st.crosshairEnabled) "Crosshair: ON" else "Crosshair: OFF"
        stylePill(btnPanelCrosshair, st.crosshairEnabled)
        btnPanelHud?.text = if (st.overlayFpsHudEnabled) "FPS HUD: ON" else "FPS HUD: OFF"
        stylePill(btnPanelHud, st.overlayFpsHudEnabled)
        btnPanelProof?.text = if (st.proofModeEnabled) "Green Proof: ON" else "Green Proof: OFF"
        stylePill(btnPanelProof, st.proofModeEnabled)
        btnPanelBeforeAfter?.text = if (st.beforeAfterBypass) "Mode: BEFORE" else "Mode: AFTER"
        stylePill(btnPanelBeforeAfter, !st.beforeAfterBypass && st.telemetry.isRunning)
        btnPanelVectors?.text = if (st.ghostingTestVectorsEnabled) "Vectors: ON" else "Vectors: OFF"
        stylePill(btnPanelVectors, st.ghostingTestVectorsEnabled)
        btnPanelRecord?.text = if (st.isRecording) "Stop Rec" else "Record"
        stylePill(btnPanelRecord, st.isRecording)
    }

    private fun removeAllViews() {
        listOf(bubbleView, panelView, fpsHudView, crosshairView, vectorOverlayView, framePresenterView, eyeFilterView).forEach { v ->
            if (v != null) runCatching { wm.removeView(v) }
        }
        bubbleView = null
        panelView = null
        fpsHudView = null
        crosshairView = null
        vectorOverlayView = null
        framePresenterView = null
        eyeFilterView = null
    }

    override fun onDestroy() {
        scope.cancel()
        removeAllViews()
        NexframeRepository.update { it.copy(overlayActive = false) }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
