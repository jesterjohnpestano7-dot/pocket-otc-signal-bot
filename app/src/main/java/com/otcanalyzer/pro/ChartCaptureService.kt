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

    private val cachedFrameLock = Any()
    private var lastCleanFrameCopy: Bitmap? = null

    private var autoCooldownMs = 55_000L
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

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_DEFAULT_TIMEFRAME = "default_timeframe"
        const val EXTRA_DEFAULT_EXPIRY = "default_expiry"
        const val EXTRA_AUTO_COOLDOWN_MS = "auto_cooldown_ms"
        const val DEBUG_VISION_FILE = "last_vision_debug.png"

        private const val CHANNEL_ID = "chart_capture"
        private const val NOTIFICATION_ID = 1001
        private const val GEAR1_INTERVAL_MS = 1000L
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

        intent.getStringExtra(EXTRA_DEFAULT_TIMEFRAME)?.takeIf { it.isNotBlank() }?.let {
            lastKnownTimeframe = it
        }
        intent.getStringExtra(EXTRA_DEFAULT_EXPIRY)?.takeIf { it.isNotBlank() }?.let {
            lastKnownExpiry = it
        }
        autoCooldownMs = intent.getLongExtra(EXTRA_AUTO_COOLDOWN_MS, 55_000L).coerceAtLeast(15_000L)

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
                    if (enabled) "Gear 1 Watchdog active (1s eco scan)"
                    else "Auto-scan paused (Manual mode)"
                )
            }

            FloatingAnalyzerOverlay.setEntryConfirmedAction { expiryDurationMs ->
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

            FloatingAnalyzerOverlay.setDemoOutcomeAction { isWin ->
                AnalysisLogger.recordDemoOutcome(
                    context = this,
                    isWin = isWin,
                    assetOverride = lastKnownPair,
                    timeframeOverride = lastKnownTimeframe
                )
                captureSilentJournalFrame { cleanBmp ->
                    AnalysisLogger.recordTradeJournalResult(this, cleanBmp, isWin)
                }
            }

            updateNotification("Gear 1 Watchdog active (1s eco scan)")
        } catch (e: Exception) {
            updateNotification("Capture error: ${e.message}")
            stopSelf()
        }

        return START_NOT_STICKY
    }
    private fun updateCachedCleanFrame(source: Bitmap) {
        if (source.isRecycled) return
        val copy = source.copy(Bitmap.Config.ARGB_8888, false) ?: return
        synchronized(cachedFrameLock) {
            lastCleanFrameCopy?.takeIf { !it.isRecycled }?.recycle()
            lastCleanFrameCopy = copy
        }
    }

    private fun getFallbackCleanBitmap(): Bitmap? {
        synchronized(cachedFrameLock) {
            val cached = lastCleanFrameCopy
            if (cached != null && !cached.isRecycled) {
                return cached.copy(Bitmap.Config.ARGB_8888, false)
            }
            return null
        }
    }

    private fun acquireCleanBitmapFromReader(): Bitmap? {
        var freshImg: Image? = null
        return try {
            freshImg = imageReader?.acquireLatestImage()
            if (freshImg != null) {
                val plane = freshImg.planes[0]
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                if (pixelStride > 0) {
                    val rowPadding = max(0, rowStride - pixelStride * freshImg.width)
                    val paddedW = freshImg.width + rowPadding / pixelStride
                    val padded = Bitmap.createBitmap(paddedW, freshImg.height, Bitmap.Config.ARGB_8888)
                    plane.buffer.rewind()
                    padded.copyPixelsFromBuffer(plane.buffer)
                    val cropped = Bitmap.createBitmap(padded, 0, 0, freshImg.width, freshImg.height)
                    padded.recycle()
                    updateCachedCleanFrame(cropped)
                    cropped
                } else null
            } else null
        } catch (_: Exception) {
            null
        } finally {
            freshImg?.close()
        }
    }

    private fun captureSilentJournalFrame(onCaptured: (Bitmap) -> Unit) {
        val handler = captureHandler ?: return
        FloatingAnalyzerOverlay.setCaptureHidden(true)
        handler.postDelayed({
            var snap: Bitmap? = null
            try {
                snap = acquireCleanBitmapFromReader() ?: getFallbackCleanBitmap()
            } finally {
                FloatingAnalyzerOverlay.setCaptureHidden(false)
            }
            if (snap != null) {
                try {
                    onCaptured(snap)
                } finally {
                    if (!snap.isRecycled) snap.recycle()
                }
            }
        }, 70L)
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
        var paddedBitmap: Bitmap? = null

        try {
            image = reader.acquireLatestImage() ?: return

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
                if (!isAuto || nowElapsed - lastGear1WatchdogElapsedMs < GEAR1_INTERVAL_MS) {
                    return
                }
                lastGear1WatchdogElapsedMs = nowElapsed
            }

            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            if (pixelStride <= 0) return

            val rowPadding = max(0, rowStride - pixelStride * image.width)
            val paddedWidth = image.width + rowPadding / pixelStride

            paddedBitmap = Bitmap.createBitmap(
                paddedWidth,
                image.height,
                Bitmap.Config.ARGB_8888
            )
            buffer.rewind()
            paddedBitmap.copyPixelsFromBuffer(buffer)

            fullBitmap = Bitmap.createBitmap(
                paddedBitmap,
                0,
                0,
                image.width,
                image.height
            )

            paddedBitmap.recycle()
            paddedBitmap = null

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
            paddedBitmap?.recycle()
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
                updateCachedCleanFrame(fallbackBitmap)
                runGear2FullAnalysis(fallbackBitmap, isManualTrigger)
            }
        }, 65L)
    }

    private fun runGear1EcoWatchdog(fullBitmap: Bitmap) {
        val quarterW = (fullBitmap.width / 4).coerceAtLeast(120)
        val quarterH = (fullBitmap.height / 4).coerceAtLeast(120)
        val quarterBitmap = Bitmap.createScaledBitmap(fullBitmap, quarterW, quarterH, false)

        PriceAxisOCR.analyze(quarterBitmap) { ocrResult ->
            quarterBitmap.recycle()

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

            if (tradeLockedUntilElapsedMs > nowElapsed) {
                val secsLeft = ((tradeLockedUntilElapsedMs - nowElapsed) / 1000L).coerceAtLeast(1L)
                fullBitmap.recycle()
                isProcessingFrame = false
                updateNotification("Trade active (${secsLeft}s left) • AUTO paused")
                return@analyze
            }

            // 2.5s settle guard after returning from another app so transition frames don't double-fire
            if (chartReappearedElapsedMs > 0L && (nowElapsed - chartReappearedElapsedMs) < APP_SWITCH_SETTLE_MS) {
                fullBitmap.recycle()
                isProcessingFrame = false
                updateNotification("Settling chart after app switch...")
                return@analyze
            }

            // Monotonic 75% per-candle lockout floor (e.g. 45s on M1) across ALL AUTO scans
            val minCandleLockoutMs = (tfSec * 750L).coerceAtLeast(3000L)
            val inPerCandleLockout = lastAutoGear2SuccessElapsedMs > 0L &&
                (nowElapsed - lastAutoGear2SuccessElapsedMs) < minCandleLockoutMs

            val triggerThreshold = if (tfSec < 60) 2 else 3
            val alreadyTriggeredThisCandle = (candleEpochId == lastTriggeredEpochId)
            val inSignalCooldown = lastActionableSignalElapsedMs > 0L &&
                (nowElapsed - lastActionableSignalElapsedMs) < autoCooldownMs

            if (countdownSec <= triggerThreshold &&
                !alreadyTriggeredThisCandle &&
                !inPerCandleLockout &&
                !inSignalCooldown
            ) {
                lastTriggeredEpochId = candleEpochId
                lastAutoGear2SuccessElapsedMs = nowElapsed
                updateNotification("Gear 2: Candle closing (${meta.countdown}) — running full scan...")
                captureCleanGear2Frame(fullBitmap, isManualTrigger = false)
            } else {
                fullBitmap.recycle()
                isProcessingFrame = false
                val statusMsg = when {
                    inSignalCooldown -> "Cooldown (${autoCooldownMs / 1000}s) • Next ${meta.countdown ?: ""}"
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
        updateCachedCleanFrame(fullBitmap)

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
                val liveDetectedPair = when {
                    meta.asset != null && meta.isOtc -> "${meta.asset} OTC"
                    meta.asset != null -> meta.asset
                    else -> null
                }

                // Strict Pair-Mismatch Lock: never carry over a stale pair when live OCR is unreadable or mismatched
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

                if (!isManualTrigger && gear1ConfirmedPair != null &&
                    !gear1ConfirmedPair.equals(liveDetectedPair, ignoreCase = true)
                ) {
                    gear1ConfirmedPair = liveDetectedPair
                    lastKnownPair = liveDetectedPair
                    FloatingAnalyzerOverlay.updateSignal(
                        pair = liveDetectedPair,
                        timeframe = meta.timeframe ?: lastKnownTimeframe,
                        expiry = lastKnownExpiry,
                        action = "NO_TRADE",
                        score = 0,
                        countdown = meta.countdown ?: "--:--",
                        reasons = listOf("Pair switched to $liveDetectedPair • Re-syncing")
                    )
                    updateNotification("Pair switched ($liveDetectedPair) • Re-syncing")
                    return@analyze
                }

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

                saveVisionDebugSnapshot(fullBitmap, ocrResult.labels, regionResult, candleResult.candles)

                val candleBars = candleResult.candles.map { CandleBar.fromReconstructed(it) }
                val isLiveEdge = isManualTrigger || (scaleResult.liveEdge?.isAtLiveEdge == true)

                val decision = SignalEngine.evaluate(
                    candles = candleBars,
                    metadata = meta,
                    isLiveEdge = isLiveEdge,
                    isCleanChart = regionResult.isCleanChart,
                    isAutoTrigger = !isManualTrigger
                )

                val recommendedExp = decision.expiry
                lastKnownExpiry = recommendedExp
                val nowDoneElapsed = SystemClock.elapsedRealtime()
                val elapsedMs = nowDoneElapsed - analysisStartElapsed

                lastAutoGear2SuccessElapsedMs = nowDoneElapsed
                if (!isManualTrigger && decision.isActionable) {
                    lastActionableSignalElapsedMs = nowDoneElapsed
                }

                if (decision.isActionable) {
                    AnalysisLogger.startTradeJournalSignal(
                        context = this,
                        cleanBitmap = fullBitmap,
                        decision = decision,
                        scaleSummary = scaleResult.message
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

                AnalysisLogger.logDecision(
                    context = this,
                    decision = decision,
                    processingMs = elapsedMs,
                    scaleSummary = scaleResult.message,
                    candleSummary = candleResult.message,
                    payoutPercent = meta.payoutPercent
                )

                val notifText = if (decision.isActionable) {
                    "SIGNAL: ${decision.direction.name} ${decision.score}pts ($liveDetectedPair $tf→$recommendedExp) [${elapsedMs}ms]"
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
        candles: List<CandleColorDetector.ReconstructedCandle>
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
        FloatingAnalyzerOverlay.setDemoOutcomeAction(null)
        FloatingAnalyzerOverlay.setEntryConfirmedAction(null)
        FloatingAnalyzerOverlay.setTradeClearedAction(null)
        FloatingAnalyzerOverlay.hide()

        synchronized(cachedFrameLock) {
            lastCleanFrameCopy?.takeIf { !it.isRecycled }?.recycle()
            lastCleanFrameCopy = null
        }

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
