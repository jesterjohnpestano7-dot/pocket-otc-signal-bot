package com.otcanalyzer.pro

import android.content.ContentValues
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

object AnalysisLogger {

    private const val FILE_NAME = "analysis_history.jsonl"
    private const val JOURNAL_FILE_NAME = "trade_journal.jsonl"
    private const val JOURNAL_DIR_NAME = "trade_journal_snaps"
    private const val VISION_HISTORY_FILE = "vision_scan_history.jsonl"
    private const val VISION_HISTORY_DIR = "vision_scan_snaps"
    private const val MAX_JOURNAL_PER_MARKET = 50
    private const val MAX_VISION_HISTORY = 15

    enum class TradeOutcome(val code: String) {
        WIN("WIN"),
        LOSS("LOSS"),
        REFUND("REFUND")
    }

    data class AnalysisEntry(
        val timeframe: String = "Unknown",
        val expiry: String = "Unknown",
        val expiryMode: String = "D",
        val quality: String = "Unknown",
        val zoom: String = "Unknown",
        val scale: String = "Unknown",
        val candleSummary: String = "Unknown",
        val regionSummary: String = "Unknown",
        val ocrSummary: String = "Unknown",
        val processingMs: Long = 0L,
        val status: String = "Completed",
        val asset: String = "Unknown",
        val isOtc: Boolean = true,
        val direction: String = "NO_TRADE",
        val score: Int = 0,
        val payoutPercent: Int? = null,
        val tradeAmount: Double? = null,
        val reasons: List<String> = emptyList(),
        val outcome: String = "PENDING",
        val orientation: String = "UNKNOWN",
        val isGhost: Boolean = false
    )

    data class AuditSummary(
        val totalScans: Int,
        val totalSignals: Int,
        val wins: Int,
        val losses: Int,
        val refunds: Int,
        val winRatePercent: Double,
        val netProfitLoss: Double,
        val journalCountOtc: Int,
        val journalCountReg: Int,
        val formattedSummary: String
    )

    data class TradeJournalRecord(
        val tradeId: Long,
        val orientation: String,
        val marketType: String,
        val isGhost: Boolean,
        val asset: String,
        val timeframe: String,
        val expiry: String,
        val expiryMode: String,
        val direction: String,
        val score: Int,
        val payoutPercent: Int,
        val tradeAmount: Double,
        val pnlDelta: Double,
        val entryPrice: Double,
        val exitPrice: Double,
        val reasons: String,
        val scaleSummary: String,
        val signalTimestamp: Long,
        val entryTimestamp: Long,
        val resultTimestamp: Long,
        val outcome: String,
        val signalImagePath: String,
        val entryImagePath: String,
        val resultImagePath: String
    )

    data class VisionScanRecord(
        val scanId: Long,
        val timestamp: Long,
        val orientation: String,
        val marketType: String,
        val asset: String,
        val timeframe: String,
        val expiry: String,
        val direction: String,
        val score: Int,
        val triggerType: String,
        val summary: String,
        val imagePath: String
    )

    private val executor = Executors.newSingleThreadExecutor()

    @Volatile
    private var activeJournalTradeId: Long = 0L

