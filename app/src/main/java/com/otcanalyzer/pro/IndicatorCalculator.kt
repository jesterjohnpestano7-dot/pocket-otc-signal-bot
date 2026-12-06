package com.otcanalyzer.pro

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

object IndicatorCalculator {

    fun calculate(candles: List<CandleBar>): IndicatorSnapshot? {
        if (candles.size < 22) return null

        val closes = candles.map { it.close }
        val lastClose = closes.last()

        val ema20Series = computeEmaSeries(closes, 20)
        val ema50Series = computeEmaSeries(closes, minOf(50, closes.size))
        val ema20 = ema20Series.last()
        val prevEma20 = if (ema20Series.size >= 2) ema20Series[ema20Series.size - 2] else ema20
        val ema50 = ema50Series.last()

        val (rsi14, prevRsi14) = computeRsiPair(closes, 14)
        val atr14 = computeAtr(candles, 14)
        val (bbUpper, bbMiddle, bbLower, bbWidthPct) = computeBollingerBands(closes, 20, 2.0)

        val (nearestSupport, nearestResistance) = detectSupportResistance(candles, atr14, lastClose)

        return IndicatorSnapshot(
            candleCount = candles.size,
            lastClose = lastClose,
            ema20 = ema20,
            ema50 = ema50,
            prevEma20 = prevEma20,
            rsi14 = rsi14,
            prevRsi14 = prevRsi14,
            atr14 = atr14,
            bbUpper = bbUpper,
            bbMiddle = bbMiddle,
            bbLower = bbLower,
            bbWidthPercent = bbWidthPct,
            nearestSupport = nearestSupport,
            nearestResistance = nearestResistance
        )
    }

    private fun computeEmaSeries(values: List<Double>, period: Int): List<Double> {
        if (values.isEmpty()) return emptyList()
        val p = period.coerceAtLeast(1)
        val k = 2.0 / (p + 1.0)
        val result = ArrayList<Double>(values.size)

        var ema = values.take(minOf(p, values.size)).average()
        for (i in values.indices) {
            ema = if (i < p) {
                values.take(i + 1).average()
            } else {
                values[i] * k + ema * (1.0 - k)
            }
            result.add(ema)
        }
        return result
    }

    private fun computeRsiPair(closes: List<Double>, period: Int): Pair<Double, Double> {
        if (closes.size <= period + 1) return 50.0 to 50.0

        var avgGain = 0.0
        var avgLoss = 0.0
        for (i in 1..period) {
            val change = closes[i] - closes[i - 1]
            if (change > 0) avgGain += change else avgLoss += abs(change)
        }
        avgGain /= period
        avgLoss /= period

        var prevRsi = toRsi(avgGain, avgLoss)
        var currRsi = prevRsi

        for (i in (period + 1) until closes.size) {
            prevRsi = currRsi
            val change = closes[i] - closes[i - 1]
            val gain = if (change > 0) change else 0.0
            val loss = if (change < 0) abs(change) else 0.0

            avgGain = (avgGain * (period - 1) + gain) / period
            avgLoss = (avgLoss * (period - 1) + loss) / period
            currRsi = toRsi(avgGain, avgLoss)
        }
        return currRsi to prevRsi
    }

    private fun toRsi(avgGain: Double, avgLoss: Double): Double {
        if (avgLoss <= 1e-12) return if (avgGain <= 1e-12) 50.0 else 100.0
        val rs = avgGain / avgLoss
        return (100.0 - (100.0 / (1.0 + rs))).coerceIn(0.0, 100.0)
    }

    private fun computeAtr(candles: List<CandleBar>, period: Int): Double {
        if (candles.size < 2) return candles.firstOrNull()?.totalRange ?: 0.0

        val trList = ArrayList<Double>(candles.size - 1)
        for (i in 1 until candles.size) {
            val curr = candles[i]
            val prevClose = candles[i - 1].close
            val tr = max(
                curr.high - curr.low,
                max(abs(curr.high - prevClose), abs(curr.low - prevClose))
            )
            trList.add(tr)
        }

        val p = minOf(period, trList.size)
        var atr = trList.take(p).average()
        for (i in p until trList.size) {
            atr = (atr * (p - 1) + trList[i]) / p
        }
        return atr
    }

    private data class BbResult(
        val upper: Double,
        val middle: Double,
        val lower: Double,
        val widthPercent: Double
    )

    private fun computeBollingerBands(
        closes: List<Double>,
        period: Int,
        stdDevMult: Double
    ): BbResult {
        val window = closes.takeLast(minOf(period, closes.size))
        val middle = window.average()
        val variance = window.sumOf { (it - middle) * (it - middle) } / window.size
        val stdDev = sqrt(variance)

        val upper = middle + stdDevMult * stdDev
        val lower = middle - stdDevMult * stdDev
        val widthPct = if (middle > 0.0) ((upper - lower) / middle) * 100.0 else 0.0

        return BbResult(upper, middle, lower, widthPct)
    }

    private fun detectSupportResistance(
        candles: List<CandleBar>,
        atr: Double,
        lastClose: Double
    ): Pair<SupportResistanceLevel?, SupportResistanceLevel?> {
        if (candles.size < 10) return null to null

        val tolerance = max(atr * 0.35, lastClose * 0.00015)
        val swingHighs = mutableListOf<Pair<Int, Double>>()
        val swingLows = mutableListOf<Pair<Int, Double>>()

        // Detect 2-bar pivot highs and pivot lows (excluding the live unclosed last bar)
        for (i in 2 until candles.size - 2) {
            val c = candles[i]
            if (c.high >= candles[i - 1].high && c.high >= candles[i - 2].high &&
                c.high >= candles[i + 1].high && c.high >= candles[i + 2].high
            ) {
                swingHighs.add(i to c.high)
            }
            if (c.low <= candles[i - 1].low && c.low <= candles[i - 2].low &&
                c.low <= candles[i + 1].low && c.low <= candles[i + 2].low
            ) {
                swingLows.add(i to c.low)
            }
        }

        val resistanceLevels = clusterLevels(swingHighs, isResistance = true, tolerance = tolerance)
        val supportLevels = clusterLevels(swingLows, isResistance = false, tolerance = tolerance)

        val nearestResistance = resistanceLevels
            .filter { it.price >= lastClose - tolerance * 0.5 }
            .minByOrNull { abs(it.price - lastClose) }

        val nearestSupport = supportLevels
            .filter { it.price <= lastClose + tolerance * 0.5 }
            .minByOrNull { abs(lastClose - it.price) }

        return nearestSupport to nearestResistance
    }

    private fun clusterLevels(
        pivots: List<Pair<Int, Double>>,
        isResistance: Boolean,
        tolerance: Double
    ): List<SupportResistanceLevel> {
        val levels = mutableListOf<SupportResistanceLevel>()
        for ((idx, price) in pivots) {
            val matchIdx = levels.indexOfFirst { abs(it.price - price) <= tolerance }
            if (matchIdx >= 0) {
                val existing = levels[matchIdx]
                val newCount = existing.touchCount + 1
                val avgPrice = (existing.price * existing.touchCount + price) / newCount
                levels[matchIdx] = SupportResistanceLevel(
                    price = avgPrice,
                    isResistance = isResistance,
                    touchCount = newCount,
                    lastTouchIndex = max(existing.lastTouchIndex, idx)
                )
            } else {
                levels.add(
                    SupportResistanceLevel(
                        price = price,
                        isResistance = isResistance,
                        touchCount = 1,
                        lastTouchIndex = idx
                    )
                )
            }
        }
        return levels
    }
}
