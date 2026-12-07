package com.otcanalyzer.pro

import android.annotation.SuppressLint
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.text.TextUtils
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

object FloatingAnalyzerOverlay {

    private var appContext: Context? = null
    private var windowManager: WindowManager? = null
    private var panel: LinearLayout? = null
    private var miniButton: FrameLayout? = null
    private var overlayParams: WindowManager.LayoutParams? = null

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
    private var lossButton: TextView? = null

    private var analyzeAction: (() -> Unit)? = null
    private var autoModeChangedAction: ((Boolean) -> Unit)? = null
    private var demoOutcomeAction: ((Boolean) -> Unit)? = null
    private var entryConfirmedAction: ((Long) -> Unit)? = null
    private var tradeClearedAction: (() -> Unit)? = null

    private var isAutoEnabled: Boolean = true
    private var isAlertSoundEnabled: Boolean = true
    private var ttsEngine: TextToSpeech? = null
    private var isTtsReady: Boolean = false

    private var isUserDragging: Boolean = false
    private var activeDrawerMode: DrawerMode = DrawerMode.NONE
    private var lastOrientation: Int = Configuration.ORIENTATION_UNDEFINED
    private var savedDockedY: Int = -1

    private var currentPair: String = "OTC PAIR"
    private var currentTimeframe: String = "M1"
    private var currentExpiry: String = "1m"
    private var lastBannerText: String = "NO TRADE • Waiting"
    private var lastBannerColor: Int = Color.rgb(55, 58, 66)

    // Entry confirmation & outcome allowance tracking
    private var hasActiveSignalForEntry: Boolean = false
    private var confirmedEntriesCount: Int = 0
    private var loggedOutcomesCount: Int = 0
    private var lastActionTapMs: Long = 0L

    private var activeSignalDir: String = ""
    private var activeSignalScore: Int = 0
    private var activeSignalExpiry: String = "1m"
    private var signalExpiresAtMs: Long = 0L
    private var consecutiveLossPair: String = ""
    private var consecutiveLossCount: Int = 0

    private val mainHandler = Handler(Looper.getMainLooper())

    private val entryCountdownRunnable = object : Runnable {
        override fun run() {
            if (signalExpiresAtMs <= 0L || activeSignalDir.isEmpty()) return
            val remainingMs = signalExpiresAtMs - System.currentTimeMillis()
            if (remainingMs <= 0L) {
                signalExpiresAtMs = 0L
                activeSignalDir = ""
                val pending = (confirmedEntriesCount - loggedOutcomesCount).coerceAtLeast(0)
                val expiredText = if (pending > 0) {
                    "EXPIRED • Grade $pending entry"
                } else {
                    "EXPIRED • Tap SCAN / AUTO"
                }
                val expiredColor = Color.rgb(68, 72, 82)
                lastBannerText = expiredText
                lastBannerColor = expiredColor
                setSignalBanner(expiredText, expiredColor)
                return
            }

            val secsLeft = ((remainingMs + 999L) / 1000L).toInt()
            val isLate = secsLeft <= 4
            val entryTag = if (confirmedEntriesCount > 0) " [${confirmedEntriesCount}IN]" else ""
            val label = if (isLate) {
                "LATE $activeSignalDir • $activeSignalExpiry • ${secsLeft}s$entryTag"
            } else {
                "$activeSignalDir ${activeSignalScore}pts • $activeSignalExpiry • ${secsLeft}s$entryTag"
            }
            val color = when {
                isLate -> Color.rgb(198, 128, 24)
                activeSignalDir == "BUY" -> Color.rgb(30, 158, 82)
                else -> Color.rgb(195, 52, 52)
            }
            lastBannerText = label
            lastBannerColor = color
            setSignalBanner(label, color)
            mainHandler.postDelayed(this, 1000L)
        }
    }

    private enum class DrawerMode { NONE, REASONING, HISTORY }

