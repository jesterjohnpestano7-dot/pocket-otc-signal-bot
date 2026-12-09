package com.otcanalyzer.pro

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

class ChartCaptureService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var notificationManager: NotificationManager? = null

    private var currentCaptureWidth = 0
    private var currentCaptureHeight = 0
    private var currentCaptureDensity = 0

    @Volatile
    private var manualScanRequested = false

    @Volatile
    private var isProcessingFrame = false

    @Volatile
    private var tradeLockedUntilElapsedMs = 0L

    @Volatile
    private var pendingJournalCallback: ((Bitmap) -> Unit)? = null

    @Volatile
    private var activeGhostTrade: GhostTradeSession? = null

    private data class GhostTradeSession(
        val tradeId: Long,
        val pair: String,
        val timeframe: String,
        val expiryLabel: String,
        val expiryModeCode: String,
        val direction: TradeDirection,
        val score: Int,
        val amount: Double,
        val payoutPercent: Int,
        var entryPrice: Double = 0.0,
        var entryCaptured: Boolean = false
    )

    private var autoCooldownMs = 45_000L
    private var lastGear1WatchdogElapsedMs = 0L
    private var lastAutoGear2SuccessElapsedMs = 0L
    private var lastActionableSignalElapsedMs = 0L
    private var chartReappearedElapsedMs = 0L

    private var lastCountdownSeconds = -1
    private var candleEpochId = 0L
    private var lastTriggeredEpochId = -1L

    private var gear1ConfirmedPair: String? = null
    private var lastKnownPair = "OTC PAIR"
    private var lastKnownTimeframe = "M1"
    private var lastKnownExpiry = "1m"
    private var lastKnownPayout = 92
    private var lastKnownAmount = 100.0

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_DEFAULT_TIMEFRAME = "default_timeframe"
        const val EXTRA_DEFAULT_EXPIRY = "default_expiry"
        const val EXTRA_AUTO_COOLDOWN_MS = "auto_cooldown_ms"
        const val DEBUG_VISION_FILE = "last_vision_debug.png"

        private const val CHANNEL_ID = "chart_capture"
        private const val NOTIFICATION_ID = 1001
        private const val GEAR1_MID_CANDLE_MS = 2000L
        private const val GEAR1_APPROACH_MS = 800L
        private const val GEAR1_FINAL_5S_MS = 350L
        private const val APP_SWITCH_SETTLE_MS = 2500L
    }
    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int
    ): Int {
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        val prefs = getSharedPreferences("otc_pro_prefs", Context.MODE_PRIVATE)
        lastKnownAmount = prefs.getFloat("default_trade_amount", 100f).toDouble().coerceAtLeast(1.0)

        intent.getStringExtra(EXTRA_DEFAULT_TIMEFRAME)?.takeIf { it.isNotBlank() }?.let {
            lastKnownTimeframe = it
        }
        intent.getStringExtra(EXTRA_DEFAULT_EXPIRY)?.takeIf { it.isNotBlank() }?.let {
            lastKnownExpiry = it
        }
        autoCooldownMs = intent.getLongExtra(EXTRA_AUTO_COOLDOWN_MS, 45_000L).coerceIn(15_000L, 48_000L)

        createNotificationChannel()
        notificationManager =
            getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        startForeground(
            NOTIFICATION_ID,
            buildNotification("Starting OTC Pro capture...")
        )

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        val resultData = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
        }

        if (resultData == null) {
            updateNotification("Screen capture permission missing")
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            val manager = getSystemService(
                Context.MEDIA_PROJECTION_SERVICE
            ) as MediaProjectionManager

            mediaProjection = manager.getMediaProjection(resultCode, resultData)
            if (mediaProjection == null) {
                updateNotification("Could not start screen capture")
                stopSelf()
                return START_NOT_STICKY
            }

            startCapture()
            FloatingAnalyzerOverlay.show(this)

            FloatingAnalyzerOverlay.setAnalyzeAction {
                manualScanRequested = true
                updateNotification("Manual scan queued...")
            }

            FloatingAnalyzerOverlay.setAutoModeChangedAction { enabled ->
                updateNotification(
                    if (enabled) "Gear 1 Eco Watchdog active"
                    else "Auto-scan paused (Manual mode)"
                )
            }

            FloatingAnalyzerOverlay.setExpiryModeChangedAction { mode ->
                updateNotification("Expiry mode: [${mode.code}] ${mode.label}")
            }

            FloatingAnalyzerOverlay.setGhostModeChangedAction { enabled ->
                if (!enabled) activeGhostTrade = null
                updateNotification(if (enabled) "Ghost Trade Mode: ON" else "Ghost Trade Mode: OFF")
            }

            FloatingAnalyzerOverlay.setEntryConfirmedAction { expiryDurationMs ->
                // Manual user entry takes precedence over background Ghost Trade
                activeGhostTrade = null
                tradeLockedUntilElapsedMs = SystemClock.elapsedRealtime() + expiryDurationMs
                updateNotification("Trade active • AUTO paused until expiry")
                captureSilentJournalFrame { cleanBmp ->
                    AnalysisLogger.recordTradeJournalEntry(this, cleanBmp)
                }
            }

            FloatingAnalyzerOverlay.setTradeClearedAction {
                tradeLockedUntilElapsedMs = 0L
                updateNotification("Trade closed • AUTO resumed")
            }

            FloatingAnalyzerOverlay.setTradeOutcomeAction { outcome ->
                activeGhostTrade = null
                val pnlDelta = AnalysisLogger.computePnlDelta(outcome, lastKnownAmount, lastKnownPayout)
                AnalysisLogger.recordDemoOutcome(
                    context = this,
                    outcome = outcome,
                    assetOverride = lastKnownPair,
                    timeframeOverride = lastKnownTimeframe,
                    amountOverride = lastKnownAmount,
                    payoutOverride = lastKnownPayout,
                    isGhost = false
                )
                captureSilentJournalFrame { cleanBmp ->
                    AnalysisLogger.recordTradeJournalResult(this, cleanBmp, outcome, pnlDelta)
                }
            }

            updateNotification("Gear 1 Eco Watchdog active")
        } catch (e: Exception) {
            updateNotification("Capture error: ${e.message}")
            stopSelf()
        }

        return START_NOT_STICKY
    }
    private fun extractBitmapFromImage(image: Image): Bitmap? {
        return try {
            val plane = image.planes[0]
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            if (pixelStride <= 0) return null
            val rowPadding = max(0, rowStride - pixelStride * image.width)
            val paddedWidth = image.width + rowPadding / pixelStride
            val padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
            plane.buffer.rewind()
            padded.copyPixelsFromBuffer(plane.buffer)
            val cropped = Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
            padded.recycle()
            cropped
        } catch (_: Exception) {
            null
        }
    }

    private fun acquireCleanBitmapFromReader(): Bitmap? {
        var freshImg: Image? = null
        return try {
            freshImg = imageReader?.acquireLatestImage()
            if (freshImg != null) extractBitmapFromImage(freshImg) else null
        } catch (_: Exception) {
            null
        } finally {
            freshImg?.close()
        }
    }

    private fun captureSilentJournalFrame(onCaptured: (Bitmap) -> Unit) {
        FloatingAnalyzerOverlay.setCaptureHidden(true)
        pendingJournalCallback = onCaptured
        captureHandler?.postDelayed({
            if (pendingJournalCallback != null) {
                pendingJournalCallback = null
                FloatingAnalyzerOverlay.setCaptureHidden(false)
            }
        }, 650L)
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

    private fun extractLiveSpotPrice(bitmap: Bitmap, ocrResult: PriceAxisOCR.OCRResult): Double? {
        val scaleResult = VerticalScaleDetector.calibrate(bitmap, ocrResult)
        val ruler = scaleResult.ruler
        val regionResult = ChartRegionDetector.analyze(bitmap, ocrResult.labels)
        val candleResult = CandleColorDetector.reconstructCandles(bitmap, regionResult, ruler)
        val lastBar = candleResult.candles.lastOrNull()
        if (lastBar != null && lastBar.close > 0.0) return lastBar.close
        return scaleResult.liveEdge?.livePrice
    }

    private fun scheduleGhostTrade(session: GhostTradeSession, delaySeconds: Int) {
        activeGhostTrade = session
        val entryDelayMs = (delaySeconds.coerceIn(0, 15) * 1000L).coerceAtLeast(1000L)
        val expiryDurationMs = parseExpiryToMillis(session.expiryLabel)

        captureHandler?.postDelayed({
            val current = activeGhostTrade ?: return@postDelayed
            if (current.tradeId != session.tradeId) return@postDelayed

            captureSilentJournalFrame { entryBmp ->
                val bmpCopy = entryBmp.copy(Bitmap.Config.ARGB_8888, false) ?: return@captureSilentJournalFrame
                PriceAxisOCR.analyze(bmpCopy) { ocrRes ->
                    try {
                        val stillActive = activeGhostTrade
                        if (stillActive == null || stillActive.tradeId != session.tradeId) return@analyze

                        val detectedPair = ocrRes.metadata.asset?.let {
                            if (ocrRes.metadata.isOtc) "$it OTC" else it
                        }
                        if (detectedPair != null && !detectedPair.equals(session.pair, ignoreCase = true)) {
                            activeGhostTrade = null
                            FloatingAnalyzerOverlay.showGhostStatus(
                                bannerText = "GHOST CANCELLED (PAIR CHANGED)",
                                bgColor = Color.rgb(100, 116, 139),
                                historyLine = "👻 CANCELLED — Pair switched to $detectedPair"
                            )
                            return@analyze
                        }

                        val spotEntry = extractLiveSpotPrice(bmpCopy, ocrRes) ?: 0.0
                        if (spotEntry <= 0.0) {
                            activeGhostTrade = null
                            FloatingAnalyzerOverlay.showGhostStatus(
                                bannerText = "GHOST SKIPPED (PRICE UNREADABLE)",
                                bgColor = Color.rgb(100, 116, 139),
                                historyLine = "👻 SKIPPED — Entry price unreadable"
                            )
                            return@analyze
                        }

                        stillActive.entryPrice = spotEntry
                        stillActive.entryCaptured = true
                        AnalysisLogger.recordTradeJournalEntry(
                            context = this,
                            cleanBitmap = bmpCopy,
                            tradeIdOverride = session.tradeId,
                            entryPrice = spotEntry
                        )
                        FloatingAnalyzerOverlay.showGhostStatus(
                            bannerText = "👻 GHOST IN @ ${String.format(Locale.US, "%.5f", spotEntry)} (${session.expiryLabel})",
                            bgColor = Color.rgb(109, 40, 217),
                            historyLine = "👻 ENTRY (${session.pair}) @ ${String.format(Locale.US, "%.5f", spotEntry)} (+${delaySeconds}s)"
                        )

                        // Schedule exact expiry result snapshot & automatic grading
                        captureHandler?.postDelayed({
                            completeGhostTrade(session)
                        }, expiryDurationMs)
                    } finally {
                        if (!bmpCopy.isRecycled) bmpCopy.recycle()
                    }
                }
            }
        }, entryDelayMs)
    }

    private fun completeGhostTrade(session: GhostTradeSession) {
        val current = activeGhostTrade ?: return
        if (current.tradeId != session.tradeId || !current.entryCaptured) return

        captureSilentJournalFrame { resultBmp ->
            val bmpCopy = resultBmp.copy(Bitmap.Config.ARGB_8888, false) ?: return@captureSilentJournalFrame
            PriceAxisOCR.analyze(bmpCopy) { ocrRes ->
                try {
                    val stillActive = activeGhostTrade
                    if (stillActive == null || stillActive.tradeId != session.tradeId) return@analyze
                    activeGhostTrade = null

                    val detectedPair = ocrRes.metadata.asset?.let {
                        if (ocrRes.metadata.isOtc) "$it OTC" else it
                    }
                    if (detectedPair != null && !detectedPair.equals(session.pair, ignoreCase = true)) {
                        FloatingAnalyzerOverlay.showGhostStatus(
                            bannerText = "GHOST CANCELLED (PAIR CHANGED)",
                            bgColor = Color.rgb(100, 116, 139),
                            historyLine = "👻 EXIT SKIPPED — Switched to $detectedPair"
                        )
                        return@analyze
                    }

                    val spotExit = extractLiveSpotPrice(bmpCopy, ocrRes) ?: 0.0
                    if (spotExit <= 0.0) {
                        FloatingAnalyzerOverlay.showGhostStatus(
                            bannerText = "GHOST EXIT UNREADABLE",
                            bgColor = Color.rgb(100, 116, 139),
                            historyLine = "👻 EXIT SKIPPED — Closing price unreadable"
                        )
                        return@analyze
                    }

                    val diff = spotExit - current.entryPrice
                    val tieTolerance = current.entryPrice * 0.000005
                    val outcome = when {
                        abs(diff) <= tieTolerance -> AnalysisLogger.TradeOutcome.REFUND
                        current.direction == TradeDirection.BUY && diff > 0.0 -> AnalysisLogger.TradeOutcome.WIN
                        current.direction == TradeDirection.SELL && diff < 0.0 -> AnalysisLogger.TradeOutcome.WIN
                        else -> AnalysisLogger.TradeOutcome.LOSS
                    }

                    val pnlDelta = AnalysisLogger.computePnlDelta(outcome, current.amount, current.payoutPercent)
                    AnalysisLogger.recordDemoOutcome(
                        context = this,
                        outcome = outcome,
                        assetOverride = current.pair,
                        timeframeOverride = current.timeframe,
                        amountOverride = current.amount,
                        payoutOverride = current.payoutPercent,
                        isGhost = true
                    )
                    AnalysisLogger.recordTradeJournalResult(
                        context = this,
                        cleanBitmap = bmpCopy,
                        outcome = outcome,
                        pnlDelta = pnlDelta,
                        tradeIdOverride = current.tradeId,
                        exitPrice = spotExit
                    )

                    val bannerColor = when (outcome) {
                        AnalysisLogger.TradeOutcome.WIN -> Color.rgb(22, 163, 74)
                        AnalysisLogger.TradeOutcome.REFUND -> Color.rgb(180, 83, 9)
                        AnalysisLogger.TradeOutcome.LOSS -> Color.rgb(220, 38, 38)
                    }
                    FloatingAnalyzerOverlay.showGhostStatus(
                        bannerText = "👻 GHOST ${outcome.code} (${String.format(Locale.US, "%.5f", spotExit)})",
                        bgColor = bannerColor,
                        historyLine = "👻 ${outcome.code} (${current.pair}) ${String.format(Locale.US, "%.5f", current.entryPrice)} → ${String.format(Locale.US, "%.5f", spotExit)}"
                    )
                } finally {
                    if (!bmpCopy.isRecycled) bmpCopy.recycle()
                }
            }
        }
    }
    private fun queryDisplayMetrics(): Triple<Int, Int, Int> {
        val metrics = DisplayMetrics()
        val windowManager = getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager

        @Suppress("DEPRECATION")
        val display = windowManager.defaultDisplay
        @Suppress("DEPRECATION")
        display.getRealMetrics(metrics)

        return Triple(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
    }

    private fun startCapture() {
        val (width, height, density) = queryDisplayMetrics()
        currentCaptureWidth = width
        currentCaptureHeight = height
        currentCaptureDensity = density

        captureThread = HandlerThread("OTCChartCapture").apply { start() }
        captureHandler = Handler(captureThread!!.looper)

        imageReader = ImageReader.newInstance(
            width,
            height,
            PixelFormat.RGBA_8888,
            2
        )

        imageReader?.setOnImageAvailableListener(
            { reader -> processLatestImage(reader) },
            captureHandler
        )

        mediaProjection?.registerCallback(
            object : MediaProjection.Callback() {
                override fun onStop() {
                    stopSelf()
                }
            },
            captureHandler
        )

        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "OTCAnalyzerCapture",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            captureHandler
        )
    }

    private fun checkAndHandleRotation() {
        val (width, height, density) = queryDisplayMetrics()
        if (width <= 0 || height <= 0) return
        if (width == currentCaptureWidth && height == currentCaptureHeight) return

        currentCaptureWidth = width
        currentCaptureHeight = height
        currentCaptureDensity = density

        try {
            val oldReader = imageReader
            oldReader?.setOnImageAvailableListener(null, null)

            val newReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            newReader.setOnImageAvailableListener(
                { reader -> processLatestImage(reader) },
                captureHandler
            )

            val vd = virtualDisplay
            if (vd != null) {
                vd.resize(width, height, density)
                vd.surface = newReader.surface
            } else {
                virtualDisplay = mediaProjection?.createVirtualDisplay(
                    "OTCAnalyzerCapture",
                    width,
                    height,
                    density,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    newReader.surface,
                    null,
                    captureHandler
                )
            }

            imageReader = newReader
            oldReader?.close()

            lastCountdownSeconds = -1
            chartReappearedElapsedMs = SystemClock.elapsedRealtime()
            FloatingAnalyzerOverlay.onOrientationChanged(this)
        } catch (e: Exception) {
            updateNotification("Rotation resize error: ${e.message}")
        }
    }
    private fun processLatestImage(reader: ImageReader) {
        var image: Image? = null
        var fullBitmap: Bitmap? = null

        try {
            image = reader.acquireLatestImage() ?: return

            // Fulfill pending Trade Journal / Ghost Trade live snapshot immediately on fresh compositor frame
            val journalCb = pendingJournalCallback
            if (journalCb != null) {
                pendingJournalCallback = null
                val liveSnap = extractBitmapFromImage(image)
                FloatingAnalyzerOverlay.setCaptureHidden(false)
                if (liveSnap != null) {
                    try {
                        journalCb(liveSnap)
                    } finally {
                        if (!liveSnap.isRecycled) liveSnap.recycle()
                    }
                }
                return
            }

            if (isProcessingFrame) {
                return
            }

            val (latestW, latestH, _) = queryDisplayMetrics()
            if (latestW != currentCaptureWidth || latestH != currentCaptureHeight) {
                image.close()
                image = null
                checkAndHandleRotation()
                return
            }

            val nowElapsed = SystemClock.elapsedRealtime()
            val isManual = manualScanRequested
            val isAuto = FloatingAnalyzerOverlay.isAutoScanEnabled()

            if (!isManual) {
                if (!isAuto) return
                if (tradeLockedUntilElapsedMs > nowElapsed) return
                if (activeGhostTrade != null) return
                if (lastActionableSignalElapsedMs > 0L && (nowElapsed - lastActionableSignalElapsedMs) < autoCooldownMs) return

                val adaptiveInterval = when {
                    lastCountdownSeconds in 1..5 -> GEAR1_FINAL_5S_MS
                    lastCountdownSeconds in 6..12 -> GEAR1_APPROACH_MS
                    else -> GEAR1_MID_CANDLE_MS
                }
                if (nowElapsed - lastGear1WatchdogElapsedMs < adaptiveInterval) {
                    return
                }
                lastGear1WatchdogElapsedMs = nowElapsed
            }

            fullBitmap = extractBitmapFromImage(image)
            val frameForPipeline = fullBitmap ?: return
            fullBitmap = null

            if (isManual) {
                manualScanRequested = false
                isProcessingFrame = true
                captureCleanGear2Frame(frameForPipeline, isManualTrigger = true)
            } else {
                isProcessingFrame = true
                runGear1EcoWatchdog(frameForPipeline)
            }
        } catch (e: Exception) {
            isProcessingFrame = false
            updateNotification("Image processing error")
        } finally {
            fullBitmap?.recycle()
            image?.close()
        }
    }

    private fun captureCleanGear2Frame(
        fallbackBitmap: Bitmap,
        isManualTrigger: Boolean
    ) {
        FloatingAnalyzerOverlay.setCaptureHidden(true)
        captureHandler?.postDelayed({
            var cleanBitmap: Bitmap? = null
            try {
                cleanBitmap = acquireCleanBitmapFromReader()
            } finally {
                FloatingAnalyzerOverlay.setCaptureHidden(false)
            }

            if (cleanBitmap != null) {
                fallbackBitmap.recycle()
                runGear2FullAnalysis(cleanBitmap, isManualTrigger)
            } else {
                runGear2FullAnalysis(fallbackBitmap, isManualTrigger)
            }
        }, 65L)
    }

    private fun runGear1EcoWatchdog(fullBitmap: Bitmap) {
        PriceAxisOCR.analyze(fullBitmap) { ocrResult ->
            val nowElapsed = SystemClock.elapsedRealtime()
            val meta = ocrResult.metadata
            val countdownSec = meta.countdownSeconds
            val tfSec = (meta.timeframeSeconds ?: 60).coerceAtLeast(5)

            if (meta.asset != null) {
                val detected = if (meta.isOtc) "${meta.asset} OTC" else meta.asset
                if (gear1ConfirmedPair == null) {
                    chartReappearedElapsedMs = nowElapsed
                }
                gear1ConfirmedPair = detected
                lastKnownPair = detected
            }
            if (meta.timeframe != null) lastKnownTimeframe = meta.timeframe
            if (meta.expiry != null) lastKnownExpiry = meta.expiry
            if (meta.payoutPercent != null) lastKnownPayout = meta.payoutPercent
            if (meta.tradeAmount != null) lastKnownAmount = meta.tradeAmount

            if (countdownSec == null) {
                lastCountdownSeconds = -1
                gear1ConfirmedPair = null
                fullBitmap.recycle()
                isProcessingFrame = false
                updateNotification("Gear 1: Syncing candle timer...")
                return@analyze
            }

            if (lastCountdownSeconds != -1 && countdownSec > lastCountdownSeconds + 3) {
                candleEpochId++
            }
            lastCountdownSeconds = countdownSec

            if (chartReappearedElapsedMs > 0L && (nowElapsed - chartReappearedElapsedMs) < APP_SWITCH_SETTLE_MS) {
                fullBitmap.recycle()
                isProcessingFrame = false
                updateNotification("Settling chart after app switch...")
                return@analyze
            }

            val minCandleLockoutMs = (tfSec * 750L).coerceAtLeast(3000L)
            val inPerCandleLockout = lastAutoGear2SuccessElapsedMs > 0L &&
                (nowElapsed - lastAutoGear2SuccessElapsedMs) < minCandleLockoutMs

            val triggerThreshold = 1
            val alreadyTriggeredThisCandle = (candleEpochId == lastTriggeredEpochId)

            if (countdownSec <= triggerThreshold &&
                !alreadyTriggeredThisCandle &&
                !inPerCandleLockout
            ) {
                lastTriggeredEpochId = candleEpochId
                lastAutoGear2SuccessElapsedMs = nowElapsed
                updateNotification("Gear 2: Candle closing (${meta.countdown}) — running full scan...")
                captureCleanGear2Frame(fullBitmap, isManualTrigger = false)
            } else {
                fullBitmap.recycle()
                isProcessingFrame = false
                val statusMsg = when {
                    inPerCandleLockout || alreadyTriggeredThisCandle -> "Candle locked • Next ${meta.countdown ?: ""}"
                    else -> "Gear 1 ($lastKnownPair $lastKnownTimeframe) • Close in ${meta.countdown}"
                }
                updateNotification(statusMsg)
            }
        }
    }

    private fun runGear2FullAnalysis(
        fullBitmap: Bitmap,
        isManualTrigger: Boolean
    ) {
        val analysisStartElapsed = SystemClock.elapsedRealtime()

        val qualityResult = ChartQualityDetector.analyze(fullBitmap)
        if (!qualityResult.isReadable) {
            fullBitmap.recycle()
            isProcessingFrame = false
            FloatingAnalyzerOverlay.updateSignal(
                pair = lastKnownPair,
                timeframe = lastKnownTimeframe,
                expiry = lastKnownExpiry,
                action = "NO_TRADE",
                score = 0,
                countdown = "--:--",
                reasons = listOf("Image quality: ${qualityResult.message}")
            )
            updateNotification("Quality blocked: ${qualityResult.message}")
            return
        }

        PriceAxisOCR.analyze(fullBitmap) { ocrResult ->
            try {
                val meta = ocrResult.metadata
                val ocrDetectedPair = when {
                    meta.asset != null && meta.isOtc -> "${meta.asset} OTC"
                    meta.asset != null -> meta.asset
                    else -> null
                }

                val liveDetectedPair = ocrDetectedPair ?: if (!isManualTrigger) gear1ConfirmedPair else null

                if (liveDetectedPair == null) {
                    val safePairLabel = gear1ConfirmedPair ?: "UNKNOWN PAIR"
                    FloatingAnalyzerOverlay.updateSignal(
                        pair = safePairLabel,
                        timeframe = meta.timeframe ?: lastKnownTimeframe,
                        expiry = lastKnownExpiry,
                        action = "NO_TRADE",
                        score = 0,
                        countdown = meta.countdown ?: "--:--",
                        reasons = listOf("Pair unreadable on chart • Rescanning")
                    )
                    updateNotification("Blocked: Live pair unreadable")
                    return@analyze
                }

                if (!isManualTrigger && gear1ConfirmedPair != null && ocrDetectedPair != null &&
                    !gear1ConfirmedPair.equals(ocrDetectedPair, ignoreCase = true)
                ) {
                    gear1ConfirmedPair = ocrDetectedPair
                    lastKnownPair = ocrDetectedPair
                    FloatingAnalyzerOverlay.updateSignal(
                        pair = ocrDetectedPair,
                        timeframe = meta.timeframe ?: lastKnownTimeframe,
                        expiry = lastKnownExpiry,
                        action = "NO_TRADE",
                        score = 0,
                        countdown = meta.countdown ?: "--:--",
                        reasons = listOf("Pair switched to $ocrDetectedPair • Re-syncing")
                    )
                    updateNotification("Pair switched ($ocrDetectedPair) • Re-syncing")
                    return@analyze
                }

                val prefs = getSharedPreferences("otc_pro_prefs", Context.MODE_PRIVATE)
                val highConfOnly = prefs.getBoolean("high_confidence_only", false)
                val activeExpiryMode = FloatingAnalyzerOverlay.getActiveExpiryMode()
                val isGhostActive = FloatingAnalyzerOverlay.isGhostModeEnabled()
                val ghostDynamicDelaySec = prefs.getInt("ghost_dynamic_delay_sec", 0)
                val fallbackAmount = prefs.getFloat("default_trade_amount", 100f).toDouble().coerceAtLeast(1.0)

                val resolvedAmount = meta.tradeAmount ?: fallbackAmount
                val resolvedPayout = meta.payoutPercent ?: lastKnownPayout
                lastKnownAmount = resolvedAmount
                lastKnownPayout = resolvedPayout

                val tf = meta.timeframe ?: lastKnownTimeframe
                val cd = meta.countdown ?: "00:00"
                lastKnownPair = liveDetectedPair
                gear1ConfirmedPair = liveDetectedPair
                lastKnownTimeframe = tf

                val scaleResult = VerticalScaleDetector.calibrate(fullBitmap, ocrResult)
                val regionResult = ChartRegionDetector.analyze(fullBitmap, ocrResult.labels)
                val candleResult = CandleColorDetector.reconstructCandles(
                    bitmap = fullBitmap,
                    chartRegion = regionResult,
                    ruler = scaleResult.ruler
                )

                val candleBars = candleResult.candles.map { CandleBar.fromReconstructed(it) }
                val isLiveEdge = isManualTrigger || (scaleResult.liveEdge?.isAtLiveEdge == true)

                val decision = SignalEngine.evaluate(
                    candles = candleBars,
                    metadata = meta,
                    isLiveEdge = isLiveEdge,
                    isCleanChart = regionResult.isCleanChart,
                    isAutoTrigger = !isManualTrigger,
                    expiryMode = activeExpiryMode,
                    fixedExpiryOverride = lastKnownExpiry,
                    highConfidenceOnly = highConfOnly
                )

                saveVisionDebugSnapshot(
                    source = fullBitmap,
                    labels = ocrResult.labels,
                    region = regionResult,
                    candles = candleResult.candles,
                    decision = decision,
                    isManualTrigger = isManualTrigger,
                    scaleSummary = scaleResult.message
                )

                val recommendedExp = decision.expiry
                if (activeExpiryMode != ExpiryMode.FIXED) {
                    lastKnownExpiry = recommendedExp
                }
                val nowDoneElapsed = SystemClock.elapsedRealtime()
                val elapsedMs = nowDoneElapsed - analysisStartElapsed

                lastAutoGear2SuccessElapsedMs = nowDoneElapsed
                if (!isManualTrigger && decision.isActionable) {
                    lastActionableSignalElapsedMs = nowDoneElapsed
                }

                var createdTradeId = 0L
                if (decision.isActionable) {
                    createdTradeId = AnalysisLogger.startTradeJournalSignal(
                        context = this,
                        cleanBitmap = fullBitmap,
                        decision = decision,
                        scaleSummary = scaleResult.message,
                        payoutPercent = resolvedPayout,
                        tradeAmount = resolvedAmount,
                        expiryModeCode = activeExpiryMode.code,
                        isGhost = isGhostActive
                    )
                }

                FloatingAnalyzerOverlay.updateSignal(
                    pair = liveDetectedPair,
                    timeframe = tf,
                    expiry = recommendedExp,
                    action = decision.direction.name,
                    score = decision.score,
                    countdown = cd,
                    reasons = decision.reasons
                )

                if (decision.isActionable && isGhostActive && createdTradeId > 0L) {
                    val effectiveDelaySec = if (activeExpiryMode == ExpiryMode.DYNAMIC) ghostDynamicDelaySec else 0
                    scheduleGhostTrade(
                        session = GhostTradeSession(
                            tradeId = createdTradeId,
                            pair = liveDetectedPair,
                            timeframe = tf,
                            expiryLabel = recommendedExp,
                            expiryModeCode = activeExpiryMode.code,
                            direction = decision.direction,
                            score = decision.score,
                            amount = resolvedAmount,
                            payoutPercent = resolvedPayout
                        ),
                        delaySeconds = effectiveDelaySec
                    )
                }

                AnalysisLogger.logDecision(
                    context = this,
                    decision = decision,
                    processingMs = elapsedMs,
                    scaleSummary = scaleResult.message,
                    candleSummary = candleResult.message,
                    payoutPercent = resolvedPayout,
                    tradeAmount = resolvedAmount,
                    expiryModeCode = activeExpiryMode.code,
                    isGhost = isGhostActive && decision.isActionable
                )

                val notifText = if (decision.isActionable) {
                    val gTag = if (isGhostActive) "[GHOST] " else ""
                    "${gTag}SIGNAL: ${decision.direction.name} ${decision.score}pts ($liveDetectedPair $tf→$recommendedExp [${activeExpiryMode.code}]) [${elapsedMs}ms]"
                } else {
                    "NO TRADE ($liveDetectedPair $tf): ${decision.blockedReason ?: "No setup"} [${elapsedMs}ms]"
                }
                updateNotification(notifText)
            } catch (e: Exception) {
                updateNotification("Gear 2 error: ${e.message}")
            } finally {
                fullBitmap.recycle()
                isProcessingFrame = false
            }
        }
    }

    private fun saveVisionDebugSnapshot(
        source: Bitmap,
        labels: List<PriceAxisOCR.PriceLabel>,
        region: ChartRegionDetector.ChartRegion,
        candles: List<CandleColorDetector.ReconstructedCandle>,
        decision: SignalDecision,
        isManualTrigger: Boolean,
        scaleSummary: String
    ) {
        try {
            val debugBmp = source.copy(Bitmap.Config.ARGB_8888, true) ?: return
            val canvas = Canvas(debugBmp)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f
            paint.color = Color.YELLOW
            canvas.drawRect(
                region.left.toFloat(),
                region.top.toFloat(),
                region.right.toFloat(),
                region.bottom.toFloat(),
                paint
            )

            paint.strokeWidth = 1.5f
            paint.color = Color.argb(130, 0, 229, 255)
            for (lbl in labels) {
                canvas.drawLine(
                    region.left.toFloat(),
                    lbl.centerY.toFloat(),
                    region.right.toFloat(),
                    lbl.centerY.toFloat(),
                    paint
                )
            }

            for (c in candles) {
                val color = if (c.isBullish) Color.rgb(0, 255, 130) else Color.rgb(255, 70, 90)
                paint.color = color
                paint.strokeWidth = 2f
                canvas.drawLine(c.centerX.toFloat(), c.wickHighY.toFloat(), c.centerX.toFloat(), c.wickLowY.toFloat(), paint)
                paint.style = Paint.Style.STROKE
                canvas.drawRect(
                    (c.centerX - 3).toFloat(),
                    c.bodyTopY.toFloat(),
                    (c.centerX + 3).toFloat(),
                    c.bodyBottomY.toFloat(),
                    paint
                )
            }

            val outFile = File(cacheDir, DEBUG_VISION_FILE)
            FileOutputStream(outFile).use { fos ->
                debugBmp.compress(Bitmap.CompressFormat.PNG, 85, fos)
            }

            AnalysisLogger.saveVisionHistoryFrame(
                context = this,
                debugBitmap = debugBmp,
                decision = decision,
                isManualTrigger = isManualTrigger,
                scaleSummary = scaleSummary
            )

            debugBmp.recycle()
        } catch (_: Exception) {
        }
    }

    private fun buildNotification(message: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        return builder
            .setContentTitle("OTC Analyzer Pro")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(message: String) {
        notificationManager?.notify(NOTIFICATION_ID, buildNotification(message))
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Chart Screen Capture",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        FloatingAnalyzerOverlay.onOrientationChanged(this, newConfig.orientation)
    }

    override fun onDestroy() {
        FloatingAnalyzerOverlay.setAnalyzeAction(null)
        FloatingAnalyzerOverlay.setAutoModeChangedAction(null)
        FloatingAnalyzerOverlay.setExpiryModeChangedAction(null)
        FloatingAnalyzerOverlay.setGhostModeChangedAction(null)
        FloatingAnalyzerOverlay.setTradeOutcomeAction(null)
        FloatingAnalyzerOverlay.setEntryConfirmedAction(null)
        FloatingAnalyzerOverlay.setTradeClearedAction(null)
        FloatingAnalyzerOverlay.hide()

        activeGhostTrade = null
        pendingJournalCallback = null
        imageReader?.setOnImageAvailableListener(null, null)
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        captureThread?.quitSafely()

        virtualDisplay = null
        imageReader = null
        mediaProjection = null
        captureHandler = null
        captureThread = null

        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
