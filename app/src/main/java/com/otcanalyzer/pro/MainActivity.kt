
package com.otcanalyzer.pro

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.graphics.Color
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

    private var selectedTimeframe = "1 Minute"
    private var selectedExpiry = "5 Minutes"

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

        addSpace(layout, 24)

        addCard(layout, "ANALYZER STATUS", "Waiting for chart connection")

        addSpace(layout, 12)

        timeframeText = addCard(
            layout, "SELECTED TIMEFRAME", selectedTimeframe
        )

        addSpace(layout, 12)

        expiryText = addCard(
            layout, "SELECTED EXPIRY", selectedExpiry
        )

        addSpace(layout, 12)

        addCard(layout, "SIGNAL", "NO TRADE")

        addSpace(layout, 24)

        addButton(layout, "START CHART ANALYSIS") {
            showMessage("Chart analysis will be implemented in the next stage.")
        }

        addButton(layout, "SELECT TIMEFRAME") {
            showSelectionDialog(
                "Select Candle Timeframe",
                timeframes,
                selectedTimeframe
            ) { choice ->
                selectedTimeframe = choice
                timeframeText.text = choice
            }
        }

        addButton(layout, "SELECT EXPIRY") {
            showSelectionDialog(
                "Select Trade Expiry",
                expiries,
                selectedExpiry
            ) { choice ->
                selectedExpiry = choice
                expiryText.text = choice
            }
        }

        addButton(layout, "SIGNAL HISTORY") {
            showMessage("Signal history will be implemented in a later stage.")
        }

        addSpace(layout, 24)

        addText(layout, "OTC Analyzer Pro v1.1", 12f, Color.LTGRAY)
        addText(
            layout,
            "Signal-only application. Manual trading only.",
            12f,
            Color.LTGRAY
        )
    }

    private fun addText(
        parent: LinearLayout,
        value: String,
        size: Float,
        color: Int
    ): TextView {
        val text = TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            setPadding(0, dp(6), 0, dp(6))
        }
        parent.addView(text)
        return text
    }

    private fun addCard(
        parent: LinearLayout,
        heading: String,
        value: String
    ): TextView {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setBackgroundColor(cardColor)
        }

        addText(card, heading, 12f, Color.LTGRAY)
        val valueText = addText(card, value, 19f, whiteColor)

        parent.addView(
            card,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        return valueText
    }

    private fun addButton(
        parent: LinearLayout,
        label: String,
        action: () -> Unit
    ) {
        val button = Button(this).apply {
            text = label
            setOnClickListener { action() }
        }

        parent.addView(
            button,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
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
        parent.addView(
            space,
            LinearLayout.LayoutParams(1, dp(height))
        )
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }
}
