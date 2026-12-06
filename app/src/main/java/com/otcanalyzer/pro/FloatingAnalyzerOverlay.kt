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
    private var expandArrow: TextView? = null
    private var drawerContainer: LinearLayout? = null
    private var drawerTitle: TextView? = null
    private var reasoningText: TextView? = null
    private var historyScroll: ScrollView? = null
    private var historyText: TextView? = null
    private var signalBanner: TextView? = null
    private var logButton: TextView? = null

    private var analyzeAction: (() -> Unit)? = null
    private var autoModeChangedAction: ((Boolean) -> Unit)? = null
    private var demoOutcomeAction: ((Boolean) -> Unit)? = null

    private var isAutoEnabled: Boolean = true
    private var isUserDragging: Boolean = false
    private var activeDrawerMode: DrawerMode = DrawerMode.NONE
    private var lastOrientation: Int = Configuration.ORIENTATION_UNDEFINED

    private var currentPair: String = "OTC PAIR"
    private var currentTimeframe: String = "M1"
    private var currentExpiry: String = "5m"
    private var lastBannerText: String = "NO TRADE • Waiting"
    private var lastBannerColor: Int = Color.rgb(55, 58, 66)

    private val mainHandler = Handler(Looper.getMainLooper())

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
    fun show(context: Context) {
        if (panel != null) return

        val appCtx = context.applicationContext ?: context
        appContext = appCtx
        windowManager = appCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager

        val landscape = isLandscape(appCtx)
        lastOrientation = if (landscape) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
        val panelWidthPx = if (landscape) 188.dp(appCtx) else 240.dp(appCtx)

        val rootLayout = LinearLayout(appCtx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(8.dp(appCtx), 6.dp(appCtx), 8.dp(appCtx), 6.dp(appCtx))
            background = GradientDrawable().apply {
                setColor(Color.argb(242, 26, 28, 34))
                cornerRadius = 10.dp(appCtx).toFloat()
                setStroke(1.dp(appCtx), Color.argb(90, 255, 255, 255))
            }
        }

        val drawer = LinearLayout(appCtx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(6.dp(appCtx), 6.dp(appCtx), 6.dp(appCtx), 6.dp(appCtx))
            background = GradientDrawable().apply {
                setColor(Color.rgb(34, 37, 45))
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
                115.dp(appCtx)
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
            textSize = 11.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(2.dp(appCtx), 2.dp(appCtx), 4.dp(appCtx), 2.dp(appCtx))
        }

        val autoBtn = TextView(appCtx).apply {
            text = if (isAutoEnabled) "AUTO" else "MANUAL"
            textSize = 9.5f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(6.dp(appCtx), 2.dp(appCtx), 6.dp(appCtx), 2.dp(appCtx))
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
                if (!isAutoEnabled) {
                    setSignalBanner("NO TRADE • Paused", Color.rgb(65, 68, 76))
                } else {
                    setSignalBanner("NO TRADE • Scanning $currentTimeframe", Color.rgb(55, 58, 66))
                }
            }
        }
        autoPill = autoBtn

        val arrowBtn = TextView(appCtx).apply {
            text = "↑"
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(7.dp(appCtx), 0, 5.dp(appCtx), 0)
            setOnClickListener { toggleDrawer(appCtx, rootLayout, DrawerMode.REASONING) }
        }
        expandArrow = arrowBtn

        val minimizeButton = TextView(appCtx).apply {
            text = "−"
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(6.dp(appCtx), 0, 4.dp(appCtx), 0)
            setOnClickListener { minimize(appCtx) }
        }

        header.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(autoBtn)
        header.addView(arrowBtn)
        header.addView(minimizeButton)

        val banner = TextView(appCtx).apply {
            text = lastBannerText
            textSize = 11.5f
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
            setSignalBanner("SCANNING...", Color.rgb(30, 105, 190))
            analyzeAction?.invoke()
        }

        val logBtn = createMicroButton(appCtx, "LOG", Color.rgb(65, 70, 80)) {
            toggleDrawer(appCtx, rootLayout, DrawerMode.HISTORY)
        }
        logButton = logBtn

        val winBtn = createMicroButton(appCtx, "✓W", Color.rgb(38, 120, 72)) {
            recordDemoOutcome(true)
        }

        val lossBtn = createMicroButton(appCtx, "✕L", Color.rgb(150, 52, 52)) {
            recordDemoOutcome(false)
        }

        actionBar.addView(
            scanBtn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.15f).apply {
                marginEnd = 3.dp(appCtx)
            }
        )
        actionBar.addView(
            logBtn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 3.dp(appCtx)
            }
        )
        actionBar.addView(
            winBtn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.85f).apply {
                marginEnd = 3.dp(appCtx)
            }
        )
        actionBar.addView(
            lossBtn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.85f)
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

        val (screenW, screenH) = getRealBounds(appCtx)
        val estimatedHeight = 96.dp(appCtx)
        val defaultX = if (landscape) {
            (screenW * 0.69f).toInt().coerceIn(0, (screenW - panelWidthPx).coerceAtLeast(0))
        } else {
            16.dp(appCtx)
        }
        val defaultY = if (landscape) {
            (screenH * 0.72f).toInt().coerceIn(0, (screenH - estimatedHeight).coerceAtLeast(0))
        } else {
            (screenH * 0.21f).toInt().coerceIn(0, (screenH - estimatedHeight).coerceAtLeast(0))
        }

        val params = WindowManager.LayoutParams(
            panelWidthPx,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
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
            val currentOrientation = if (isNowLandscape) {
                Configuration.ORIENTATION_LANDSCAPE
            } else {
                Configuration.ORIENTATION_PORTRAIT
            }
            lastOrientation = currentOrientation

            val activeButton = miniButton
            if (activeButton != null) {
                val bubbleSize = 46.dp(context)
                params.width = bubbleSize
                params.height = bubbleSize
                if (isNowLandscape) {
                    params.x = (screenW * 0.69f).toInt().coerceIn(0, (screenW - bubbleSize).coerceAtLeast(0))
                    params.y = (screenH * 0.72f).toInt().coerceIn(0, (screenH - bubbleSize).coerceAtLeast(0))
                } else {
                    params.x = params.x.coerceIn(0, (screenW - bubbleSize).coerceAtLeast(0))
                    params.y = params.y.coerceIn(0, (screenH - bubbleSize).coerceAtLeast(0))
                }
                if (activeButton.isAttachedToWindow) {
                    try {
                        windowManager?.updateViewLayout(activeButton, params)
                    } catch (_: Exception) {
                    }
                }
                return@post
            }

            val currentPanel = panel ?: return@post
            val targetWidth = if (isNowLandscape) 188.dp(context) else 240.dp(context)
            val currentHeight = if (currentPanel.height > 0) currentPanel.height else 96.dp(context)

            params.width = targetWidth
            params.height = WindowManager.LayoutParams.WRAP_CONTENT

            if (isNowLandscape) {
                params.x = (screenW * 0.69f).toInt().coerceIn(0, (screenW - targetWidth).coerceAtLeast(0))
                params.y = (screenH * 0.72f).toInt().coerceIn(0, (screenH - currentHeight).coerceAtLeast(0))
            } else {
                params.x = 16.dp(context).coerceIn(0, (screenW - targetWidth).coerceAtLeast(0))
                params.y = (screenH * 0.21f).toInt().coerceIn(0, (screenH - currentHeight).coerceAtLeast(0))
            }

            if (currentPanel.isAttachedToWindow) {
                try {
                    windowManager?.updateViewLayout(currentPanel, params)
                } catch (_: Exception) {
                }
            }

            currentPanel.post {
                val postPanel = panel ?: return@post
                val postParams = overlayParams ?: return@post
                val (w, h) = getRealBounds(context)
                val measuredH = if (postPanel.height > 0) postPanel.height else currentHeight
                if (w > h) {
                    postParams.x = (w * 0.69f).toInt().coerceIn(0, (w - targetWidth).coerceAtLeast(0))
                    postParams.y = (h * 0.72f).toInt().coerceIn(0, (h - measuredH).coerceAtLeast(0))
                } else {
                    postParams.x = 16.dp(context).coerceIn(0, (w - targetWidth).coerceAtLeast(0))
                    postParams.y = (h * 0.21f).toInt().coerceIn(0, (h - measuredH).coerceAtLeast(0))
                }
                if (postPanel.isAttachedToWindow) {
                    try {
                        windowManager?.updateViewLayout(postPanel, postParams)
                    } catch (_: Exception) {
                    }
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
                val heightDiff = oldHeight - newHeight
                if (heightDiff > 0 && isLandscape(context)) {
                    val (_, screenH) = getRealBounds(context)
                    params.y = (params.y + heightDiff).coerceIn(
                        0,
                        (screenH - newHeight).coerceAtLeast(0)
                    )
                    try {
                        windowManager?.updateViewLayout(rootLayout, params)
                    } catch (_: Exception) {
                    }
                }
            }
            return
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
            if (heightDiff > 0 && isLandscape(context)) {
                params.y = (params.y - heightDiff).coerceAtLeast(8.dp(context))
                try {
                    windowManager?.updateViewLayout(rootLayout, params)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun loadHistoryRecords(context: Context) {
        val records = AnalysisLogger.readLatest(context, 10)
        val formatter = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

        historyText?.text = if (records.isEmpty()) {
            "No saved analyses yet."
        } else {
            records.mapIndexed { index, record ->
                try {
                    val item = JSONObject(record)
                    val timestamp = item.optLong("timestamp", 0L)
                    val timeStr = if (timestamp > 0L) formatter.format(Date(timestamp)) else "--:--"
                    val status = item.optString("status", "NO TRADE")
                    val tf = item.optString("timeframe", currentTimeframe)
                    val exp = item.optString("expiry", currentExpiry)
                    "#${records.size - index} [$timeStr] $status ($tf→$exp)"
                } catch (e: Exception) {
                    "Unreadable record"
                }
            }.joinToString("\n──────────\n")
        }
    }

    private fun recordDemoOutcome(isWin: Boolean) {
        demoOutcomeAction?.invoke(isWin)
        val prevText = lastBannerText
        val prevColor = lastBannerColor

        val flashText = if (isWin) "✓ SAVED: WIN ($currentPair)" else "✕ SAVED: LOSS ($currentPair)"
        val flashColor = if (isWin) Color.rgb(28, 150, 80) else Color.rgb(175, 45, 45)

        setSignalBanner(flashText, flashColor)
        mainHandler.postDelayed({ setSignalBanner(prevText, prevColor) }, 1600L)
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
            val targetWidth = if (landscape) 188.dp(context) else 240.dp(context)
            params.width = targetWidth
            params.height = WindowManager.LayoutParams.WRAP_CONTENT

            val (screenW, screenH) = getRealBounds(context)
            if (landscape) {
                params.x = (screenW * 0.69f).toInt().coerceIn(0, (screenW - targetWidth).coerceAtLeast(0))
                params.y = (screenH * 0.72f).toInt().coerceIn(0, (screenH - 96.dp(context)).coerceAtLeast(0))
            } else {
                params.x = 16.dp(context).coerceIn(0, (screenW - targetWidth).coerceAtLeast(0))
                params.y = (screenH * 0.21f).toInt().coerceIn(0, (screenH - 96.dp(context)).coerceAtLeast(0))
            }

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
                    maxY = (screenH - h).coerceAtLeast(0)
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
        currentPair = pair
        currentTimeframe = timeframe
        currentExpiry = expiry

        val upperAction = action.uppercase(Locale.getDefault())
        val bannerColor = when {
            upperAction.startsWith("BUY") -> Color.rgb(30, 158, 82)
            upperAction.startsWith("SELL") -> Color.rgb(195, 52, 52)
            else -> Color.rgb(55, 58, 66)
        }

        val bannerLabel = if (upperAction == "BUY" || upperAction == "SELL") {
            "$upperAction $score% | $timeframe→$expiry | $countdown"
        } else {
            val shortReason = reasons.firstOrNull()?.take(18) ?: "Waiting"
            "NO TRADE • $shortReason"
        }

        lastBannerText = bannerLabel
        lastBannerColor = bannerColor

        mainHandler.post {
            if (isUserDragging) return@post
            setSignalBanner(bannerLabel, bannerColor)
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
            textSize = 10f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(4.dp(context), 5.dp(context), 4.dp(context), 5.dp(context))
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

        try {
            oldButton?.let { windowManager?.removeViewImmediate(it) }
        } catch (_: Exception) {
        }

        try {
            oldPanel?.let { windowManager?.removeViewImmediate(it) }
        } catch (_: Exception) {
        }

        autoPill = null
        expandArrow = null
        drawerContainer = null
        drawerTitle = null
        reasoningText = null
        historyScroll = null
        historyText = null
        signalBanner = null
        logButton = null
    }
}
