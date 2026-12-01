
package com.otcanalyzer.pro

import android.app.Activity
import android.os.Bundle
import android.graphics.Color
import android.view.Gravity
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

        addCard(layout, "SELECTED TIMEFRAME", "1 Minute")

        addSpace(layout, 12)

        addCard(layout, "SELECTED EXPIRY", "5 Minutes")

        addSpace(layout, 12)

        addCard(layout, "SIGNAL", "NO TRADE")

        addSpace(layout, 24)

        addButton(layout, "START CHART ANALYSIS")
        addButton(layout, "SELECT TIMEFRAME")
        addButton(layout, "SELECT EXPIRY")
        addButton(layout, "SIGNAL HISTORY")

        addSpace(layout, 24)

        addText(
            layout,
            "OTC Analyzer Pro v1.0",
            12f,
            Color.LTGRAY
        )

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
    ) {
        val text = TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            setPadding(0, dp(6), 0, dp(6))
        }

        parent.addView(text)
    }

    private fun addCard(
        parent: LinearLayout,
        heading: String,
        value: String
    ) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setBackgroundColor(cardColor)
        }

        addText(card, heading, 12f, Color.LTGRAY)
        addText(card, value, 19f, whiteColor)

        parent.addView(
            card,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
    }

    private fun addButton(
        parent: LinearLayout,
        label: String
    ) {
        val button = Button(this).apply {
            text = label
            setOnClickListener {
                Toast.makeText(
                    this@MainActivity,
                    "Feature coming soon!",
                    Toast.LENGTH_SHORT
                ).show()
            }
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

    private fun addSpace(
        parent: LinearLayout,
        height: Int
    ) {
        val space = TextView(this)

        parent.addView(
            space,
            LinearLayout.LayoutParams(
                1,
                dp(height)
            )
        )
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }
}
