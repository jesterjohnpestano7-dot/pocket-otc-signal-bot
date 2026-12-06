package com.otcanalyzer.pro

import kotlin.math.abs
import kotlin.math.max

object SignalEngine {

    private const val MIN_CANDLES = 18
    private const val MIN_CONFLUENCE_SCORE = 54
    private const val MIN_DIRECTION_MARGIN = 18

    fun evaluate(
        candles: List<CandleBar>,
        metadata: PriceAxisOCR.ChartMetadata? = null,
        isLiveEdge: Boolean = true,
        isCleanChart: Boolean = true
    ): SignalDecision {
        val assetLabel = buildAssetLabel(metadata)
        val tfLabel = metadata?.timeframe ?: "M1"
        val fallbackExpiry = metadata?.expiry ?: "00:01:00"

        // Rule 1: Minimum Candle History Gatekeeper
        if (candles.size < MIN_CANDLES) {
            return blocked(
                assetLabel, tfLabel, fallbackExpiry,
                "Need $MIN_CANDLES candles (${candles.size})"
            )
        }

        // Rule 2: Live-Edge & Clean-Canvas Gatekeeper
        if (!isLiveEdge) {
            return blocked(assetLabel, tfLabel, fallbackExpiry, "Not at live chart edge")
        }
        if (!isCleanChart) {
            return blocked(assetLabel, tfLabel, fallbackExpiry, "Overlays blocking candles")
        }

        val snap = IndicatorCalculator.calculate(candles)
            ?: return blocked(assetLabel, tfLabel, fallbackExpiry, "Failed to compute indicators")

        val curr = candles.last()
        val prev = candles[candles.size - 2]
        val prev2 = candles[candles.size - 3]

        // Rule 3: Volatility Spike Gatekeeper (> 2.4x ATR14)
        if (snap.atr14 > 0.0 && curr.totalRange > snap.atr14 * 2.4) {
            return blocked(
                assetLabel, tfLabel, fallbackExpiry,
                "Volatility spike (>2.4x ATR)",
                snap
            )
        }

        // Rule 4: Bollinger Squeeze / Choppy Doji Range Gatekeeper
        if (snap.atr14 <= 0.0 || snap.bbWidthPercent < 0.025) {
            return blocked(assetLabel, tfLabel, fallbackExpiry, "Flat market / BB squeeze", snap)
        }
        val recentFive = candles.takeLast(5)
        val dojiCount = recentFive.count { it.isDoji || it.bodyRatio < 0.24 }
        if (dojiCount >= 3) {
            return blocked(assetLabel, tfLabel, fallbackExpiry, "Choppy doji range • Wait", snap)
        }

        // Evaluate Rules 6–15 Confluence for BUY and SELL
        val buyEval = scoreBuySide(candles, curr, prev, prev2, snap)
        val sellEval = scoreSellSide(candles, curr, prev, prev2, snap)

        val isBuyLead = buyEval.score >= sellEval.score
        val topScore = if (isBuyLead) buyEval.score else sellEval.score
        val margin = abs(buyEval.score - sellEval.score)
        val candidateDir = if (isBuyLead) TradeDirection.BUY else TradeDirection.SELL
        val candidateReasons = if (isBuyLead) buyEval.reasons else sellEval.reasons
        val recommendedExpiry = if (isBuyLead) buyEval.recommendedExpiry else sellEval.recommendedExpiry

        // Strict Last-Candle Color Lock (Never fire BUY on red candle or SELL on green candle)
        if (candidateDir == TradeDirection.BUY && !curr.isBullish) {
            return blocked(assetLabel, tfLabel, recommendedExpiry, "Wait: latest candle is red", snap)
        }
        if (candidateDir == TradeDirection.SELL && curr.isBullish) {
            return blocked(assetLabel, tfLabel, recommendedExpiry, "Wait: latest candle is green", snap)
        }

        // Rule 5: 4th-Touch S/R Breakout Trap Gatekeeper
        val srZone = max(snap.atr14 * 0.45, snap.lastClose * 0.0002)
        if (candidateDir == TradeDirection.BUY) {
            val sup = snap.nearestSupport
            if (sup != null && sup.touchCount >= 4 && abs(curr.low - sup.price) <= srZone) {
                return blocked(
                    assetLabel, tfLabel, recommendedExpiry,
                    "Support tested ${sup.touchCount}x (breakout risk)",
                    snap
                )
            }
        } else {
            val res = snap.nearestResistance
            if (res != null && res.touchCount >= 4 && abs(curr.high - res.price) <= srZone) {
                return blocked(
                    assetLabel, tfLabel, recommendedExpiry,
                    "Resistance tested ${res.touchCount}x (breakout risk)",
                    snap
                )
            }
        }

        // Final Confluence Threshold Check
        if (topScore < MIN_CONFLUENCE_SCORE || margin < MIN_DIRECTION_MARGIN) {
            val summary = if (candidateReasons.isNotEmpty()) {
                candidateReasons.take(2)
            } else {
                listOf("Mixed signals (${buyEval.score} vs ${sellEval.score})")
            }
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

        return SignalDecision(
            direction = candidateDir,
            score = topScore,
            confidencePercent = topScore.coerceIn(55, 98),
            asset = assetLabel,
            timeframe = tfLabel,
            expiry = recommendedExpiry,
            gatekeeperPassed = true,
            reasons = candidateReasons.take(4),
            indicators = snap
        )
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
        snap: IndicatorSnapshot
    ): SideEvaluation {
        if (!curr.isBullish || snap.rsi14 > 68.0) {
            return SideEvaluation(0, emptyList(), "1m")
        }

        // Block over-extended 4+ green candle streak (exhaustion pullback trap)
        val lastFour = candles.takeLast(4)
        if (lastFour.size == 4 && lastFour.all { it.isBullish }) {
            return SideEvaluation(0, emptyList(), "1m")
        }

        var score = 0
        var isSharpReversal = false
        val reasons = mutableListOf<String>()
        val srZone = max(snap.atr14 * 0.45, snap.lastClose * 0.0002)

        // Rule 6: EMA 20 > EMA 50 Bullish Trend + Rising EMA20 Slope (+24 pts)
        val isBullishTrend = snap.ema20 > snap.ema50
        if (isBullishTrend && snap.ema20 > snap.prevEma20) {
            score += 24
            reasons.add("Bullish EMA 20/50")
        } else if (isBullishTrend) {
            score += 15
            reasons.add("Above rising EMA 50")
        }

        // Rule 7: Confirmed EMA 20 Bounce OR Trend Continuation (+18 pts)
        val touchedEma20 = curr.low <= snap.ema20 + srZone * 0.5 || prev.low <= snap.ema20 + srZone * 0.4
        if (touchedEma20 && curr.close > snap.ema20 && curr.close > prev.close) {
            score += 18
            reasons.add("Confirmed EMA 20 bounce")
        } else if (isBullishTrend && curr.close > snap.ema20 && curr.close > prev.close) {
            score += 13
            reasons.add("Bullish continuation")
        }

        // Rule 8: RSI 14 Oversold Hook or Healthy Trend Zone 46..66 (+20 pts)
        if (snap.rsi14 <= 38.0 && snap.rsi14 > snap.prevRsi14) {
            score += 20
            isSharpReversal = true
            reasons.add("RSI oversold hook (${snap.rsi14.toInt()})")
        } else if (snap.rsi14 in 46.0..66.0 && snap.rsi14 >= snap.prevRsi14 - 1.0) {
            score += 15
            reasons.add("RSI healthy (${snap.rsi14.toInt()})")
        }

        // Rule 9: Bollinger Lower Band Touch & Re-Entry (+20 pts)
        if ((curr.low <= snap.bbLower || prev.low <= snap.bbLower) && curr.close > snap.bbLower) {
            score += 20
            isSharpReversal = true
            reasons.add("BB lower rejection")
        }

        // Rule 10: Support Bounce (2–3 Touches) + Bullish Price Action (+25 pts)
        val sup = snap.nearestSupport
        if (sup != null && sup.touchCount in 2..3 && abs(curr.low - sup.price) <= srZone) {
            score += 16
            isSharpReversal = true
            reasons.add("Support bounce (${sup.touchCount}x)")
        }

        val currLowerRejection = curr.totalRange > 0.0 &&
            (curr.lowerWick / curr.totalRange) >= 0.40
        val prevLowerPinConfirm = prev.totalRange > 0.0 &&
            (prev.lowerWick / prev.totalRange) >= 0.45 && curr.close > prev.high
        val isBullishEngulfing = !prev.isBullish &&
            curr.close >= prev.open && curr.open <= prev.close &&
            curr.bodySize > prev.bodySize
        val threeBarMomentum = prev.isBullish &&
            curr.close > prev.close && prev.close > prev2.close

        if (isBullishEngulfing) {
            score += 18
            isSharpReversal = true
            reasons.add("Bullish engulfing")
        } else if (currLowerRejection) {
            score += 15
            isSharpReversal = true
            reasons.add("Lower wick rejection")
        } else if (prevLowerPinConfirm) {
            score += 14
            isSharpReversal = true
            reasons.add("Pin-bar confirmation")
        } else if (threeBarMomentum) {
            score += 14
            reasons.add("Bullish momentum")
        } else if (curr.bodyRatio >= 0.40) {
            score += 10
            reasons.add("Strong green close")
        }

        // Penalty: Immediate resistance wall right overhead
        val res = snap.nearestResistance
        if (res != null && res.price >= curr.close && (res.price - curr.close) <= srZone * 0.65) {
            score -= 16
        }

        val expiryRec = if (isSharpReversal) "1m" else "3m"
        return SideEvaluation(score.coerceIn(0, 100), reasons, expiryRec)
    }

    private fun scoreSellSide(
        candles: List<CandleBar>,
        curr: CandleBar,
        prev: CandleBar,
        prev2: CandleBar,
        snap: IndicatorSnapshot
    ): SideEvaluation {
        if (curr.isBullish || snap.rsi14 < 32.0) {
            return SideEvaluation(0, emptyList(), "1m")
        }

        // Block over-extended 4+ red candle streak (exhaustion bounce trap)
        val lastFour = candles.takeLast(4)
        if (lastFour.size == 4 && lastFour.all { !it.isBullish }) {
            return SideEvaluation(0, emptyList(), "1m")
        }

        var score = 0
        var isSharpReversal = false
        val reasons = mutableListOf<String>()
        val srZone = max(snap.atr14 * 0.45, snap.lastClose * 0.0002)

        // Rule 11: EMA 20 < EMA 50 Bearish Trend + Falling EMA20 Slope (+24 pts)
        val isBearishTrend = snap.ema20 < snap.ema50
        if (isBearishTrend && snap.ema20 < snap.prevEma20) {
            score += 24
            reasons.add("Bearish EMA 20/50")
        } else if (isBearishTrend) {
            score += 15
            reasons.add("Below falling EMA 50")
        }

        // Rule 12: Confirmed EMA 20 Rejection OR Trend Continuation (+18 pts)
        val touchedEma20 = curr.high >= snap.ema20 - srZone * 0.5 || prev.high >= snap.ema20 - srZone * 0.4
        if (touchedEma20 && curr.close < snap.ema20 && curr.close < prev.close) {
            score += 18
            reasons.add("Confirmed EMA 20 reject")
        } else if (isBearishTrend && curr.close < snap.ema20 && curr.close < prev.close) {
            score += 13
            reasons.add("Bearish continuation")
        }

        // Rule 13: RSI 14 Overbought Hook or Healthy Bearish Zone 34..54 (+20 pts)
        if (snap.rsi14 >= 62.0 && snap.rsi14 < snap.prevRsi14) {
            score += 20
            isSharpReversal = true
            reasons.add("RSI overbought hook (${snap.rsi14.toInt()})")
        } else if (snap.rsi14 in 34.0..54.0 && snap.rsi14 <= snap.prevRsi14 + 1.0) {
            score += 15
            reasons.add("RSI bearish (${snap.rsi14.toInt()})")
        }

        // Rule 14: Bollinger Upper Band Touch & Re-Entry (+20 pts)
        if ((curr.high >= snap.bbUpper || prev.high >= snap.bbUpper) && curr.close < snap.bbUpper) {
            score += 20
            isSharpReversal = true
            reasons.add("BB upper rejection")
        }

        // Rule 15: Resistance Rejection (2–3 Touches) + Bearish Price Action (+25 pts)
        val res = snap.nearestResistance
        if (res != null && res.touchCount in 2..3 && abs(curr.high - res.price) <= srZone) {
            score += 16
            isSharpReversal = true
            reasons.add("Resistance reject (${res.touchCount}x)")
        }

        val currUpperRejection = curr.totalRange > 0.0 &&
            (curr.upperWick / curr.totalRange) >= 0.40
        val prevUpperPinConfirm = prev.totalRange > 0.0 &&
            (prev.upperWick / prev.totalRange) >= 0.45 && curr.close < prev.low
        val isBearishEngulfing = prev.isBullish &&
            curr.close <= prev.open && curr.open >= prev.close &&
            curr.bodySize > prev.bodySize
        val threeBarMomentum = !prev.isBullish &&
            curr.close < prev.close && prev.close < prev2.close

        if (isBearishEngulfing) {
            score += 18
            isSharpReversal = true
            reasons.add("Bearish engulfing")
        } else if (currUpperRejection) {
            score += 15
            isSharpReversal = true
            reasons.add("Upper wick rejection")
        } else if (prevUpperPinConfirm) {
            score += 14
            isSharpReversal = true
            reasons.add("Pin-bar confirmation")
        } else if (threeBarMomentum) {
            score += 14
            reasons.add("Bearish momentum")
        } else if (curr.bodyRatio >= 0.40) {
            score += 10
            reasons.add("Strong red close")
        }

        // Penalty: Immediate support floor right underneath
        val sup = snap.nearestSupport
        if (sup != null && sup.price <= curr.close && (curr.close - sup.price) <= srZone * 0.65) {
            score -= 16
        }

        val expiryRec = if (isSharpReversal) "1m" else "3m"
        return SideEvaluation(score.coerceIn(0, 100), reasons, expiryRec)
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

