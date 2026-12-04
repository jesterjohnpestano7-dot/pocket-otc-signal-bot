
package com.otcanalyzer.pro

import android.graphics.Bitmap
import kotlin.math.abs

object ChartRegionDetector {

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
}
