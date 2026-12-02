
package com.otcanalyzer.pro

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

object FloatingAnalyzerOverlay {

    private var windowManager: WindowManager? = null
    private var panel: LinearLayout? = null

    private var qualityText: TextView? = null
    private var zoomText: TextView? = null
    private var scaleText: TextView? = null
    private var candleText: TextView? = null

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

        val title = TextView(context).apply {
            text = "OTC ANALYZER PRO"
            setTextColor(Color.WHITE)
            textSize = 14f
        }

        qualityText = createText(context, "Quality: Waiting...")
        zoomText = createText(context, "Zoom: Waiting...")
        scaleText = createText(context, "Scale: Waiting...")
        candleText = createText(context, "Candles: Waiting...")

        layout.addView(title)
        layout.addView(qualityText)
        layout.addView(zoomText)
        layout.addView(scaleText)
        layout.addView(candleText)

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
        var initialX = 0
var initialY = 0
var initialTouchX = 0f
var initialTouchY = 0f

layout.setOnTouchListener { _, event ->

    when (event.action) {

        android.view.MotionEvent.ACTION_DOWN -> {
            initialX = params.x
            initialY = params.y
            initialTouchX = event.rawX
            initialTouchY = event.rawY
            true
        }

        android.view.MotionEvent.ACTION_MOVE -> {
            params.x = initialX +
                (event.rawX - initialTouchX).toInt()

            params.y = initialY +
                (event.rawY - initialTouchY).toInt()

            windowManager?.updateViewLayout(layout, params)
            true
        }

        else -> true
    }
}

        try {
            windowManager?.addView(layout, params)
            panel = layout
        } catch (e: Exception) {
            panel = null
        }
    }

fun update(
    quality: String,
    zoom: String,
    scale: String,
    candles: String
) {
    android.os.Handler(
        android.os.Looper.getMainLooper()
    ).post {
        qualityText?.text = "Quality: $quality"
        zoomText?.text = "Zoom: $zoom"
        scaleText?.text = "Scale: $scale"
        candleText?.text = "Candles: $candles"
    }
    }

    fun hide() {
        try {
            panel?.let {
                windowManager?.removeView(it)
            }
        } catch (_: Exception) {
        }

        panel = null
        qualityText = null
        zoomText = null
        scaleText = null
        candleText = null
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
