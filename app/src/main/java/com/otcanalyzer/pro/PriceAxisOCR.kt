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
import kotlin.math.roundToInt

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
        val payoutPercent: Int? = null,
        val tradeAmount: Double? = null,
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

    private val KNOWN_CURRENCY_CODES = setOf(
        "AED", "AMD", "ARS", "AUD", "AZN", "BDT", "BHD", "BND", "BOB", "BRL",
        "BYN", "CAD", "CHF", "CLP", "CNH", "CNY", "COP", "CRC", "CZK", "DKK",
        "DOP", "DZD", "EGP", "ETB", "EUR", "GBP", "GEL", "GHS", "GTQ", "HKD",
        "HNL", "HUF", "IDR", "ILS", "INR", "IQD", "IRR", "ISK", "JMD", "JOD",
        "JPY", "KES", "KGS", "KHR", "KRW", "KWD", "KZT", "LAK", "LBP", "LKR",
        "MAD", "MDL", "MKD", "MMK", "MNT", "MUR", "MXN", "MYR", "MZN", "NGN",
        "NIO", "NOK", "NPR", "NZD", "OMR", "PAB", "PEN", "PHP", "PKR", "PLN",
        "PYG", "QAR", "RON", "RSD", "RUB", "RWF", "SAR", "SEK", "SGD", "SYP",
        "THB", "TJS", "TMT", "TND", "TRY", "TTD", "TWD", "TZS", "UAH", "UGX",
        "USD", "UYU", "UZS", "VES", "VND", "XAF", "XAG", "XAU", "XOF", "YER",
        "ZAR", "ZMW", "BTC", "ETH", "LTC", "XRP", "SOL"
    )

    private val PAIR_REGEX = Regex("\\b([A-Z]{3,4})\\s*[/\\-]\\s*([A-Z]{3,4})\\b")
    private val COMPACT_FX_REGEX = Regex(
        "\\b(EURUSD|GBPUSD|USDJPY|AUDUSD|USDCAD|USDCHF|NZDUSD|EURJPY|GBPJPY|EURGBP|AUDJPY|EURAUD|AUDCAD|AUDCHF|CADJPY|CHFJPY|EURCAD|EURCHF|EURNZD|GBPAUD|GBPCAD|GBPCHF|GBPNZD|NZDCAD|NZDCHF|NZDJPY|USDCOP|USDVND|USDPHP|USDBRL|USDINR|USDMXN|USDIDR|USDTHB|USDBDT|MADUSD|KESUSD|BHDCNY|QARCNY|YERUSD|BTCUSD|ETHUSD|LTCUSD|XRPUSD|SOLUSD|XAUUSD|XAGUSD)\\b"
    )
    private val SINGLE_TICKER_REGEX = Regex(
        "\\b(CRYPTO\\s*IDX|BITCOIN|ETHEREUM|CARDANO|SOLANA|RIPPLE|LITECOIN|DOGECOIN|POLKADOT|AVALANCHE|CHAINLINK|TONCOIN|TRON|POLYGON|GOLD|SILVER|OIL|BRENT|WTI|US30|US100|US500|NAS100|SPX500|GER30|GER40|UK100|JPN225|AAPL|TSLA|AMZN|MSFT|NVDA|GOOGL|META|NFLX|INTC|AMD|BA|JPM|V|MA)\\b"
    )
    private val OTC_REGEX = Regex("(?:\\bOTC\\b|_OTC\\b|\\(OTC\\))", RegexOption.IGNORE_CASE)
    private val TIMEFRAME_REGEX = Regex(
        "\\b(?:([SMHD])\\s*(\\d{1,2})|(\\d{1,2})\\s*(SEC|MIN|HR|S|M|H))\\b",
        RegexOption.IGNORE_CASE
    )
    private val HMS_TIMER_REGEX = Regex("(?<!\\d)(\\d{1,2}):(\\d{2}):(\\d{2})(?!\\d)")
    private val MS_TIMER_REGEX = Regex("(?<!\\d)(\\d{1,2}):(\\d{2})")
    private val PAYOUT_REGEX = Regex("\\b(\\d{2,3})\\s*%")
    private val AMOUNT_REGEX = Regex("^\\$?\\s*(\\d{1,6}(?:\\.\\d{1,2})?)\\s*$")
    fun analyze(
        bitmap: Bitmap,
        onComplete: (OCRResult) -> Unit
    ) {
        if (bitmap.isRecycled || bitmap.width < 100 || bitmap.height < 100) {
            onComplete(OCRResult(labels = emptyList(), message = "Image too small"))
            return
        }

        val origWidth = bitmap.width
        val origHeight = bitmap.height

        val maxDim = max(origWidth, origHeight)
        val scaleFactor = if (maxDim < 720) 2 else 1
        val processBitmap = if (scaleFactor > 1) {
            Bitmap.createScaledBitmap(
                bitmap,
                origWidth * scaleFactor,
                origHeight * scaleFactor,
                true
            )
        } else {
            bitmap
        }

        val image = InputImage.fromBitmap(processBitmap, 0)

        recognizer.process(image)
            .addOnSuccessListener { visionText ->
                if (processBitmap !== bitmap && !processBitmap.isRecycled) {
                    processBitmap.recycle()
                }
                onComplete(parseVisionText(visionText, origWidth, origHeight, scaleFactor))
            }
            .addOnFailureListener {
                if (processBitmap !== bitmap && !processBitmap.isRecycled) {
                    processBitmap.recycle()
                }
                onComplete(OCRResult(labels = emptyList(), message = "OCR recognition failed"))
            }
    }

    private fun parseVisionText(
        visionText: Text,
        screenWidth: Int,
        screenHeight: Int,
        scaleFactor: Int
    ): OCRResult {
        val rawPriceLabels = mutableListOf<PriceLabel>()
        val topLeftCandidates = mutableListOf<Pair<Rect, String>>()
        val topBarCandidates = mutableListOf<Pair<Rect, String>>()
        val tradePanelCandidates = mutableListOf<Pair<Rect, String>>()
        val chartTimerCandidates = mutableListOf<Pair<Rect, String>>()

        val isLandscape = screenWidth > screenHeight

        val priceAxisMinX = if (isLandscape) (screenWidth * 0.58).toInt() else (screenWidth * 0.78).toInt()
        val priceAxisMaxX = if (isLandscape) (screenWidth * 0.70).toInt() else screenWidth
        val priceAxisMinY = if (isLandscape) (screenHeight * 0.16).toInt() else (screenHeight * 0.12).toInt()
        val priceAxisMaxY = if (isLandscape) (screenHeight * 0.88).toInt() else (screenHeight * 0.66).toInt()

        val topBarMaxY = if (isLandscape) (screenHeight * 0.36).toInt() else (screenHeight * 0.22).toInt()
        val topLeftMaxX = if (isLandscape) (screenWidth * 0.45).toInt() else (screenWidth * 0.65).toInt()

        for (block in visionText.textBlocks) {
            for (line in block.lines) {
                val rawBounds = line.boundingBox ?: continue
                val text = line.text.trim()
                if (text.isEmpty()) continue

                val bounds = if (scaleFactor > 1) {
                    Rect(
                        (rawBounds.left.toFloat() / scaleFactor).roundToInt(),
                        (rawBounds.top.toFloat() / scaleFactor).roundToInt(),
                        (rawBounds.right.toFloat() / scaleFactor).roundToInt(),
                        (rawBounds.bottom.toFloat() / scaleFactor).roundToInt()
                    )
                } else {
                    Rect(rawBounds)
                }

                val cx = bounds.centerX()
                val cy = bounds.centerY()

                if (cx in priceAxisMinX..priceAxisMaxX && cy in priceAxisMinY..priceAxisMaxY) {
                    parsePriceLine(text, bounds)?.let { rawPriceLabels.add(it) }
                }
                if (cy <= topBarMaxY && cx <= topLeftMaxX) {
                    topLeftCandidates.add(bounds to text)
                }
                if (cy <= topBarMaxY) {
                    topBarCandidates.add(bounds to text)
                }

                val inTradePanel = if (isLandscape) {
                    cx >= (screenWidth * 0.68).toInt()
                } else {
                    cy >= (screenHeight * 0.68).toInt()
                }
                if (inTradePanel) {
                    tradePanelCandidates.add(bounds to text)
                }

                val inLivePriceBadgeZone = if (isLandscape) {
                    cx in (screenWidth * 0.36).toInt()..(screenWidth * 0.70).toInt() &&
                        cy in (screenHeight * 0.16).toInt()..(screenHeight * 0.86).toInt()
                } else {
                    cx in (screenWidth * 0.48).toInt()..(screenWidth * 0.92).toInt() &&
                        cy in (screenHeight * 0.14).toInt()..(screenHeight * 0.67).toInt()
                }
                if (inLivePriceBadgeZone) {
                    chartTimerCandidates.add(bounds to text)
                }
            }
        }
        val validatedLabels = filterConsistentPriceLabels(
            rawPriceLabels.sortedBy { it.centerY },
            screenHeight
        )
        val priceScale = computePriceScale(validatedLabels)
        val (asset, isOtc) = extractAssetAndOtc(topLeftCandidates)
        val (timeframe, timeframeSec) = extractTimeframe(topBarCandidates, chartTimerCandidates)
        val (expiry, expirySec) = extractExpiry(tradePanelCandidates, topBarCandidates)
        val payoutPct = extractPayoutPercent(tradePanelCandidates)
        val amountVal = extractTradeAmount(tradePanelCandidates)
        val (countdown, countdownSec) = extractCountdown(
            chartTimerCandidates = chartTimerCandidates,
            detectedExpiry = expiry,
            timeframeSeconds = timeframeSec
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
            payoutPercent = payoutPct,
            tradeAmount = amountVal,
            priceScale = priceScale
        )

        val summaryParts = mutableListOf<String>()
        if (asset != null) summaryParts.add(if (isOtc) "$asset OTC" else asset)
        if (timeframe != null) summaryParts.add(timeframe)
        if (countdown != null) summaryParts.add("CD:$countdown")
        if (payoutPct != null) summaryParts.add("${payoutPct}%")
        if (amountVal != null) summaryParts.add("$${amountVal.toInt()}")
        summaryParts.add("Prices:${validatedLabels.size}")

        val message = if (validatedLabels.isNotEmpty() || asset != null || countdown != null) {
            summaryParts.joinToString(" | ")
        } else {
            "No chart elements recognized"
        }

        return OCRResult(labels = validatedLabels, message = message, metadata = metadata)
    }

    private fun extractPayoutPercent(tradePanelCandidates: List<Pair<Rect, String>>): Int? {
        for ((_, raw) in tradePanelCandidates) {
            val match = PAYOUT_REGEX.find(raw) ?: continue
            val pct = match.groupValues[1].toIntOrNull() ?: continue
            if (pct in 20..120) return pct
        }
        return null
    }

    private fun extractTradeAmount(tradePanelCandidates: List<Pair<Rect, String>>): Double? {
        val sorted = tradePanelCandidates.sortedWith(compareBy({ it.first.top }, { it.first.left }))
        for ((_, raw) in sorted) {
            if (raw.contains(":") || raw.contains("%")) continue
                val cleaned = raw.trim().uppercase(Locale.US)
                val match = TIMEFRAME_REGEX.find(cleaned) ?: continue
            val value = match.groupValues[1].toDoubleOrNull() ?: continue
            if (value in 1.0..50000.0) return value
        }
        return null
    }

    private fun parsePriceLine(rawText: String, bounds: Rect): PriceLabel? {
        if (rawText.contains("%") || rawText.contains("$") || rawText.contains(":")) return null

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
        if (price < 2.0 && !normalized.contains(".")) return null
        if (price <= 0.0) return null

        return PriceLabel(
            text = normalized,
            price = price,
            centerY = bounds.centerY(),
            bounds = Rect(bounds)
        )
    }

    private fun countDecimals(priceText: String): Int {
        val dotIdx = priceText.indexOf('.')
        return if (dotIdx >= 0) priceText.length - dotIdx - 1 else 0
    }
    private fun filterConsistentPriceLabels(
        sortedByY: List<PriceLabel>,
        screenHeight: Int
    ): List<PriceLabel> {
        if (sortedByY.isEmpty()) return emptyList()

        val decimalCounts = sortedByY.groupingBy { countDecimals(it.text) }.eachCount()
        val dominantDecimals = decimalCounts.maxByOrNull { it.value }?.key ?: 5
        val samePrecision = sortedByY.filter { abs(countDecimals(it.text) - dominantDecimals) <= 1 }
        val pool = if (samePrecision.size >= 2) samePrecision else sortedByY

        if (pool.size <= 2) return pool

        val minGapPx = max(6, (screenHeight * 0.012f).roundToInt())
        val deduped = mutableListOf<PriceLabel>()
        for (label in pool) {
            val prev = deduped.lastOrNull()
            if (prev == null || abs(label.centerY - prev.centerY) > minGapPx) {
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
                    if (slope in (medianSlope * 0.70)..(medianSlope * 1.30)) {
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

        val meanY = labels.map { it.centerY.toDouble() }.average()
        val meanP = labels.map { it.price }.average()
        var num = 0.0
        var den = 0.0
        for (lbl in labels) {
            val dp = lbl.price - meanP
            val dy = lbl.centerY - meanY
            num += dp * (-dy)
            den += dp * dp
        }
        val pixelsPerUnit = if (den > 0.0 && num > 0.0) {
            num / den
        } else {
            totalDeltaY / totalDeltaPrice
        }

        val decimals = labels.maxOfOrNull { countDecimals(it.text) } ?: 5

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
    private fun normalizeCurrencyCode(rawCode: String): String? {
        if (rawCode in KNOWN_CURRENCY_CODES) return rawCode
        if (rawCode.length == 4) {
            val trimmedLeft = rawCode.substring(1)
            if (trimmedLeft in KNOWN_CURRENCY_CODES) return trimmedLeft
            val trimmedRight = rawCode.substring(0, 3)
            if (trimmedRight in KNOWN_CURRENCY_CODES) return trimmedRight
        }
        return null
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
                    val cleanBase = normalizeCurrencyCode(pairMatch.groupValues[1])
                    val cleanQuote = normalizeCurrencyCode(pairMatch.groupValues[2])
                    if (cleanBase != null && cleanQuote != null && cleanBase != cleanQuote) {
                        detectedAsset = "$cleanBase/$cleanQuote"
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
            for ((_, raw) in sorted) {
                val match = SINGLE_TICKER_REGEX.find(raw.uppercase(Locale.US))
                if (match != null) {
                    detectedAsset = match.groupValues[1].replace(Regex("\\s+"), " ")
                    break
                }
            }
        }

        return detectedAsset to isOtc
    }

    private fun extractTimeframe(
        topBarCandidates: List<Pair<Rect, String>>,
        chartTimerCandidates: List<Pair<Rect, String>>
    ): Pair<String?, Int?> {
        val searchPools = listOf(topBarCandidates, chartTimerCandidates)
        for (pool in searchPools) {
            for ((_, raw) in pool) {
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

                if (seconds != null && seconds in 3..86400) {
                    return "$unit$num" to seconds
                }
            }
        }
        return null to null
    }

    private fun normalizeTimerDigits(raw: String): String {
        return raw
            .replace("O", "0")
            .replace("o", "0")
            .replace("S", "5")
            .replace("s", "5")
            .replace("B", "8")
            .replace("l", "1")
            .replace("I", "1")
    }

    private fun extractExpiry(
        tradePanelCandidates: List<Pair<Rect, String>>,
        topBarCandidates: List<Pair<Rect, String>>
    ): Pair<String?, Int?> {
        val sortedTrade = tradePanelCandidates.sortedBy { it.first.top }

        for ((_, raw) in sortedTrade) {
            if (raw.contains("UTC", ignoreCase = true)) continue
            val norm = normalizeTimerDigits(raw)
            HMS_TIMER_REGEX.find(norm)?.let { match ->
                val h = match.groupValues[1].toIntOrNull() ?: 0
                val m = match.groupValues[2].toIntOrNull() ?: 0
                val s = match.groupValues[3].toIntOrNull() ?: 0
                val totalSec = h * 3600 + m * 60 + s
                if (totalSec in 3..14400) return match.value to totalSec
            }
        }

        for ((_, raw) in sortedTrade) {
            if (raw.contains("UTC", ignoreCase = true)) continue
            val norm = normalizeTimerDigits(raw)
            MS_TIMER_REGEX.find(norm)?.let { match ->
                val m = match.groupValues[1].toIntOrNull() ?: 0
                val s = match.groupValues[2].toIntOrNull() ?: 0
                val totalSec = m * 60 + s
                if (totalSec in 3..3600) return match.value to totalSec
            }
        }

        for ((_, raw) in topBarCandidates) {
            if (raw.contains("UTC", ignoreCase = true)) continue
            val norm = normalizeTimerDigits(raw)
            HMS_TIMER_REGEX.find(norm)?.let { match ->
                val h = match.groupValues[1].toIntOrNull() ?: 0
                val m = match.groupValues[2].toIntOrNull() ?: 0
                val s = match.groupValues[3].toIntOrNull() ?: 0
                val totalSec = h * 3600 + m * 60 + s
                if (totalSec in 3..14400) return match.value to totalSec
            }
        }

        return null to null
    }

    private fun extractCountdown(
        chartTimerCandidates: List<Pair<Rect, String>>,
        detectedExpiry: String?,
        timeframeSeconds: Int?
    ): Pair<String?, Int?> {
        val maxAllowedSec = (timeframeSeconds ?: 3600).coerceAtLeast(3)
        val sortedChart = chartTimerCandidates.sortedByDescending { it.first.centerX() }

        for ((_, raw) in sortedChart) {
            if (raw.contains("UTC", ignoreCase = true)) continue

            val norm = normalizeTimerDigits(raw)
            MS_TIMER_REGEX.find(norm)?.let { match ->
                val value = match.value
                if (value == detectedExpiry) return@let
                val m = match.groupValues[1].toIntOrNull() ?: 0
                val s = match.groupValues[2].toIntOrNull() ?: 0
                if (m < 60 && s < 60) {
                    val totalSec = m * 60 + s
                    if (totalSec in 1..maxAllowedSec) return value to totalSec
                }
            }
        }

        return null to null
    }
}
