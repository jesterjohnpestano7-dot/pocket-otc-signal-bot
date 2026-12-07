package com.otcanalyzer.pro

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File

class MainActivity : Activity() {

    private val backgroundColor = Color.rgb(15, 23, 42)
    private val cardColor = Color.rgb(30, 41, 59)
    private val greenColor = Color.rgb(34, 197, 94)
    private val whiteColor = Color.WHITE

    private lateinit var timeframeText: TextView
    private lateinit var expiryText: TextView
    private lateinit var cooldownText: TextView
    private lateinit var statusText: TextView
    private lateinit var auditText: TextView

    private var selectedTimeframe = "1 Minute"
    private var selectedExpiry = "1 Minute"
    private var selectedCooldown = "55 Seconds (1 M1 Candle)"

    private val requestCode = 1001

    private val timeframes = arrayOf(
        "5 Seconds", "10 Seconds", "15 Seconds",
        "30 Seconds", "1 Minute", "2 Minutes",
        "5 Minutes", "15 Minutes", "30 Minutes",
        "1 Hour", "4 Hours"
    )

    private val expiries = arrayOf(
        "3 Seconds", "5 Seconds", "15 Seconds", "30 Seconds",
        "1 Minute", "2 Minutes", "3 Minutes", "5 Minutes",
        "15 Minutes", "30 Minutes", "1 Hour", "4 Hours"
    )

