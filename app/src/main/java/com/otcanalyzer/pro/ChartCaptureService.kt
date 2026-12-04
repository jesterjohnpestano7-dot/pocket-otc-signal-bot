
package com.otcanalyzer.pro

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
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
private var lastAnalysisTime = 0L

@Volatile
private var analyzeRequested = false
@Volatile
private var analysisResultVisible = false

private var previousGeometry: ChartGeometryMonitor.GeometrySnapshot? = null
private var geometryStableFrames = 0

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        private const val CHANNEL_ID = "chart_capture"
        private const val NOTIFICATION_ID = 1001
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
            getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager

        startForeground(
            NOTIFICATION_ID,
            buildNotification("Starting screen capture...")
        )

        val resultCode = intent.getIntExtra(
            EXTRA_RESULT_CODE,
            0
        )

        val resultData =
            if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(
                    EXTRA_RESULT_DATA,
                    Intent::class.java
                )
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra<Intent>(
                    EXTRA_RESULT_DATA
                )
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

            mediaProjection = manager.getMediaProjection(
                resultCode,
                resultData
            )

            if (mediaProjection == null) {
                updateNotification("Could not start screen capture")
                stopSelf()
                return START_NOT_STICKY
            }

            startCapture()
FloatingAnalyzerOverlay.show(this)

FloatingAnalyzerOverlay.setAnalyzeAction {
    analyzeRequested = true

    FloatingAnalyzerOverlay.update(
        "BUTTON PRESSED",
        "Click received",
        "Waiting for chart frame...",
        "Analysis queued",
        "Request received"
    )

    updateNotification("Analysis requested. Waiting for fresh chart frame...")
}

