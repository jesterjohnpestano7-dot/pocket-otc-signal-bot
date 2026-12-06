package com.otcanalyzer.pro

import kotlin.math.abs
import kotlin.math.max

object SignalEngine {

    private const val MIN_CANDLES = 22
    private const val MIN_CONFLUENCE_SCORE = 65
    private const val MIN_DIRECTION_MARGIN = 20

    fun evaluate(
        candles: List<CandleBar>,
        metadata: PriceAxisOCR.ChartMetadata? = null,
        isLiveEdge: Boolean = true,
        isCleanChart: Boolean = true
    ): SignalDecision {
        val assetLabel = buildAssetLabel(metadata)
        val tfLabel = metadata?.timeframe ?: "M1"
        val expiryLabel = metadata?.expiry ?: "00:01:00"

        // Rule 1: Minimum Candle History Gatekeeper
        if (candles.size < MIN_CANDLES) {
            return blocked(
                assetLabel, tfLabel, expiryLabel,
                "Rule 1: Need at least $MIN_CANDLES candles (found ${candles.size})"
            )
        }

        // Rule 2: Live-Edge & Clean-Canvas Gatekeeper
        if (!isLiveEdge) {
            return blocked(
                assetLabel, tfLabel, expiryLabel,
                "Rule 2: Not at live chart edge (scroll right to live candle)"
            )
        }
        if (!isCleanChart) {
            return blocked(
                assetLabel, tfLabel, expiryLabel,
                "Rule 2: Chart overlays blocking candles (use candlesticks only)"
            )
        }

        val snap = IndicatorCalculator.calculate(candles)
            ?: return blocked(assetLabel, tfLabel, expiryLabel, "Failed to compute indicators")

        val curr = candles.last()
        val prev = candles[candles.size - 2]
        val prev2 = candles[candles.size - 3]

        // Rule 3: Volatility Spike Gatekeeper (> 2.6x ATR14)
        if (snap.atr14 > 0.0 && curr.totalRange > snap.atr14 * 2.6) {
            return blocked(
                assetLabel, tfLabel, expiryLabel,
                "Rule 3: Spike detected (bar range > 2.6x ATR) — wait for stabilization",
                snap
            )
        }

        // Rule 4: Bollinger Squeeze / Dead Market Gatekeeper
        if (snap.atr14 <= 0.0 || snap.bbWidthPercent < 0.035) {
            return blocked(
                assetLabel, tfLabel, expiryLabel,
                "Rule 4: Bollinger squeeze / flat market — low payout probability",
                snap
            )
        }

        // Evaluate Rules 6–15 Confluence for BUY and SELL
        val buyEval = scoreBuySide(curr, prev, prev2, snap)
        val sellEval = scoreSellSide(curr, prev, prev2, snap)

        val isBuyLead = buyEval.score >= sellEval.score
        val topScore = if (isBuyLead) buyEval.score else sellEval.score
        val margin = abs(buyEval.score - sellEval.score)
        val candidateDir = if (isBuyLead) TradeDirection.BUY else TradeDirection.SELL
        val candidateReasons = if (isBuyLead) buyEval.reasons else sellEval.reasons

        // Rule 5: 4th-Touch S/R Breakout Trap Gatekeeper
        val srZone = max(snap.atr14 * 0.45, snap.lastClose * 0.0002)
        if (candidateDir == TradeDirection.BUY) {
            val sup = snap.nearestSupport
            if (sup != null && sup.touchCount >= 4 && abs(curr.low - sup.price) <= srZone) {
                return blocked(
                    assetLabel, tfLabel, expiryLabel,
                    "Rule 5: Support tested ${sup.touchCount}x — high breakdown risk",
                    snap
                )
            }
        } else {
            val res = snap.nearestResistance
            if (res != null && res.touchCount >= 4 && abs(curr.high - res.price) <= srZone) {
                return blocked(
                    assetLabel, tfLabel, expiryLabel,
                    "Rule 5: Resistance tested ${res.touchCount}x — high breakout risk",
                    snap
                )
            }
        }

        // Final Confluence Threshold Check
        if (topScore < MIN_CONFLUENCE_SCORE || margin < MIN_DIRECTION_MARGIN) {
            val summary = if (candidateReasons.isNotEmpty()) {
                candidateReasons.take(2)
            } else {
                listOf("Mixed signals (BUY ${buyEval.score} vs SELL ${sellEval.score})")
            }
            return SignalDecision(
                direction = TradeDirection.NO_TRADE,
                score = topScore,
                confidencePercent = topScore.coerceIn(0, 99),
                asset = assetLabel,
                timeframe = tfLabel,
                expiry = expiryLabel,
                gatekeeperPassed = true,
                blockedReason = "Low confluence ($topScore/100, margin $margin)",
                reasons = summary,
                indicators = snap
            )
        }

        return SignalDecision(
            direction = candidateDir,
            score = topScore,
            confidencePercent = topScore.coerceIn(65, 98),
            asset = assetLabel,
            timeframe = tfLabel,
            expiry = expiryLabel,
            gatekeeperPassed = true,
            reasons = candidateReasons.take(4),
            indicators = snap
        )
    }

