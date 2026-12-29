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
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.TypedValue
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
import com.karthik.nexframe.engine.FramePresentationBus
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
import kotlin.math.min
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
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var framePresenterView: FramePresenterView? = null
    private var framePresenterParams: WindowManager.LayoutParams? = null

    private var vectorOverlayView: VectorOverlayView? = null
    private var vectorOverlayParams: WindowManager.LayoutParams? = null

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
    private var lastBubbleTapMs = 0L
    private var pendingSingleTapRunnable: Runnable? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            emergencyKillSwitch(stopEngineToo = true)
            return START_NOT_STICKY
        }

        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundCompat()
        setupBubbleOnly()
        NexframeRepository.update { it.copy(overlayActive = true) }

        scope.launch {
            NexframeRepository.state.collectLatest { st ->
                syncOverlayWindows(st)
            }
        }

        // 500ms Watchdog + Vector Overlay refresh + Auto-Start Game detection
        scope.launch {
            while (true) {
                val st = NexframeRepository.state.value
                val nowNs = SystemClock.elapsedRealtimeNanos()

                // Watchdog: If engine running, check if frames stalled > 500ms -> remove presenter immediately to never trap touch
                if (st.telemetry.isRunning && framePresenterView != null) {
                    val lastCap = FramePresentationBus.lastFrameCapturedNs
                    if (lastCap > 0L && (nowNs - lastCap) > 500_000_000L) {
                        FramePresentationBus.publishSkip()
                        removeFramePresenter()
                    }
                } else if (st.telemetry.isRunning && !st.beforeAfterBypass && framePresenterView == null) {
                    val lastCap = FramePresentationBus.lastFrameCapturedNs
                    if (lastCap > 0L && (nowNs - lastCap) <= 450_000_000L) {
                        syncOverlayWindows(st)
                    }
                }

                if (st.ghostingTestVectorsEnabled && st.telemetry.isRunning && vectorOverlayView != null) {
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

    /**
     * Android 12+ (API 31+) blocks touches through any FLAG_NOT_TOUCHABLE overlay whose
     * combined opacity exceeds InputManager.maximumObscuringOpacityForTouch (0.80f).
     * Staying strictly below that guarantees 100% pass-through touches to the game!
     */
    private fun getSafePassThroughAlpha(): Float {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val im = getSystemService(Context.INPUT_SERVICE) as InputManager
            val sysMax = im.maximumObscuringOpacityForTouch
            return min(0.75f, sysMax - 0.05f).coerceAtLeast(0.40f)
        }
        return 1.0f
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
            .setContentText("Double-tap bubble or tap STOP to close • CRAFTED BY K A R T H I K")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(pendingOpen)
            .addAction(0, "STOP", pendingStop)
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

    @SuppressLint("ClickableViewAccessibility")
    private fun setupBubbleOnly() {
        if (bubbleView != null) return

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
        // Strictly <= 56dp (48dp) small touchable floating bubble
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
                    if (abs(dx) > 10 || abs(dy) > 10) moved = true
                    p.x = startX + dx
                    p.y = startY + dy
                    runCatching { wm.updateViewLayout(bubbleText, p) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        val now = SystemClock.uptimeMillis()
                        if (now - lastBubbleTapMs <= 340L) {
                            // EMERGENCY DOUBLE-TAP KILL SWITCH
                            pendingSingleTapRunnable?.let { mainHandler.removeCallbacks(it) }
                            pendingSingleTapRunnable = null
                            lastBubbleTapMs = 0L
                            emergencyKillSwitch(stopEngineToo = true)
                        } else {
                            lastBubbleTapMs = now
                            val r = Runnable { togglePanel() }
                            pendingSingleTapRunnable = r
                            mainHandler.postDelayed(r, 240L)
                        }
                    }
                    true
                }
                else -> false
            }
        }
        bubbleView = bubbleText
        wm.addView(bubbleText, bubbleParams)
    }

    private fun emergencyKillSwitch(stopEngineToo: Boolean) {
        removeAllViews()
        NexframeRepository.update { it.copy(overlayActive = false) }
        if (stopEngineToo) {
            FrameEngineService.stop(this)
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun togglePanel() {
        panelOpen = !panelOpen
        if (panelOpen) {
            attachControlPanel()
            syncPanelTexts(NexframeRepository.state.value)
        } else {
            removeControlPanel()
        }
    }

    private fun attachControlPanel() {
        if (panelView != null) return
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
            text = "NEXFRAME (2x Tap = Kill)"
            textSize = 13f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeBtn = makePillButton("HIDE") {
            panelOpen = false
            removeControlPanel()
        }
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
                panelOpen = false
                removeControlPanel()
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

        val closeBtnFooter = makePillButton("STOP & CLOSE OVERLAY") {
            emergencyKillSwitch(stopEngineToo = true)
        }.apply {
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(6f)
            layoutParams = lp
        }
        root.addView(closeBtnFooter)

        val scroll = ScrollView(this).apply { addView(root) }
        val st = NexframeRepository.state.value
        val params = WindowManager.LayoutParams(
            dp(290f),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
            alpha = st.overlayOpacity
        }
        panelView = scroll
        panelParams = params
        wm.addView(scroll, params)
    }

    private fun removeControlPanel() {
        panelView?.let { runCatching { wm.removeView(it) } }
        panelView = null
        panelParams = null
        tvPanelEngineStatus = null
        btnPanelEngineToggle = null
        btnPanelFps60 = null
        btnPanelFps120 = null
        btnPanelFps144 = null
        btnPanelFilter = null
        btnPanelCrosshair = null
        btnPanelHud = null
        btnPanelProof = null
        btnPanelBeforeAfter = null
        btnPanelVectors = null
        btnPanelRecord = null
        btnPanelRamBoost = null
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

    private fun syncOverlayWindows(st: NexframeUiState) {
        val safeMax = getSafePassThroughAlpha()
        val needsEye = st.eyeProtectionLevel > 1f || st.nightModeEnabled || st.radixColorMode != RadixColorMode.OFF || st.brightnessLockEnabled
        val needsVectors = st.ghostingTestVectorsEnabled && st.telemetry.isRunning
        val needsPresenter = st.telemetry.isRunning && !st.beforeAfterBypass

        // Distribute safe combined pass-through opacity across active full-screen overlays
        // so Android 12+ InputDispatcher combined opacity NEVER exceeds 0.75f!
        val activeFullOverlays = (if (needsEye) 1 else 0) + (if (needsPresenter) 1 else 0) + (if (needsVectors) 1 else 0)
        val perOverlayAlpha = when (activeFullOverlays) {
            0 -> safeMax
            1 -> safeMax
            2 -> min(0.50f, safeMax * 0.68f) // 1 - (1-0.5)*(1-0.5) = 0.75 <= 0.80
            else -> 0.36f                    // 1 - (0.64^3) = 0.738 <= 0.80
        }

        // 1. Eye / Color Filter window (only attached when active!)
        if (needsEye) {
            val eyeAlpha = ((st.eyeProtectionLevel / 100f) * 95f).roundToInt() + (if (st.nightModeEnabled) 55 else 0)
            val filterColor = when {
                eyeAlpha > 5 -> Color.argb(eyeAlpha.coerceIn(0, 160), 255, 165, 60)
                st.radixColorMode == RadixColorMode.VIVID -> Color.argb(18, 139, 92, 246)
                st.radixColorMode == RadixColorMode.COLORFUL -> Color.argb(18, 6, 182, 212)
                st.radixColorMode == RadixColorMode.AMOLED_BLACK -> Color.argb(42, 0, 0, 0)
                st.radixColorMode == RadixColorMode.HDR_BOOST -> Color.argb(16, 255, 255, 255)
                else -> Color.TRANSPARENT
            }
            if (eyeFilterView == null) {
                eyeFilterView = View(this).apply { setBackgroundColor(filterColor) }
                eyeFilterParams = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    alpha = perOverlayAlpha
                    screenBrightness = if (st.brightnessLockEnabled) 1.0f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                }
                wm.addView(eyeFilterView, eyeFilterParams)
            } else {
                eyeFilterView?.setBackgroundColor(filterColor)
                eyeFilterParams?.let { p ->
                    p.alpha = perOverlayAlpha
                    p.screenBrightness = if (st.brightnessLockEnabled) 1.0f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    runCatching { wm.updateViewLayout(eyeFilterView, p) }
                }
            }
        } else {
            removeEyeFilter()
        }

        // 2. Frame Presenter TextureView (ONLY attached while Frame Engine active & not bypassed!)
        if (needsPresenter) {
            if (framePresenterView == null) {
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
                    alpha = perOverlayAlpha
                }
                wm.addView(framePresenterView, framePresenterParams)
            } else {
                framePresenterParams?.let { p ->
                    if (abs(p.alpha - perOverlayAlpha) > 0.02f) {
                        p.alpha = perOverlayAlpha
                        runCatching { wm.updateViewLayout(framePresenterView, p) }
                    }
                }
            }
        } else {
            removeFramePresenter()
        }

        // 3. Vector Arrows Overlay (only attached when enabled!)
        if (needsVectors) {
            if (vectorOverlayView == null) {
                vectorOverlayView = VectorOverlayView(this)
                vectorOverlayParams = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    alpha = perOverlayAlpha
                }
                wm.addView(vectorOverlayView, vectorOverlayParams)
            } else {
                vectorOverlayParams?.let { p ->
                    if (abs(p.alpha - perOverlayAlpha) > 0.02f) {
                        p.alpha = perOverlayAlpha
                        runCatching { wm.updateViewLayout(vectorOverlayView, p) }
                    }
                }
            }
        } else {
            removeVectorOverlay()
        }

        // 4. Crosshair Overlay (only attached when enabled!)
        if (st.crosshairEnabled) {
            val px = dp(st.crosshairSizeDp)
            if (crosshairView == null) {
                crosshairView = CrosshairView(this).apply {
                    styleIndex = st.crosshairStyle
                    crosshairColor = st.crosshairColorHex
                }
                crosshairParams = WindowManager.LayoutParams(
                    px,
                    px,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.CENTER
                    alpha = safeMax
                }
                wm.addView(crosshairView, crosshairParams)
            } else {
                crosshairView?.styleIndex = st.crosshairStyle
                crosshairView?.crosshairColor = st.crosshairColorHex
                crosshairParams?.let { cp ->
                    if (cp.width != px) {
                        cp.width = px
                        cp.height = px
                        runCatching { wm.updateViewLayout(crosshairView, cp) }
                    }
                }
            }
        } else {
            removeCrosshair()
        }

        // 5. FPS HUD Pill (only attached when enabled!)
        if (st.overlayFpsHudEnabled) {
            val nat = st.telemetry.nativeFps.roundToInt()
            val gen = st.telemetry.generatedFps.roundToInt()
            val lat = st.telemetry.inputLatencyMs.roundToInt()
            val hudText = if (st.telemetry.isRunning) {
                if (st.beforeAfterBypass) "BEFORE (RAW) • NAT $nat FPS"
                else "NAT $nat | GEN $gen FPS • ${lat}ms"
            } else {
                "NEXFRAME STANDBY • ${st.fpsMultiplier.targetFps} FPS"
            }
            if (fpsHudView == null) {
                fpsHudView = TextView(this).apply {
                    text = hudText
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
                    alpha = min(st.overlayOpacity, safeMax)
                }
                wm.addView(fpsHudView, fpsHudParams)
            } else {
                fpsHudView?.text = hudText
                fpsHudParams?.let { p ->
                    val targetA = min(st.overlayOpacity, safeMax)
                    if (abs(p.alpha - targetA) > 0.02f) {
                        p.alpha = targetA
                        runCatching { wm.updateViewLayout(fpsHudView, p) }
                    }
                }
            }
        } else {
            removeFpsHud()
        }

        // 6. Keep bubble opacity & panel controls updated
        bubbleView?.alpha = st.overlayOpacity
        if (panelOpen && panelView != null) {
            panelView?.alpha = st.overlayOpacity
            panelView?.scaleX = st.overlayScale
            panelView?.scaleY = st.overlayScale
            syncPanelTexts(st)
        }
    }

    private fun syncPanelTexts(st: NexframeUiState) {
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

    private fun removeFramePresenter() {
        framePresenterView?.let { runCatching { wm.removeView(it) } }
        framePresenterView = null
        framePresenterParams = null
    }

    private fun removeVectorOverlay() {
        vectorOverlayView?.let { runCatching { wm.removeView(it) } }
        vectorOverlayView = null
        vectorOverlayParams = null
    }

    private fun removeEyeFilter() {
        eyeFilterView?.let { runCatching { wm.removeView(it) } }
        eyeFilterView = null
        eyeFilterParams = null
    }

    private fun removeCrosshair() {
        crosshairView?.let { runCatching { wm.removeView(it) } }
        crosshairView = null
        crosshairParams = null
    }

    private fun removeFpsHud() {
        fpsHudView?.let { runCatching { wm.removeView(it) } }
        fpsHudView = null
        fpsHudParams = null
    }

    private fun removeAllViews() {
        removeControlPanel()
        removeFpsHud()
        removeCrosshair()
        removeVectorOverlay()
        removeFramePresenter()
        removeEyeFilter()
        bubbleView?.let { runCatching { wm.removeView(it) } }
        bubbleView = null
        bubbleParams = null
    }

    override fun onDestroy() {
        pendingSingleTapRunnable?.let { mainHandler.removeCallbacks(it) }
        scope.cancel()
        removeAllViews()
        NexframeRepository.update { it.copy(overlayActive = false) }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
