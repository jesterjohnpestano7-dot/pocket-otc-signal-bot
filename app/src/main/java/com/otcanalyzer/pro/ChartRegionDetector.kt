
package com.otcanalyzer.pro

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs

object ChartRegionDetector {

    private const val SCAN_STEP = 4

    data class ChartRegion(
        val isValid: Boolean,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val width: Int,
        val height: Int,
        val confidence: Float,
        val message: String
    )

    private fun isCandleColor(pixel: Int): Boolean {
        val red = Color.red(pixel)
        val green = Color.green(pixel)
        val blue = Color.blue(pixel)

        val isRed =
            red > 130 &&
            red > green * 1.25 &&
            red > blue * 1.15

        val isGreen =
            green > 100 &&
            green > red * 1.20 &&
            green > blue * 1.10

        return isRed || isGreen
    }
}
