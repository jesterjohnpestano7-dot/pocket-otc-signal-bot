
package com.otcanalyzer.pro

import android.graphics.Bitmap
import android.graphics.Color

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

    private fun countCandlePixels(
        bitmap: Bitmap,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
    ): Int {

        var count = 0

        val startX = left.coerceIn(0, bitmap.width)
        val endX = right.coerceIn(0, bitmap.width)
        val startY = top.coerceIn(0, bitmap.height)
        val endY = bottom.coerceIn(0, bitmap.height)

        for (y in startY until endY step SCAN_STEP) {
            for (x in startX until endX step SCAN_STEP) {

                val pixel = bitmap.getPixel(x, y)

                if (isCandleColor(pixel)) {
                    count++
                }
            }
        }

        return count
    }

    private fun scanHorizontalActivity(
        bitmap: Bitmap,
        startY: Int,
        endY: Int
    ): List<Int> {

        val activity = mutableListOf<Int>()

        val safeStartY = startY.coerceIn(0, bitmap.height)
        val safeEndY = endY.coerceIn(0, bitmap.height)

        for (x in 0 until bitmap.width step SCAN_STEP) {

            var count = 0

            for (y in safeStartY until safeEndY step SCAN_STEP) {

                if (isCandleColor(bitmap.getPixel(x, y))) {
                    count++
                }
            }

            activity.add(count)
        }

        return activity
    }

    private fun scanVerticalActivity(
        bitmap: Bitmap,
        startX: Int,
        endX: Int
    ): List<Int> {

        val activity = mutableListOf<Int>()

        val safeStartX = startX.coerceIn(0, bitmap.width)
        val safeEndX = endX.coerceIn(0, bitmap.width)

        for (y in 0 until bitmap.height step SCAN_STEP) {

            var count = 0

            for (x in safeStartX until safeEndX step SCAN_STEP) {

                if (isCandleColor(bitmap.getPixel(x, y))) {
                    count++
                }
            }

            activity.add(count)
        }

        return activity
    }
}