    fun detectOrientationLabel(context: Context): String {
        val orientation = context.resources.configuration.orientation
        return if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
            "LANDSCAPE"
        } else {
            "PORTRAIT"
        }
    }

    fun resolveMarketType(asset: String, isOtcFlag: Boolean = false): String {
        return if (isOtcFlag || asset.contains("OTC", ignoreCase = true)) "OTC" else "REGULAR"
    }

    private fun saveJpeg(context: Context, dirName: String, bitmap: Bitmap, fileName: String, quality: Int = 90): String {
        return try {
            val dir = File(context.applicationContext.filesDir, dirName)
            if (!dir.exists()) dir.mkdirs()
            val outFile = File(dir, fileName)
            FileOutputStream(outFile).use { fos ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality, fos)
            }
            outFile.absolutePath
        } catch (_: Exception) {
            ""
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
        val marketType = resolveMarketType(entry.asset, entry.isOtc)

        executor.execute {
            try {
                val record = JSONObject().apply {
                    put("timestamp", System.currentTimeMillis())
                    put("type", "SCAN")
                    put("marketType", marketType)
                    put("isGhost", entry.isGhost)
                    put("asset", entry.asset)
                    put("timeframe", entry.timeframe)
                    put("expiry", entry.expiry)
                    put("expiryMode", entry.expiryMode)
                    put("direction", entry.direction)
                    put("score", entry.score)
                    if (entry.payoutPercent != null) put("payoutPercent", entry.payoutPercent)
                    if (entry.tradeAmount != null) put("tradeAmount", entry.tradeAmount)
                    put("outcome", entry.outcome)
                    put("orientation", resolvedOrientation)
                    put("reasons", entry.reasons.joinToString(" | "))
                    put("scale", entry.scale)
                    put("candles", entry.candleSummary)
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
        candleSummary: String = "",
        payoutPercent: Int? = null,
        tradeAmount: Double? = null,
        expiryModeCode: String = "D",
        isGhost: Boolean = false
    ) {
        log(
            context = context,
            entry = AnalysisEntry(
                asset = decision.asset,
                isOtc = decision.asset.contains("OTC", ignoreCase = true),
                timeframe = decision.timeframe,
                expiry = decision.expiry,
                expiryMode = expiryModeCode,
                direction = decision.direction.name,
                score = decision.score,
                payoutPercent = payoutPercent,
                tradeAmount = tradeAmount,
                reasons = decision.reasons,
                scale = scaleSummary,
                candleSummary = candleSummary,
                processingMs = processingMs,
                status = if (decision.isActionable) "SIGNAL_${decision.direction.name}" else "NO_TRADE",
                outcome = if (decision.isActionable) "PENDING" else "SKIPPED",
                orientation = detectOrientationLabel(context),
                isGhost = isGhost
            )
        )
    }

    fun saveVisionHistoryFrame(
        context: Context,
        debugBitmap: Bitmap,
        decision: SignalDecision,
        isManualTrigger: Boolean,
        scaleSummary: String
    ) {
        val appContext = context.applicationContext
        val orientation = detectOrientationLabel(appContext)
        val marketType = resolveMarketType(decision.asset)
        val scanId = System.currentTimeMillis()
        val bmpCopy = debugBitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return

        executor.execute {
            try {
                val imgPath = saveJpeg(appContext, VISION_HISTORY_DIR, bmpCopy, "vision_${scanId}.jpg", 82)
                val obj = JSONObject().apply {
                    put("scanId", scanId)
                    put("timestamp", scanId)
                    put("orientation", orientation)
                    put("marketType", marketType)
                    put("asset", decision.asset)
                    put("timeframe", decision.timeframe)
                    put("expiry", decision.expiry)
                    put("direction", decision.direction.name)
                    put("score", decision.score)
                    put("triggerType", if (isManualTrigger) "MANUAL" else "AUTO")
                    put("summary", "${decision.blockedReason ?: decision.reasons.firstOrNull() ?: "OK"} | $scaleSummary")
                    put("imagePath", imgPath)
                }
                val vFile = File(appContext.filesDir, VISION_HISTORY_FILE)
                vFile.appendText(obj.toString() + "\n")

                val lines = vFile.readLines().filter { it.isNotBlank() }
                if (lines.size > MAX_VISION_HISTORY) {
                    val toDrop = lines.take(lines.size - MAX_VISION_HISTORY)
                    for (dropLine in toDrop) {
                        try {
                            val oldPath = JSONObject(dropLine).optString("imagePath", "")
                            if (oldPath.isNotEmpty()) File(oldPath).delete()
                        } catch (_: Exception) {
                        }
                    }
                    val kept = lines.takeLast(MAX_VISION_HISTORY)
                    vFile.writeText(kept.joinToString("\n") + "\n")
                }
            } catch (_: Exception) {
            } finally {
                if (!bmpCopy.isRecycled) bmpCopy.recycle()
            }
        }
    }

    fun readVisionHistory(context: Context): List<VisionScanRecord> {
        val vFile = File(context.applicationContext.filesDir, VISION_HISTORY_FILE)
        if (!vFile.exists()) return emptyList()
        return vFile.readLines().filter { it.isNotBlank() }.mapNotNull { line ->
            try {
                val o = JSONObject(line)
                VisionScanRecord(
                    scanId = o.optLong("scanId", 0L),
                    timestamp = o.optLong("timestamp", 0L),
                    orientation = o.optString("orientation", "UNKNOWN"),
                    marketType = o.optString("marketType", "OTC"),
                    asset = o.optString("asset", "UNKNOWN"),
                    timeframe = o.optString("timeframe", "M1"),
                    expiry = o.optString("expiry", "1m"),
                    direction = o.optString("direction", "NO_TRADE"),
                    score = o.optInt("score", 0),
                    triggerType = o.optString("triggerType", "AUTO"),
                    summary = o.optString("summary", ""),
                    imagePath = o.optString("imagePath", "")
                )
            } catch (_: Exception) {
                null
            }
        }.reversed()
    }
    fun startTradeJournalSignal(
        context: Context,
        cleanBitmap: Bitmap,
        decision: SignalDecision,
        scaleSummary: String,
        payoutPercent: Int = 92,
        tradeAmount: Double = 100.0,
        expiryModeCode: String = "D",
        isGhost: Boolean = false
    ): Long {
        if (!decision.isActionable) return 0L
        val appContext = context.applicationContext
        val orientation = detectOrientationLabel(appContext)
        val marketType = resolveMarketType(decision.asset)
        val tradeId = System.currentTimeMillis()
        activeJournalTradeId = tradeId
        val bmpCopy = cleanBitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return tradeId

        executor.execute {
            try {
                val sigPath = saveJpeg(appContext, JOURNAL_DIR_NAME, bmpCopy, "trade_${tradeId}_1_signal.jpg", 92)
                val obj = JSONObject().apply {
                    put("tradeId", tradeId)
                    put("orientation", orientation)
                    put("marketType", marketType)
                    put("isGhost", isGhost)
                    put("asset", decision.asset)
                    put("timeframe", decision.timeframe)
                    put("expiry", decision.expiry)
                    put("expiryMode", expiryModeCode)
                    put("direction", decision.direction.name)
                    put("score", decision.score)
                    put("payoutPercent", payoutPercent)
                    put("tradeAmount", tradeAmount)
                    put("pnlDelta", 0.0)
                    put("entryPrice", 0.0)
                    put("exitPrice", 0.0)
                    put("reasons", decision.reasons.joinToString(" | "))
                    put("scaleSummary", scaleSummary)
                    put("signalTimestamp", tradeId)
                    put("entryTimestamp", 0L)
                    put("resultTimestamp", 0L)
                    put("outcome", "SIGNAL_ONLY")
                    put("signalImagePath", sigPath)
                    put("entryImagePath", "")
                    put("resultImagePath", "")
                }
                val jFile = File(appContext.filesDir, JOURNAL_FILE_NAME)
                jFile.appendText(obj.toString() + "\n")
                pruneJournalByMarket(appContext)
            } catch (_: Exception) {
            } finally {
                if (!bmpCopy.isRecycled) bmpCopy.recycle()
            }
        }
        return tradeId
    }

    fun recordTradeJournalEntry(
        context: Context,
        cleanBitmap: Bitmap,
        tradeIdOverride: Long = 0L,
        entryPrice: Double = 0.0
    ) {
        val targetId = if (tradeIdOverride > 0L) tradeIdOverride else activeJournalTradeId
        if (targetId <= 0L) return
        val appContext = context.applicationContext
        val entryTs = System.currentTimeMillis()
        val bmpCopy = cleanBitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return

        executor.execute {
            try {
                val entryPath = saveJpeg(appContext, JOURNAL_DIR_NAME, bmpCopy, "trade_${targetId}_2_entry.jpg", 92)
                updateJournalRecord(appContext, targetId) { obj ->
                    obj.put("entryTimestamp", entryTs)
                    obj.put("entryImagePath", entryPath)
                    if (entryPrice > 0.0) obj.put("entryPrice", entryPrice)
                    obj.put("outcome", "OPEN")
                }
            } catch (_: Exception) {
            } finally {
                if (!bmpCopy.isRecycled) bmpCopy.recycle()
            }
        }
    }

    fun recordTradeJournalResult(
        context: Context,
        cleanBitmap: Bitmap,
        outcome: TradeOutcome,
        pnlDelta: Double,
        tradeIdOverride: Long = 0L,
        exitPrice: Double = 0.0
    ) {
        val targetId = if (tradeIdOverride > 0L) tradeIdOverride else activeJournalTradeId
        if (targetId <= 0L) return
        val appContext = context.applicationContext
        val resultTs = System.currentTimeMillis()
        val bmpCopy = cleanBitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return

        executor.execute {
            try {
                val resPath = saveJpeg(appContext, JOURNAL_DIR_NAME, bmpCopy, "trade_${targetId}_3_result.jpg", 92)
                updateJournalRecord(appContext, targetId) { obj ->
                    obj.put("resultTimestamp", resultTs)
                    obj.put("resultImagePath", resPath)
                    if (exitPrice > 0.0) obj.put("exitPrice", exitPrice)
                    obj.put("outcome", outcome.code)
                    obj.put("pnlDelta", pnlDelta)
                }
                pruneJournalByMarket(appContext)
            } catch (_: Exception) {
            } finally {
                if (!bmpCopy.isRecycled) bmpCopy.recycle()
            }
        }
    }
    private fun updateJournalRecord(
        appContext: Context,
        tradeId: Long,
        mutator: (JSONObject) -> Unit
    ) {
        val jFile = File(appContext.filesDir, JOURNAL_FILE_NAME)
        if (!jFile.exists()) return
        val lines = jFile.readLines().filter { it.isNotBlank() }.toMutableList()
        for (i in lines.indices.reversed()) {
            val obj = JSONObject(lines[i])
            if (obj.optLong("tradeId", 0L) == tradeId) {
                mutator(obj)
                lines[i] = obj.toString()
                break
            }
        }
        jFile.writeText(if (lines.isEmpty()) "" else lines.joinToString("\n") + "\n")
    }

    private fun pruneJournalByMarket(appContext: Context) {
        val jFile = File(appContext.filesDir, JOURNAL_FILE_NAME)
        if (!jFile.exists()) return
        val records = jFile.readLines().filter { it.isNotBlank() }.mapNotNull {
            try { JSONObject(it) } catch (_: Exception) { null }
        }
        val otcList = records.filter { resolveMarketType(it.optString("asset"), it.optString("marketType") == "OTC") == "OTC" }
        val regList = records.filter { resolveMarketType(it.optString("asset"), it.optString("marketType") == "OTC") == "REGULAR" }

        val toDelete = mutableListOf<JSONObject>()
        if (otcList.size > MAX_JOURNAL_PER_MARKET) {
            toDelete.addAll(otcList.take(otcList.size - MAX_JOURNAL_PER_MARKET))
        }
        if (regList.size > MAX_JOURNAL_PER_MARKET) {
            toDelete.addAll(regList.take(regList.size - MAX_JOURNAL_PER_MARKET))
        }
        if (toDelete.isEmpty()) return

        val deleteIds = toDelete.map { it.optLong("tradeId", 0L) }.toSet()
        for (obj in toDelete) {
            listOf("signalImagePath", "entryImagePath", "resultImagePath").forEach { key ->
                val path = obj.optString(key, "")
                if (path.isNotEmpty()) {
                    try { File(path).delete() } catch (_: Exception) {}
                }
            }
        }
        val kept = records.filter { it.optLong("tradeId", 0L) !in deleteIds }
        jFile.writeText(if (kept.isEmpty()) "" else kept.joinToString("\n") { it.toString() } + "\n")
    }

    fun readTradeJournal(context: Context): List<TradeJournalRecord> {
        val jFile = File(context.applicationContext.filesDir, JOURNAL_FILE_NAME)
        if (!jFile.exists()) return emptyList()
        return jFile.readLines().filter { it.isNotBlank() }.mapNotNull { line ->
            try {
                val o = JSONObject(line)
                val asset = o.optString("asset", "UNKNOWN")
                TradeJournalRecord(
                    tradeId = o.optLong("tradeId", 0L),
                    orientation = o.optString("orientation", "UNKNOWN"),
                    marketType = o.optString("marketType", resolveMarketType(asset)),
                    isGhost = o.optBoolean("isGhost", false),
                    asset = asset,
                    timeframe = o.optString("timeframe", "M1"),
                    expiry = o.optString("expiry", "1m"),
                    expiryMode = o.optString("expiryMode", "D"),
                    direction = o.optString("direction", "NO_TRADE"),
                    score = o.optInt("score", 0),
                    payoutPercent = o.optInt("payoutPercent", 92),
                    tradeAmount = o.optDouble("tradeAmount", 100.0),
                    pnlDelta = o.optDouble("pnlDelta", 0.0),
                    entryPrice = o.optDouble("entryPrice", 0.0),
                    exitPrice = o.optDouble("exitPrice", 0.0),
                    reasons = o.optString("reasons", ""),
                    scaleSummary = o.optString("scaleSummary", ""),
                    signalTimestamp = o.optLong("signalTimestamp", 0L),
                    entryTimestamp = o.optLong("entryTimestamp", 0L),
                    resultTimestamp = o.optLong("resultTimestamp", 0L),
                    outcome = o.optString("outcome", "SIGNAL_ONLY"),
                    signalImagePath = o.optString("signalImagePath", ""),
                    entryImagePath = o.optString("entryImagePath", ""),
                    resultImagePath = o.optString("resultImagePath", "")
                )
            } catch (_: Exception) {
                null
            }
        }.reversed()
    }

    fun resetDemoAudit(context: Context) {
        val appContext = context.applicationContext
        executor.execute {
            try {
                val file = File(appContext.filesDir, FILE_NAME)
                if (file.exists()) file.writeText("")
            } catch (_: Exception) {
            }
        }
    }

    fun buildExportText(context: Context): String {
        val appContext = context.applicationContext
        val summary = getAuditSummary(appContext).formattedSummary
        val historyFile = File(appContext.filesDir, FILE_NAME)
        val journalFile = File(appContext.filesDir, JOURNAL_FILE_NAME)

        val sb = StringBuilder()
        sb.append("=== OTC ANALYZER PRO AUDIT EXPORT ===\n")
        sb.append(summary).append("\n\n")
        sb.append("=== TRADE JOURNAL METADATA ===\n")
        if (journalFile.exists()) sb.append(journalFile.readText()).append("\n")
        sb.append("=== SCAN & OUTCOME HISTORY ===\n")
        if (historyFile.exists()) sb.append(historyFile.readText()).append("\n")
        return sb.toString()
    }
    fun computePnlDelta(outcome: TradeOutcome, tradeAmount: Double, payoutPercent: Int): Double {
        return when (outcome) {
            TradeOutcome.WIN -> tradeAmount * (payoutPercent.coerceIn(10, 120) / 100.0)
            TradeOutcome.LOSS -> -tradeAmount
            TradeOutcome.REFUND -> 0.0
        }
    }

    fun recordDemoOutcome(
        context: Context,
        outcome: TradeOutcome,
        assetOverride: String? = null,
        timeframeOverride: String? = null,
        amountOverride: Double? = null,
        payoutOverride: Int? = null,
        isGhost: Boolean = false
    ) {
        val appContext = context.applicationContext
        val currentOrientation = detectOrientationLabel(appContext)

        executor.execute {
            try {
                val file = File(appContext.filesDir, FILE_NAME)
                var lastAsset = assetOverride ?: "Unknown"
                var lastTf = timeframeOverride ?: "M1"
                var lastExpiry = "1m"
                var lastExpiryMode = "D"
                var lastDir = "UNKNOWN"
                var lastScore = 0
                var lastOrientation = currentOrientation
                var lastAmount = amountOverride ?: 100.0
                var lastPayout = payoutOverride ?: 92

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
                        lastExpiryMode = prevJson.optString("expiryMode", lastExpiryMode)
                        lastDir = prevJson.optString("direction", lastDir)
                        lastScore = prevJson.optInt("score", 0)
                        lastOrientation = prevJson.optString("orientation", currentOrientation)
                        if (amountOverride == null && prevJson.has("tradeAmount")) {
                            lastAmount = prevJson.optDouble("tradeAmount", lastAmount)
                        }
                        if (payoutOverride == null && prevJson.has("payoutPercent")) {
                            lastPayout = prevJson.optInt("payoutPercent", lastPayout)
                        }
                    }
                }

                val marketType = resolveMarketType(lastAsset)
                val pnlDelta = computePnlDelta(outcome, lastAmount, lastPayout)

                val record = JSONObject().apply {
                    put("timestamp", System.currentTimeMillis())
                    put("type", "OUTCOME")
                    put("marketType", marketType)
                    put("isGhost", isGhost)
                    put("asset", lastAsset)
                    put("timeframe", lastTf)
                    put("expiry", lastExpiry)
                    put("expiryMode", lastExpiryMode)
                    put("direction", lastDir)
                    put("score", lastScore)
                    put("tradeAmount", lastAmount)
                    put("payoutPercent", lastPayout)
                    put("pnlDelta", pnlDelta)
                    put("outcome", outcome.code)
                    put("orientation", lastOrientation)
                    put("status", if (isGhost) "GHOST_${outcome.code}" else "DEMO_${outcome.code}")
                }

                file.appendText(record.toString() + "\n")
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
    fun getAuditSummary(context: Context): AuditSummary {
        val appContext = context.applicationContext
        val journalRecords = readTradeJournal(appContext)
        val otcJCount = journalRecords.count { it.marketType == "OTC" }
        val regJCount = journalRecords.count { it.marketType == "REGULAR" }

        val file = File(appContext.filesDir, FILE_NAME)
        if (!file.exists() || file.readText().isBlank()) {
            return AuditSummary(
                0, 0, 0, 0, 0, 0.0, 0.0, otcJCount, regJCount,
                "Demo Audit: 0 trades logged yet\nJournal: ${otcJCount} OTC / ${regJCount} REG saved"
            )
        }

        return try {
            var totalScans = 0
            var totalSignals = 0
            var wins = 0
            var losses = 0
            var refunds = 0
            var netPnl = 0.0

            var userW = 0; var userL = 0; var userR = 0; var userPnl = 0.0
            var ghostW = 0; var ghostL = 0; var ghostR = 0; var ghostPnl = 0.0

            val marketStats = linkedMapOf<String, DoubleArray>()
            val modeStats = linkedMapOf<String, IntArray>()

            for (line in file.readLines()) {
                if (line.isBlank()) continue
                val obj = JSONObject(line)
                val type = obj.optString("type", "SCAN")
                if (type == "OUTCOME") {
                    val outcomeStr = obj.optString("outcome")
                    val isWin = outcomeStr == "WIN"
                    val isLoss = outcomeStr == "LOSS"
                    val isRefund = outcomeStr == "REFUND"
                    val isGhost = obj.optBoolean("isGhost", false)
                    val delta = obj.optDouble("pnlDelta", 0.0)

                    if (isWin) wins++ else if (isLoss) losses++ else if (isRefund) refunds++
                    netPnl += delta

                    if (isGhost) {
                        if (isWin) ghostW++ else if (isLoss) ghostL++ else if (isRefund) ghostR++
                        ghostPnl += delta
                    } else {
                        if (isWin) userW++ else if (isLoss) userL++ else if (isRefund) userR++
                        userPnl += delta
                    }

                    if (isWin || isLoss || isRefund) {
                        val asset = obj.optString("asset", "Unknown")
                        val mType = obj.optString("marketType", resolveMarketType(asset))
                        val mArr = marketStats.getOrPut(mType) { DoubleArray(4) }
                        if (isWin) mArr[0] += 1.0 else if (isLoss) mArr[1] += 1.0 else mArr[2] += 1.0
                        mArr[3] += delta

                        val orientKey = obj.optString("orientation", "UNKNOWN")
                        if ((orientKey == "PORTRAIT" || orientKey == "LANDSCAPE") && (isWin || isLoss)) {
                            val oArr = modeStats.getOrPut(orientKey) { intArrayOf(0, 0) }
                            if (isWin) oArr[0]++ else oArr[1]++
                        }
                    }
                } else {
                    totalScans++
                    val dir = obj.optString("direction", "NO_TRADE")
                    if (dir == "BUY" || dir == "SELL") totalSignals++
                }
            }

            val decisive = wins + losses
            val winRate = if (decisive > 0) (wins * 100.0) / decisive else 0.0
            val uWr = if (userW + userL > 0) (userW * 100.0) / (userW + userL) else 0.0
            val gWr = if (ghostW + ghostL > 0) (ghostW * 100.0) / (ghostW + ghostL) else 0.0
            val uSign = if (userPnl >= 0) "+" else "-"
            val gSign = if (ghostPnl >= 0) "+" else "-"

            val marketBreakdown = marketStats.entries.joinToString("\n") { (mkt, arr) ->
                val w = arr[0].toInt()
                val l = arr[1].toInt()
                val r = arr[2].toInt()
                val p = arr[3]
                val mWr = if (w + l > 0) (w * 100) / (w + l) else 0
                val pSign = if (p >= 0) "+" else "-"
                String.format(Locale.US, "• %s: %dW/%dL/%dR (%d%% WR) • %s$%.2f", mkt, w, l, r, mWr, pSign, kotlin.math.abs(p))
            }

            val orientBreakdown = modeStats.entries
                .filter { (it.value[0] + it.value[1]) > 0 }
                .joinToString(" | ") { (orient, wl) ->
                    val wr = (wl[0] * 100) / (wl[0] + wl[1])
                    "$orient: $wr% (${wl[0]}W/${wl[1]}L)"
                }

            val sb = StringBuilder()
            sb.append(
                String.format(
                    Locale.US,
                    "User: %dW/%dL/%dR (%.1f%% WR) • %s$%.2f\nGhost: %dW/%dL/%dR (%.1f%% WR) • %s$%.2f",
                    userW, userL, userR, uWr, uSign, kotlin.math.abs(userPnl),
                    ghostW, ghostL, ghostR, gWr, gSign, kotlin.math.abs(ghostPnl)
                )
            )
            if (marketBreakdown.isNotEmpty()) sb.append("\n$marketBreakdown")
            sb.append("\nJournal: ${otcJCount} OTC / ${regJCount} REG sets")
            if (orientBreakdown.isNotEmpty()) sb.append(" • $orientBreakdown")

            AuditSummary(
                totalScans = totalScans,
                totalSignals = totalSignals,
                wins = wins,
                losses = losses,
                refunds = refunds,
                winRatePercent = winRate,
                netProfitLoss = netPnl,
                journalCountOtc = otcJCount,
                journalCountReg = regJCount,
                formattedSummary = sb.toString()
            )
        } catch (e: Exception) {
            AuditSummary(0, 0, 0, 0, 0, 0.0, 0.0, otcJCount, regJCount, "Audit read error")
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
                val expMode = obj.optString("expiryMode", "D")
                val dir = obj.optString("direction", "NO_TRADE")
                val score = obj.optInt("score", 0)
                val ghostTag = if (obj.optBoolean("isGhost", false)) "[GHOST] " else ""

                if (type == "OUTCOME") {
                    val outcome = obj.optString("outcome", "?")
                    val delta = obj.optDouble("pnlDelta", 0.0)
                    val pSign = if (delta >= 0) "+" else "-"
                    String.format(
                        Locale.US,
                        "[%s] %s%s (%s$%.2f) • %s (%s→%s [%s]) %s",
                        timeStr, ghostTag, outcome, pSign, kotlin.math.abs(delta), asset, tf, exp, expMode, dir
                    )
                } else {
                    val ms = obj.optLong("processingMs", 0L)
                    "[$timeStr] $ghostTag$asset ($tf→$exp [$expMode]) • $dir (${score}pts, ${ms}ms)"
                }
        } catch (e: Exception) {
            null
           }
        }
    }

    fun saveBitmapToGallery(
        context: Context,
        bitmap: Bitmap,
        fileNamePrefix: String
    ): String? {
        return try {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val fileName = "${fileNamePrefix}_${stamp}.jpg"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/OTCAnalyzerPro")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
            fileName
        } catch (e: Exception) {
            null
        }
    }
}

