package com.otcanalyzer.pro

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

object FloatingAnalyzerOverlay {

    private var windowManager: WindowManager? = null
    private var appContext: Context? = null
    private var miniButton: TextView? = null
    private var panel: LinearLayout? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var miniParams: WindowManager.LayoutParams? = null

    private var isExpanded = true
    private var isAutoScan = true
    private var isAudioAlertEnabled = true
    private var isGhostModeEnabled = false
    private var currentExpiryMode = ExpiryMode.DYNAMIC

    private var ghostModePill: TextView? = null
    private var expiryModePill: TextView? = null
    private var autoPill: TextView? = null
    private var soundToggle: TextView? = null
    private var expandArrow: TextView? = null
    private var drawerContainer: LinearLayout? = null
    private var drawerTitle: TextView? = null
    private var reasoningText: TextView? = null
    private var historyScroll: ScrollView? = null
    private var historyText: TextView? = null
    private var signalBanner: TextView? = null
    private var logButton: TextView? = null
    private var entryButton: TextView? = null
    private var winButton: TextView? = null
    private var refundButton: TextView? = null
    private var lossButton: TextView? = null

    private var ttsEngine: TextToSpeech? = null
    private var isTtsReady = false

    private enum class DrawerMode {
        NONE, REASONING, HISTORY
    }

    private var activeDrawerMode = DrawerMode.NONE
    private val scanHistory = ArrayDeque<String>()
    private const val MAX_HISTORY_ITEMS = 12

    private val mainHandler = Handler(Looper.getMainLooper())
    private var entryWindowSecondsLeft = 0
    private var currentSignalSummary = "NO TRADE"
    private var currentPairLabel = "OTC PAIR"
    private var currentExpiryLabel = "1m"
    private var lastNoTradeSignature = ""
    private var isCurrentSignalActionable = false

    private var hasActiveSignalForEntry = false
    private var confirmedEntriesCount = 0
    private var loggedOutcomesCount = 0

    private var lastLossPair = ""
    private var consecutivePairLosses = 0
    private var sessionWins = 0
    private var sessionLosses = 0
    private var sessionStartElapsedMs = 0L

    private var onAnalyzeNow: (() -> Unit)? = null
    private var onAutoModeChanged: ((Boolean) -> Unit)? = null
    private var onExpiryModeChanged: ((ExpiryMode) -> Unit)? = null
    private var onGhostModeChanged: ((Boolean) -> Unit)? = null
    private var onTradeOutcome: ((AnalysisLogger.TradeOutcome) -> Unit)? = null
    private var onEntryConfirmed: ((Long) -> Unit)? = null
    private var onTradeCleared: (() -> Unit)? = null

    private var isUserDragging = false
    private var lastOrientation = Configuration.ORIENTATION_UNDEFINED
    private var savedDockedY = -1
    private val entryCountdownRunnable = object : Runnable {
        override fun run() {
            if (!isCurrentSignalActionable) return
            if (entryWindowSecondsLeft > 0) {
                setSignalBanner(
                    text = "$currentSignalSummary • ${entryWindowSecondsLeft}s",
                    bgColor = if (currentSignalSummary.startsWith("BUY")) Color.rgb(16, 185, 129) else Color.rgb(239, 68, 68)
                )
                entryWindowSecondsLeft--
                mainHandler.postDelayed(this, 1000L)
            } else {
                setSignalBanner(
                    text = "LATE $currentSignalSummary",
                    bgColor = Color.rgb(180, 83, 9)
                )
            }
        }
    }

    private val configCallbacks = object : ComponentCallbacks2 {
        override fun onConfigurationChanged(newConfig: Configuration) {
            appContext?.let { ctx ->
                onOrientationChanged(ctx, newConfig.orientation)
            }
        }

        override fun onLowMemory() {}
        override fun onTrimMemory(level: Int) {}
    }

    private fun Int.dp(context: Context): Int =
        (this * context.resources.displayMetrics.density).roundToInt()

    fun setAnalyzeAction(action: (() -> Unit)?) {
        onAnalyzeNow = action
    }

    fun setAutoModeChangedAction(action: ((Boolean) -> Unit)?) {
        onAutoModeChanged = action
    }

    fun setExpiryModeChangedAction(action: ((ExpiryMode) -> Unit)?) {
        onExpiryModeChanged = action
    }

    fun setGhostModeChangedAction(action: ((Boolean) -> Unit)?) {
        onGhostModeChanged = action
    }

    fun setTradeOutcomeAction(action: ((AnalysisLogger.TradeOutcome) -> Unit)?) {
        onTradeOutcome = action
    }

    fun setEntryConfirmedAction(action: ((Long) -> Unit)?) {
        onEntryConfirmed = action
    }

    fun setTradeClearedAction(action: (() -> Unit)?) {
        onTradeCleared = action
    }

