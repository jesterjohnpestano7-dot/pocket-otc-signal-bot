package com.otcanalyzer.pro

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

object VerticalScaleDetector {

    data class LinearRuler(
        val slopePricePerPixel: Double,
        val interceptPrice: Double,
        val rSquared: Double,
        val minPrice: Double,
        val maxPrice: Double,
        val decimals: Int,
        val isValid: Boolean
    ) {
        fun yToPrice(y: Float): Double {
            val raw = slopePricePerPixel * y + interceptPrice
            val factor = 10.0.pow(decimals.coerceIn(0, 8))
            return (raw * factor).roundToInt() / factor
        }

        fun priceToY(price: Double): Float {
            if (abs(slopePricePerPixel) < 1e-12) return 0f
            return ((price - interceptPrice) / slopePricePerPixel).toFloat()
        }
    }

    data class LiveEdgeStatus(
        val isAtLiveEdge: Boolean,
        val hasCountdownTimer: Boolean,
        val hasTimeframe: Boolean,
        val reason: String
    )

    data class ScaleResult(
        val isReadable: Boolean,
        val averageVerticalDetail: Double,
        val message: String,
        val ruler: LinearRuler? = null,
        val liveEdge: LiveEdgeStatus? = null
    )

    fun analyze(bitmap: Bitmap): ScaleResult {
        if (bitmap.isRecycled || bitmap.width < 100 || bitmap.height < 100) {
            return failed("Image too small")
        }

        val startX = bitmap.width * 82 / 100
        val endX = bitmap.width * 99 / 100
        val startY = bitmap.height * 15 / 100
        val endY = bitmap.height * 70 / 100

        var brightPixels = 0
        var horizontalTransitions = 0
        var totalSamples = 0

        for (y in startY until endY step 2) {
            var previousBrightness = -1
            for (x in startX until endX step 2) {
                val pixel = bitmap.getPixel(x, y)
                val red = (pixel shr 16) and 0xFF
                val green = (pixel shr 8) and 0xFF
                val blue = pixel and 0xFF
                val brightness = (0.299 * red + 0.587 * green + 0.114 * blue).toInt()

                if (brightness > 170) brightPixels++
                if (previousBrightness >= 0 && abs(brightness - previousBrightness) > 35) {
                    horizontalTransitions++
                }
                previousBrightness = brightness
                totalSamples++
            }
        }

        val detail = if (totalSamples > 0) {
            horizontalTransitions.toDouble() / totalSamples * 100.0
        } else {
            0.0
        }

        val readable = brightPixels >= 8 && detail > 0.5
        val message = if (readable) {
            "Price-scale visual details detected"
        } else {
            "Insufficient price-scale visual details"
        }

        return ScaleResult(
            isReadable = readable,
            averageVerticalDetail = detail,
            message = message
        )
    }

    /**
     * Step 2 Full Calibration:
     * Combines pixel contrast check + Live-Edge Guard + OLS Linear Ruler (R^2 >= 0.995).
     */
    fun calibrate(
        bitmap: Bitmap,
        ocrResult: PriceAxisOCR.OCRResult
    ): ScaleResult {
        val visualCheck = analyze(bitmap)
        if (!visualCheck.isReadable) {
            return visualCheck
        }

        val liveEdge = checkLiveEdge(ocrResult.metadata)
        if (!liveEdge.isAtLiveEdge) {
            return ScaleResult(
                isReadable = false,
                averageVerticalDetail = visualCheck.averageVerticalDetail,
                message = liveEdge.reason,
                ruler = null,
                liveEdge = liveEdge
            )
        }

        val ruler = fitLinearRuler(ocrResult.labels)
        if (ruler == null || !ruler.isValid) {
            val r2Text = ruler?.let { String.format("%.4f", it.rSquared) } ?: "N/A"
            return ScaleResult(
                isReadable = false,
                averageVerticalDetail = visualCheck.averageVerticalDetail,
                message = "Price scale linearity failed (R2=$r2Text < 0.995)",
                ruler = ruler,
                liveEdge = liveEdge
            )
        }

        val r2Formatted = String.format("%.4f", ruler.rSquared)
        return ScaleResult(
            isReadable = true,
            averageVerticalDetail = visualCheck.averageVerticalDetail,
            message = "Scale calibrated (R2=$r2Formatted, ${ruler.decimals}dp)",
            ruler = ruler,
            liveEdge = liveEdge
        )
    }

