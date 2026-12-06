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
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    private val PAIR_REGEX = Regex("\\b([A-Z]{2,5})\\s*[/\\-]\\s*([A-Z]{2,5})\\b")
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
        if (bitmap.isRecycled || bitmap.width < 100 || bitmap.height < 100) {
            onComplete(OCRResult(labels = emptyList(), message = "Image too small"))
            return
        }

        val width = bitmap.width
        val height = bitmap.height
        val image = InputImage.fromBitmap(bitmap, 0)

        recognizer.process(image)
            .addOnSuccessListener { visionText ->
                onComplete(parseVisionText(visionText, width, height))
            }
            .addOnFailureListener {
                onComplete(OCRResult(labels = emptyList(), message = "OCR recognition failed"))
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
                if (cy <= topBarMaxY && cx <= topLeftMaxX) topLeftCandidates.add(bounds to text)
                if (cy <= topBarMaxY) topBarCandidates.add(bounds to text)
                if (cx >= rightPanelMinX) rightPanelCandidates.add(bounds to text)
                if (cy > topBarMaxY && cx < rightPanelMinX) chartTimerCandidates.add(bounds to text)
            }
        }

        val validatedLabels = filterConsistentPriceLabels(rawPriceLabels.sortedBy { it.centerY })
        val priceScale = computePriceScale(validatedLabels)
        val (asset, isOtc) = extractAssetAndOtc(topLeftCandidates)
        val (timeframe, timeframeSec) = extractTimeframe(topBarCandidates)
        val (expiry, expirySec) = extractExpiry(rightPanelCandidates, topBarCandidates)
        val (countdown, countdownSec) = extractCountdown(chartTimerCandidates, rightPanelCandidates, expiry)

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
        if (asset != null) summaryParts.add(if (isOtc) "$asset OTC" else asset)
        if (timeframe != null) summaryParts.add(timeframe)
        summaryParts.add("Prices: ${validatedLabels.size}")

        val message = if (validatedLabels.isNotEmpty() || asset != null) {
            summaryParts.joinToString(" | ")
        } else {
            "No chart elements recognized"
        }

        return OCRResult(labels = validatedLabels, message = message, metadata = metadata)
    }

    private fun parsePriceLine(rawText: String, bounds: Rect): PriceLabel? {
        val normalized = rawText
            .trim()
            .replace(" ", "")
            .replace(",", ".")
            .replace("O", "0")
            .replace("o", "0")
            .replace("l", "1")
            .replace("I", "1")
            .replace("S", "5")
            .replace("s", "5")
            .replace("B", "8")

        val match = Regex("^(\\d{1,7}(?:\\.\\d{1,8})?)$").matchEntire(normalized)
            ?: return null

        val price = match.value.toDoubleOrNull() ?: return null
        if (price <= 0.0) return null

        return PriceLabel(
            text = rawText,
            price = price,
            centerY = bounds.centerY(),
            bounds = Rect(bounds)
        )
    }

    private fun filterConsistentPriceLabels(sortedByY: List<PriceLabel>): List<PriceLabel> {
        if (sortedByY.size <= 2) return sortedByY

        val deduped = mutableListOf<PriceLabel>()
        for (label in sortedByY) {
            val prev = deduped.lastOrNull()
            if (prev == null || abs(label.centerY - prev.centerY) > 8) {
                deduped.add(label)
            }
        }

        if (deduped.size <= 2) return deduped

        val monotonic = mutableListOf<PriceLabel>()
        for (candidate in deduped) {
            if (monotonic.isEmpty()) {
                monotonic.add(candidate)
            } else if (candidate.price < monotonic.last().price) {
                monotonic.add(candidate)
            }
        }

        if (monotonic.size >= 3) {
            val slopes = mutableListOf<Double>()
            for (i in 0 until monotonic.size - 1) {
                val dy = (monotonic[i + 1].centerY - monotonic[i].centerY).toDouble()
                val dp = monotonic[i].price - monotonic[i + 1].price
                if (dy > 0 && dp > 0) slopes.add(dy / dp)
            }
            if (slopes.isNotEmpty()) {
                val medianSlope = slopes.sorted()[slopes.size / 2]
                val filtered = mutableListOf(monotonic.first())
                for (i in 1 until monotonic.size) {
                    val prev = filtered.last()
                    val curr = monotonic[i]
                    val dy = (curr.centerY - prev.centerY).toDouble()
                    val dp = prev.price - curr.price
                    val slope = if (dp > 0) dy / dp else 0.0
                    if (slope in (medianSlope * 0.65)..(medianSlope * 1.35)) {
                        filtered.add(curr)
                    }
                }
                if (filtered.size >= 2) return filtered
            }
        }

        return monotonic
    }

    private fun computePriceScale(labels: List<PriceLabel>): PriceScale? {
        if (labels.size < 2) return null

        val top = labels.first()
        val bottom = labels.last()
        val totalDeltaY = (bottom.centerY - top.centerY).toDouble()
        val totalDeltaPrice = top.price - bottom.price

        if (totalDeltaY <= 0.0 || totalDeltaPrice <= 0.0) return null

        val pixelsPerUnit = totalDeltaY / totalDeltaPrice
        val decimals = labels.maxOfOrNull { label ->
            val clean = label.text.replace(",", ".").trim()
            val dotIdx = clean.indexOf('.')
            if (dotIdx >= 0) clean.length - dotIdx - 1 else 0
        } ?: 2

        val diffs = mutableListOf<Double>()
        for (i in 0 until labels.size - 1) {
            val diff = labels[i].price - labels[i + 1].price
            if (diff > 0) diffs.add(diff)
        }
        val medianTick = if (diffs.isNotEmpty()) {
            diffs.sorted()[diffs.size / 2]
        } else {
            totalDeltaPrice / max(1, labels.size - 1)
        }

        return PriceScale(
            minPrice = bottom.price,
            maxPrice = top.price,
            decimals = decimals.coerceIn(0, 8),
            tickStep = medianTick,
            pixelsPerPriceUnit = pixelsPerUnit
        )
    }
    private fun extractAssetAndOtc(
        topLeftCandidates: List<Pair<Rect, String>>
    ): Pair<String?, Boolean> {
        var detectedAsset: String? = null
        var isOtc = false

        val sorted = topLeftCandidates.sortedWith(
            compareBy({ it.first.top }, { it.first.left })
        )

        for ((_, raw) in sorted) {
            val upper = raw.uppercase(Locale.US)
            if (OTC_REGEX.containsMatchIn(upper)) isOtc = true

            if (detectedAsset == null) {
                val pairMatch = PAIR_REGEX.find(upper)
                if (pairMatch != null) {
                    val base = pairMatch.groupValues[1]
                    val quote = pairMatch.groupValues[2]
                    if (base != "OTC" && quote != "OTC") {
                        detectedAsset = "$base/$quote"
                    }
                } else {
                    val compactMatch = COMPACT_FX_REGEX.find(upper)
                    if (compactMatch != null) {
                        val sym = compactMatch.groupValues[1]
                        detectedAsset = "${sym.substring(0, 3)}/${sym.substring(3)}"
                    }
                }
            }
        }

        if (detectedAsset == null) {
            val singleTickerRegex = Regex(
                "\\b(GOLD|SILVER|OIL|BRENT|US30|US100|US500|NAS100|SPX500|GER30|UK100|AAPL|TSLA|AMZN|MSFT|NVDA|GOOGL|META|NFLX)\\b"
            )
            for ((_, raw) in sorted) {
                val match = singleTickerRegex.find(raw.uppercase(Locale.US))
                if (match != null) {
                    detectedAsset = match.groupValues[1]
                    break
                }
            }
        }

        return detectedAsset to isOtc
    }

    private fun extractTimeframe(
        topBarCandidates: List<Pair<Rect, String>>
    ): Pair<String?, Int?> {
        for ((_, raw) in topBarCandidates) {
            val cleaned = raw.trim().replace(" ", "").uppercase(Locale.US)
            val match = TIMEFRAME_REGEX.matchEntire(cleaned) ?: continue

            val prefixUnit = match.groupValues[1]
            val prefixNum = match.groupValues[2].toIntOrNull()
            val suffixNum = match.groupValues[3].toIntOrNull()
            val suffixUnit = match.groupValues[4]

            val (num, unit) = if (prefixUnit.isNotEmpty() && prefixNum != null) {
                prefixNum to prefixUnit
            } else if (suffixNum != null && suffixUnit.isNotEmpty()) {
                suffixNum to suffixUnit.first().toString()
            } else {
                continue
            }

            val seconds = when (unit) {
                "S" -> num
                "M" -> num * 60
                "H" -> num * 3600
                "D" -> num * 86400
                else -> null
            }

            if (seconds != null && seconds > 0) {
                return "$unit$num" to seconds
            }
        }
        return null to null
    }

    private fun extractExpiry(
        rightPanelCandidates: List<Pair<Rect, String>>,
        topBarCandidates: List<Pair<Rect, String>>
    ): Pair<String?, Int?> {
        val sortedRight = rightPanelCandidates.sortedBy { it.first.top }

        for ((_, raw) in sortedRight) {
            HMS_TIMER_REGEX.find(raw)?.let { match ->
                val h = match.groupValues[1].toIntOrNull() ?: 0
                val m = match.groupValues[2].toIntOrNull() ?: 0
                val s = match.groupValues[3].toIntOrNull() ?: 0
                val totalSec = h * 3600 + m * 60 + s
                if (totalSec in 5..86400) return match.value to totalSec
            }
        }

        for ((_, raw) in sortedRight) {
            MS_TIMER_REGEX.find(raw)?.let { match ->
                val m = match.groupValues[1].toIntOrNull() ?: 0
                val s = match.groupValues[2].toIntOrNull() ?: 0
                val totalSec = m * 60 + s
                if (totalSec in 5..3600) return match.value to totalSec
            }
        }

        for ((_, raw) in topBarCandidates) {
            HMS_TIMER_REGEX.find(raw)?.let { match ->
                val h = match.groupValues[1].toIntOrNull() ?: 0
                val m = match.groupValues[2].toIntOrNull() ?: 0
                val s = match.groupValues[3].toIntOrNull() ?: 0
                val totalSec = h * 3600 + m * 60 + s
                if (totalSec in 5..86400) return match.value to totalSec
            }
        }

        return null to null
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
                    if (totalSec in 1..3599) return value to totalSec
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
                    if (totalSec in 1..3599) return value to totalSec
                }
            }
        }

        return null to null
    }
}