    fun isAutoScanEnabled(): Boolean = isAutoScan

    fun isGhostModeEnabled(): Boolean = isGhostModeEnabled

    fun getActiveExpiryMode(): ExpiryMode = currentExpiryMode

    fun syncExpiryMode(mode: ExpiryMode) {
        currentExpiryMode = mode
        mainHandler.post { updateExpiryModePillUI() }
    }

    fun syncGhostMode(enabled: Boolean) {
        isGhostModeEnabled = enabled
        mainHandler.post { updateGhostPillUI() }
    }

    fun showGhostStatus(bannerText: String, bgColor: Int, historyLine: String) {
        mainHandler.post {
            appendHistory(historyLine)
            if (!isCurrentSignalActionable || entryWindowSecondsLeft <= 0) {
                setSignalBanner(bannerText, bgColor)
            }
        }
    }

    fun setCaptureHidden(hidden: Boolean) {
        mainHandler.post {
            val targetAlpha = if (hidden) 0f else 1f
            miniButton?.alpha = targetAlpha
            panel?.alpha = targetAlpha
        }
    }

    private fun initTts(context: Context) {
        if (ttsEngine != null) return
        try {
            ttsEngine = TextToSpeech(context.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    ttsEngine?.language = Locale.US
                    ttsEngine?.setSpeechRate(1.08f)
                    isTtsReady = true
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun triggerSignalFeedback(context: Context, action: String, pair: String, expiry: String, score: Int) {
        if (!isAudioAlertEnabled) return

        // Standardized Direction Haptics: 1 long pulse (240ms) = BUY, 2 short pulses (110ms) = SELL
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }

            if (vibrator != null && vibrator.hasVibrator()) {
                val pattern = if (action == "BUY") {
                    longArrayOf(0, 240)
                } else {
                    longArrayOf(0, 110, 90, 110)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(pattern, -1)
                }
            }
        } catch (_: Exception) {
        }

        if (isTtsReady && ttsEngine != null) {
            try {
                val cleanPair = pair.replace("OTC", "", ignoreCase = true)
                    .replace("/", " ")
                    .trim()
                    .map { if (it.isLetter()) "$it " else "$it" }
                    .joinToString("")
                    .replace(Regex("\\s+"), " ")
                val spokenExpiry = when {
                    expiry.endsWith("s") -> "${expiry.dropLast(1)} seconds"
                    expiry == "1m" -> "1 minute"
                    expiry.endsWith("m") -> "${expiry.dropLast(1)} minutes"
                    expiry == "1h" -> "1 hour"
                    expiry.endsWith("h") -> "${expiry.dropLast(1)} hours"
                    else -> expiry
                }
                val urgency = if (score >= 68) "High confidence " else ""
                val dirWord = if (action == "BUY") "Buy" else "Sell"
                val phrase = "$urgency$dirWord, $cleanPair, $spokenExpiry"
                ttsEngine?.speak(phrase, TextToSpeech.QUEUE_FLUSH, null, "otc_signal_tts")
            } catch (_: Exception) {
            }
        }
    }
    private fun checkSessionGatekeeperWarning(context: Context): String? {
        val prefs = context.getSharedPreferences("otc_pro_prefs", Context.MODE_PRIVATE)
        val demoOverride = prefs.getBoolean("demo_guard_override", false)
        if (demoOverride) return null

        val lossGuardOn = prefs.getBoolean("guard_loss_enabled", true)
        val winGuardOn = prefs.getBoolean("guard_win_enabled", true)
        val stateGuardOn = prefs.getBoolean("guard_state_enabled", true)

        if (lossGuardOn && sessionLosses >= 3) {
            return "🛑 3 DAILY LOSSES • PAUSE SESSION"
        }
        val netWins = sessionWins - sessionLosses
        if (winGuardOn && netWins >= 5) {
            return "🎯 +$netWins NET WINS • WITHDRAW PROFIT"
        }
        if (stateGuardOn) {
            val elapsedHours = if (sessionStartElapsedMs > 0L) {
                (SystemClock.elapsedRealtime() - sessionStartElapsedMs) / 3_600_000.0
            } else {
                0.0
            }
            val currentHour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            if (elapsedHours >= 4.0) {
                return "⏰ >4H SESSION • REST TO PROTECT BRAIN"
            }
            if (currentHour >= 18 || currentHour < 6) {
                return "🌙 AFTER 6 PM • REST (OR DEMO OVERRIDE)"
            }
        }
        return null
    }

    fun show(context: Context) {
        if (windowManager != null && (miniButton != null || panel != null)) return

        val appCtx = context.applicationContext
        appContext = appCtx
        windowManager = appCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        initTts(appCtx)

        val prefs = appCtx.getSharedPreferences("otc_pro_prefs", Context.MODE_PRIVATE)
        isAudioAlertEnabled = prefs.getBoolean("audio_alerts_enabled", true)
        isGhostModeEnabled = prefs.getBoolean("ghost_mode_enabled", false)
        currentExpiryMode = ExpiryMode.fromCode(prefs.getString("expiry_mode_code", "D"))

        val currentOrient = appCtx.resources.configuration.orientation
        lastOrientation = currentOrient
        savedDockedY = -1
        isUserDragging = false
        activeDrawerMode = DrawerMode.NONE
        hasActiveSignalForEntry = false
        confirmedEntriesCount = 0
        loggedOutcomesCount = 0
        sessionWins = 0
        sessionLosses = 0
        sessionStartElapsedMs = SystemClock.elapsedRealtime()

        try {
            appCtx.registerComponentCallbacks(configCallbacks)
        } catch (_: Exception) {
        }

        val layoutType =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE

        val (defaultX, defaultY) = getDefaultDock(appCtx, currentOrient)
        val panelW = getPanelWidthPx(appCtx, currentOrient)

        overlayParams = WindowManager.LayoutParams(
            panelW,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = defaultX
            y = defaultY
        }

        miniParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = defaultX
            y = defaultY
        }

        miniButton = TextView(appCtx).apply {
            text = "OTC"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(14.dp(appCtx), 9.dp(appCtx), 14.dp(appCtx), 9.dp(appCtx))
            background = GradientDrawable().apply {
                setColor(Color.argb(235, 16, 185, 129))
                cornerRadius = 14.dp(appCtx).toFloat()
            }
            visibility = View.GONE
            attachDragAndTap(this) { expand() }
        }

        panel = buildHUD(appCtx)

        windowManager?.addView(miniButton, miniParams)
        windowManager?.addView(panel, overlayParams)
        updateGhostPillUI()
        updateExpiryModePillUI()
        refreshActionButtonsState()
    }
    private fun getScreenBounds(context: Context): Pair<Int, Int> {
        val wm = windowManager ?: (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val dm = context.resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun getDefaultDock(context: Context, orientation: Int): Pair<Int, Int> {
        val (screenW, screenH) = getScreenBounds(context)
        val panelWidth = getPanelWidthPx(context, orientation)
        val estPanelHeight = 128.dp(context)

        return if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
            val x = (screenW - panelWidth - 6.dp(context)).coerceAtLeast(4.dp(context))
            val y = (screenH - estPanelHeight - 8.dp(context)).coerceAtLeast(4.dp(context))
            x to y
        } else {
            val x = (screenW - panelWidth - 6.dp(context)).coerceAtLeast(4.dp(context))
            val y = (screenH - estPanelHeight - 10.dp(context)).coerceAtLeast(24.dp(context))
            x to y
        }
    }

    private fun getPanelWidthPx(context: Context, orientation: Int): Int {
        val (screenW, _) = getScreenBounds(context)
        return if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
            284.dp(context).coerceAtMost((screenW * 0.42f).roundToInt())
        } else {
            318.dp(context).coerceAtMost((screenW * 0.86f).roundToInt())
        }
    }

