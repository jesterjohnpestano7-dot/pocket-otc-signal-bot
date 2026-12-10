package com.otcanalyzer.pro

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private val OVERLAY_REQUEST_CODE = 100
    private val CAPTURE_REQUEST_CODE = 101
    private val EXPORT_FILE_REQUEST_CODE = 102

    private var selectedTimeframe = "M1"
    private var selectedExpiry = "1m"
    private var selectedExpiryMode = ExpiryMode.DYNAMIC
    private var highConfidenceOnly = false
    private var defaultTradeAmount = 100.0
    private var ghostModeEnabled = false
    private var ghostDynamicDelaySec = 0

    private var guardLossEnabled = true
    private var guardWinEnabled = true
    private var guardStateEnabled = true
    private var demoGuardOverride = false

    private lateinit var overlayStatusText: TextView
    private lateinit var timeframeDisplayText: TextView
    private lateinit var expiryDisplayText: TextView
    private lateinit var expiryModeDisplayText: TextView
    private lateinit var signalQualityDisplayText: TextView
    private lateinit var tradeAmountDisplayText: TextView
    private lateinit var ghostModeDisplayText: TextView
    private lateinit var auditSummaryText: TextView
    private lateinit var logTextView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("otc_pro_prefs", Context.MODE_PRIVATE)
        selectedTimeframe = prefs.getString("default_tf", "M1") ?: "M1"
        selectedExpiry = prefs.getString("default_exp", "1m") ?: "1m"
        selectedExpiryMode = ExpiryMode.fromCode(prefs.getString("expiry_mode_code", "D"))
        highConfidenceOnly = prefs.getBoolean("high_confidence_only", false)
        defaultTradeAmount = prefs.getFloat("default_trade_amount", 100f).toDouble().coerceAtLeast(1.0)
        ghostModeEnabled = prefs.getBoolean("ghost_mode_enabled", false)
        ghostDynamicDelaySec = prefs.getInt("ghost_dynamic_delay_sec", 0)

        guardLossEnabled = prefs.getBoolean("guard_loss_enabled", true)
        guardWinEnabled = prefs.getBoolean("guard_win_enabled", true)
        guardStateEnabled = prefs.getBoolean("guard_state_enabled", true)
        demoGuardOverride = prefs.getBoolean("demo_guard_override", false)

        val scrollView = ScrollView(this).apply {
            setBackgroundColor(Color.rgb(18, 22, 28))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(44, 52, 44, 52)
        }

        val title = TextView(this).apply {
            text = "OTC Analyzer Pro"
            textSize = 25f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        }

        val subtitle = TextView(this).apply {
            text = "Prime Brain v2.1.3 • Ghost Shadow Testing • D/F/A Expiry • OTC & REG Audit"
            textSize = 12.5f
            setTextColor(Color.rgb(148, 163, 184))
            setPadding(0, 6, 0, 24)
        }

        root.addView(title)
        root.addView(subtitle)

        overlayStatusText = TextView(this).apply {
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(28, 24, 28, 24)
            setBackgroundColor(Color.rgb(30, 41, 59))
        }
        root.addView(overlayStatusText)
        root.addView(spacer(16))

        val overlayPermButton = createButton("1. GRANT OVERLAY PERMISSION", Color.rgb(37, 99, 235)) {
            requestOverlayPermission()
        }
        root.addView(overlayPermButton)
        root.addView(spacer(14))

        val startBtn = createButton("2. START CHART ANALYSIS", Color.rgb(16, 185, 129)) {
            startChartCapture()
        }
        root.addView(startBtn)
        root.addView(spacer(14))

        val stopBtn = createButton("STOP ANALYSIS", Color.rgb(220, 38, 38)) {
            stopService(Intent(this, ChartCaptureService::class.java))
            FloatingAnalyzerOverlay.hide()
            Toast.makeText(this, "Analyzer stopped", Toast.LENGTH_SHORT).show()
        }
        root.addView(stopBtn)
        root.addView(spacer(22))

        val settingsCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 24, 28, 24)
            setBackgroundColor(Color.rgb(30, 41, 59))
        }

        timeframeDisplayText = TextView(this).apply {
            text = "DEFAULT TIMEFRAME (FALLBACK): $selectedTimeframe"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(56, 189, 248))
        }
        settingsCard.addView(timeframeDisplayText)
        settingsCard.addView(spacer(8))

        val tfButton = createButton("SELECT TIMEFRAME", Color.rgb(51, 65, 85)) {
            showTimeframeDialog()
        }
        settingsCard.addView(tfButton)
        settingsCard.addView(spacer(14))

        expiryModeDisplayText = TextView(this).apply {
            text = "EXPIRY MODE [${selectedExpiryMode.code}]: ${selectedExpiryMode.label}"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(52, 211, 153))
        }
        settingsCard.addView(expiryModeDisplayText)
        settingsCard.addView(spacer(8))

        val expiryModeBtn = createButton("CYCLE EXPIRY MODE (D / F / A)", Color.rgb(14, 116, 144)) {
            selectedExpiryMode = selectedExpiryMode.next()
            getSharedPreferences("otc_pro_prefs", Context.MODE_PRIVATE)
                .edit()
                .putString("expiry_mode_code", selectedExpiryMode.code)
                .apply()
            FloatingAnalyzerOverlay.syncExpiryMode(selectedExpiryMode)
            refreshSettingsLabels()
        }
        settingsCard.addView(expiryModeBtn)
        settingsCard.addView(spacer(14))

        expiryDisplayText = TextView(this).apply {
            text = "FIXED / FALLBACK EXPIRY: $selectedExpiry"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(56, 189, 248))
        }
        settingsCard.addView(expiryDisplayText)
        settingsCard.addView(spacer(8))

        val expButton = createButton("SELECT FIXED / FALLBACK EXPIRY", Color.rgb(51, 65, 85)) {
            showExpiryDialog()
        }
        settingsCard.addView(expButton)
        settingsCard.addView(spacer(14))

        signalQualityDisplayText = TextView(this).apply {
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(250, 204, 21))
        }
        settingsCard.addView(signalQualityDisplayText)
        settingsCard.addView(spacer(8))

        val qualityBtn = createButton("TOGGLE SIGNAL QUALITY (STD 52+ / HC 68+)", Color.rgb(109, 40, 217)) {
            highConfidenceOnly = !highConfidenceOnly
            getSharedPreferences("otc_pro_prefs", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("high_confidence_only", highConfidenceOnly)
                .apply()
            refreshSettingsLabels()
        }
        settingsCard.addView(qualityBtn)
        settingsCard.addView(spacer(14))

        ghostModeDisplayText = TextView(this).apply {
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(192, 132, 252))
        }
        settingsCard.addView(ghostModeDisplayText)
        settingsCard.addView(spacer(8))

        val ghostToggleBtn = createButton("TOGGLE GHOST SHADOW TRADE (ON / OFF)", Color.rgb(124, 58, 237)) {
            ghostModeEnabled = !ghostModeEnabled
            getSharedPreferences("otc_pro_prefs", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("ghost_mode_enabled", ghostModeEnabled)
                .apply()
            FloatingAnalyzerOverlay.syncGhostMode(ghostModeEnabled)
            refreshSettingsLabels()
        }
        settingsCard.addView(ghostToggleBtn)
        settingsCard.addView(spacer(8))

        val ghostDelayBtn = createButton("SET GHOST [D] ENTRY DELAY (0s / 3s / 5s / 8s)", Color.rgb(71, 85, 105)) {
            showGhostDelayDialog()
        }
        settingsCard.addView(ghostDelayBtn)
        settingsCard.addView(spacer(14))

        tradeAmountDisplayText = TextView(this).apply {
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(226, 232, 240))
        }
        settingsCard.addView(tradeAmountDisplayText)
        settingsCard.addView(spacer(8))

        val amountBtn = createButton("SET DEFAULT TRADE AMOUNT ($)", Color.rgb(51, 65, 85)) {
            showTradeAmountDialog()
        }
        settingsCard.addView(amountBtn)
        settingsCard.addView(spacer(12))

        val guardBtn = createButton("SESSION GUARDS & DEMO OVERRIDE", Color.rgb(180, 83, 9)) {
            showSessionGuardsDialog()
        }
        settingsCard.addView(guardBtn)

        root.addView(settingsCard)
        root.addView(spacer(20))

        val auditCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 24, 28, 24)
            setBackgroundColor(Color.rgb(30, 41, 59))
        }

        val auditTitle = TextView(this).apply {
            text = "PERFORMANCE AUDIT (OTC vs REGULAR)"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(52, 211, 153))
        }
        auditCard.addView(auditTitle)
        auditCard.addView(spacer(8))

        auditSummaryText = TextView(this).apply {
            text = "Loading stats..."
            textSize = 12.5f
            setTextColor(Color.rgb(226, 232, 240))
        }
        auditCard.addView(auditSummaryText)
        auditCard.addView(spacer(14))

        val visionBtn = createButton("VIEW LAST VISION SCAN", Color.rgb(14, 116, 144)) {
            showLastVisionDialog()
        }
        auditCard.addView(visionBtn)
        auditCard.addView(spacer(10))

        val visionHistBtn = createButton("VIEW AUTO SCAN VISION HISTORY (15)", Color.rgb(3, 105, 161)) {
            showVisionHistoryDialog()
        }
        auditCard.addView(visionHistBtn)
        auditCard.addView(spacer(10))

        val journalBtn = createButton("VIEW TRADE JOURNAL (3-SNAPSHOT)", Color.rgb(124, 58, 237)) {
            showTradeJournalDialog()
        }
        auditCard.addView(journalBtn)
        auditCard.addView(spacer(10))

        val resetAuditBtn = createButton("RESET DEMO AUDIT (KEEP JOURNAL)", Color.rgb(71, 85, 105)) {
            AlertDialog.Builder(this)
                .setTitle("Reset Demo Win-Rate Counter?")
                .setMessage("Clears the W/L/R counter for a fresh session while keeping your saved 3-snapshot Trade Journal intact.")
                .setPositiveButton("Reset Counter") { _, _ ->
                    AnalysisLogger.resetDemoAudit(this)
                    auditSummaryText.postDelayed({ refreshLogsAndAudit() }, 200L)
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        auditCard.addView(resetAuditBtn)

        root.addView(auditCard)
        root.addView(spacer(20))

        val logHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val logTitle = TextView(this).apply {
            text = "SIGNAL HISTORY & EXPORT"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(56, 189, 248))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val exportBtn = Button(this).apply {
            text = "Save Log"
            textSize = 12f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(37, 99, 235))
            setOnClickListener { launchSaveExportPicker() }
        }

        logHeaderRow.addView(logTitle)
        logHeaderRow.addView(exportBtn)
        root.addView(logHeaderRow)
        root.addView(spacer(8))

        logTextView = TextView(this).apply {
            text = "No analyses logged yet."
            textSize = 12f
            setTextColor(Color.rgb(203, 213, 225))
            setBackgroundColor(Color.rgb(30, 41, 59))
            setPadding(24, 24, 24, 24)
        }
        root.addView(logTextView)

        scrollView.addView(root)
        setContentView(scrollView)
        refreshSettingsLabels()
    }

    private fun refreshSettingsLabels() {
        timeframeDisplayText.text = "DEFAULT TIMEFRAME (FALLBACK): $selectedTimeframe"
        expiryModeDisplayText.text = "EXPIRY MODE [${selectedExpiryMode.code}]: ${selectedExpiryMode.label}"
        expiryDisplayText.text = "FIXED / FALLBACK EXPIRY: $selectedExpiry"
        signalQualityDisplayText.text = if (highConfidenceOnly) {
            "SIGNAL QUALITY: HIGH CONFIDENCE ONLY (68+ pts)"
        } else {
            "SIGNAL QUALITY: STANDARD (52+ pts)"
        }
        val delayLabel = if (ghostDynamicDelaySec == 0) {
            "0s (Instant Candle Open)"
        } else {
            "+${ghostDynamicDelaySec}s Human Delay in [D] Mode"
        }
        ghostModeDisplayText.text = if (ghostModeEnabled) {
            "GHOST TRADE [G]: ON • $delayLabel"
        } else {
            "GHOST TRADE [G]: OFF • $delayLabel"
        }
        tradeAmountDisplayText.text = String.format(
            Locale.US,
            "DEFAULT TRADE AMOUNT (FALLBACK): $%.2f",
            defaultTradeAmount
        )
    }

    private fun showGhostDelayDialog() {
        val labels = arrayOf(
            "0s — Instant Candle Open (Own Pace)",
            "+3s — Fast Human Adjustment ([D] Mode Only)",
            "+5s — Normal Human Adjustment ([D] Mode Only)",
            "+8s — Slow Human Adjustment ([D] Mode Only)"
        )
        val values = arrayOf(0, 3, 5, 8)
        AlertDialog.Builder(this)
            .setTitle("Ghost [D] Dynamic Entry Delay")
            .setItems(labels) { _, which ->
                ghostDynamicDelaySec = values[which]
                getSharedPreferences("otc_pro_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putInt("ghost_dynamic_delay_sec", ghostDynamicDelaySec)
                    .apply()
                refreshSettingsLabels()
            }
            .show()
    }

    private fun showTradeAmountDialog() {
        val input = EditText(this).apply {
            setText(String.format(Locale.US, "%.0f", defaultTradeAmount))
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle("Default Trade Amount ($)")
            .setMessage("Used for P/L calculation whenever Pocket Option's Amount box is not readable on screen.")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val parsed = input.text.toString().trim().toDoubleOrNull()
                if (parsed != null && parsed in 1.0..50000.0) {
                    defaultTradeAmount = parsed
                    getSharedPreferences("otc_pro_prefs", Context.MODE_PRIVATE)
                        .edit()
                        .putFloat("default_trade_amount", parsed.toFloat())
                        .apply()
                    refreshSettingsLabels()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showSessionGuardsDialog() {
        val prefs = getSharedPreferences("otc_pro_prefs", Context.MODE_PRIVATE)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(44, 24, 44, 12)
        }

        val lossCb = CheckBox(this).apply {
            text = "Loss Guard: Pause after 3 daily losses"
            isChecked = guardLossEnabled
        }
        val winCb = CheckBox(this).apply {
            text = "Win Guard: Stop at +5 net wins / withdraw"
            isChecked = guardWinEnabled
        }
        val stateCb = CheckBox(this).apply {
            text = "Trader State Guard: Pause after 6 PM or >4h"
            isChecked = guardStateEnabled
        }
        val overrideCb = CheckBox(this).apply {
            text = "Demo Data-Collection Override (Bypass guards for testing)"
            isChecked = demoGuardOverride
        }

        container.addView(lossCb)
        container.addView(winCb)
        container.addView(stateCb)
        container.addView(overrideCb)

        AlertDialog.Builder(this)
            .setTitle("Session Gatekeepers & Demo Override")
            .setView(container)
            .setPositiveButton("Save") { _, _ ->
                guardLossEnabled = lossCb.isChecked
                guardWinEnabled = winCb.isChecked
                guardStateEnabled = stateCb.isChecked
                demoGuardOverride = overrideCb.isChecked
                prefs.edit()
                    .putBoolean("guard_loss_enabled", guardLossEnabled)
                    .putBoolean("guard_win_enabled", guardWinEnabled)
                    .putBoolean("guard_state_enabled", guardStateEnabled)
                    .putBoolean("demo_guard_override", demoGuardOverride)
                    .apply()
                Toast.makeText(this, "Session guards updated", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

     private fun showLastVisionDialog() {
        val debugFile = File(cacheDir, ChartCaptureService.DEBUG_VISION_FILE)
        if (!debugFile.exists()) {
            Toast.makeText(this, "No vision scan recorded yet — run SCAN or AUTO first", Toast.LENGTH_SHORT).show()
            return
        }
        val bmp = BitmapFactory.decodeFile(debugFile.absolutePath)
        if (bmp == null) {
            Toast.makeText(this, "Could not load debug vision image", Toast.LENGTH_SHORT).show()
            return
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 20, 24, 12)
        }
        val caption = TextView(this).apply {
            text = "Yellow = Chart Crop | Cyan = OCR Price Lines | Green/Red = Reconstructed OHLC"
            textSize = 11.5f
            setPadding(0, 0, 0, 12)
        }
        val imgView = ImageView(this).apply {
            setImageBitmap(bmp)
            adjustViewBounds = true
        }
        container.addView(caption)
        container.addView(imgView)

        AlertDialog.Builder(this)
            .setTitle("Bot Vision View (Last Scan)")
            .setView(container)
            .setNeutralButton("Save Photo") { _, _ ->
                val saved = AnalysisLogger.saveBitmapToGallery(this, bmp, "LastScan")
                Toast.makeText(this, if (saved != null) "Saved $saved" else "Save failed", Toast.LENGTH_SHORT).show()
            }
            .setPositiveButton("Close") { _, _ -> bmp.recycle() }
            .setOnDismissListener { if (!bmp.isRecycled) bmp.recycle() }
            .show()
    }

    private fun showVisionHistoryDialog() {
        val records = AnalysisLogger.readVisionHistory(this)
        if (records.isEmpty()) {
            Toast.makeText(this, "No AUTO/SCAN vision history yet — run a scan first", Toast.LENGTH_SHORT).show()
            return
        }
        val timeFmt = SimpleDateFormat("hh:mm:ss a", Locale.getDefault())
        val labels = records.mapIndexed { idx, r ->
            "#${idx + 1} [${r.triggerType}] ${r.asset} (${r.timeframe}→${r.expiry}) • ${r.direction} (${r.score}pts) • ${timeFmt.format(Date(r.timestamp))}"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Auto & Manual Vision History (${records.size})")
            .setItems(labels) { _, which ->
                showSingleVisionHistoryRecord(records[which], which + 1)
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showSingleVisionHistoryRecord(rec: AnalysisLogger.VisionScanRecord, scanNumber: Int = 0) {
        val timeFmt = SimpleDateFormat("hh:mm:ss a", Locale.getDefault())
        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 20, 28, 20)
        }
        val metaText = TextView(this).apply {
            text = "Trigger: ${rec.triggerType} (${rec.orientation}) • Market: ${rec.marketType}\n" +
                "Pair: ${rec.asset} (${rec.timeframe}→${rec.expiry}) • Result: ${rec.direction} (${rec.score}pts)\n" +
                "Time: ${timeFmt.format(Date(rec.timestamp))}\n" +
                "Detail: ${rec.summary}"
            textSize = 12f
            setPadding(0, 0, 0, 14)
        }
        box.addView(metaText)

        val f = File(rec.imagePath)
        val bmp = if (f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null
        if (bmp != null) {
            val iv = ImageView(this).apply {
                setImageBitmap(bmp)
                adjustViewBounds = true
            }
            box.addView(iv)
        }
        scroll.addView(box)

        val prefix = if (scanNumber > 0) "#$scanNumber • " else ""
        val builder = AlertDialog.Builder(this)
            .setTitle("${prefix}Vision Scan • ${rec.asset}")
            .setView(scroll)
            .setPositiveButton("Back to List") { _, _ -> showVisionHistoryDialog() }
            .setNegativeButton("Close", null)

        if (bmp != null) {
            val safeAsset = rec.asset.replace(Regex("[^A-Za-z0-9]"), "_")
            builder.setNeutralButton("Save Photo") { _, _ ->
                val saved = AnalysisLogger.saveBitmapToGallery(this, bmp, "Scan${scanNumber}_${safeAsset}")
                Toast.makeText(this, if (saved != null) "Saved $saved" else "Save failed", Toast.LENGTH_SHORT).show()
            }
        }
        builder.show()
    }

    private fun showTradeJournalDialog() {
        val records = AnalysisLogger.readTradeJournal(this)
        if (records.isEmpty()) {
            Toast.makeText(this, "No 3-snapshot trades recorded yet", Toast.LENGTH_SHORT).show()
            return
        }
        val timeFmt = SimpleDateFormat("hh:mm:ss a", Locale.getDefault())
        val labels = records.mapIndexed { idx, r ->
            val pSign = if (r.pnlDelta >= 0) "+" else "-"
            val pnlStr = if (r.outcome in listOf("WIN", "LOSS", "REFUND")) {
                String.format(Locale.US, " (%s$%.2f)", pSign, kotlin.math.abs(r.pnlDelta))
            } else ""
            val ghostTag = if (r.isGhost) "[GHOST] " else ""
            "#${idx + 1} $ghostTag[${r.marketType}/${r.orientation}] ${r.asset} ${r.direction} (${r.score}pts • ${r.expiry}[${r.expiryMode}]) • ${r.outcome}$pnlStr • ${timeFmt.format(Date(r.signalTimestamp))}"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Trade Journal (${records.size} Sets)")
            .setItems(labels) { _, which ->
                showTradeJournalDetail(records[which], which + 1)
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showTradeJournalDetail(rec: AnalysisLogger.TradeJournalRecord, tradeNumber: Int = 0) {
        val timeFmt = SimpleDateFormat("hh:mm:ss a", Locale.getDefault())
        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 20, 28, 20)
        }

        val pSign = if (rec.pnlDelta >= 0) "+" else "-"
        val execType = if (rec.isGhost) "GHOST SHADOW TRADE" else "USER TRADE"
        val priceLine = if (rec.entryPrice > 0.0 || rec.exitPrice > 0.0) {
            String.format(Locale.US, "\nSpot Prices: Entry %.5f → Exit %.5f", rec.entryPrice, rec.exitPrice)
        } else ""

        val meta = TextView(this).apply {
            text = String.format(
                Locale.US,
                "Type: %s • Market: %s (%s) • Asset: %s\nSignal: %s %dpts (%s → %s [Mode %s])\nStake: $%.2f @ %d%% • Outcome: %s (%s$%.2f)%s\nCalibration: %s\nRules: %s\nSignal: %s | Entry: %s | Result: %s",
                execType, rec.marketType, rec.orientation, rec.asset,
                rec.direction, rec.score, rec.timeframe, rec.expiry, rec.expiryMode,
                rec.tradeAmount, rec.payoutPercent, rec.outcome, pSign, kotlin.math.abs(rec.pnlDelta), priceLine,
                rec.scaleSummary, rec.reasons,
                timeFmt.format(Date(rec.signalTimestamp)),
                if (rec.entryTimestamp > 0L) timeFmt.format(Date(rec.entryTimestamp)) else "Not logged",
                if (rec.resultTimestamp > 0L) timeFmt.format(Date(rec.resultTimestamp)) else "Not graded"
            )
            textSize = 12f
            setPadding(0, 0, 0, 14)
        }
        box.addView(meta)

        val safeAsset = rec.asset.replace(Regex("[^A-Za-z0-9]"), "_")
        val steps = listOf(
            Triple("1. SIGNAL SNAPSHOT (${timeFmt.format(Date(rec.signalTimestamp))})", rec.signalImagePath, "01_Signal"),
            Triple("2. ENTRY SNAPSHOT (${if (rec.entryTimestamp > 0L) timeFmt.format(Date(rec.entryTimestamp)) else "N/A"})", rec.entryImagePath, "02_Entry"),
            Triple("3. RESULT SNAPSHOT (${if (rec.resultTimestamp > 0L) timeFmt.format(Date(rec.resultTimestamp)) else "N/A"})", rec.resultImagePath, "03_Result")
        )

        for ((titleStr, path, stageTag) in steps) {
            val headerRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 12, 0, 6)
            }

            val lbl = TextView(this).apply {
                text = titleStr
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            headerRow.addView(lbl)

            val f = File(path)
            val bmp = if (path.isNotEmpty() && f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null
            if (bmp != null) {
                val saveStageBtn = Button(this).apply {
                    text = "SAVE PHOTO"
                    textSize = 11f
                    setTextColor(Color.rgb(34, 197, 94))
                    setBackgroundColor(Color.TRANSPARENT)
                    setOnClickListener {
                        val saved = AnalysisLogger.saveBitmapToGallery(
                            this@MainActivity,
                            bmp,
                            "Trade${tradeNumber}_${safeAsset}_${stageTag}"
                        )
                        Toast.makeText(
                            this@MainActivity,
                            if (saved != null) "Saved $saved" else "Save failed",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                headerRow.addView(saveStageBtn)
            }

            box.addView(headerRow)

            if (bmp != null) {
                val iv = ImageView(this).apply {
                    setImageBitmap(bmp)
                    adjustViewBounds = true
                }
                box.addView(iv)
            } else {
                val missing = TextView(this).apply {
                    text = "(Snapshot not captured)"
                    textSize = 11.5f
                }
                box.addView(missing)
            }
        }

        scroll.addView(box)
        val numPrefix = if (tradeNumber > 0) "#$tradeNumber • " else ""
        AlertDialog.Builder(this)
            .setTitle("$numPrefix${rec.asset} • ${rec.outcome}")
            .setView(scroll)
            .setPositiveButton("Back to List") { _, _ -> showTradeJournalDialog() }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun launchSaveExportPicker() {
        val fileName = "otc_analyzer_audit_${SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())}.txt"
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, fileName)
        }
        try {
            startActivityForResult(intent, EXPORT_FILE_REQUEST_CODE)
        } catch (e: Exception) {
            Toast.makeText(this, "Save picker error: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onResume() {
        super.onResume()
        val prefs = getSharedPreferences("otc_pro_prefs", Context.MODE_PRIVATE)
        selectedExpiryMode = ExpiryMode.fromCode(prefs.getString("expiry_mode_code", selectedExpiryMode.code))
        ghostModeEnabled = prefs.getBoolean("ghost_mode_enabled", ghostModeEnabled)
        ghostDynamicDelaySec = prefs.getInt("ghost_dynamic_delay_sec", ghostDynamicDelaySec)
        refreshSettingsLabels()
        updateOverlayStatus()
        refreshLogsAndAudit()
    }

    private fun refreshLogsAndAudit() {
        val summary = AnalysisLogger.getAuditSummary(this)
        auditSummaryText.text = summary.formattedSummary

        val recentLogs = AnalysisLogger.readFormattedLogs(this, 12)
        logTextView.text = if (recentLogs.isEmpty()) {
            "No analyses logged yet."
        } else {
            recentLogs.joinToString("\n\n")
        }
    }

    private fun updateOverlayStatus() {
        val enabled =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)

        if (enabled) {
            overlayStatusText.text = "Overlay Permission: GRANTED ✓"
            overlayStatusText.setTextColor(Color.rgb(52, 211, 153))
        } else {
            overlayStatusText.text = "Overlay Permission: REQUIRED (Tap Step 1)"
            overlayStatusText.setTextColor(Color.rgb(248, 113, 113))
        }
    }

    private fun showTimeframeDialog() {
        val timeframes = arrayOf("S5", "S15", "S30", "M1", "M2", "M3", "M5", "M15", "M30", "H1", "H4")
        AlertDialog.Builder(this)
            .setTitle("Select Default Chart Timeframe")
            .setItems(timeframes) { _, which ->
                selectedTimeframe = timeframes[which]
                getSharedPreferences("otc_pro_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putString("default_tf", selectedTimeframe)
                    .apply()
                refreshSettingsLabels()
            }
            .show()
    }

    private fun showExpiryDialog() {
        val expiryLabels = arrayOf("15 Seconds", "30 Seconds", "1 Minute", "2 Minutes", "3 Minutes", "5 Minutes", "15 Minutes", "30 Minutes", "1 Hour", "4 Hours")
        val expiryCodes = arrayOf("15s", "30s", "1m", "2m", "3m", "5m", "15m", "30m", "1h", "4h")

        AlertDialog.Builder(this)
            .setTitle("Select Fixed / Fallback Expiry")
            .setItems(expiryLabels) { _, which ->
                selectedExpiry = expiryCodes[which]
                getSharedPreferences("otc_pro_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putString("default_exp", selectedExpiry)
                    .apply()
                refreshSettingsLabels()
            }
            .show()
    }

    private fun requestOverlayPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivityForResult(intent, OVERLAY_REQUEST_CODE)
        } else {
            Toast.makeText(this, "Overlay permission already granted", Toast.LENGTH_SHORT).show()
        }
    }

    private fun startChartCapture() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Please grant Overlay Permission first", Toast.LENGTH_SHORT).show()
            requestOverlayPermission()
            return
        }

        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), CAPTURE_REQUEST_CODE)
    }

    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode == OVERLAY_REQUEST_CODE) {
            updateOverlayStatus()
        }

        if (requestCode == EXPORT_FILE_REQUEST_CODE && resultCode == Activity.RESULT_OK && data?.data != null) {
            val uri = data.data!!
            try {
                val textData = AnalysisLogger.buildExportText(this)
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(textData.toByteArray(Charsets.UTF_8))
                }
                Toast.makeText(this, "Audit log saved ✓", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this, "Save failed: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }

        if (requestCode == CAPTURE_REQUEST_CODE && resultCode == Activity.RESULT_OK && data != null) {
            val serviceIntent = Intent(this, ChartCaptureService::class.java).apply {
                putExtra(ChartCaptureService.EXTRA_RESULT_CODE, resultCode)
                putExtra(ChartCaptureService.EXTRA_RESULT_DATA, data)
                putExtra(ChartCaptureService.EXTRA_DEFAULT_TIMEFRAME, selectedTimeframe)
                putExtra(ChartCaptureService.EXTRA_DEFAULT_EXPIRY, selectedExpiry)
                putExtra(ChartCaptureService.EXTRA_AUTO_COOLDOWN_MS, 45_000L)
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }

            Toast.makeText(this, "OTC Analyzer Pro started", Toast.LENGTH_SHORT).show()
        }
    }

    private fun createButton(
        label: String,
        bgColor: Int,
        onClick: () -> Unit
    ): Button {
        return Button(this).apply {
            text = label
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setBackgroundColor(bgColor)
            setPadding(24, 30, 24, 30)
            setOnClickListener { onClick() }
        }
    }

    private fun spacer(heightDp: Int): View {
        return View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                heightDp
            )
        }
    }
}