    private val configCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            val ctx = appContext ?: return
            onOrientationChanged(ctx, newConfig.orientation)
        }

        override fun onLowMemory() = Unit
    }

    private fun Int.dp(context: Context): Int =
        (this * context.resources.displayMetrics.density).toInt()
    private fun initAlerts(context: Context) {
        if (ttsEngine != null) return
        try {
            ttsEngine = TextToSpeech(context.applicationContext) { status ->
                isTtsReady = (status == TextToSpeech.SUCCESS)
                if (isTtsReady) {
                    ttsEngine?.language = Locale.US
                    ttsEngine?.setSpeechRate(1.08f)
                }
            }
        } catch (_: Exception) {
            isTtsReady = false
        }
    }

    private fun triggerSignalAlert(context: Context, pair: String, dir: String, score: Int, expiry: String) {
        if (!isAlertSoundEnabled) return

        // Haptic vibration (double pulse for >= 68 pts high-confluence setups)
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vibrator?.hasVibrator() == true) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val timings = if (score >= 68) longArrayOf(0, 160, 90, 180) else longArrayOf(0, 140)
                    vibrator.vibrate(VibrationEffect.createWaveform(timings, -1))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(if (score >= 68) 320L else 140L)
                }
            }
        } catch (_: Exception) {
        }

        // Offline Voice announcement
        if (isTtsReady) {
            try {
                val spokenPair = pair
                    .replace("OTC", "", ignoreCase = true)
                    .replace("/", " ")
                    .trim()
                    .map { if (it.isLetter()) "$it " else "$it" }
                    .joinToString("")
                val spokenExpiry = when {
                    expiry.endsWith("s") -> "${expiry.dropLast(1)} seconds"
                    expiry.endsWith("h") -> "${expiry.dropLast(1)} hours"
                    expiry == "1m" -> "1 minute"
                    expiry.endsWith("m") -> "${expiry.dropLast(1)} minutes"
                    else -> expiry
                }
                val prefix = if (score >= 68) "High confidence " else ""
                val phrase = "$prefix$dir, $spokenPair, $spokenExpiry"
                ttsEngine?.speak(phrase, TextToSpeech.QUEUE_FLUSH, null, "otc_sig")
            } catch (_: Exception) {
            }
        }
    }

    private fun getRealBounds(context: Context): Pair<Int, Int> {
        val wm = windowManager ?: (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).also {
            windowManager = it
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
            metrics.widthPixels to metrics.heightPixels
        }
    }

    private fun isLandscape(context: Context): Boolean {
        val (w, h) = getRealBounds(context)
        return w > h
    }

    private fun getDefaultDock(context: Context, landscape: Boolean, widthPx: Int, heightPx: Int): Pair<Int, Int> {
        val (screenW, screenH) = getRealBounds(context)
        return if (landscape) {
            val x = (screenW * 0.69f).toInt().coerceIn(0, (screenW - widthPx).coerceAtLeast(0))
            val y = (screenH * 0.66f).toInt().coerceIn(0, (screenH - heightPx - 8.dp(context)).coerceAtLeast(0))
            x to y
        } else {
            val x = ((screenW - widthPx) / 2).coerceIn(0, (screenW - widthPx).coerceAtLeast(0))
            val y = (screenH * 0.53f).toInt().coerceIn(0, (screenH - heightPx - 16.dp(context)).coerceAtLeast(0))
            x to y
        }
    }

    fun show(context: Context) {
        if (panel != null) return

        val appCtx = context.applicationContext ?: context
        appContext = appCtx
        windowManager = appCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        initAlerts(appCtx)

        val landscape = isLandscape(appCtx)
        lastOrientation = if (landscape) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
        val panelWidthPx = if (landscape) 204.dp(appCtx) else 256.dp(appCtx)

        val rootLayout = LinearLayout(appCtx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(7.dp(appCtx), 6.dp(appCtx), 7.dp(appCtx), 6.dp(appCtx))
            background = GradientDrawable().apply {
                setColor(Color.argb(248, 22, 25, 32))
                cornerRadius = 10.dp(appCtx).toFloat()
                setStroke(1.dp(appCtx), Color.argb(100, 255, 255, 255))
            }
        }

        val drawer = LinearLayout(appCtx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(6.dp(appCtx), 6.dp(appCtx), 6.dp(appCtx), 6.dp(appCtx))
            background = GradientDrawable().apply {
                setColor(Color.rgb(32, 36, 45))
                cornerRadius = 8.dp(appCtx).toFloat()
            }
        }

        val dTitle = TextView(appCtx).apply {
            text = "SIGNAL REASONING"
            textSize = 10f
            setTextColor(Color.rgb(160, 175, 200))
            setPadding(0, 0, 0, 4.dp(appCtx))
        }
        drawerTitle = dTitle

        val rText = TextView(appCtx).apply {
            text = "• Waiting for live chart scan...\n• Keep Pocket Option at live edge"
            textSize = 10.5f
            setTextColor(Color.WHITE)
            setLineSpacing(2f, 1.1f)
        }
        reasoningText = rText

        val hText = TextView(appCtx).apply {
            text = "No saved analyses found."
            textSize = 10f
            setTextColor(Color.WHITE)
            setLineSpacing(2f, 1.1f)
        }
        historyText = hText

        val hScroll = ScrollView(appCtx).apply {
            visibility = View.GONE
            isFillViewport = true
            isNestedScrollingEnabled = false
            addView(
                hText,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
        historyScroll = hScroll

        drawer.addView(dTitle)
        drawer.addView(rText)
        drawer.addView(
            hScroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                110.dp(appCtx)
            )
        )
        drawerContainer = drawer
        val header = LinearLayout(appCtx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 4.dp(appCtx))
        }

        val title = TextView(appCtx).apply {
            text = "OTC PRO"
            setTextColor(Color.WHITE)
            textSize = 11f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(2.dp(appCtx), 2.dp(appCtx), 3.dp(appCtx), 2.dp(appCtx))
        }

        val autoBtn = TextView(appCtx).apply {
            text = if (isAutoEnabled) "AUTO" else "MANUAL"
            textSize = 9f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(5.dp(appCtx), 2.dp(appCtx), 5.dp(appCtx), 2.dp(appCtx))
            background = createPillDrawable(
                if (isAutoEnabled) Color.rgb(34, 160, 85) else Color.rgb(90, 95, 105)
            )
            setOnClickListener {
                isAutoEnabled = !isAutoEnabled
                text = if (isAutoEnabled) "AUTO" else "MANUAL"
                background = createPillDrawable(
                    if (isAutoEnabled) Color.rgb(34, 160, 85) else Color.rgb(90, 95, 105)
                )
                autoModeChangedAction?.invoke(isAutoEnabled)
                stopEntryCountdown()
                if (!isAutoEnabled) {
                    setSignalBanner("NO TRADE • Paused", Color.rgb(65, 68, 76))
                } else {
                    setSignalBanner("NO TRADE • Scanning $currentTimeframe", Color.rgb(55, 58, 66))
                }
            }
        }
        autoPill = autoBtn

        val soundBtn = TextView(appCtx).apply {
            text = if (isAlertSoundEnabled) "🔊" else "🔇"
            textSize = 11f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(5.dp(appCtx), 0, 3.dp(appCtx), 0)
            setOnClickListener {
                isAlertSoundEnabled = !isAlertSoundEnabled
                text = if (isAlertSoundEnabled) "🔊" else "🔇"
                if (!isAlertSoundEnabled) {
                    try {
                        ttsEngine?.stop()
                    } catch (_: Exception) {
                    }
                }
            }
        }
        soundToggle = soundBtn

        val arrowBtn = TextView(appCtx).apply {
            text = "↑"
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(5.dp(appCtx), 0, 4.dp(appCtx), 0)
            setOnClickListener { toggleDrawer(appCtx, rootLayout, DrawerMode.REASONING) }
        }
        expandArrow = arrowBtn

        val minimizeButton = TextView(appCtx).apply {
            text = "−"
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(5.dp(appCtx), 0, 3.dp(appCtx), 0)
            setOnClickListener { minimize(appCtx) }
        }

        header.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(autoBtn)
        header.addView(soundBtn)
        header.addView(arrowBtn)
        header.addView(minimizeButton)

        val banner = TextView(appCtx).apply {
            text = lastBannerText
            textSize = 10.5f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(6.dp(appCtx), 7.dp(appCtx), 6.dp(appCtx), 7.dp(appCtx))
            background = GradientDrawable().apply {
                setColor(lastBannerColor)
                cornerRadius = 6.dp(appCtx).toFloat()
            }
        }
        signalBanner = banner

        val actionBar = LinearLayout(appCtx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 5.dp(appCtx), 0, 0)
        }

        val scanBtn = createMicroButton(appCtx, "SCAN", Color.rgb(30, 105, 190)) {
            stopEntryCountdown()
            setSignalBanner("SCANNING...", Color.rgb(30, 105, 190))
            analyzeAction?.invoke()
        }

        val logBtn = createMicroButton(appCtx, "LOG", Color.rgb(65, 70, 80)) {
            toggleDrawer(appCtx, rootLayout, DrawerMode.HISTORY)
        }
        logButton = logBtn

        val inBtn = createMicroButton(appCtx, "+IN", Color.rgb(185, 118, 22)) {
            confirmTradeEntry(appCtx)
        }
        entryButton = inBtn

        val winBtn = createMicroButton(appCtx, "✓W", Color.rgb(38, 120, 72)) {
            recordDemoOutcome(appCtx, true)
        }
        winButton = winBtn

        val lossBtn = createMicroButton(appCtx, "✕L", Color.rgb(150, 52, 52)) {
            recordDemoOutcome(appCtx, false)
        }
        lossButton = lossBtn

        updateActionButtonsState(appCtx)

        actionBar.addView(
            scanBtn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.05f).apply {
                marginEnd = 2.dp(appCtx)
            }
        )
        actionBar.addView(
            logBtn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.85f).apply {
                marginEnd = 2.dp(appCtx)
            }
        )
        actionBar.addView(
            inBtn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.00f).apply {
                marginEnd = 2.dp(appCtx)
            }
        )
        actionBar.addView(
            winBtn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.80f).apply {
                marginEnd = 2.dp(appCtx)
            }
        )
        actionBar.addView(
            lossBtn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.80f)
        )

        rootLayout.addView(
            drawer,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = 5.dp(appCtx)
            }
        )
        rootLayout.addView(header)
        rootLayout.addView(
            banner,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        rootLayout.addView(actionBar)

        val estimatedHeight = 96.dp(appCtx)
        val (defaultX, defaultY) = getDefaultDock(appCtx, landscape, panelWidthPx, estimatedHeight)
        savedDockedY = defaultY

        val params = WindowManager.LayoutParams(
            panelWidthPx,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = defaultX
            y = defaultY
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        overlayParams = params
        panel = rootLayout

        attachDrag(appCtx, title, params, rootLayout)

        try {
            windowManager?.addView(rootLayout, params)
            appCtx.registerComponentCallbacks(configCallbacks)
        } catch (e: Exception) {
            panel = null
            overlayParams = null
        }
    }
    fun onOrientationChanged(context: Context, forcedOrientation: Int? = null) {
        mainHandler.post {
            val params = overlayParams ?: return@post
            val (screenW, screenH) = getRealBounds(context)
            if (screenW <= 0 || screenH <= 0) return@post

            val isNowLandscape = when (forcedOrientation) {
                Configuration.ORIENTATION_LANDSCAPE -> true
                Configuration.ORIENTATION_PORTRAIT -> false
                else -> screenW > screenH
            }
            lastOrientation = if (isNowLandscape) {
                Configuration.ORIENTATION_LANDSCAPE
            } else {
                Configuration.ORIENTATION_PORTRAIT
            }

            val activeButton = miniButton
            if (activeButton != null) {
                val bubbleSize = 46.dp(context)
                params.width = bubbleSize
                params.height = bubbleSize
                val (dx, dy) = getDefaultDock(context, isNowLandscape, bubbleSize, bubbleSize)
                params.x = dx
                params.y = dy
                if (activeButton.isAttachedToWindow) {
                    try {
                        windowManager?.updateViewLayout(activeButton, params)
                    } catch (_: Exception) {
                    }
                }
                return@post
            }

            val currentPanel = panel ?: return@post
            val targetWidth = if (isNowLandscape) 204.dp(context) else 256.dp(context)
            val currentHeight = if (currentPanel.height > 0) currentPanel.height else 96.dp(context)

            params.width = targetWidth
            params.height = WindowManager.LayoutParams.WRAP_CONTENT
            val (dx, dy) = getDefaultDock(context, isNowLandscape, targetWidth, currentHeight)
            params.x = dx
            params.y = dy
            savedDockedY = dy

            if (currentPanel.isAttachedToWindow) {
                try {
                    windowManager?.updateViewLayout(currentPanel, params)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun toggleDrawer(context: Context, rootLayout: LinearLayout, targetMode: DrawerMode) {
        val drawer = drawerContainer ?: return
        val params = overlayParams ?: return
        val oldHeight = rootLayout.height

        if (activeDrawerMode == targetMode && drawer.visibility == View.VISIBLE) {
            drawer.visibility = View.GONE
            activeDrawerMode = DrawerMode.NONE
            expandArrow?.text = "↑"
            logButton?.background = createButtonDrawable(context, Color.rgb(65, 70, 80))

            rootLayout.post {
                val newHeight = rootLayout.height
                val (_, screenH) = getRealBounds(context)
                val targetY = if (savedDockedY >= 0) savedDockedY else params.y
                params.y = targetY.coerceIn(0, (screenH - newHeight - 8.dp(context)).coerceAtLeast(0))
                try {
                    windowManager?.updateViewLayout(rootLayout, params)
                } catch (_: Exception) {
                }
            }
            return
        }

        if (drawer.visibility != View.VISIBLE) {
            savedDockedY = params.y
        }

        activeDrawerMode = targetMode
        drawer.visibility = View.VISIBLE

        if (targetMode == DrawerMode.REASONING) {
            expandArrow?.text = "↓"
            logButton?.background = createButtonDrawable(context, Color.rgb(65, 70, 80))
            drawerTitle?.text = "REASONING ($currentPair • $currentTimeframe)"
            reasoningText?.visibility = View.VISIBLE
            historyScroll?.visibility = View.GONE
        } else {
            expandArrow?.text = "↑"
            logButton?.background = createButtonDrawable(context, Color.rgb(30, 105, 190))
            drawerTitle?.text = "DEMO HISTORY (LATEST 10)"
            reasoningText?.visibility = View.GONE
            historyScroll?.visibility = View.VISIBLE
            loadHistoryRecords(context)
            historyScroll?.scrollTo(0, 0)
        }

        rootLayout.post {
            val newHeight = rootLayout.height
            val heightDiff = newHeight - oldHeight
            val (_, screenH) = getRealBounds(context)
            if (heightDiff > 0) {
                params.y = (params.y - heightDiff).coerceIn(
                    8.dp(context),
                    (screenH - newHeight - 8.dp(context)).coerceAtLeast(8.dp(context))
                )
                try {
                    windowManager?.updateViewLayout(rootLayout, params)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun loadHistoryRecords(context: Context) {
        val records = AnalysisLogger.readLatest(context, 10)
        val formatter = SimpleDateFormat("hh:mm:ss a", Locale.getDefault())

        historyText?.text = if (records.isEmpty()) {
            "No saved analyses yet."
        } else {
            records.mapIndexed { index, record ->
                try {
                    val item = JSONObject(record)
                    val timestamp = item.optLong("timestamp", 0L)
                    val timeStr = if (timestamp > 0L) formatter.format(Date(timestamp)) else "--:--"
                    val asset = item.optString("asset", currentPair)
                    val type = item.optString("type", "SCAN")
                    val dir = item.optString("direction", "NO_TRADE")
                    val score = item.optInt("score", 0)
                    val exp = item.optString("expiry", currentExpiry)

                    if (type == "OUTCOME") {
                        val outcome = item.optString("outcome", "?")
                        "#${records.size - index} [$timeStr] $outcome • $asset ($dir $exp)"
                    } else if (dir == "BUY" || dir == "SELL") {
                        "#${records.size - index} [$timeStr] $asset • $dir ${score}pts ($exp)"
                    } else {
                        "#${records.size - index} [$timeStr] $asset • NO TRADE"
                    }
                } catch (e: Exception) {
                    "Unreadable record"
                }
            }.joinToString("\n──────────\n")
        }
    }
    private fun parseExpiryToMillis(expiryStr: String): Long {
        val clean = expiryStr.trim().lowercase(Locale.US)
        return when {
            clean.endsWith("s") -> (clean.dropLast(1).toLongOrNull() ?: 60L) * 1000L
            clean.endsWith("h") -> (clean.dropLast(1).toLongOrNull() ?: 1L) * 3600_000L
            clean.endsWith("m") -> (clean.dropLast(1).toLongOrNull() ?: 1L) * 60_000L
            else -> 60_000L
        }.coerceIn(3_000L, 14_400_000L)
    }

    private fun confirmTradeEntry(context: Context) {
        val now = System.currentTimeMillis()
        if (now - lastActionTapMs < 400L) return
        if (!hasActiveSignalForEntry) {
            setSignalBanner("NO SIGNAL • Scan first", Color.rgb(75, 78, 88))
            return
        }
        if (confirmedEntriesCount >= 4) {
            setSignalBanner("MAX 4 ENTRIES PER SIGNAL", Color.rgb(198, 120, 20))
            return
        }

        lastActionTapMs = now
        confirmedEntriesCount++
        updateActionButtonsState(context)

        // Lock AUTO scan until this trade's expiry finishes (Trade-Lock Synchronization)
        val lockMs = parseExpiryToMillis(activeSignalExpiry)
        entryConfirmedAction?.invoke(lockMs)

        val pending = confirmedEntriesCount - loggedOutcomesCount
        val flashText = "✓ IN #$confirmedEntriesCount ($activeSignalExpiry lock • $pending)"
        lastBannerText = flashText
        lastBannerColor = Color.rgb(185, 118, 22)
        setSignalBanner(flashText, lastBannerColor)
    }

    private fun recordDemoOutcome(context: Context, isWin: Boolean) {
        val now = System.currentTimeMillis()
        if (now - lastActionTapMs < 500L) return

        val remainingToLog = confirmedEntriesCount - loggedOutcomesCount
        if (remainingToLog <= 0) {
            setSignalBanner("TAP +IN WHEN ENTERING", Color.rgb(75, 78, 88))
            return
        }

        lastActionTapMs = now
        loggedOutcomesCount++
        updateActionButtonsState(context)
        demoOutcomeAction?.invoke(isWin)

        val leftAfterThis = (confirmedEntriesCount - loggedOutcomesCount).coerceAtLeast(0)
        if (leftAfterThis == 0) {
            tradeClearedAction?.invoke()
        }

        if (!isWin) {
            if (consecutiveLossPair == currentPair) {
                consecutiveLossCount++
            } else {
                consecutiveLossPair = currentPair
                consecutiveLossCount = 1
            }
        } else if (consecutiveLossPair == currentPair) {
            consecutiveLossCount = 0
        }

        val leftTag = if (leftAfterThis > 0) " ($leftAfterThis left)" else ""
        val flashText = when {
            !isWin && consecutiveLossCount >= 2 -> "⚠️ 2L ON $currentPair • SWITCH"
            isWin -> "✓ SAVED WIN$leftTag"
            else -> "✕ SAVED LOSS$leftTag"
        }
        val flashColor = when {
            !isWin && consecutiveLossCount >= 2 -> Color.rgb(198, 120, 20)
            isWin -> Color.rgb(28, 150, 80)
            else -> Color.rgb(175, 45, 45)
        }

        lastBannerText = flashText
        lastBannerColor = flashColor
        setSignalBanner(flashText, flashColor)
    }

    private fun updateActionButtonsState(context: Context) {
        val canEnter = hasActiveSignalForEntry && confirmedEntriesCount < 4
        entryButton?.apply {
            isEnabled = canEnter
            alpha = if (canEnter) 1f else 0.45f
            text = if (confirmedEntriesCount > 0) "+IN($confirmedEntriesCount)" else "+IN"
            background = createButtonDrawable(
                context,
                if (canEnter) Color.rgb(185, 118, 22) else Color.rgb(65, 70, 80)
            )
        }

        val canGrade = (confirmedEntriesCount - loggedOutcomesCount) > 0
        winButton?.apply {
            isEnabled = canGrade
            alpha = if (canGrade) 1f else 0.45f
            background = createButtonDrawable(
                context,
                if (canGrade) Color.rgb(38, 120, 72) else Color.rgb(65, 70, 80)
            )
        }
        lossButton?.apply {
            isEnabled = canGrade
            alpha = if (canGrade) 1f else 0.45f
            background = createButtonDrawable(
                context,
                if (canGrade) Color.rgb(150, 52, 52) else Color.rgb(65, 70, 80)
            )
        }
    }

    private fun stopEntryCountdown() {
        signalExpiresAtMs = 0L
        activeSignalDir = ""
        mainHandler.removeCallbacks(entryCountdownRunnable)
    }
    private fun minimize(context: Context) {
        val currentPanel = panel ?: return
        val params = overlayParams ?: return

        try {
            windowManager?.removeView(currentPanel)

            val bubbleSize = 46.dp(context)
            val bubbleContainer = FrameLayout(context)

            val circle = TextView(context).apply {
                text = "OTC"
                textSize = 12f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.rgb(28, 95, 175))
                    setStroke(1.dp(context), Color.WHITE)
                }
            }

            val statusDot = View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (isAutoEnabled) Color.rgb(46, 210, 105) else Color.GRAY)
                    setStroke(1.dp(context), Color.BLACK)
                }
            }

            bubbleContainer.addView(circle, FrameLayout.LayoutParams(bubbleSize, bubbleSize))
            bubbleContainer.addView(
                statusDot,
                FrameLayout.LayoutParams(11.dp(context), 11.dp(context)).apply {
                    gravity = Gravity.TOP or Gravity.END
                }
            )

            bubbleContainer.setOnClickListener { expand(context) }

            val (screenW, screenH) = getRealBounds(context)
            params.width = bubbleSize
            params.height = bubbleSize
            params.x = params.x.coerceIn(0, (screenW - bubbleSize).coerceAtLeast(0))
            params.y = params.y.coerceIn(0, (screenH - bubbleSize).coerceAtLeast(0))

            miniButton = bubbleContainer
            attachDrag(context, bubbleContainer, params, bubbleContainer)
            windowManager?.addView(bubbleContainer, params)
        } catch (e: Exception) {
            miniButton = null
        }
    }

    private fun expand(context: Context) {
        val button = miniButton ?: return
        val currentPanel = panel ?: return
        val params = overlayParams ?: return

        try {
            windowManager?.removeView(button)

            val landscape = isLandscape(context)
            val targetWidth = if (landscape) 204.dp(context) else 256.dp(context)
            params.width = targetWidth
            params.height = WindowManager.LayoutParams.WRAP_CONTENT

            val (dx, dy) = getDefaultDock(context, landscape, targetWidth, 96.dp(context))
            params.x = dx
            params.y = dy
            savedDockedY = dy

            windowManager?.addView(currentPanel, params)
            miniButton = null
        } catch (_: Exception) {
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDrag(
        context: Context,
        handle: View,
        params: WindowManager.LayoutParams,
        rootView: View
    ) {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var maxX = 0
        var maxY = 0
        val touchThreshold = 6f

        handle.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY

                    val (screenW, screenH) = getRealBounds(context)
                    val w = if (rootView.width > 0) rootView.width else params.width
                    val h = if (rootView.height > 0) rootView.height else 92.dp(context)
                    maxX = (screenW - w).coerceAtLeast(0)
                    maxY = (screenH - h - 8.dp(context)).coerceAtLeast(0)
                    isUserDragging = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val deltaX = event.rawX - initialTouchX
                    val deltaY = event.rawY - initialTouchY

                    if (!isUserDragging && (abs(deltaX) > touchThreshold || abs(deltaY) > touchThreshold)) {
                        isUserDragging = true
                    }

                    if (isUserDragging) {
                        val newX = (initialX + deltaX.toInt()).coerceIn(0, maxX)
                        val newY = (initialY + deltaY.toInt()).coerceIn(0, maxY)

                        if (params.x != newX || params.y != newY) {
                            params.x = newX
                            params.y = newY
                            if (activeDrawerMode == DrawerMode.NONE) {
                                savedDockedY = newY
                            }
                            try {
                                windowManager?.updateViewLayout(rootView, params)
                            } catch (_: Exception) {
                            }
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    if (!isUserDragging) handle.performClick()
                    isUserDragging = false
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    isUserDragging = false
                    true
                }

                else -> false
            }
        }
    }

    fun setAnalyzeAction(action: (() -> Unit)?) {
        analyzeAction = action
    }

    fun setAutoModeChangedAction(action: ((Boolean) -> Unit)?) {
        autoModeChangedAction = action
    }

    fun setDemoOutcomeAction(action: ((Boolean) -> Unit)?) {
        demoOutcomeAction = action
    }

    fun setEntryConfirmedAction(action: ((Long) -> Unit)?) {
        entryConfirmedAction = action
    }

    fun setTradeClearedAction(action: (() -> Unit)?) {
        tradeClearedAction = action
    }

    fun isAutoScanEnabled(): Boolean = isAutoEnabled

    fun setCaptureHidden(hidden: Boolean) {
        mainHandler.post { panel?.alpha = if (hidden) 0f else 1f }
    }

    fun updateSignal(
        pair: String,
        timeframe: String,
        expiry: String,
        action: String,
        score: Int,
        countdown: String,
        reasons: List<String>
    ) {
        if (isUserDragging) return

        val isPairSwitch = currentPair != "OTC PAIR" && pair != "UNKNOWN" && currentPair != pair
        if (isPairSwitch) {
            stopEntryCountdown()
            hasActiveSignalForEntry = false
            confirmedEntriesCount = 0
            loggedOutcomesCount = 0
            tradeClearedAction?.invoke()
        }

        currentPair = pair
        currentTimeframe = timeframe
        currentExpiry = if (expiry.contains(":")) "1m" else expiry

        val upperAction = action.uppercase(Locale.getDefault())

        mainHandler.post {
            if (isUserDragging) return@post
            val ctx = appContext

            if (upperAction == "BUY" || upperAction == "SELL") {
                hasActiveSignalForEntry = true
                if (confirmedEntriesCount == loggedOutcomesCount) {
                    confirmedEntriesCount = 0
                    loggedOutcomesCount = 0
                }
                activeSignalDir = upperAction
                activeSignalScore = score
                activeSignalExpiry = currentExpiry
                if (ctx != null) {
                    updateActionButtonsState(ctx)
                    triggerSignalAlert(ctx, currentPair, upperAction, score, currentExpiry)
                }

                signalExpiresAtMs = System.currentTimeMillis() + 12_000L
                mainHandler.removeCallbacks(entryCountdownRunnable)
                mainHandler.post(entryCountdownRunnable)
            } else {
                stopEntryCountdown()
                hasActiveSignalForEntry = false
                if (ctx != null) updateActionButtonsState(ctx)
                val shortReason = reasons.firstOrNull()?.take(22) ?: "Waiting"
                val bannerLabel = "NO TRADE • $shortReason"
                val bannerColor = Color.rgb(55, 58, 66)
                lastBannerText = bannerLabel
                lastBannerColor = bannerColor
                setSignalBanner(bannerLabel, bannerColor)
            }

            if (activeDrawerMode == DrawerMode.REASONING) {
                drawerTitle?.text = "REASONING ($currentPair • $currentTimeframe)"
            }
            reasoningText?.text = if (reasons.isEmpty()) {
                "• No clear setup detected yet."
            } else {
                reasons.take(4).joinToString("\n") { "• $it" }
            }
        }
    }

    fun update(quality: String, zoom: String, scale: String, candles: String, region: String) {
        if (isUserDragging) return
        mainHandler.post {
            if (isUserDragging) return@post
            reasoningText?.text = buildString {
                append("• Quality: $quality\n")
                append("• Zoom: $zoom\n")
                append("• Scale: $scale\n")
                append("• Candles: $candles")
            }
            if (lastBannerText.startsWith("SCANNING")) {
                setSignalBanner("NO TRADE • Ready ($currentTimeframe)", Color.rgb(55, 58, 66))
            }
        }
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
            textSize = 9.5f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(2.dp(context), 5.dp(context), 2.dp(context), 5.dp(context))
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
        lossButton = null
    }
}