    private fun updatePanelWidth(context: Context, orientation: Int) {
        val currentPanel = panel ?: return
        val newWidth = getPanelWidthPx(context, orientation)

        overlayParams?.width = newWidth
        val lp = currentPanel.layoutParams
        if (lp != null && lp.width != newWidth) {
            lp.width = newWidth
            currentPanel.layoutParams = lp
        }

        drawerContainer?.layoutParams?.width = newWidth - 14.dp(context)
        reasoningText?.maxWidth = newWidth - 24.dp(context)
        historyText?.maxWidth = newWidth - 24.dp(context)
    }

    fun onOrientationChanged(context: Context, forcedOrientation: Int? = null) {
        mainHandler.post {
            val currentPanel = panel ?: return@post
            val currentMini = miniButton ?: return@post
            val params = overlayParams ?: return@post
            val wm = windowManager ?: return@post

            val newOrient = forcedOrientation ?: context.resources.configuration.orientation
            if (newOrient == lastOrientation && !isUserDragging) {
                clampInsideScreen(context)
                return@post
            }

            lastOrientation = newOrient
            isUserDragging = false
            savedDockedY = -1

            updatePanelWidth(context, newOrient)
            val (dockX, dockY) = getDefaultDock(context, newOrient)
            params.x = dockX
            params.y = dockY

            try {
                if (currentPanel.windowToken != null) wm.updateViewLayout(currentPanel, params)
                if (currentMini.windowToken != null) {
                    val mLp = miniParams ?: params
                    mLp.x = dockX
                    mLp.y = dockY
                    wm.updateViewLayout(currentMini, mLp)
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun clampInsideScreen(context: Context) {
        if (isUserDragging) return
        val params = overlayParams ?: return
        val wm = windowManager ?: return
        val activeView = if (isExpanded) panel else miniButton
        if (activeView == null || activeView.windowToken == null) return

        val (screenW, screenH) = getScreenBounds(context)
        val viewW = if (activeView.width > 0) activeView.width else getPanelWidthPx(context, lastOrientation)
        val viewH = if (activeView.height > 0) activeView.height else 128.dp(context)

        val maxX = (screenW - viewW - 2.dp(context)).coerceAtLeast(0)
        val maxY = (screenH - viewH - 2.dp(context)).coerceAtLeast(0)

        val clampedX = params.x.coerceIn(0, maxX)
        val clampedY = if (savedDockedY >= 0 && activeDrawerMode == DrawerMode.NONE) {
            savedDockedY.coerceIn(0, maxY)
        } else {
            params.y.coerceIn(0, maxY)
        }

        if (clampedX != params.x || clampedY != params.y) {
            params.x = clampedX
            params.y = clampedY
            try {
                if (panel?.windowToken != null) wm.updateViewLayout(panel, params)
                if (miniButton?.windowToken != null) {
                    val mLp = miniParams ?: params
                    mLp.x = clampedX
                    mLp.y = clampedY
                    wm.updateViewLayout(miniButton, mLp)
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun attachDragAndTap(view: View, onTap: (() -> Unit)? = null) {
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        view.setOnTouchListener { v, event ->
            val params = overlayParams ?: return@setOnTouchListener false
            val wm = windowManager ?: return@setOnTouchListener false
            val ctx = v.context

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    isUserDragging = true
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).roundToInt()
                    val dy = (event.rawY - touchY).roundToInt()
                    if (abs(dx) > 6 || abs(dy) > 6) moved = true

                    val (screenW, screenH) = getScreenBounds(ctx)
                    val viewW = if (v.width > 0) v.width else 240.dp(ctx)
                    val viewH = if (v.height > 0) v.height else 110.dp(ctx)

                    params.x = (initialX + dx).coerceIn(0, (screenW - viewW).coerceAtLeast(0))
                    params.y = (initialY + dy).coerceIn(0, (screenH - viewH).coerceAtLeast(0))
                    savedDockedY = params.y

                    try {
                        if (panel?.windowToken != null) wm.updateViewLayout(panel, params)
                        if (miniButton?.windowToken != null) {
                            val mLp = miniParams ?: params
                            mLp.x = params.x
                            mLp.y = params.y
                            wm.updateViewLayout(miniButton, mLp)
                        }
                    } catch (_: Exception) {
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isUserDragging = false
                    if (!moved) {
                        onTap?.invoke()
                    }
                    true
                }

                else -> false
            }
        }
    }

    private fun buildHUD(context: Context): LinearLayout {
        val orientation = context.resources.configuration.orientation
        val panelWidth = getPanelWidthPx(context, orientation)

        val container = LinearLayout(context).apply {
            this.orientation = LinearLayout.VERTICAL
            setPadding(7.dp(context), 6.dp(context), 7.dp(context), 6.dp(context))
            layoutParams = LinearLayout.LayoutParams(panelWidth, LinearLayout.LayoutParams.WRAP_CONTENT)
            background = GradientDrawable().apply {
                setColor(Color.argb(238, 22, 25, 32))
                cornerRadius = 11.dp(context).toFloat()
                setStroke(1.dp(context), Color.argb(95, 148, 163, 184))
            }
        }
        attachDragAndTap(container)

        val headerRow = LinearLayout(context).apply {
            this.orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        attachDragAndTap(headerRow)

        val dragTitle = TextView(context).apply {
            text = "OTC PRO"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        attachDragAndTap(dragTitle)

        ghostModePill = TextView(context).apply {
            text = "G"
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(6.dp(context), 3.dp(context), 6.dp(context), 3.dp(context))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = 3.dp(context)
            }
            setOnClickListener {
                isGhostModeEnabled = !isGhostModeEnabled
                updateGhostPillUI()
                context.getSharedPreferences("otc_pro_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean("ghost_mode_enabled", isGhostModeEnabled)
                    .apply()
                onGhostModeChanged?.invoke(isGhostModeEnabled)
            }
        }

        expiryModePill = TextView(context).apply {
            text = currentExpiryMode.code
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(6.dp(context), 3.dp(context), 6.dp(context), 3.dp(context))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = 3.dp(context)
            }
            setOnClickListener {
                currentExpiryMode = currentExpiryMode.next()
                updateExpiryModePillUI()
                context.getSharedPreferences("otc_pro_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putString("expiry_mode_code", currentExpiryMode.code)
                    .apply()
                onExpiryModeChanged?.invoke(currentExpiryMode)
            }
        }

        autoPill = TextView(context).apply {
            text = "AUTO"
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(6.dp(context), 3.dp(context), 6.dp(context), 3.dp(context))
            background = createPillDrawable(Color.rgb(16, 185, 129))
            setOnClickListener {
                isAutoScan = !isAutoScan
                updateAutoPillUI()
                onAutoModeChanged?.invoke(isAutoScan)
            }
        }

        soundToggle = TextView(context).apply {
            text = if (isAudioAlertEnabled) "🔊" else "🔇"
            textSize = 12f
            setPadding(4.dp(context), 2.dp(context), 2.dp(context), 2.dp(context))
            setOnClickListener {
                isAudioAlertEnabled = !isAudioAlertEnabled
                text = if (isAudioAlertEnabled) "🔊" else "🔇"
                context.getSharedPreferences("otc_pro_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean("audio_alerts_enabled", isAudioAlertEnabled)
                    .apply()
            }
        }

        expandArrow = TextView(context).apply {
            text = "↑"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(56, 189, 248))
            setPadding(4.dp(context), 2.dp(context), 3.dp(context), 2.dp(context))
            setOnClickListener { toggleDrawerMode(DrawerMode.REASONING) }
        }

        val hideBtn = TextView(context).apply {
            text = "—"
            textSize = 13f
            setTextColor(Color.LTGRAY)
            setPadding(3.dp(context), 2.dp(context), 2.dp(context), 2.dp(context))
            setOnClickListener { collapse() }
        }

        headerRow.addView(dragTitle)
        headerRow.addView(ghostModePill)
        headerRow.addView(expiryModePill)
        headerRow.addView(autoPill)
        headerRow.addView(soundToggle)
        headerRow.addView(expandArrow)
        headerRow.addView(hideBtn)
        container.addView(headerRow)

        drawerContainer = LinearLayout(context).apply {
            this.orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(6.dp(context), 5.dp(context), 6.dp(context), 5.dp(context))
            background = GradientDrawable().apply {
                setColor(Color.argb(215, 15, 18, 24))
                cornerRadius = 7.dp(context).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                panelWidth - 14.dp(context),
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 5.dp(context)
            }
        }

        drawerTitle = TextView(context).apply {
            text = "REASONING"
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(56, 189, 248))
            maxLines = 1
        }

        reasoningText = TextView(context).apply {
            text = "• Waiting for scan..."
            textSize = 10.5f
            setTextColor(Color.rgb(226, 232, 240))
            maxWidth = panelWidth - 24.dp(context)
            maxLines = 6
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 2.dp(context), 0, 0)
        }

        historyScroll = ScrollView(context).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                84.dp(context)
            ).apply {
                topMargin = 2.dp(context)
            }
        }

        historyText = TextView(context).apply {
            text = "No scans yet."
            textSize = 10f
            setTextColor(Color.rgb(203, 213, 225))
            maxWidth = panelWidth - 24.dp(context)
        }
        historyScroll?.addView(historyText)

        drawerContainer?.addView(drawerTitle)
        drawerContainer?.addView(reasoningText)
        drawerContainer?.addView(historyScroll)
        container.addView(drawerContainer)

        signalBanner = TextView(context).apply {
            text = "NO TRADE • READY"
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(8.dp(context), 7.dp(context), 8.dp(context), 7.dp(context))
            background = GradientDrawable().apply {
                setColor(Color.rgb(51, 65, 85))
                cornerRadius = 6.dp(context).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 5.dp(context)
            }
        }
        signalBanner?.let { attachDragAndTap(it) }
        container.addView(signalBanner)

        val buttonRow = LinearLayout(context).apply {
            this.orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 5.dp(context)
            }
        }

        val scanBtn = createMicroButton(context, "SCAN", Color.rgb(37, 99, 235)) {
            onAnalyzeNow?.invoke()
        }

        logButton = createMicroButton(context, "LOG", Color.rgb(71, 85, 105)) {
            toggleDrawerMode(DrawerMode.HISTORY)
        }

        entryButton = createMicroButton(context, "+IN", Color.rgb(14, 116, 144)) {
            confirmEntry()
        }

        winButton = createMicroButton(context, "✓W", Color.rgb(22, 163, 74)) {
            recordOutcome(AnalysisLogger.TradeOutcome.WIN)
        }

        refundButton = createMicroButton(context, "=R", Color.rgb(180, 83, 9)) {
            recordOutcome(AnalysisLogger.TradeOutcome.REFUND)
        }

        lossButton = createMicroButton(context, "✕L", Color.rgb(220, 38, 38)) {
            recordOutcome(AnalysisLogger.TradeOutcome.LOSS)
        }

        fun cellParams(weight: Float, endMarginDp: Int = 2): LinearLayout.LayoutParams {
            return LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight).apply {
                marginEnd = endMarginDp.dp(context)
            }
        }

        buttonRow.addView(scanBtn, cellParams(1.15f))
        buttonRow.addView(logButton, cellParams(0.95f))
        buttonRow.addView(entryButton, cellParams(1.0f))
        buttonRow.addView(winButton, cellParams(0.85f))
        buttonRow.addView(refundButton, cellParams(0.85f))
        buttonRow.addView(lossButton, cellParams(0.85f, 0))
        container.addView(buttonRow)

        return container
    }

    private fun confirmEntry() {
        if (!hasActiveSignalForEntry) return
        if (confirmedEntriesCount >= 4) return

        confirmedEntriesCount++
        refreshActionButtonsState()

        val expiryMs = parseExpiryToMillis(currentExpiryLabel)
        onEntryConfirmed?.invoke(expiryMs)

        appendHistory("→ ENTRY #$confirmedEntriesCount ($currentPairLabel $currentExpiryLabel)")
        setSignalBanner(
            text = "IN #$confirmedEntriesCount ($currentExpiryLabel) • W/R/L",
            bgColor = Color.rgb(14, 116, 144)
        )
    }

    private fun parseExpiryToMillis(exp: String): Long {
        val clean = exp.trim().lowercase(Locale.US)
        return when {
            clean.endsWith("s") -> (clean.dropLast(1).toLongOrNull() ?: 60L) * 1000L
            clean.endsWith("m") -> (clean.dropLast(1).toLongOrNull() ?: 1L) * 60_000L
            clean.endsWith("h") -> (clean.dropLast(1).toLongOrNull() ?: 1L) * 3_600_000L
            else -> 60_000L
        }.coerceIn(5_000L, 14_400_000L)
    }

    private fun refreshActionButtonsState() {
        val canAddEntry = hasActiveSignalForEntry && confirmedEntriesCount < 4
        val remainingToGrade = confirmedEntriesCount - loggedOutcomesCount
        val canGrade = remainingToGrade > 0

        entryButton?.text = if (confirmedEntriesCount > 0) "+IN($confirmedEntriesCount)" else "+IN"
        entryButton?.alpha = if (canAddEntry) 1.0f else 0.45f
        entryButton?.isEnabled = canAddEntry

        winButton?.alpha = if (canGrade) 1.0f else 0.40f
        refundButton?.alpha = if (canGrade) 1.0f else 0.40f
        lossButton?.alpha = if (canGrade) 1.0f else 0.40f
        winButton?.isEnabled = canGrade
        refundButton?.isEnabled = canGrade
        lossButton?.isEnabled = canGrade
    }

    private fun toggleDrawerMode(targetMode: DrawerMode) {
        val drawer = drawerContainer ?: return
        val ctx = appContext ?: return

        activeDrawerMode = if (activeDrawerMode == targetMode) {
            DrawerMode.NONE
        } else {
            targetMode
        }

        when (activeDrawerMode) {
            DrawerMode.NONE -> {
                drawer.visibility = View.GONE
                expandArrow?.text = "↑"
                logButton?.background = createButtonDrawable(ctx, Color.rgb(71, 85, 105))
            }
            DrawerMode.REASONING -> {
                drawer.visibility = View.VISIBLE
                drawerTitle?.text = "REASONING ($currentPairLabel)"
                reasoningText?.visibility = View.VISIBLE
                historyScroll?.visibility = View.GONE
                expandArrow?.text = "↓"
                logButton?.background = createButtonDrawable(ctx, Color.rgb(71, 85, 105))
            }
            DrawerMode.HISTORY -> {
                drawer.visibility = View.VISIBLE
                drawerTitle?.text = "DEMO HISTORY (${scanHistory.size})"
                reasoningText?.visibility = View.GONE
                historyScroll?.visibility = View.VISIBLE
                expandArrow?.text = "↑"
                logButton?.background = createButtonDrawable(ctx, Color.rgb(14, 116, 144))
            }
        }

        panel?.post { clampInsideScreen(ctx) }
    }

    private fun updateGhostPillUI() {
        ghostModePill?.apply {
            text = "G"
            background = createPillDrawable(
                if (isGhostModeEnabled) Color.rgb(124, 58, 237) else Color.rgb(71, 85, 105)
            )
        }
    }

    private fun updateExpiryModePillUI() {
        val bgColor = when (currentExpiryMode) {
            ExpiryMode.DYNAMIC -> Color.rgb(14, 116, 144)
            ExpiryMode.FIXED -> Color.rgb(109, 40, 217)
            ExpiryMode.ADAPTIVE -> Color.rgb(180, 83, 9)
        }
        expiryModePill?.apply {
            text = currentExpiryMode.code
            background = createPillDrawable(bgColor)
        }
    }

    private fun updateAutoPillUI() {
        autoPill?.apply {
            text = if (isAutoScan) "AUTO" else "MAN"
            background = createPillDrawable(
                if (isAutoScan) Color.rgb(16, 185, 129) else Color.rgb(100, 116, 139)
            )
        }
    }

    private fun collapse() {
        isExpanded = false
        panel?.visibility = View.GONE
        miniButton?.let { btn ->
            val mLp = miniParams
            val pLp = overlayParams
            if (mLp != null && pLp != null) {
                mLp.x = pLp.x
                mLp.y = pLp.y
                try { windowManager?.updateViewLayout(btn, mLp) } catch (_: Exception) {}
            }
            btn.visibility = View.VISIBLE
        }
    }

    private fun expand() {
        isExpanded = true
        miniButton?.visibility = View.GONE
        panel?.visibility = View.VISIBLE
        appContext?.let { clampInsideScreen(it) }
    }


    private fun recordOutcome(outcome: AnalysisLogger.TradeOutcome) {
        val remainingToGrade = confirmedEntriesCount - loggedOutcomesCount
        if (remainingToGrade <= 0) return

        stopEntryCountdown()
        onTradeOutcome?.invoke(outcome)
        loggedOutcomesCount++

        appendHistory("★ ${outcome.code} #$loggedOutcomesCount — $currentPairLabel ($currentExpiryLabel)")

        when (outcome) {
            AnalysisLogger.TradeOutcome.WIN -> {
                sessionWins++
                consecutivePairLosses = 0
                setSignalBanner("SAVED WIN #$loggedOutcomesCount ✓", Color.rgb(22, 163, 74))
            }
            AnalysisLogger.TradeOutcome.REFUND -> {
                setSignalBanner("SAVED REFUND #$loggedOutcomesCount (=R)", Color.rgb(180, 83, 9))
            }
            AnalysisLogger.TradeOutcome.LOSS -> {
                sessionLosses++
                if (lastLossPair == currentPairLabel) {
                    consecutivePairLosses++
                } else {
                    lastLossPair = currentPairLabel
                    consecutivePairLosses = 1
                }

                if (consecutivePairLosses >= 2) {
                    setSignalBanner("2 LOSSES ($currentPairLabel) • SWITCH", Color.rgb(185, 28, 28))
                } else {
                    setSignalBanner("SAVED LOSS #$loggedOutcomesCount ✕", Color.rgb(220, 38, 38))
                }
            }
        }

        if (loggedOutcomesCount >= confirmedEntriesCount) {
            hasActiveSignalForEntry = false
            onTradeCleared?.invoke()
        }
        refreshActionButtonsState()
    }

    private fun appendHistory(line: String) {
        val timeStr = SimpleDateFormat("hh:mm:ss a", Locale.getDefault()).format(Date())
        if (scanHistory.size >= MAX_HISTORY_ITEMS) {
            scanHistory.removeLast()
        }
        scanHistory.addFirst("[$timeStr] $line")

        val numbered = scanHistory.mapIndexed { idx, item ->
            "#${scanHistory.size - idx} $item"
        }.joinToString("\n")
        historyText?.text = numbered
        if (activeDrawerMode == DrawerMode.HISTORY) {
            drawerTitle?.text = "DEMO HISTORY (${scanHistory.size})"
        }
    }

    fun updateSignal(
        pair: String,
        timeframe: String,
        expiry: String,
        action: String,
        score: Int,
        countdown: String,
        reasons: List<String> = emptyList()
    ) {
        mainHandler.post {
            stopEntryCountdown()

            val pairChanged = currentPairLabel != pair && pair != "OTC PAIR"
            currentPairLabel = pair
            currentExpiryLabel = expiry

            if (pairChanged) {
                hasActiveSignalForEntry = false
                confirmedEntriesCount = 0
                loggedOutcomesCount = 0
                onTradeCleared?.invoke()
            }

            val formattedReasons = if (reasons.isNotEmpty()) {
                reasons.take(6).joinToString("\n") { "• $it" }
            } else {
                "• $pair ($timeframe) • $countdown"
            }
            reasoningText?.text = formattedReasons
            if (activeDrawerMode == DrawerMode.REASONING) {
                drawerTitle?.text = "REASONING ($pair)"
            }

            val ctx = appContext
            val guardWarning = if (ctx != null) checkSessionGatekeeperWarning(ctx) else null
            val modeCode = currentExpiryMode.code
            val ghostPrefix = if (isGhostModeEnabled) "[G] " else ""

            when (action) {
                "BUY" -> {
                    lastNoTradeSignature = ""
                    if (guardWarning != null) {
                        isCurrentSignalActionable = false
                        setSignalBanner(guardWarning, Color.rgb(180, 83, 9))
                        appendHistory("$pair • BLOCKED ($guardWarning)")
                    } else {
                        isCurrentSignalActionable = true
                        hasActiveSignalForEntry = true
                        confirmedEntriesCount = 0
                        loggedOutcomesCount = 0
                        currentSignalSummary = "${ghostPrefix}BUY ${score}pts • $expiry [$modeCode]"
                        entryWindowSecondsLeft = 12
                        appendHistory("$pair • ${ghostPrefix}BUY ${score}pts ($expiry [$modeCode])")
                        ctx?.let { triggerSignalFeedback(it, "BUY", pair, expiry, score) }
                        mainHandler.post(entryCountdownRunnable)
                    }
                }
                "SELL" -> {
                    lastNoTradeSignature = ""
                    if (guardWarning != null) {
                        isCurrentSignalActionable = false
                        setSignalBanner(guardWarning, Color.rgb(180, 83, 9))
                        appendHistory("$pair • BLOCKED ($guardWarning)")
                    } else {
                        isCurrentSignalActionable = true
                        hasActiveSignalForEntry = true
                        confirmedEntriesCount = 0
                        loggedOutcomesCount = 0
                        currentSignalSummary = "${ghostPrefix}SELL ${score}pts • $expiry [$modeCode]"
                        entryWindowSecondsLeft = 12
                        appendHistory("$pair • ${ghostPrefix}SELL ${score}pts ($expiry [$modeCode])")
                        ctx?.let { triggerSignalFeedback(it, "SELL", pair, expiry, score) }
                        mainHandler.post(entryCountdownRunnable)
                    }
                }
                else -> {
                    isCurrentSignalActionable = false
                    val shortBlock = reasons.firstOrNull() ?: "WAIT"
                    val sigKey = "$pair|$shortBlock"
                    if (sigKey != lastNoTradeSignature) {
                        lastNoTradeSignature = sigKey
                        appendHistory("$pair • NO TRADE ($shortBlock)")
                    }
                    setSignalBanner(
                        text = guardWarning ?: "NO TRADE • $shortBlock",
                        bgColor = if (guardWarning != null) Color.rgb(180, 83, 9) else Color.rgb(51, 65, 85)
                    )
                }
                }
                else -> {
                    isCurrentSignalActionable = false
                    val shortBlock = reasons.firstOrNull() ?: "WAIT"
                    appendHistory("$pair • NO TRADE ($shortBlock)")
                    setSignalBanner(
                        text = guardWarning ?: "NO TRADE • $shortBlock",
                        bgColor = if (guardWarning != null) Color.rgb(180, 83, 9) else Color.rgb(51, 65, 85)
                    )
                }
            }

            refreshActionButtonsState()
            appContext?.let { clampInsideScreen(it) }
        }
    }

    private fun stopEntryCountdown() {
        mainHandler.removeCallbacks(entryCountdownRunnable)
    }

    private fun setSignalBanner(text: String, bgColor: Int) {
        signalBanner?.apply {
            this.text = text
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = 6.dp(context).toFloat()
            }
        }
    }

