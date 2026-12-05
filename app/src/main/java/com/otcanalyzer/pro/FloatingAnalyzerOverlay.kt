
package com.otcanalyzer.pro

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object FloatingAnalyzerOverlay {

    private var windowManager: WindowManager? = null
    private var panel: LinearLayout? = null
    private var miniButton: TextView? = null
    private var overlayParams: WindowManager.LayoutParams? = null

    private var qualityText: TextView? = null
    private var zoomText: TextView? = null
    private var scaleText: TextView? = null
    private var candleText: TextView? = null
    private var regionText: TextView? = null
    private var analyzeAction: (() -> Unit)? = null
    private var historyText: TextView? = null
    private var historyScroll: ScrollView? = null

    fun show(context: Context) {

        if (panel != null) return

        windowManager = context.getSystemService(
            Context.WINDOW_SERVICE
        ) as WindowManager

        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 14, 18, 14)
            setBackgroundColor(Color.rgb(30, 30, 30))
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val title = TextView(context).apply {
            text = "OTC ANALYZER PRO"
            setTextColor(Color.WHITE)
            textSize = 14f
        }

        val minimizeButton = TextView(context).apply {
            text = "−"
            textSize = 22f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(14, 0, 14, 0)

            setOnClickListener {
                minimize(context)
            }
        }

        header.addView(
            title,
            LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
        )

        header.addView(minimizeButton)

        qualityText = createText(context, "Quality: Waiting...")
        zoomText = createText(context, "Zoom: Waiting...")
        scaleText = createText(context, "Scale: Waiting...")
        candleText = createText(context, "Candles: Waiting...")
        regionText = createText(context, "Region: Waiting...")

        val historyContent = createText(
            context,
            "No history loaded"
        )

        historyText = historyContent

        val historyContainer = ScrollView(context).apply {
            visibility = View.GONE
            isFillViewport = true

            addView(
    historyContent,
    android.widget.FrameLayout.LayoutParams(
        android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
        android.widget.FrameLayout.LayoutParams.WRAP_CONTENT
    )
)
        }

        historyScroll = historyContainer

        layout.addView(header)
        layout.addView(qualityText)
        layout.addView(zoomText)
        layout.addView(scaleText)
        layout.addView(candleText)
        layout.addView(regionText)

        val historyHeight = (
            240 * context.resources.displayMetrics.density
        ).toInt()

        layout.addView(
            historyContainer,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                historyHeight
            )
        )

        val analyzeButton = TextView(context).apply {
            text = "ANALYZE"
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(20, 14, 20, 14)

            background = GradientDrawable().apply {
                setColor(Color.rgb(30, 100, 180))
                cornerRadius = 12f
            }

            setOnClickListener {
                analyzeAction?.invoke()
            }
        }

        layout.addView(analyzeButton)

        val historyButton = TextView(context).apply {
            text = "HISTORY"
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(20, 14, 20, 14)

            background = GradientDrawable().apply {
                setColor(Color.rgb(70, 70, 70))
                cornerRadius = 12f
            }

            setOnClickListener {

                val records = AnalysisLogger.readLatest(
                    context,
                    10
                )

                val formatter = SimpleDateFormat(
                    "dd MMM yyyy, hh:mm:ss a",
                    Locale.getDefault()
                )

                historyText?.apply {

                    text = if (records.isEmpty()) {
                        "No saved analyses found."
                    } else {

                        records.mapIndexed { index, record ->

                            try {
                                val item = JSONObject(record)

                                val timestamp = item.optLong(
                                    "timestamp",
                                    0L
                                )

                                val date = if (timestamp > 0L) {
                                    formatter.format(Date(timestamp))
                                } else {
                                    "Unknown time"
                                }

                                buildString {
                                    append("ANALYSIS #${records.size - index}\n")
                                    append("Date: $date\n")
                                    append("Quality: ${item.optString("quality")}\n")
                                    append("Timeframe: ${item.optString("timeframe")}\n")
                                    append("Expiry: ${item.optString("expiry")}\n")
                                    append("Candles: ${item.optString("candles")}\n")
                                    append("OCR: ${item.optString("ocr")}\n")
                                    append("Processing: ${item.optLong("processingMs")} ms\n")
                                    append("Status: ${item.optString("status")}")
                                }

                            } catch (e: Exception) {
                                "Unable to read this analysis record."
                            }

                        }.joinToString(
                            "\n\n--------------------\n\n"
                        )
                    }

                    visibility = View.VISIBLE
                }

                historyScroll?.apply {
    visibility = View.VISIBLE
    scrollTo(0, 0)
}

layout.post {
    layout.requestLayout()
    layout.invalidate()
}
            }
        }

        layout.addView(historyButton)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 20
            y = 120
        }

        overlayParams = params
        panel = layout

        // Only the title area is used as the drag handle.
        attachDrag(title, params, layout)

        try {
            windowManager?.addView(layout, params)
        } catch (e: Exception) {
            panel = null
            overlayParams = null
        }
    }

    private fun minimize(context: Context) {

        val currentPanel = panel ?: return
        val params = overlayParams ?: return

        try {
            windowManager?.removeView(currentPanel)

            val button = TextView(context).apply {
                text = "OTC"
                textSize = 13f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER

                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.rgb(30, 100, 180))
                }

                setOnClickListener {
                    expand()
                }
            }

            params.width = 60
            params.height = 60

            miniButton = button

            attachDrag(button, params, button)

            windowManager?.addView(button, params)

        } catch (e: Exception) {
            miniButton = null
        }
    }

    private fun expand() {

        val button = miniButton ?: return
        val currentPanel = panel ?: return
        val params = overlayParams ?: return

        try {
            windowManager?.removeView(button)

            params.width =
                WindowManager.LayoutParams.WRAP_CONTENT

            params.height =
                WindowManager.LayoutParams.WRAP_CONTENT

            windowManager?.addView(currentPanel, params)

            miniButton = null

        } catch (e: Exception) {
        }
    }

    

