package com.otcanalyzer.pro

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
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
    private const val MAX_JOURNAL_PER_ORIENTATION = 50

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
        val payoutPercent: Int? = null,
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
        val journalCountPortrait: Int,
        val journalCountLandscape: Int,
        val formattedSummary: String
    )

    data class TradeJournalRecord(
        val tradeId: Long,
        val orientation: String,
        val asset: String,
        val timeframe: String,
        val expiry: String,
        val direction: String,
        val score: Int,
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

    private fun saveFullResJpeg(context: Context, bitmap: Bitmap, fileName: String): String {
        return try {
            val dir = File(context.applicationContext.filesDir, JOURNAL_DIR_NAME)
            if (!dir.exists()) dir.mkdirs()
            val outFile = File(dir, fileName)
            FileOutputStream(outFile).use { fos ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, fos)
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
                    if (entry.payoutPercent != null) put("payoutPercent", entry.payoutPercent)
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
        candleSummary: String = "",
        payoutPercent: Int? = null
    ) {
        log(
            context = context,
            entry = AnalysisEntry(
                asset = decision.asset,
                timeframe = decision.timeframe,
                expiry = decision.expiry,
                direction = decision.direction.name,
                score = decision.score,
                payoutPercent = payoutPercent,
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

    fun startTradeJournalSignal(
        context: Context,
        cleanBitmap: Bitmap,
        decision: SignalDecision,
        scaleSummary: String
    ) {
        if (!decision.isActionable) return
        val appContext = context.applicationContext
        val orientation = detectOrientationLabel(appContext)
        val tradeId = System.currentTimeMillis()
        activeJournalTradeId = tradeId
        val bmpCopy = cleanBitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return

        executor.execute {
            try {
                val sigPath = saveFullResJpeg(appContext, bmpCopy, "trade_${tradeId}_1_signal.jpg")
                val obj = JSONObject().apply {
                    put("tradeId", tradeId)
                    put("orientation", orientation)
                    put("asset", decision.asset)
                    put("timeframe", decision.timeframe)
                    put("expiry", decision.expiry)
                    put("direction", decision.direction.name)
                    put("score", decision.score)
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
                pruneJournalByOrientation(appContext)
            } catch (_: Exception) {
            } finally {
                if (!bmpCopy.isRecycled) bmpCopy.recycle()
            }
        }
    }

    fun recordTradeJournalEntry(
        context: Context,
        cleanBitmap: Bitmap
    ) {
        val targetId = activeJournalTradeId
        if (targetId <= 0L) return
        val appContext = context.applicationContext
        val entryTs = System.currentTimeMillis()
        val bmpCopy = cleanBitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return

        executor.execute {
            try {
                val entryPath = saveFullResJpeg(appContext, bmpCopy, "trade_${targetId}_2_entry.jpg")
                updateJournalRecord(appContext, targetId) { obj ->
                    obj.put("entryTimestamp", entryTs)
                    obj.put("entryImagePath", entryPath)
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
        isWin: Boolean
    ) {
        val targetId = activeJournalTradeId
        if (targetId <= 0L) return
        val appContext = context.applicationContext
        val resultTs = System.currentTimeMillis()
        val outcomeStr = if (isWin) "WIN" else "LOSS"
        val bmpCopy = cleanBitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return

        executor.execute {
            try {
                val resPath = saveFullResJpeg(appContext, bmpCopy, "trade_${targetId}_3_result.jpg")
                updateJournalRecord(appContext, targetId) { obj ->
                    obj.put("resultTimestamp", resultTs)
                    obj.put("resultImagePath", resPath)
                    obj.put("outcome", outcomeStr)
                }
                pruneJournalByOrientation(appContext)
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

    private fun pruneJournalByOrientation(appContext: Context) {
        val jFile = File(appContext.filesDir, JOURNAL_FILE_NAME)
        if (!jFile.exists()) return
        val records = jFile.readLines().filter { it.isNotBlank() }.mapNotNull {
            try { JSONObject(it) } catch (_: Exception) { null }
        }
        val portraitList = records.filter { it.optString("orientation") == "PORTRAIT" }
        val landscapeList = records.filter { it.optString("orientation") == "LANDSCAPE" }

        val toDelete = mutableListOf<JSONObject>()
        if (portraitList.size > MAX_JOURNAL_PER_ORIENTATION) {
            toDelete.addAll(portraitList.take(portraitList.size - MAX_JOURNAL_PER_ORIENTATION))
        }
        if (landscapeList.size > MAX_JOURNAL_PER_ORIENTATION) {
            toDelete.addAll(landscapeList.take(landscapeList.size - MAX_JOURNAL_PER_ORIENTATION))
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
                TradeJournalRecord(
                    tradeId = o.optLong("tradeId", 0L),
                    orientation = o.optString("orientation", "UNKNOWN"),
                    asset = o.optString("asset", "UNKNOWN"),
                    timeframe = o.optString("timeframe", "M1"),
                    expiry = o.optString("expiry", "1m"),
                    direction = o.optString("direction", "NO_TRADE"),
                    score = o.optInt("score", 0),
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
                // Non-destructive reset: clears W/L audit counters while preserving Trade Journal evidence
                val file = File(appContext.filesDir, FILE_NAME)
                if (file.exists()) file.writeText("")
            } catch (_: Exception) {
            }
        }
    }

    fun buildExportFile(context: Context): File? {
        return try {
            val appContext = context.applicationContext
            val outFile = File(appContext.cacheDir, "otc_analyzer_audit_export.txt")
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

            outFile.writeText(sb.toString())
            outFile
        } catch (_: Exception) {
            null
        }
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
        val appContext = context.applicationContext
        val journalRecords = readTradeJournal(appContext)
        val pCount = journalRecords.count { it.orientation == "PORTRAIT" }
        val lCount = journalRecords.count { it.orientation == "LANDSCAPE" }

        val file = File(appContext.filesDir, FILE_NAME)
        if (!file.exists() || file.readText().isBlank()) {
            return AuditSummary(
                0, 0, 0, 0, 0.0, pCount, lCount,
                "Demo Audit: 0 trades logged yet\nJournal: ${pCount}P / ${lCount}L saved"
            )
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
            sb.append("\nJournal: ${pCount}P / ${lCount}L full sets")
            if (modeBreakdown.isNotEmpty()) sb.append("\nMode: $modeBreakdown")
            if (expBreakdown.isNotEmpty()) sb.append("\nExpiry: $expBreakdown")
            if (topPairs.isNotEmpty()) sb.append("\nPairs: $topPairs")

            AuditSummary(
                totalScans = totalScans,
                totalSignals = totalSignals,
                wins = wins,
                losses = losses,
                winRatePercent = winRate,
                journalCountPortrait = pCount,
                journalCountLandscape = lCount,
                formattedSummary = sb.toString()
            )
        } catch (e: Exception) {
            AuditSummary(0, 0, 0, 0, 0.0, pCount, lCount, "Audit read error")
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

