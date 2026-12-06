package com.otcanalyzer.pro

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

object PriceAxisOCR {

    data class PriceLabel(
        val text: String,
        val price: Double,
        val centerY: Int,
        val bounds: Rect
    )

    data class PriceScale(
        val minPrice: Double,
        val maxPrice: Double,
        val decimals: Int,
        val tickStep: Double,
        val pixelsPerPriceUnit: Double
    ) {
        fun yToPrice(y: Float, referenceLabel: PriceLabel): Double {
            if (pixelsPerPriceUnit <= 0.0) return referenceLabel.price
            val deltaY = referenceLabel.centerY - y
            return referenceLabel.price + (deltaY / pixelsPerPriceUnit)
        }

        fun priceToY(targetPrice: Double, referenceLabel: PriceLabel): Float {
            if (pixelsPerPriceUnit <= 0.0) return referenceLabel.centerY.toFloat()
            val deltaPrice = targetPrice - referenceLabel.price
            return (referenceLabel.centerY - (deltaPrice * pixelsPerPriceUnit)).toFloat()
        }
    }

    data class ChartMetadata(
        val asset: String? = null,
        val isOtc: Boolean = false,
        val timeframe: String? = null,
        val timeframeSeconds: Int? = null,
        val expiry: String? = null,
        val expirySeconds: Int? = null,
        val countdown: String? = null,
        val countdownSeconds: Int? = null,
        val priceScale: PriceScale? = null
    )

    data class OCRResult(
        val labels: List<PriceLabel>,
        val message: String,
        val metadata: ChartMetadata = ChartMetadata()
    )

    private val recognizer by lazy {
        TextRecognition.getClient(
            TextRecognizerOptions.DEFAULT_OPTIONS
        )
    }

    private val PAIR_REGEX = Regex(
        "\\b([A-Z]{2,5})\\s*[/\\-]\\s*([A-Z]{2,5})\\b"
    )
    private val COMPACT_FX_REGEX = Regex(
        "\\b(EURUSD|GBPUSD|USDJPY|AUDUSD|USDCAD|USDCHF|NZDUSD|EURJPY|GBPJPY|EURGBP|AUDJPY|EURAUD|BTCUSD|ETHUSD|XAUUSD|XAGUSD)\\b"
    )
    private val OTC_REGEX = Regex("\\bOTC\\b", RegexOption.IGNORE_CASE)

    private val TIMEFRAME_REGEX = Regex(
        "^(?:([SMHD])\\s*(\\d{1,2})|(\\d{1,2})\\s*(SEC|MIN|HR|S|M|H))$",
        RegexOption.IGNORE_CASE
    )

    private val HMS_TIMER_REGEX = Regex("\\b(\\d{1,2}):(\\d{2}):(\\d{2})\\b")
    private val MS_TIMER_REGEX = Regex("\\b(\\d{1,2}):(\\d{2})\\b")

    fun analyze(
        bitmap: Bitmap,
        onComplete: (OCRResult) -> Unit
    ) {
        if (
            bitmap.isRecycled ||
            bitmap.width < 100 ||
            bitmap.height < 100
        ) {
            onComplete(
                OCRResult(
                    labels = emptyList(),
                    message = "Image too small"
                )
            )
            return
        }

        val width = bitmap.width
        val height = bitmap.height
        val image = InputImage.fromBitmap(bitmap, 0)

        recognizer.process(image)
            .addOnSuccessListener { visionText ->
                val result = parseVisionText(visionText, width, height)
                onComplete(result)
            }
            .addOnFailureListener {
                onComplete(
                    OCRResult(
                        labels = emptyList(),
                        message = "OCR recognition failed"
                    )
                )
            }
    }