    private data class SideEvaluation(
        val score: Int,
        val reasons: List<String>
    )

    private fun scoreBuySide(
        curr: CandleBar,
        prev: CandleBar,
        prev2: CandleBar,
        snap: IndicatorSnapshot
    ): SideEvaluation {
        var score = 0
        val reasons = mutableListOf<String>()
        val srZone = max(snap.atr14 * 0.45, snap.lastClose * 0.0002)

        // Rule 6: EMA 20 > EMA 50 Bullish Trend + Rising EMA20 Slope (+22 pts)
        val isBullishTrend = snap.ema20 > snap.ema50
        if (isBullishTrend && snap.ema20 > snap.prevEma20) {
            score += 22
            reasons.add("Bullish EMA 20/50 uptrend")
        } else if (isBullishTrend) {
            score += 14
            reasons.add("Price above rising EMA 50")
        }

        // Rule 7: Dynamic EMA 20 Pullback Bounce OR Mid-Band Continuation (+18 pts)
        val touchedEma20 = curr.low <= snap.ema20 + srZone * 0.6 || prev.low <= snap.ema20 + srZone * 0.4
        if (touchedEma20 && curr.close > snap.ema20 && curr.isBullish) {
            score += 18
            reasons.add("Clean bounce off EMA 20")
        } else if (isBullishTrend && curr.close > snap.ema20 && prev.close > snap.ema20 &&
            curr.isBullish && prev.isBullish && curr.close > prev.close
        ) {
            score += 14
            reasons.add("Bullish trend continuation")
        }

        // Rule 8: RSI 14 Oversold Reversal or Bullish Momentum Zone (+20 pts)
        if (snap.rsi14 <= 35.0 && snap.rsi14 > snap.prevRsi14) {
            score += 20
            reasons.add("RSI oversold hook up (${snap.rsi14.toInt()})")
        } else if (snap.rsi14 in 48.0..68.0 && snap.rsi14 > snap.prevRsi14) {
            score += 16
            reasons.add("RSI bullish momentum (${snap.rsi14.toInt()})")
        }

        // Rule 9: Bollinger Lower Band Touch & Re-Entry (+20 pts)
        if ((curr.low <= snap.bbLower || prev.low <= snap.bbLower) &&
            curr.close > snap.bbLower && curr.isBullish
        ) {
            score += 20
            reasons.add("Bollinger lower band rejection")
        }

        // Rule 10: Support Bounce (2–3 Touches) + Bullish Price Action (+25 pts)
        val sup = snap.nearestSupport
        if (sup != null && sup.touchCount in 2..3 && abs(curr.low - sup.price) <= srZone) {
            score += 15
            reasons.add("Support bounce (${sup.touchCount}x level)")
        }

        val currLowerRejection = curr.totalRange > 0.0 &&
            (curr.lowerWick / curr.totalRange) >= 0.42 &&
            curr.close >= curr.open
        val prevLowerPinConfirm = prev.totalRange > 0.0 &&
            (prev.lowerWick / prev.totalRange) >= 0.48 &&
            curr.isBullish && curr.close > prev.high
        val isBullishEngulfing = curr.isBullish && !prev.isBullish &&
            curr.close >= prev.open && curr.open <= prev.close &&
            curr.bodySize > prev.bodySize
        val threeBarMomentum = curr.isBullish && prev.isBullish &&
            curr.close > prev.close && prev.close > prev2.close && curr.bodyRatio >= 0.50

        if (isBullishEngulfing) {
            score += 16
            reasons.add("Bullish engulfing candle")
        } else if (currLowerRejection) {
            score += 14
            reasons.add("Strong lower rejection wick")
        } else if (prevLowerPinConfirm) {
            score += 13
            reasons.add("Pin-bar bullish confirmation")
        } else if (threeBarMomentum) {
            score += 12
            reasons.add("Sustained bullish push")
        } else if (curr.isBullish && curr.bodyRatio >= 0.55) {
            score += 9
            reasons.add("Solid bullish close")
        }

        // Penalty: Buying directly into overbought RSI > 74 or fresh resistance
        if (snap.rsi14 > 74.0) score -= 18
        val res = snap.nearestResistance
        if (res != null && abs(res.price - curr.close) <= srZone * 0.6) score -= 15

        return SideEvaluation(score.coerceIn(0, 100), reasons)
    }

