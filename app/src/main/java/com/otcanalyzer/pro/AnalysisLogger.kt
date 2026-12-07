package com.otcanalyzer.pro

import android.content.Context
import android.content.res.Configuration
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
        val outcome: String = "PENDING",
        val orientation: String = "UNKNOWN"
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

    private fun detectOrientationLabel(context: Context): String {
        val orientation = context.resources.configuration.orientation
        return if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
            "LANDSCAPE"
        } else {
            "PORTRAIT"
        }
    }

    fun log(
        context: Context,
        entry: AnalysisEntry
    ) {
        val appContext = context.applicationContext
        val resolvedOrientation = if (entry.orientation == "UNKNOWN") {
            detectOrientationLabel(appContext)
        } else {
            entry.orientation
        }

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
                    put("orientation", resolvedOrientation)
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
                outcome = if (decision.isActionable) "PENDING" else "SKIPPED",
                orientation = detectOrientationLabel(context)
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
        val currentOrientation = detectOrientationLabel(appContext)

        executor.execute {
            try {
                val file = File(appContext.filesDir, FILE_NAME)
                var lastAsset = assetOverride ?: "Unknown"
                var lastTf = timeframeOverride ?: "M1"
                var lastExpiry = "1m"
                var lastDir = "UNKNOWN"
                var lastScore = 0
                var lastOrientation = currentOrientation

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
                        lastExpiry = prevJson.optString("expiry", lastExpiry)
                        lastDir = prevJson.optString("direction", lastDir)
                        lastScore = prevJson.optInt("score", 0)
                        lastOrientation = prevJson.optString("orientation", currentOrientation)
                    }
                }
                val record = JSONObject().apply {
                    put("timestamp", System.currentTimeMillis())
                    put("type", "OUTCOME")
                    put("asset", lastAsset)
                    put("timeframe", lastTf)
                    put("expiry", lastExpiry)
                    put("direction", lastDir)
                    put("score", lastScore)
                    put("outcome", outcomeLabel)
                    put("orientation", lastOrientation)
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
            val pairStats = linkedMapOf<String, IntArray>()
            val expiryStats = linkedMapOf<String, IntArray>()
            val modeStats = linkedMapOf<String, IntArray>()

            for (line in file.readLines()) {
                if (line.isBlank()) continue
                val obj = JSONObject(line)
                val type = obj.optString("type", "SCAN")
                if (type == "OUTCOME") {
                    val isWin = obj.optString("outcome") == "WIN"
                    val isLoss = obj.optString("outcome") == "LOSS"
                    if (isWin) wins++ else if (isLoss) losses++

                    if (isWin || isLoss) {
                        val asset = obj.optString("asset", "Unknown")
                        val pArr = pairStats.getOrPut(asset) { intArrayOf(0, 0) }
                        if (isWin) pArr[0]++ else pArr[1]++

                        val rawExp = obj.optString("expiry", "1m")
                        val expKey = if (rawExp == "00:01:00") "1m" else if (rawExp == "00:03:00") "3m" else rawExp
                        val eArr = expiryStats.getOrPut(expKey) { intArrayOf(0, 0) }
                        if (isWin) eArr[0]++ else eArr[1]++

                        val modeKey = obj.optString("orientation", "UNKNOWN")
                        if (modeKey == "PORTRAIT" || modeKey == "LANDSCAPE") {
                            val mArr = modeStats.getOrPut(modeKey) { intArrayOf(0, 0) }
                            if (isWin) mArr[0]++ else mArr[1]++
                        }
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

            val topPairs = pairStats.entries
                .filter { it.key != "Unknown" && (it.value[0] + it.value[1]) > 0 }
                .sortedByDescending { it.value[0] + it.value[1] }
                .take(3)
                .joinToString(" • ") { (pair, wl) ->
                    val wr = (wl[0] * 100) / (wl[0] + wl[1])
                    "$pair: $wr% (${wl[0]}W/${wl[1]}L)"
                }

            val expBreakdown = expiryStats.entries
                .filter { (it.value[0] + it.value[1]) > 0 }
                .joinToString(" | ") { (exp, wl) ->
                    val wr = (wl[0] * 100) / (wl[0] + wl[1])
                    "$exp: $wr% (${wl[0]}W/${wl[1]}L)"
                }

            val modeBreakdown = modeStats.entries
                .filter { (it.value[0] + it.value[1]) > 0 }
                .joinToString(" | ") { (mode, wl) ->
                    val wr = (wl[0] * 100) / (wl[0] + wl[1])
                    "$mode: $wr% (${wl[0]}W/${wl[1]}L)"
                }

            val sb = StringBuilder()
            sb.append(String.format(Locale.US, "Overall: %dW / %dL (%.1f%% WR) • Signals: %d", wins, losses, winRate, totalSignals))
            if (modeBreakdown.isNotEmpty()) sb.append("\nMode: $modeBreakdown")
            if (expBreakdown.isNotEmpty()) sb.append("\nExpiry: $expBreakdown")
            if (topPairs.isNotEmpty()) sb.append("\nPairs: $topPairs")

            AuditSummary(
                totalScans = totalScans,
                totalSignals = totalSignals,
                wins = wins,
                losses = losses,
                winRatePercent = winRate,
                formattedSummary = sb.toString()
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
        val timeFmt = SimpleDateFormat("hh:mm:ss a", Locale.getDefault())

        return rawLines.mapNotNull { line ->
            try {
                val obj = JSONObject(line)
                val timeStr = timeFmt.format(Date(obj.optLong("timestamp", 0L)))
                val type = obj.optString("type", "SCAN")
                val asset = obj.optString("asset", "?")
                val tf = obj.optString("timeframe", "?")
                val exp = obj.optString("expiry", "1m")
                val dir = obj.optString("direction", "NO_TRADE")
                val score = obj.optInt("score", 0)
                val mode = obj.optString("orientation", "").take(4)

                if (type == "OUTCOME") {
                    val outcome = obj.optString("outcome", "?")
                    "[$timeStr] $outcome • $asset ($mode $tf→$exp) $dir"
                } else {
                    val ms = obj.optLong("processingMs", 0L)
                    "[$timeStr] $asset ($mode $tf→$exp) • $dir (${score}pts, ${ms}ms)"
                }
            } catch (e: Exception) {
                null
            }
        }
    }
}
