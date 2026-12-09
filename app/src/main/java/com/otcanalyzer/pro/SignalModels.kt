package com.otcanalyzer.pro

enum class TradeDirection {
    BUY,
    SELL,
    NO_TRADE
}

data class CandleBar(
    val index: Int,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val isBullish: Boolean,
    val isDoji: Boolean = false
) {
    val bodySize: Double get() = kotlin.math.abs(close - open)
    val totalRange: Double get() = (high - low).coerceAtLeast(0.0)
    val upperWick: Double get() = (high - maxOf(open, close)).coerceAtLeast(0.0)
    val lowerWick: Double get() = (minOf(open, close) - low).coerceAtLeast(0.0)
    val bodyRatio: Double get() = if (totalRange > 0.0) bodySize / totalRange else 0.0

    companion object {
        fun fromReconstructed(rc: CandleColorDetector.ReconstructedCandle): CandleBar {
            val safeOpen = rc.open.coerceAtLeast(1e-8)
            val safeClose = rc.close.coerceAtLeast(1e-8)
            val safeHigh = maxOf(safeOpen, safeClose, rc.high)
            val safeLow = minOf(safeOpen, safeClose, rc.low).coerceAtLeast(1e-8)
            return CandleBar(
                index = rc.index,
                open = safeOpen,
                high = safeHigh,
                low = safeLow,
                close = safeClose,
                isBullish = rc.isBullish,
                isDoji = rc.isDoji
            )
        }
    }
}

data class SupportResistanceLevel(
    val price: Double,
    val isResistance: Boolean,
    val touchCount: Int,
    val lastTouchIndex: Int
)

data class IndicatorSnapshot(
    val candleCount: Int,
    val lastClose: Double,
    val ema20: Double,
    val ema50: Double,
    val prevEma20: Double,
    val rsi14: Double,
    val prevRsi14: Double,
    val atr14: Double,
    val bbUpper: Double,
    val bbMiddle: Double,
    val bbLower: Double,
    val bbWidthPercent: Double,
    val nearestSupport: SupportResistanceLevel?,
    val nearestResistance: SupportResistanceLevel?
)

data class SignalDecision(
    val direction: TradeDirection,
    val score: Int,
    val confidencePercent: Int,
    val asset: String,
    val timeframe: String,
    val expiry: String,
    val gatekeeperPassed: Boolean,
    val blockedReason: String? = null,
    val reasons: List<String> = emptyList(),
    val indicators: IndicatorSnapshot? = null
) {
    val isActionable: Boolean
        get() = gatekeeperPassed && direction != TradeDirection.NO_TRADE
}