    private fun parseVisionText(
        visionText: Text,
        screenWidth: Int,
        screenHeight: Int
    ): OCRResult {
        val rawPriceLabels = mutableListOf<PriceLabel>()
        val topLeftCandidates = mutableListOf<Pair<Rect, String>>()
        val topBarCandidates = mutableListOf<Pair<Rect, String>>()
        val rightPanelCandidates = mutableListOf<Pair<Rect, String>>()
        val chartTimerCandidates = mutableListOf<Pair<Rect, String>>()

        val priceAxisMinX = (screenWidth * 0.74).toInt()
        val priceAxisMinY = (screenHeight * 0.08).toInt()
        val priceAxisMaxY = (screenHeight * 0.88).toInt()

        val topBarMaxY = (screenHeight * 0.16).toInt()
        val topLeftMaxX = (screenWidth * 0.48).toInt()
        val rightPanelMinX = (screenWidth * 0.76).toInt()

        for (block in visionText.textBlocks) {
            for (line in block.lines) {
                val bounds = line.boundingBox ?: continue
                val text = line.text.trim()
                if (text.isEmpty()) continue

                val cx = bounds.centerX()
                val cy = bounds.centerY()

                if (cx >= priceAxisMinX && cy in priceAxisMinY..priceAxisMaxY) {
                    parsePriceLine(text, bounds)?.let { rawPriceLabels.add(it) }
                }

                if (cy <= topBarMaxY && cx <= topLeftMaxX) {
                    topLeftCandidates.add(bounds to text)
                }

                if (cy <= topBarMaxY) {
                    topBarCandidates.add(bounds to text)
                }

                if (cx >= rightPanelMinX) {
                    rightPanelCandidates.add(bounds to text)
                }

                if (cy > topBarMaxY && cx < rightPanelMinX) {
                    chartTimerCandidates.add(bounds to text)
                }
            }
        }

        val sortedLabels = rawPriceLabels.sortedBy { it.centerY }
        val validatedLabels = filterConsistentPriceLabels(sortedLabels)
        val priceScale = computePriceScale(validatedLabels)

        val (asset, isOtc) = extractAssetAndOtc(topLeftCandidates)
        val (timeframe, timeframeSec) = extractTimeframe(topBarCandidates)
        val (expiry, expirySec) = extractExpiry(rightPanelCandidates, topBarCandidates)
        val (countdown, countdownSec) = extractCountdown(
            chartTimerCandidates,
            rightPanelCandidates,
            expiry
        )

        val metadata = ChartMetadata(
            asset = asset,
            isOtc = isOtc,
            timeframe = timeframe,
            timeframeSeconds = timeframeSec,
            expiry = expiry,
            expirySeconds = expirySec,
            countdown = countdown,
            countdownSeconds = countdownSec,
            priceScale = priceScale
        )

        val summaryParts = mutableListOf<String>()
        if (asset != null) {
            summaryParts.add(if (isOtc) "$asset OTC" else asset)
        }
        if (timeframe != null) {
            summaryParts.add(timeframe)
        }
        summaryParts.add("Prices: ${validatedLabels.size}")

        val message = if (validatedLabels.isNotEmpty() || asset != null) {
            summaryParts.joinToString(" | ")
        } else {
            "No chart elements recognized"
        }

        return OCRResult(
            labels = validatedLabels,
            message = message,
            metadata = metadata
        )
    }
    private fun extractCountdown(
        chartTimerCandidates: List<Pair<Rect, String>>,
        rightPanelCandidates: List<Pair<Rect, String>>,
        detectedExpiry: String?
    ): Pair<String?, Int?> {
        for ((_, raw) in chartTimerCandidates) {
            MS_TIMER_REGEX.find(raw)?.let { match ->
                val value = match.value
                if (value == detectedExpiry) return@let
                val m = match.groupValues[1].toIntOrNull() ?: 0
                val s = match.groupValues[2].toIntOrNull() ?: 0
                if (m < 60 && s < 60) {
                    val totalSec = m * 60 + s
                    if (totalSec in 1..3599) {
                        return value to totalSec
                    }
                }
            }
        }

        for ((_, raw) in rightPanelCandidates) {
            MS_TIMER_REGEX.find(raw)?.let { match ->
                val value = match.value
                if (value == detectedExpiry || (detectedExpiry != null && detectedExpiry.endsWith(value))) {
                    return@let
                }
                val m = match.groupValues[1].toIntOrNull() ?: 0
                val s = match.groupValues[2].toIntOrNull() ?: 0
                if (m < 60 && s < 60) {
                    val totalSec = m * 60 + s
                    if (totalSec in 1..3599) {
                        return value to totalSec
                    }
                }
            }
        }

        return null to null
    }
}