    private fun scoreSellSide(
        curr: CandleBar,
        prev: CandleBar,
        prev2: CandleBar,
        snap: IndicatorSnapshot
    ): SideEvaluation {
        var score = 0
        val reasons = mutableListOf<String>()
        val srZone = max(snap.atr14 * 0.45, snap.lastClose * 0.0002)

        // Rule 11: EMA 20 < EMA 50 Bearish Trend + Falling EMA20 Slope (+22 pts)
        val isBearishTrend = snap.ema20 < snap.ema50
        if (isBearishTrend && snap.ema20 < snap.prevEma20) {
            score += 22
            reasons.add("Bearish EMA 20/50 downtrend")
        } else if (isBearishTrend) {
            score += 14
            reasons.add("Price below falling EMA 50")
        }

        // Rule 12: Dynamic EMA 20 Pullback Rejection OR Mid-Band Continuation (+18 pts)
        val touchedEma20 = curr.high >= snap.ema20 - srZone * 0.6 || prev.high >= snap.ema20 - srZone * 0.4
        if (touchedEma20 && curr.close < snap.ema20 && !curr.isBullish) {
            score += 18
            reasons.add("Clean rejection at EMA 20")
        } else if (isBearishTrend && curr.close < snap.ema20 && prev.close < snap.ema20 &&
            !curr.isBullish && !prev.isBullish && curr.close < prev.close
        ) {
            score += 14
            reasons.add("Bearish trend continuation")
        }

        // Rule 13: RSI 14 Overbought Reversal or Bearish Momentum Zone (+20 pts)
        if (snap.rsi14 >= 65.0 && snap.rsi14 < snap.prevRsi14) {
            score += 20
            reasons.add("RSI overbought hook down (${snap.rsi14.toInt()})")
        } else if (snap.rsi14 in 32.0..52.0 && snap.rsi14 < snap.prevRsi14) {
            score += 16
            reasons.add("RSI bearish momentum (${snap.rsi14.toInt()})")
        }

        // Rule 14: Bollinger Upper Band Touch & Re-Entry (+20 pts)
        if ((curr.high >= snap.bbUpper || prev.high >= snap.bbUpper) &&
            curr.close < snap.bbUpper && !curr.isBullish
        ) {
            score += 20
            reasons.add("Bollinger upper band rejection")
        }

        // Rule 15: Resistance Rejection (2–3 Touches) + Bearish Price Action (+25 pts)
        val res = snap.nearestResistance
        if (res != null && res.touchCount in 2..3 && abs(curr.high - res.price) <= srZone) {
            score += 15
            reasons.add("Resistance rejection (${res.touchCount}x level)")
        }

        val currUpperRejection = curr.totalRange > 0.0 &&
            (curr.upperWick / curr.totalRange) >= 0.42 &&
            curr.close <= curr.open
        val prevUpperPinConfirm = prev.totalRange > 0.0 &&
            (prev.upperWick / prev.totalRange) >= 0.48 &&
            !curr.isBullish && curr.close < prev.low
        val isBearishEngulfing = !curr.isBullish && prev.isBullish &&
            curr.close <= prev.open && curr.open >= prev.close &&
            curr.bodySize > prev.bodySize
        val threeBarMomentum = !curr.isBullish && !prev.isBullish &&
            curr.close < prev.close && prev.close < prev2.close && curr.bodyRatio >= 0.50

        if (isBearishEngulfing) {
            score += 16
            reasons.add("Bearish engulfing candle")
        } else if (currUpperRejection) {
            score += 14
            reasons.add("Strong upper rejection wick")
        } else if (prevUpperPinConfirm) {
            score += 13
            reasons.add("Pin-bar bearish confirmation")
        } else if (threeBarMomentum) {
            score += 12
            reasons.add("Sustained bearish push")
        } else if (!curr.isBullish && curr.bodyRatio >= 0.55) {
            score += 9
            reasons.add("Solid bearish close")
        }

        // Penalty: Selling directly into oversold RSI < 26 or fresh support
        if (snap.rsi14 < 26.0) score -= 18
        val sup = snap.nearestSupport
        if (sup != null && abs(curr.close - sup.price) <= srZone * 0.6) score -= 15

        return SideEvaluation(score.coerceIn(0, 100), reasons)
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