    private val cooldownOptions = arrayOf(
        "30 Seconds",
        "55 Seconds (1 M1 Candle)",
        "2 Minutes",
        "3 Minutes"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("otc_pro_prefs", Context.MODE_PRIVATE)
        selectedCooldown = prefs.getString("auto_cooldown_label", "55 Seconds (1 M1 Candle)")
            ?: "55 Seconds (1 M1 Candle)"

        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    2001
                )
            }
        }

        val scrollView = ScrollView(this).apply {
            setBackgroundColor(backgroundColor)
            clipToPadding = false
            setOnApplyWindowInsetsListener { view, insets ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val bars = insets.getInsets(WindowInsets.Type.systemBars())
                    view.setPadding(bars.left, bars.top, bars.right, bars.bottom + dp(24))
                } else {
                    @Suppress("DEPRECATION")
                    view.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom + dp(24))
                }
                insets
            }
        }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(24))
        }

        scrollView.addView(layout)
        setContentView(scrollView)

        addText(layout, "OTC ANALYZER PRO", 26f, greenColor)
        addText(layout, "Advanced OTC Chart Analyzer", 14f, whiteColor)
        addSpace(layout, 16)

        statusText = addCard(
            layout,
            "ANALYZER STATUS",
            "Waiting for chart connection"
        )

        addSpace(layout, 10)

        auditText = addCard(
            layout,
            "DEMO WIN-RATE AUDIT",
            AnalysisLogger.getAuditSummary(this).formattedSummary
        )

        addSpace(layout, 10)

        cooldownText = addCard(
            layout,
            "AUTO-SCAN COOLDOWN (WHEN SKIPPED)",
            selectedCooldown
        )

        addSpace(layout, 10)

        timeframeText = addCard(
            layout,
            "DEFAULT TIMEFRAME (FALLBACK)",
            selectedTimeframe
        )

        addSpace(layout, 10)

        expiryText = addCard(
            layout,
            "DEFAULT EXPIRY (FALLBACK)",
            selectedExpiry
        )

        addSpace(layout, 16)

        addButton(layout, "START CHART ANALYSIS") {
            requestScreenCapture()
        }

        addButton(layout, "STOP SCREEN CAPTURE") {
            stopScreenCapture()
        }

        addButton(layout, "VIEW LAST VISION SCAN") {
            showLastVisionDebugDialog()
        }

        addButton(layout, "SELECT AUTO COOLDOWN") {
            showSelectionDialog(
                "Select Auto-Scan Cooldown",
                cooldownOptions,
                selectedCooldown
            ) { choice ->
                selectedCooldown = choice
                cooldownText.text = choice
                getSharedPreferences("otc_pro_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putString("auto_cooldown_label", choice)
                    .apply()
            }
        }

        addButton(layout, "SELECT TIMEFRAME") {
            showSelectionDialog(
                "Select Default Candle Timeframe",
                timeframes,
                selectedTimeframe
            ) { choice ->
                selectedTimeframe = choice
                timeframeText.text = choice
            }
        }

        addButton(layout, "SELECT EXPIRY") {
            showSelectionDialog(
                "Select Default Trade Expiry",
                expiries,
                selectedExpiry
            ) { choice ->
                selectedExpiry = choice
                expiryText.text = choice
            }
        }

        addButton(layout, "SIGNAL HISTORY & AUDIT") {
            showSignalHistoryDialog()
        }

        addSpace(layout, 16)

        addText(layout, "OTC Analyzer Pro v2.1", 12f, Color.LTGRAY)

        addText(
            layout,
            "Signal-only application. Manual trading only.",
            12f,
            Color.LTGRAY
        )
    }

    override fun onResume() {
        super.onResume()
        if (::auditText.isInitialized) {
            auditText.text = AnalysisLogger.getAuditSummary(this).formattedSummary
        }
    }

    private fun requestScreenCapture() {
        if (!Settings.canDrawOverlays(this)) {
            showMessage("Please grant 'Display over other apps' permission first.")
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            return
        }

        val manager = getSystemService(
            Context.MEDIA_PROJECTION_SERVICE
        ) as MediaProjectionManager

        val captureIntent = manager.createScreenCaptureIntent()
        startActivityForResult(captureIntent, requestCode)
    }
    @Deprecated("Use of startActivityForResult for screen capture")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode != this.requestCode) return

        if (resultCode == RESULT_OK && data != null) {
            val serviceIntent = Intent(
                this,
                ChartCaptureService::class.java
            ).apply {
                putExtra(ChartCaptureService.EXTRA_RESULT_CODE, resultCode)
                putExtra(ChartCaptureService.EXTRA_RESULT_DATA, data)
                putExtra(ChartCaptureService.EXTRA_DEFAULT_TIMEFRAME, formatShortTimeframe(selectedTimeframe))
                putExtra(ChartCaptureService.EXTRA_DEFAULT_EXPIRY, formatShortExpiry(selectedExpiry))
                putExtra(ChartCaptureService.EXTRA_AUTO_COOLDOWN_MS, parseCooldownMs(selectedCooldown))
            }

            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(serviceIntent)
                } else {
                    startService(serviceIntent)
                }

                statusText.text = "Capture active (${formatShortTimeframe(selectedTimeframe)} • ${selectedCooldown.substringBefore(" (")})"
            } catch (e: Exception) {
                statusText.text = "Screen capture failed"
                showMessage("Could not start screen capture: ${e.message}")
            }
        } else {
            statusText.text = "Screen capture permission denied"
            showMessage("Screen capture was cancelled.")
        }
    }

    private fun stopScreenCapture() {
        stopService(Intent(this, ChartCaptureService::class.java))
        statusText.text = "Screen capture stopped"
        auditText.text = AnalysisLogger.getAuditSummary(this).formattedSummary
        showMessage("Screen capture stopped.")
    }

    private fun showLastVisionDebugDialog() {
        val debugFile = File(cacheDir, ChartCaptureService.DEBUG_VISION_FILE)
        if (!debugFile.exists()) {
            showMessage("No vision scan captured yet. Run SCAN or AUTO on a live chart first.")
            return
        }
        val bmp = BitmapFactory.decodeFile(debugFile.absolutePath)
        if (bmp == null) {
            showMessage("Could not load vision debug image.")
            return
        }
        val imageView = ImageView(this).apply {
            setImageBitmap(bmp)
            adjustViewBounds = true
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        AlertDialog.Builder(this)
            .setTitle("Bot Vision View (Yellow=Crop, Cyan=Axis, G/R=Candles)")
            .setView(imageView)
            .setPositiveButton("Close") { _, _ ->
                if (!bmp.isRecycled) bmp.recycle()
            }
            .setOnDismissListener {
                if (!bmp.isRecycled) bmp.recycle()
            }
            .show()
    }

    private fun showSignalHistoryDialog() {
        val summary = AnalysisLogger.getAuditSummary(this)
        val logs = AnalysisLogger.readFormattedLogs(this, 25)
        auditText.text = summary.formattedSummary

        val bodyText = if (logs.isEmpty()) {
            "${summary.formattedSummary}\n\nNo scans or demo outcomes logged yet.\nUse +IN then ✓W / ✕L on the overlay during live testing."
        } else {
            "${summary.formattedSummary}\n\n${logs.joinToString("\n\n")}"
        }

        AlertDialog.Builder(this)
            .setTitle("Signal History & Demo Audit")
            .setMessage(bodyText)
            .setPositiveButton("Close", null)
            .show()
    }

    private fun parseCooldownMs(label: String): Long {
        return when {
            label.startsWith("30") -> 30_000L
            label.startsWith("2 ") -> 120_000L
            label.startsWith("3 ") -> 180_000L
            else -> 55_000L
        }
    }

    private fun formatShortTimeframe(label: String): String {
        return when (label) {
            "5 Seconds" -> "S5"
            "10 Seconds" -> "S10"
            "15 Seconds" -> "S15"
            "30 Seconds" -> "S30"
            "1 Minute" -> "M1"
            "2 Minutes" -> "M2"
            "5 Minutes" -> "M5"
            "15 Minutes" -> "M15"
            "30 Minutes" -> "M30"
            "1 Hour" -> "H1"
            "4 Hours" -> "H4"
            else -> "M1"
        }
    }
    private fun formatShortExpiry(label: String): String {
        return when (label) {
            "3 Seconds" -> "00:00:03"
            "5 Seconds" -> "00:00:05"
            "15 Seconds" -> "00:00:15"
            "30 Seconds" -> "00:00:30"
            "1 Minute" -> "00:01:00"
            "2 Minutes" -> "00:02:00"
            "3 Minutes" -> "00:03:00"
            "5 Minutes" -> "00:05:00"
            "15 Minutes" -> "00:15:00"
            "30 Minutes" -> "00:30:00"
            "1 Hour" -> "01:00:00"
            "4 Hours" -> "04:00:00"
            else -> "00:01:00"
        }
    }

    private fun addText(parent: LinearLayout, value: String, size: Float, color: Int): TextView {
        val text = TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            setPadding(0, dp(6), 0, dp(6))
        }
        parent.addView(text)
        return text
    }

    private fun addCard(parent: LinearLayout, heading: String, value: String): TextView {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setBackgroundColor(cardColor)
        }
        addText(card, heading, 12f, Color.LTGRAY)
        val valueText = addText(card, value, 16f, whiteColor)
        parent.addView(
            card,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        return valueText
    }

    private fun addButton(parent: LinearLayout, label: String, action: () -> Unit) {
        val button = Button(this).apply {
            text = label
            setOnClickListener { action() }
        }
        parent.addView(
            button,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        )
    }

    private fun showSelectionDialog(
        title: String,
        options: Array<String>,
        current: String,
        onSelected: (String) -> Unit
    ) {
        val checked = options.indexOf(current)
        AlertDialog.Builder(this)
            .setTitle(title)
            .setSingleChoiceItems(options, checked) { dialog, which ->
                onSelected(options[which])
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showMessage(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun addSpace(parent: LinearLayout, height: Int) {
        val space = TextView(this)
        parent.addView(space, LinearLayout.LayoutParams(1, dp(height)))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