    private fun checkLiveEdge(
        metadata: PriceAxisOCR.ChartMetadata
    ): LiveEdgeStatus {
        val hasCountdown = metadata.countdownSeconds != null && metadata.countdownSeconds > 0
        val hasTimeframe = metadata.timeframeSeconds != null && metadata.timeframeSeconds > 0

        if (!hasCountdown) {
            return LiveEdgeStatus(
                isAtLiveEdge = false,
                hasCountdownTimer = false,
                hasTimeframe = hasTimeframe,
                reason = "Live-Edge Guard: Countdown timer (00:XX) not visible (historical scroll?)"
            )
        }

        return LiveEdgeStatus(
            isAtLiveEdge = true,
            hasCountdownTimer = true,
            hasTimeframe = hasTimeframe,
            reason = "Live edge confirmed (${metadata.countdown ?: "active"})"
        )
    }

    private fun fitLinearRuler(
        labels: List<PriceAxisOCR.PriceLabel>
    ): LinearRuler? {
        if (labels.size < 2) return null

        var working = labels.sortedBy { it.centerY }
        var bestFit = computeOls(working) ?: return null

        // If R^2 < 0.995 and we have >= 4 labels, drop the single worst outlier and re-fit once
        if (bestFit.rSquared < 0.995 && working.size >= 4) {
            val worstIdx = working.indices.maxByOrNull { idx ->
                val predicted = bestFit.slopePricePerPixel * working[idx].centerY + bestFit.interceptPrice
                abs(working[idx].price - predicted)
            }
            if (worstIdx != null) {
                working = working.filterIndexed { index, _ -> index != worstIdx }
                computeOls(working)?.let { bestFit = it }
            }
        }

        return bestFit
    }

    private fun computeOls(
        labels: List<PriceAxisOCR.PriceLabel>
    ): LinearRuler? {
        val n = labels.size
        if (n < 2) return null

        var sumX = 0.0
        var sumY = 0.0
        for (l in labels) {
            sumX += l.centerY.toDouble()
            sumY += l.price
        }
        val meanX = sumX / n
        val meanY = sumY / n

        var sXX = 0.0
        var sXY = 0.0
        var sYY = 0.0
        for (l in labels) {
            val dx = l.centerY.toDouble() - meanX
            val dy = l.price - meanY
            sXX += dx * dx
            sXY += dx * dy
            sYY += dy * dy
        }

        if (abs(sXX) < 1e-9 || abs(sYY) < 1e-12) return null

        val slope = sXY / sXX
        // On charts, Y increases downward while price decreases downward -> slope must be negative
        if (slope >= 0.0) return null

        val intercept = meanY - slope * meanX

        var ssRes = 0.0
        for (l in labels) {
            val pred = slope * l.centerY.toDouble() + intercept
            val err = l.price - pred
            ssRes += err * err
        }

        val rSquared = (1.0 - (ssRes / sYY)).coerceIn(0.0, 1.0)
        val decimals = labels.maxOfOrNull { label ->
            val clean = label.text.replace(",", ".").trim()
            val dotIdx = clean.indexOf('.')
            if (dotIdx >= 0) clean.length - dotIdx - 1 else 0
        } ?: 2

        return LinearRuler(
            slopePricePerPixel = slope,
            interceptPrice = intercept,
            rSquared = rSquared,
            minPrice = labels.last().price,
            maxPrice = labels.first().price,
            decimals = decimals.coerceIn(0, 8),
            isValid = rSquared >= 0.995
        )
    }

    private fun failed(message: String): ScaleResult {
        return ScaleResult(
            isReadable = false,
            averageVerticalDetail = 0.0,
            message = message
        )
    }
}
