package com.otcanalyzer.pro

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

object AnalysisLogger {

    private const val FILE_NAME = "analysis_history.jsonl"

    data class AnalysisEntry(
        val timeframe: String = "Unknown",
        val expiry: String = "Unknown",
        val quality: String = "Unknown",
        val zoom: String = "Unknown",
        val scale: String = "Unknown",
        val candleSummary: String = "Unknown",
        val regionSummary: String = "Unknown",
        val ocrSummary: String = "Unknown",
        val processingMs: Long = 0L,
        val status: String = "Completed",
        val asset: String = "Unknown",
        val direction: String = "NO_TRADE",
        val score: Int = 0,
        val reasons: List<String> = emptyList(),
        val outcome: String = "PENDING"
    )

    data class AuditSummary(
        val totalScans: Int,
        val totalSignals: Int,
        val wins: Int,
        val losses: Int,
        val winRatePercent: Double,
        val formattedSummary: String
    )

    private val executor = Executors.newSingleThreadExecutor()

    fun log(
        context: Context,
        entry: AnalysisEntry
    ) {
        val appContext = context.applicationContext

        executor.execute {
            try {
                val record = JSONObject().apply {
                    put("timestamp", System.currentTimeMillis())
                    put("type", "SCAN")
                    put("asset", entry.asset)
                    put("timeframe", entry.timeframe)
                    put("expiry", entry.expiry)
                    put("direction", entry.direction)
                    put("score", entry.score)
                    put("outcome", entry.outcome)
                    put("reasons", entry.reasons.joinToString(" | "))
                    put("quality", entry.quality)
                    put("zoom", entry.zoom)
                    put("scale", entry.scale)
                    put("candles", entry.candleSummary)
                    put("region", entry.regionSummary)
                    put("ocr", entry.ocrSummary)
                    put("processingMs", entry.processingMs)
                    put("status", entry.status)
                }

                val file = File(appContext.filesDir, FILE_NAME)
                file.appendText(record.toString() + "\n")
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun logDecision(
        context: Context,
        decision: SignalDecision,
        processingMs: Long,
        scaleSummary: String = "Calibrated",
        candleSummary: String = ""
    ) {
        log(
            context = context,
            entry = AnalysisEntry(
                asset = decision.asset,
                timeframe = decision.timeframe,
                expiry = decision.expiry,
                direction = decision.direction.name,
                score = decision.score,
                reasons = decision.reasons,
                scale = scaleSummary,
                candleSummary = candleSummary,
                processingMs = processingMs,
                status = if (decision.isActionable) "SIGNAL_${decision.direction.name}" else "NO_TRADE",
                outcome = if (decision.isActionable) "PENDING" else "SKIPPED"
            )
        )
    }

    fun recordDemoOutcome(
        context: Context,
        isWin: Boolean,
        assetOverride: String? = null,
        timeframeOverride: String? = null
    ) {
        val appContext = context.applicationContext
        val outcomeLabel = if (isWin) "WIN" else "LOSS"

        executor.execute {
            try {
                val file = File(appContext.filesDir, FILE_NAME)
                var lastAsset = assetOverride ?: "Unknown"
                var lastTf = timeframeOverride ?: "M1"
                var lastDir = "UNKNOWN"
                var lastScore = 0

                if (file.exists()) {
                    val lastSignalLine = file.readLines()
                        .lastOrNull { line ->
                            line.contains("\"direction\":\"BUY\"") ||
                                line.contains("\"direction\":\"SELL\"")
                        }
                    if (lastSignalLine != null) {
                        val prevJson = JSONObject(lastSignalLine)
                        if (assetOverride == null) lastAsset = prevJson.optString("asset", lastAsset)
                        if (timeframeOverride == null) lastTf = prevJson.optString("timeframe", lastTf)
                        lastDir = prevJson.optString("direction", lastDir)
                        lastScore = prevJson.optInt("score", 0)
                    }
                }

                val record = JSONObject().apply {
                    put("timestamp", System.currentTimeMillis())
                    put("type", "OUTCOME")
                    put("asset", lastAsset)
                    put("timeframe", lastTf)
                    put("direction", lastDir)
                    put("score", lastScore)
                    put("outcome", outcomeLabel)
                    put("status", "DEMO_$outcomeLabel")
                }

                file.appendText(record.toString() + "\n")
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun getAuditSummary(context: Context): AuditSummary {
        val file = File(context.applicationContext.filesDir, FILE_NAME)
        if (!file.exists()) {
            return AuditSummary(0, 0, 0, 0, 0.0, "Demo Audit: 0 trades logged yet")
        }

        return try {
            var totalScans = 0
            var totalSignals = 0
            var wins = 0
            var losses = 0

            for (line in file.readLines()) {
                if (line.isBlank()) continue
                val obj = JSONObject(line)
                val type = obj.optString("type", "SCAN")
                if (type == "OUTCOME") {
                    when (obj.optString("outcome")) {
                        "WIN" -> wins++
                        "LOSS" -> losses++
                    }
                } else {
                    totalScans++
                    val dir = obj.optString("direction", "NO_TRADE")
                    if (dir == "BUY" || dir == "SELL") {
                        totalSignals++
                    }
                }
            }

            val graded = wins + losses
            val winRate = if (graded > 0) (wins * 100.0) / graded else 0.0
            val formatted = String.format(
                Locale.US,
                "Demo Audit: %dW / %dL (%.1f%% WR) | Signals: %d",
                wins, losses, winRate, totalSignals
            )

            AuditSummary(
                totalScans = totalScans,
                totalSignals = totalSignals,
                wins = wins,
                losses = losses,
                winRatePercent = winRate,
                formattedSummary = formatted
            )
        } catch (e: Exception) {
            AuditSummary(0, 0, 0, 0, 0.0, "Audit read error")
        }
    }

    fun readLatest(
        context: Context,
        limit: Int = 20
    ): List<String> {
        val file = File(context.applicationContext.filesDir, FILE_NAME)
        if (!file.exists()) return emptyList()

        return try {
            file.readLines()
                .filter { it.isNotBlank() }
                .takeLast(limit)
                .reversed()
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun readFormattedLogs(
        context: Context,
        limit: Int = 15
    ): List<String> {
        val rawLines = readLatest(context, limit)
        val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

        return rawLines.mapNotNull { line ->
            try {
                val obj = JSONObject(line)
                val timeStr = timeFmt.format(Date(obj.optLong("timestamp", 0L)))
                val type = obj.optString("type", "SCAN")
                val asset = obj.optString("asset", "?")
                val tf = obj.optString("timeframe", "?")
                val dir = obj.optString("direction", "NO_TRADE")
                val score = obj.optInt("score", 0)

                if (type == "OUTCOME") {
                    val outcome = obj.optString("outcome", "?")
                    "[$timeStr] $outcome — $asset ($tf) $dir"
                } else {
                    val ms = obj.optLong("processingMs", 0L)
                    "[$timeStr] $asset $tf → $dir ($score/100, ${ms}ms)"
                }
            } catch (e: Exception) {
                null
            }
        }
    }
}
