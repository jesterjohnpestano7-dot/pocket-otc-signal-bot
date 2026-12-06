package com.otcanalyzer.pro

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private val backgroundColor = Color.rgb(15, 23, 42)
    private val cardColor = Color.rgb(30, 41, 59)
    private val greenColor = Color.rgb(34, 197, 94)
    private val whiteColor = Color.WHITE

    private lateinit var timeframeText: TextView
    private lateinit var expiryText: TextView
    private lateinit var statusText: TextView
    private lateinit var auditText: TextView

    private var selectedTimeframe = "1 Minute"
    private var selectedExpiry = "1 Minute"

    private val requestCode = 1001

    private val timeframes = arrayOf(
        "5 Seconds", "10 Seconds", "15 Seconds",
        "30 Seconds", "1 Minute", "2 Minutes",
        "5 Minutes", "15 Minutes", "30 Minutes",
        "1 Hour"
    )

    private val expiries = arrayOf(
        "15 Seconds", "30 Seconds", "1 Minute",
        "2 Minutes", "3 Minutes", "5 Minutes",
        "10 Minutes", "15 Minutes", "30 Minutes",
        "1 Hour"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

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

        val scrollView = ScrollView(this)
        scrollView.setBackgroundColor(backgroundColor)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(28))
        }

        scrollView.addView(layout)
        setContentView(scrollView)

        addText(layout, "OTC ANALYZER PRO", 26f, greenColor)
        addText(layout, "Advanced OTC Chart Analyzer", 14f, whiteColor)

        addSpace(layout, 20)

        statusText = addCard(
            layout,
            "ANALYZER STATUS",
            "Waiting for chart connection"
        )

        addSpace(layout, 12)

        auditText = addCard(
            layout,
            "DEMO WIN-RATE AUDIT",
            AnalysisLogger.getAuditSummary(this).formattedSummary
        )

        addSpace(layout, 12)

        timeframeText = addCard(
            layout,
            "DEFAULT TIMEFRAME (FALLBACK)",
            selectedTimeframe
        )

        addSpace(layout, 12)

        expiryText = addCard(
            layout,
            "DEFAULT EXPIRY (FALLBACK)",
            selectedExpiry
        )

        addSpace(layout, 20)

        addButton(layout, "START CHART ANALYSIS") {
            requestScreenCapture()
        }

        addButton(layout, "STOP SCREEN CAPTURE") {
            stopScreenCapture()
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

        addSpace(layout, 20)

        addText(layout, "OTC Analyzer Pro v1.3", 12f, Color.LTGRAY)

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
    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_DEFAULT_TIMEFRAME = "default_timeframe"
        const val EXTRA_DEFAULT_EXPIRY = "default_expiry"

        private const val CHANNEL_ID = "chart_capture"
        private const val NOTIFICATION_ID = 1001
        private const val GEAR1_INTERVAL_MS = 1000L
        private const val SIGNAL_COOLDOWN_MS = 180_000L
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int
    ): Int {
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        intent.getStringExtra(EXTRA_DEFAULT_TIMEFRAME)?.takeIf { it.isNotBlank() }?.let {
            lastKnownTimeframe = it
        }
        intent.getStringExtra(EXTRA_DEFAULT_EXPIRY)?.takeIf { it.isNotBlank() }?.let {
            lastKnownExpiry = it
        }