private fun attachDrag(
    handle: View,
    params: WindowManager.LayoutParams,
    rootView: View
) {

    var initialX = 0
    var initialY = 0
    var initialTouchX = 0f
    var initialTouchY = 0f
    var isDragging = false

    // Lower threshold makes dragging respond sooner.
    val touchThreshold = 5f

    handle.setOnTouchListener { _, event ->

        when (event.actionMasked) {

            MotionEvent.ACTION_DOWN -> {
                initialX = params.x
                initialY = params.y

                initialTouchX = event.rawX
                initialTouchY = event.rawY

                isDragging = false
                true
            }

            MotionEvent.ACTION_MOVE -> {

                val deltaX = event.rawX - initialTouchX
                val deltaY = event.rawY - initialTouchY

                if (!isDragging) {

                    if (
                        kotlin.math.abs(deltaX) > touchThreshold ||
                        kotlin.math.abs(deltaY) > touchThreshold
                    ) {
                        isDragging = true
                    }
                }

                if (isDragging) {

                    val newX = initialX + deltaX.toInt()
                    val newY = initialY + deltaY.toInt()

                    if (params.x != newX || params.y != newY) {

                        params.x = newX
                        params.y = newY

                        try {
                            windowManager?.updateViewLayout(
                                rootView,
                                params
                            )
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    }
                }

                true
            }

            MotionEvent.ACTION_UP -> {

                if (!isDragging) {
                    handle.performClick()
                }

                isDragging = false
                true
            }

            MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                true
            }

            else -> false
        }
    }
}


    fun setAnalyzeAction(action: (() -> Unit)?) {
        analyzeAction = action
    }

    fun update(
        quality: String,
        zoom: String,
        scale: String,
        candles: String,
        region: String
    ) {
        android.os.Handler(
            android.os.Looper.getMainLooper()
        ).post {
            qualityText?.text = "Quality: $quality"
            zoomText?.text = "Zoom: $zoom"
            scaleText?.text = "Scale: $scale"
            candleText?.text = "Candles: $candles"
            regionText?.text = "Region: $region"
        }
    }

    fun hide() {

        val oldButton = miniButton
        val oldPanel = panel

        miniButton = null
        panel = null
        overlayParams = null

        try {
            oldButton?.let {
                windowManager?.removeViewImmediate(it)
            }
        } catch (e: Exception) {
        }

        try {
            oldPanel?.let {
                windowManager?.removeViewImmediate(it)
            }
        } catch (e: Exception) {
        }

        qualityText = null
        zoomText = null
        scaleText = null
        candleText = null
        regionText = null
        historyText = null
        historyScroll = null
    }

    private fun createText(
        context: Context,
        value: String
    ): TextView {
        return TextView(context).apply {
            text = value
            setTextColor(Color.WHITE)
            textSize = 12f
            setPadding(0, 6, 0, 6)
        }
    }
}
