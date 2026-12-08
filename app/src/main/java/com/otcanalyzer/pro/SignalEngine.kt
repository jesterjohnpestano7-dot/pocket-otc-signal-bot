package com.otcanalyzer.pro

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object SignalEngine {

    private const val MIN_CANDLES = 18
    private const val PREFERRED_EMA50_CANDLES = 35
    private const val MIN_CONFLUENCE_SCORE = 52
    private const val MIN_DIRECTION_MARGIN = 16
    private const val MIN_RECOMMENDED_PAYOUT = 80

    fun evaluate(
        candles: List<CandleBar>,
        metadata: PriceAxisOCR.ChartMetadata? = null,
        isLiveEdge: Boolean = true,
        isCleanChart: Boolean = true,
        isAutoTrigger: Boolean = false
    ): SignalDecision {
        val assetLabel = buildAssetLabel(metadata)
        val tfLabel = metadata?.timeframe ?: "M1"
        val tfSec = (metadata?.timeframeSeconds ?: 60).coerceAtLeast(5)
        val fallbackExpiry = formatExpirySeconds(tfSec)
        val calTag = if (metadata?.priceScale != null) "PRICE" else "SHAPE"

        // Rule 1: Minimum Candle History Gatekeeper
        if (candles.size < MIN_CANDLES) {
            return blocked(
                assetLabel, tfLabel, fallbackExpiry,
                "Need $MIN_CANDLES candles (${candles.size}) [$calTag]"
            )
        }

        // OHLC Geometry Sanity Validation before indicator math
        if (!hasValidOhlcGeometry(candles)) {
            return blocked(
                assetLabel, tfLabel, fallbackExpiry,
                "Invalid OHLC candle geometry [$calTag]"
            )
        }

        // Rule 2: Live-Edge & Clean-Canvas Gatekeeper
        if (!isLiveEdge) {
            return blocked(assetLabel, tfLabel, fallbackExpiry, "Not at live chart edge [$calTag]")
        }
        if (!isCleanChart) {
            return blocked(assetLabel, tfLabel, fallbackExpiry, "Overlays blocking candles [$calTag]")
        }

        // Closing-Candle Rollover Guard: if AUTO caught a tiny 1-2s newborn tick after reset, use completed bar
        val cdSec = metadata?.countdownSeconds
        val effectiveCandles = if (
            isAutoTrigger &&
            candles.size >= MIN_CANDLES + 1 &&
            cdSec != null &&
            cdSec >= (tfSec - 3) &&
            candles.last().bodyRatio < 0.25
        ) {
            candles.dropLast(1)
        } else {
            candles
        }

        val snap = IndicatorCalculator.calculate(effectiveCandles)
            ?: return blocked(assetLabel, tfLabel, fallbackExpiry, "Failed to compute indicators")

        val curr = effectiveCandles.last()
        val prev = effectiveCandles[effectiveCandles.size - 2]
        val prev2 = effectiveCandles[effectiveCandles.size - 3]

        // Rule 3: Volatility Spike Gatekeeper (> 2.5x ATR14)
        if (snap.atr14 > 0.0 && curr.totalRange > snap.atr14 * 2.5) {
            return blocked(
                assetLabel, tfLabel, fallbackExpiry,
                "Volatility spike (>2.5x ATR) [$calTag]",
                snap
            )
        }

        // Rule 4: Bollinger Squeeze / Choppy Doji Range Gatekeeper
        if (snap.atr14 <= 0.0 || snap.bbWidthPercent < 0.008) {
            return blocked(assetLabel, tfLabel, fallbackExpiry, "Flat market / BB squeeze [$calTag]", snap)
        }
        val recentFive = effectiveCandles.takeLast(5)
        val dojiCount = recentFive.count { it.isDoji || it.bodyRatio < 0.18 }
        if (dojiCount >= 4) {
            return blocked(assetLabel, tfLabel, fallbackExpiry, "Choppy doji range • Wait [$calTag]", snap)
        }

        // Evaluate Rules 6–15 Confluence for BUY and SELL
        val buyEval = scoreBuySide(effectiveCandles, curr, prev, prev2, snap, tfSec)
        val sellEval = scoreSellSide(effectiveCandles, curr, prev, prev2, snap, tfSec)

        val isBuyLead = buyEval.score >= sellEval.score
        val rawTopScore = if (isBuyLead) buyEval.score else sellEval.score
        val warmUpPenalty = if (effectiveCandles.size < PREFERRED_EMA50_CANDLES) 5 else 0
        val topScore = (rawTopScore - warmUpPenalty).coerceIn(0, 100)
        val margin = abs(buyEval.score - sellEval.score)
        val candidateDir = if (isBuyLead) TradeDirection.BUY else TradeDirection.SELL
        val candidateReasons = (if (isBuyLead) buyEval.reasons else sellEval.reasons).toMutableList()
        if (warmUpPenalty > 0) {
            candidateReasons.add("Short EMA50 (${effectiveCandles.size} bars, -5)")
        }

        // Separate execution-quality payout check (never alters 0–100 technical score)
        val payoutPct = metadata?.payoutPercent
        if (payoutPct != null && payoutPct < MIN_RECOMMENDED_PAYOUT) {
            candidateReasons.add("⚠️ Low payout ${payoutPct}% (<80%)")
        }

        val recommendedExpiry = if (isBuyLead) buyEval.recommendedExpiry else sellEval.recommendedExpiry

        // Strict Last-Candle Color & EMA 20 Price-Position Lock
        if (candidateDir == TradeDirection.BUY) {
            if (!curr.isBullish) {
                return blocked(assetLabel, tfLabel, recommendedExpiry, "Wait: latest candle is red [$calTag]", snap)
            }
            if (curr.close < snap.ema20) {
                return blocked(assetLabel, tfLabel, recommendedExpiry, "Wait: close below EMA 20 [$calTag]", snap)
            }
        } else {
            if (curr.isBullish) {
                return blocked(assetLabel, tfLabel, recommendedExpiry, "Wait: latest candle is green [$calTag]", snap)
            }
            if (curr.close > snap.ema20) {
                return blocked(assetLabel, tfLabel, recommendedExpiry, "Wait: close above EMA 20 [$calTag]", snap)
            }
        }

        // Rule 5: 4th-Touch S/R Breakout Trap Gatekeeper
        val srZone = max(snap.atr14 * 0.45, snap.lastClose * 0.0002)
        if (candidateDir == TradeDirection.BUY) {
            val sup = snap.nearestSupport
            if (sup != null && sup.touchCount >= 4 && abs(curr.low - sup.price) <= srZone) {
                return blocked(assetLabel, tfLabel, recommendedExpiry, "Support tested ${sup.touchCount}x", snap)
            }
        } else {
            val res = snap.nearestResistance
            if (res != null && res.touchCount >= 4 && abs(curr.high - res.price) <= srZone) {
                return blocked(assetLabel, tfLabel, recommendedExpiry, "Resistance tested ${res.touchCount}x", snap)
            }
        }

        // Final Confluence Threshold Check (displays full auditable math breakdown)
        if (topScore < MIN_CONFLUENCE_SCORE || margin < MIN_DIRECTION_MARGIN) {
            val headerLine = "Score $topScore/100 (B:${buyEval.score} S:${sellEval.score}) [$calTag]"
            val summary = listOf(headerLine) + candidateReasons
            return SignalDecision(
                direction = TradeDirection.NO_TRADE,
                score = topScore,
                confidencePercent = topScore.coerceIn(0, 99),
                asset = assetLabel,
                timeframe = tfLabel,
                expiry = recommendedExpiry,
                gatekeeperPassed = true,
                blockedReason = "Low confluence ($topScore/100, margin $margin)",
                reasons = summary,
                indicators = snap
            )
        }

        candidateReasons.add("Cal: $calTag (${effectiveCandles.size} bars)")
        return SignalDecision(
            direction = candidateDir,
            score = topScore,
            confidencePercent = topScore.coerceIn(55, 98),
            asset = assetLabel,
            timeframe = tfLabel,
            expiry = recommendedExpiry,
            gatekeeperPassed = true,
            reasons = candidateReasons,
            indicators = snap
        )
    }

    private fun hasValidOhlcGeometry(candles: List<CandleBar>): Boolean {
        return candles.all { c ->
            c.open > 0.0 && c.high > 0.0 && c.low > 0.0 && c.close > 0.0 &&
                c.high >= max(c.open, c.close) - 1e-9 &&
                c.low <= min(c.open, c.close) + 1e-9
        }
    }

    private data class SideEvaluation(
        val score: Int,
        val reasons: List<String>,
        val recommendedExpiry: String
    )
    private fun scoreBuySide(
        candles: List<CandleBar>,
        curr: CandleBar,
        prev: CandleBar,
        prev2: CandleBar,
        snap: IndicatorSnapshot,
        tfSec: Int
    ): SideEvaluation {
        var score = 0
        var isSharpReversal = false
        var isBounceTrigger = false
        val reasons = mutableListOf<String>()
        val srZone = max(snap.atr14 * 0.45, snap.lastClose * 0.0002)

        // Rule 6: EMA 20 > EMA 50 Bullish Trend + Rising EMA20 Slope (+24 pts)
        val isBullishTrend = snap.ema20 > snap.ema50
        if (isBullishTrend && snap.ema20 > snap.prevEma20) {
            score += 24
            reasons.add("Bullish EMA 20/50 (+24)")
        } else if (isBullishTrend) {
            score += 16
            reasons.add("Above rising EMA 50 (+16)")
        }

        // Rule 7: Confirmed EMA 20 Bounce OR Trend Continuation (+18 pts)
        val touchedEma20 = curr.low <= snap.ema20 + srZone * 0.5 || prev.low <= snap.ema20 + srZone * 0.4
        if (touchedEma20 && curr.close > snap.ema20 && curr.isBullish) {
            score += 18
            isBounceTrigger = true
            reasons.add("EMA 20 bounce (+18)")
        } else if (isBullishTrend && curr.close > snap.ema20 && curr.isBullish) {
            score += 14
            reasons.add("Bullish continuation (+14)")
        }

        // Rule 8: RSI 14 Oversold Hook or Healthy Trend Zone 45..71 (+20 pts)
        if (snap.rsi14 <= 38.0 && snap.rsi14 > snap.prevRsi14) {
            score += 20
            isSharpReversal = true
            reasons.add("RSI oversold hook ${snap.rsi14.toInt()} (+20)")
        } else if (snap.rsi14 in 45.0..71.0 && snap.rsi14 >= snap.prevRsi14 - 1.5) {
            score += 16
            reasons.add("RSI bullish ${snap.rsi14.toInt()} (+16)")
        } else if (snap.rsi14 > 72.0) {
            score -= 22
            reasons.add("RSI overbought ${snap.rsi14.toInt()} (-22)")
        }

        // Rule 9: Bollinger Lower Band Touch & Re-Entry (+20 pts)
        if ((curr.low <= snap.bbLower || prev.low <= snap.bbLower) && curr.close > snap.bbLower && curr.isBullish) {
            score += 20
            isSharpReversal = true
            reasons.add("BB lower rejection (+20)")
        }

        // Rule 10: Support Bounce (2–3 Touches) + Bullish Price Action (+16 to +18 pts)
        val sup = snap.nearestSupport
        if (sup != null && sup.touchCount in 2..3 && abs(curr.low - sup.price) <= srZone) {
            score += 16
            isSharpReversal = true
            reasons.add("Support bounce ${sup.touchCount}x (+16)")
        }

        val currLowerRejection = curr.totalRange > 0.0 &&
            (curr.lowerWick / curr.totalRange) >= 0.40 && curr.isBullish
        val prevLowerPinConfirm = prev.totalRange > 0.0 &&
            (prev.lowerWick / prev.totalRange) >= 0.45 && curr.isBullish && curr.close > prev.high
        val isBullishEngulfing = curr.isBullish && !prev.isBullish &&
            curr.close >= prev.open && curr.open <= prev.close &&
            curr.bodySize > prev.bodySize
        val threeBarMomentum = curr.isBullish && prev.isBullish &&
            curr.close > prev.close && prev.close > prev2.close

        if (isBullishEngulfing) {
            score += 18
            isBounceTrigger = true
            reasons.add("Bullish engulfing (+18)")
        } else if (currLowerRejection) {
            score += 15
            isSharpReversal = true
            reasons.add("Lower wick reject (+15)")
        } else if (prevLowerPinConfirm) {
            score += 14
            isSharpReversal = true
            reasons.add("Pin-bar confirm (+14)")
        } else if (threeBarMomentum) {
            score += 14
            reasons.add("3-bar momentum (+14)")
        } else if (curr.isBullish && curr.bodyRatio >= 0.35) {
            score += 10
            reasons.add("Strong green close (+10)")
        }

        val lastFive = candles.takeLast(5)
        if (lastFive.size == 5 && lastFive.all { it.isBullish }) {
            score -= 14
            reasons.add("5-bar exhaustion (-14)")
        }
        val res = snap.nearestResistance
        val distToWallAtr = if (res != null && res.price >= curr.close && snap.atr14 > 0.0) {
            (res.price - curr.close) / snap.atr14
        } else {
            99.0
        }
        if (distToWallAtr <= 0.60) {
            score -= 14
            reasons.add("Near resistance (-14)")
        }

        val expiryRec = computeDynamicExpiry(
            tfSec = tfSec,
            isSharpReversal = isSharpReversal,
            isBounceTrigger = isBounceTrigger,
            currBodyToAtr = if (snap.atr14 > 0.0) curr.bodySize / snap.atr14 else 1.0,
            distToWallAtr = distToWallAtr,
            score = score
        )
        return SideEvaluation(score.coerceIn(0, 100), reasons, expiryRec)
    }
    private fun scoreSellSide(
        candles: List<CandleBar>,
        curr: CandleBar,
        prev: CandleBar,
        prev2: CandleBar,
        snap: IndicatorSnapshot,
        tfSec: Int
    ): SideEvaluation {
        var score = 0
        var isSharpReversal = false
        var isBounceTrigger = false
        val reasons = mutableListOf<String>()
        val srZone = max(snap.atr14 * 0.45, snap.lastClose * 0.0002)

        // Rule 11: EMA 20 < EMA 50 Bearish Trend + Falling EMA20 Slope (+24 pts)
        val isBearishTrend = snap.ema20 < snap.ema50
        if (isBearishTrend && snap.ema20 < snap.prevEma20) {
            score += 24
            reasons.add("Bearish EMA 20/50 (+24)")
        } else if (isBearishTrend) {
            score += 16
            reasons.add("Below falling EMA 50 (+16)")
        }

        // Rule 12: Confirmed EMA 20 Rejection OR Trend Continuation (+18 pts)
        val touchedEma20 = curr.high >= snap.ema20 - srZone * 0.5 || prev.high >= snap.ema20 - srZone * 0.4
        if (touchedEma20 && curr.close < snap.ema20 && !curr.isBullish) {
            score += 18
            isBounceTrigger = true
            reasons.add("EMA 20 reject (+18)")
        } else if (isBearishTrend && curr.close < snap.ema20 && !curr.isBullish) {
            score += 14
            reasons.add("Bearish continuation (+14)")
        }

        // Rule 13: RSI 14 Overbought Hook or Healthy Bearish Zone 29..55 (+20 pts)
        if (snap.rsi14 >= 62.0 && snap.rsi14 < snap.prevRsi14) {
            score += 20
            isSharpReversal = true
            reasons.add("RSI overbought hook ${snap.rsi14.toInt()} (+20)")
        } else if (snap.rsi14 in 29.0..55.0 && snap.rsi14 <= snap.prevRsi14 + 1.5) {
            score += 16
            reasons.add("RSI bearish ${snap.rsi14.toInt()} (+16)")
        } else if (snap.rsi14 < 28.0) {
            score -= 22
            reasons.add("RSI oversold ${snap.rsi14.toInt()} (-22)")
        }

        // Rule 14: Bollinger Upper Band Touch & Re-Entry (+20 pts)
        if ((curr.high >= snap.bbUpper || prev.high >= snap.bbUpper) && curr.close < snap.bbUpper && !curr.isBullish) {
            score += 20
            isSharpReversal = true
            reasons.add("BB upper rejection (+20)")
        }

        // Rule 15: Resistance Rejection (2–3 Touches) + Bearish Price Action (+16 to +18 pts)
        val res = snap.nearestResistance
        if (res != null && res.touchCount in 2..3 && abs(curr.high - res.price) <= srZone) {
            score += 16
            isSharpReversal = true
            reasons.add("Resistance reject ${res.touchCount}x (+16)")
        }

        val currUpperRejection = curr.totalRange > 0.0 &&
            (curr.upperWick / curr.totalRange) >= 0.40 && !curr.isBullish
        val prevUpperPinConfirm = prev.totalRange > 0.0 &&
            (prev.upperWick / prev.totalRange) >= 0.45 && !curr.isBullish && curr.close < prev.low
        val isBearishEngulfing = !curr.isBullish && prev.isBullish &&
            curr.close <= prev.open && curr.open >= prev.close &&
            curr.bodySize > prev.bodySize
        val threeBarMomentum = !curr.isBullish && !prev.isBullish &&
            curr.close < prev.close && prev.close < prev2.close

        if (isBearishEngulfing) {
            score += 18
            isBounceTrigger = true
            reasons.add("Bearish engulfing (+18)")
        } else if (currUpperRejection) {
            score += 15
            isSharpReversal = true
            reasons.add("Upper wick reject (+15)")
        } else if (prevUpperPinConfirm) {
            score += 14
            isSharpReversal = true
            reasons.add("Pin-bar confirm (+14)")
        } else if (threeBarMomentum) {
            score += 14
            reasons.add("3-bar momentum (+14)")
        } else if (!curr.isBullish && curr.bodyRatio >= 0.35) {
            score += 10
            reasons.add("Strong red close (+10)")
        }

        val lastFive = candles.takeLast(5)
        if (lastFive.size == 5 && lastFive.all { !it.isBullish }) {
            score -= 14
            reasons.add("5-bar exhaustion (-14)")
        }
        val sup = snap.nearestSupport
        val distToWallAtr = if (sup != null && sup.price <= curr.close && snap.atr14 > 0.0) {
            (curr.close - sup.price) / snap.atr14
        } else {
            99.0
        }
        if (distToWallAtr <= 0.60) {
            score -= 14
            reasons.add("Near support (-14)")
        }

        val expiryRec = computeDynamicExpiry(
            tfSec = tfSec,
            isSharpReversal = isSharpReversal,
            isBounceTrigger = isBounceTrigger,
            currBodyToAtr = if (snap.atr14 > 0.0) curr.bodySize / snap.atr14 else 1.0,
            distToWallAtr = distToWallAtr,
            score = score
        )
        return SideEvaluation(score.coerceIn(0, 100), reasons, expiryRec)
    }

    private fun computeDynamicExpiry(
        tfSec: Int,
        isSharpReversal: Boolean,
        isBounceTrigger: Boolean,
        currBodyToAtr: Double,
        distToWallAtr: Double,
        score: Int
    ): String {
        val candleMultiplier = when {
            isSharpReversal || distToWallAtr < 1.2 -> 1
            isBounceTrigger || currBodyToAtr >= 1.15 -> 2
            score >= 62 && currBodyToAtr < 0.70 && distToWallAtr > 3.0 -> 5
            else -> 3
        }
        val rawSeconds = (tfSec * candleMultiplier).coerceIn(5, 14400)
        return formatExpirySeconds(rawSeconds)
    }

    fun formatExpirySeconds(totalSeconds: Int): String {
        val clamped = totalSeconds.coerceIn(3, 14400)
        return when {
            clamped < 60 -> "${clamped}s"
            clamped % 3600 == 0 -> "${clamped / 3600}h"
            clamped % 60 == 0 -> "${clamped / 60}m"
            else -> "${(clamped / 60.0).roundToInt()}m"
        }
    }

    private fun buildAssetLabel(metadata: PriceAxisOCR.ChartMetadata?): String {
        val raw = metadata?.asset ?: return "UNKNOWN"
        return if (metadata.isOtc && !raw.contains("OTC", ignoreCase = true)) {
            "$raw OTC"
        } else {
            raw
        }
    }

    private fun blocked(
        asset: String,
        timeframe: String,
        expiry: String,
        reason: String,
        snap: IndicatorSnapshot? = null
    ): SignalDecision {
        return SignalDecision(
            direction = TradeDirection.NO_TRADE,
            score = 0,
            confidencePercent = 0,
            asset = asset,
            timeframe = timeframe,
            expiry = expiry,
            gatekeeperPassed = false,
            blockedReason = reason,
            reasons = listOf(reason),
            indicators = snap
        )
    }
}