updateNotification("Screen capture active. Waiting for analysis...")

        } catch (e: Exception) {
            updateNotification("Capture error: ${e.message}")
            stopSelf()
        }

        return START_NOT_STICKY
    }

    private fun startCapture() {

        val metrics = DisplayMetrics()

        val windowManager = getSystemService(
            Context.WINDOW_SERVICE
        ) as android.view.WindowManager

        @Suppress("DEPRECATION")
        val display = windowManager.defaultDisplay

        @Suppress("DEPRECATION")
        display.getRealMetrics(metrics)

        val width = metrics.widthPixels
        val height = metrics.heightPixels
        val density = metrics.densityDpi

        captureThread = HandlerThread(
            "OTCChartCapture"
        ).apply {
            start()
        }

        captureHandler = Handler(
            captureThread!!.looper
        )

        imageReader = ImageReader.newInstance(
            width,
            height,
            PixelFormat.RGBA_8888,
            2
        )

        imageReader?.setOnImageAvailableListener(
            { reader ->
                processLatestImage(reader)
            },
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

    private fun processLatestImage(
        reader: ImageReader
    ) {

        var image: Image? = null
        var bitmap: Bitmap? = null
        var paddedBitmap: Bitmap? = null

        try {
            image = reader.acquireLatestImage() ?: return

            val now = System.currentTimeMillis()

            if (!analyzeRequested && now - lastAnalysisTime < 1000) {
    return
}

lastAnalysisTime = now

            val plane = image.planes[0]
            val buffer = plane.buffer

            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride

            if (pixelStride <= 0) return

            val rowPadding = max(
                0,
                rowStride - pixelStride * image.width
            )

            val paddedWidth =
                image.width + rowPadding / pixelStride

            paddedBitmap = Bitmap.createBitmap(
                paddedWidth,
                image.height,
                Bitmap.Config.ARGB_8888
            )

            buffer.rewind()
            paddedBitmap.copyPixelsFromBuffer(buffer)

            bitmap = Bitmap.createBitmap(
                paddedBitmap,
                0,
                0,
                image.width,
                image.height
            )

            val currentBitmap = bitmap ?: return

if (analyzeRequested) {

    
val analysisStartTime = System.currentTimeMillis()
    val result = ChartQualityDetector.analyze(currentBitmap)
    val zoomResult = ChartZoomDetector.analyze(currentBitmap)
    val scaleResult = VerticalScaleDetector.analyze(currentBitmap)
    val candleResult = CandleColorDetector.analyze(currentBitmap)
    val regionResult = ChartRegionDetector.analyze(currentBitmap)

        val message = if (result.isReadable) {
        "Quality OK | Region: ${regionResult.message} | Zoom: ${zoomResult.message} | Scale: ${scaleResult.message}"
    } else {
        "Image quality failed: ${result.message} | Region: ${regionResult.message}"
    }

    val averageWidth =
        if (candleResult.candidates.isNotEmpty()) {
            candleResult.candidates.map { it.width }.average().toInt()
        } else {
            0
        }

    val averageHeight =
        if (candleResult.candidates.isNotEmpty()) {
            candleResult.candidates.map { it.height }.average().toInt()
        } else {
            0
        }

    val leftEdgeCount =
        candleResult.candidates.count {
            it.left <= currentBitmap.width / 20 + 2
        }

        val regionSummary = if (regionResult.isValid) {
        "Region:${regionResult.left},${regionResult.top}-${regionResult.right},${regionResult.bottom}"
    } else {
        regionResult.message
    }

    val candleSummary =
        "G:${candleResult.greenCount} R:${candleResult.redCount} | Avg:${averageWidth}x${averageHeight} | Left:$leftEdgeCount | Occupied:${candleResult.occupiedWidthPercent}% | $regionSummary"

    PriceAxisOCR.analyze(currentBitmap) { ocrResult ->

        val priceSummary = if (ocrResult.labels.isNotEmpty()) {
            ocrResult.labels.take(6).joinToString(" | ") {
                "${it.text} (Y:${it.centerY})"
            }
        } else {
            ocrResult.message
        }

        FloatingAnalyzerOverlay.update(
            if (result.isReadable) "OK" else result.message,
            zoomResult.message,
            scaleResult.message,
            candleSummary,
            "OCR: $priceSummary"
        )

        updateNotification(
            "Chart analysis | OCR: ${ocrResult.labels.size} price labels"
        )
AnalysisLogger.log(
    this,
    AnalysisLogger.AnalysisEntry(
        quality = if (result.isReadable) "OK" else result.message,
        zoom = zoomResult.message,
        scale = scaleResult.message,
        candleSummary = candleSummary,
        regionSummary = regionSummary,
        ocrSummary = priceSummary,
        processingMs = System.currentTimeMillis() - analysisStartTime,
        status = "Completed"
    )
)
    }

    
   

analyzeRequested = false
analysisResultVisible = true

} else if (!analysisResultVisible) {

    

    val geometry = ChartGeometryMonitor.analyze(currentBitmap)

    val previous = previousGeometry

val changed = previous != null &&
    ChartGeometryMonitor.hasChanged(previous, geometry)

if (!geometry.isValid || changed) {
    geometryStableFrames = 0
} else {
    geometryStableFrames++
}

previousGeometry = geometry

    val status = when {
    !geometry.isValid -> geometry.message
    changed -> "Chart geometry changed"
    geometryStableFrames < 3 -> "Checking chart stability"
    else -> "Chart geometry stable"
}

        FloatingAnalyzerOverlay.update(
        "Monitoring",
        status,
        "Full analysis: press ANALYZE",
        "Activity: ${geometry.horizontalActivity} | Spacing estimate: ${geometry.estimatedColumnSpacing}",
        "Waiting for full analysis"
    )

    updateNotification(status)
}

        } catch (e: Exception) {
            updateNotification("Image processing error")
        } finally {
            bitmap?.recycle()
            paddedBitmap?.recycle()
            image?.close()
        }
    }

    private fun buildNotification(
        message: String
    ): Notification {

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

    private fun updateNotification(
        message: String
    ) {
        notificationManager?.notify(
            NOTIFICATION_ID,
            buildNotification(message)
        )
    }

    private fun createNotificationChannel() {

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {

            val channel = NotificationChannel(
                CHANNEL_ID,
                "Chart Screen Capture",
                NotificationManager.IMPORTANCE_LOW
            )

            val manager = getSystemService(
                NotificationManager::class.java
            )

            manager.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
    android.util.Log.d("OTC_ANALYZER", "Service onDestroy called")
    FloatingAnalyzerOverlay.setAnalyzeAction(null)
FloatingAnalyzerOverlay.hide()

        imageReader?.setOnImageAvailableListener(
            null,
            null
        )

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

override fun onBind(intent: Intent?): IBinder? {
    return null
}
}
