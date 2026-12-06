package com.otcanalyzer.pro

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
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
import android.util.DisplayMetrics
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

    private var lastGear1WatchdogTime = 0L
    private var lastCountdownSeconds = -1
    private var candleEpochId = 0L
    private var lastTriggeredEpochId = -1L
    private var lastActionableSignalTime = 0L

    private var lastKnownPair = "OTC PAIR"
    private var lastKnownTimeframe = "M1"
    private var lastKnownExpiry = "00:01:00"

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        private const val CHANNEL_ID = "chart_capture"
        private const val NOTIFICATION_ID = 1001
        private const val GEAR1_INTERVAL_MS = 1000L
        private const val SIGNAL_COOLDOWN_MS = 180_000L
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

            FloatingAnalyzerOverlay.setDemoOutcomeAction { isWin ->
                AnalysisLogger.recordDemoOutcome(
                    context = this,
                    isWin = isWin,
                    assetOverride = lastKnownPair,
                    timeframeOverride = lastKnownTimeframe
                )
            }

            updateNotification("Gear 1 Watchdog active (1s eco scan)")
        } catch (e: Exception) {
            updateNotification("Capture error: ${e.message}")
            stopSelf()
        }

        return START_NOT_STICKY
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
            imageReader?.setOnImageAvailableListener(null, null)
            virtualDisplay?.release()
            imageReader?.close()

            imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            imageReader?.setOnImageAvailableListener(
                { reader -> processLatestImage(reader) },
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
            lastCountdownSeconds = -1
        } catch (_: Exception) {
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

            // Detect Portrait <-> Landscape rotation and rebuild VirtualDisplay if needed
            val (latestW, latestH, _) = queryDisplayMetrics()
            if (latestW != currentCaptureWidth || latestH != currentCaptureHeight) {
                image.close()
                image = null
                checkAndHandleRotation()
                return
            }

            val now = System.currentTimeMillis()
            val isManual = manualScanRequested
            val isAuto = FloatingAnalyzerOverlay.isAutoScanEnabled()

            if (!isManual) {
                if (!isAuto || now - lastGear1WatchdogTime < GEAR1_INTERVAL_MS) {
                    return
                }
                lastGear1WatchdogTime = now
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

    /**
     * Self-Occlusion Protection:
     * Hides the floating HUD briefly so MediaProjection captures an unobstructed chart frame,
     * then restores the HUD right as Gear 2 starts analyzing.
     */
    private fun captureCleanGear2Frame(
        fallbackBitmap: Bitmap,
        isManualTrigger: Boolean
    ) {
        FloatingAnalyzerOverlay.setCaptureHidden(true)
        captureHandler?.postDelayed({
            var freshImg: Image? = null
            var cleanBitmap: Bitmap? = null
            try {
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
                        cleanBitmap = Bitmap.createBitmap(padded, 0, 0, freshImg.width, freshImg.height)
                        padded.recycle()
                    }
                }
            } catch (_: Exception) {
            } finally {
                freshImg?.close()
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
        val quarterW = (fullBitmap.width / 4).coerceAtLeast(120)
        val quarterH = (fullBitmap.height / 4).coerceAtLeast(120)
        val quarterBitmap = Bitmap.createScaledBitmap(fullBitmap, quarterW, quarterH, false)

        PriceAxisOCR.analyze(quarterBitmap) { ocrResult ->
            quarterBitmap.recycle()

            val meta = ocrResult.metadata
            val countdownSec = meta.countdownSeconds
            val tfSec = meta.timeframeSeconds ?: 60

            if (meta.asset != null) {
                lastKnownPair = if (meta.isOtc) "${meta.asset} OTC" else meta.asset
            }
            if (meta.timeframe != null) lastKnownTimeframe = meta.timeframe
            if (meta.expiry != null) lastKnownExpiry = meta.expiry

            if (countdownSec == null) {
                fullBitmap.recycle()
                isProcessingFrame = false
                updateNotification("Gear 1: Waiting for live chart timer...")
                return@analyze
            }

            if (lastCountdownSeconds != -1 && countdownSec > lastCountdownSeconds + 3) {
                candleEpochId++
            }
            lastCountdownSeconds = countdownSec

            val triggerThreshold = if (tfSec < 60) 2 else 3
            val alreadyTriggeredThisCandle = (candleEpochId == lastTriggeredEpochId)
            val now = System.currentTimeMillis()
            val inCooldown = (now - lastActionableSignalTime) < SIGNAL_COOLDOWN_MS

            if (countdownSec <= triggerThreshold && !alreadyTriggeredThisCandle && !inCooldown) {
                lastTriggeredEpochId = candleEpochId
                updateNotification("Gear 2: Candle closing (${meta.countdown}) — running full scan...")
                captureCleanGear2Frame(fullBitmap, isManualTrigger = false)
            } else {
                fullBitmap.recycle()
                isProcessingFrame = false
                val statusMsg = when {
                    inCooldown -> "Cooldown active • Next candle ${meta.countdown ?: ""}"
                    alreadyTriggeredThisCandle -> "Candle locked • Next candle ${meta.countdown ?: ""}"
                    else -> "Gear 1 (${lastKnownPair} $lastKnownTimeframe) • Close in ${meta.countdown}"
                }
                updateNotification(statusMsg)
            }
        }
    }

    private fun loadHistoryRecords(context: Context) {
        val audit = AnalysisLogger.getAuditSummary(context)
        val formattedLogs = AnalysisLogger.readFormattedLogs(context, 12)

        drawerTitle?.text = audit.formattedSummary
        historyText?.text = if (formattedLogs.isEmpty()) {
            "No saved analyses yet.\nTap SCAN or let AUTO trigger at 00:03."
        } else {
            formattedLogs.joinToString("\n──────────\n")
        }
    }