    private fun createMicroButton(context: Context, label: String, bgColor: Int, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(2.dp(context), 8.dp(context), 2.dp(context), 8.dp(context))
            background = createButtonDrawable(context, bgColor)
            setOnClickListener { onClick() }
        }
    }

    private fun createButtonDrawable(context: Context, color: Int): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = 5.dp(context).toFloat()
        }
    }

    private fun createPillDrawable(color: Int): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = 999f
        }
    }

    fun hide() {
        stopEntryCountdown()
        try {
            ttsEngine?.stop()
            ttsEngine?.shutdown()
        } catch (_: Exception) {
        }
        ttsEngine = null
        isTtsReady = false

        try {
            appContext?.unregisterComponentCallbacks(configCallbacks)
        } catch (_: Exception) {
        }

        val oldButton = miniButton
        val oldPanel = panel
        miniButton = null
        panel = null
        overlayParams = null
        miniParams = null
        appContext = null
        isUserDragging = false
        activeDrawerMode = DrawerMode.NONE
        lastOrientation = Configuration.ORIENTATION_UNDEFINED
        savedDockedY = -1
        hasActiveSignalForEntry = false
        confirmedEntriesCount = 0
        loggedOutcomesCount = 0

        try {
            oldButton?.let { windowManager?.removeViewImmediate(it) }
        } catch (_: Exception) {
        }

        try {
            oldPanel?.let { windowManager?.removeViewImmediate(it) }
        } catch (_: Exception) {
        }

        ghostModePill = null
        expiryModePill = null
        autoPill = null
        soundToggle = null
        expandArrow = null
        drawerContainer = null
        drawerTitle = null
        reasoningText = null
        historyScroll = null
        historyText = null
        signalBanner = null
        logButton = null
        entryButton = null
        winButton = null
        refundButton = null
        lossButton = null
    }
}

