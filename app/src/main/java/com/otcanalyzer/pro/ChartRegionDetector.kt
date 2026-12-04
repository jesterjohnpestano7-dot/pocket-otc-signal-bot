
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
    fun analyze(bitmap: Bitmap): ChartRegion {

        if (bitmap.width < 100 || bitmap.height < 100) {
            return ChartRegion(
                false, 0, 0, 0, 0,
                0, 0, 0f,
                "Screenshot is too small"
            )
        }

        val horizontal = scanHorizontalActivity(
            bitmap, 0, bitmap.height
        )

        val maxHorizontal = horizontal.maxOrNull() ?: 0
        val horizontalThreshold =
            maxOf(1, (maxHorizontal * 0.15f).toInt())

        val activeColumns = horizontal.indices.filter {
            horizontal[it] >= horizontalThreshold
        }

        val vertical = scanVerticalActivity(
            bitmap, 0, bitmap.width
        )

        val maxVertical = vertical.maxOrNull() ?: 0
        val verticalThreshold =
            maxOf(1, (maxVertical * 0.15f).toInt())

        val activeRows = vertical.indices.filter {
            vertical[it] >= verticalThreshold
        }

        if (activeColumns.isEmpty() || activeRows.isEmpty()) {
            return ChartRegion(
                false, 0, 0, 0, 0,
                0, 0, 0f,
                "No chart-colored activity detected"
            )
        }

        val left = activeColumns.first() * SCAN_STEP
        val right = (
            activeColumns.last() * SCAN_STEP + SCAN_STEP
        ).coerceAtMost(bitmap.width)

        val top = activeRows.first() * SCAN_STEP
        val bottom = (
            activeRows.last() * SCAN_STEP + SCAN_STEP
        ).coerceAtMost(bitmap.height)

        val width = right - left
        val height = bottom - top

        val candlePixels = countCandlePixels(
            bitmap, left, top, right, bottom
        )

        val isValid =
            width >= bitmap.width * 0.25f &&
            height >= bitmap.height * 0.20f &&
            candlePixels >= 10

        val confidence = (
            candlePixels.toFloat() /
            ((width * height) / (SCAN_STEP * SCAN_STEP)).coerceAtLeast(1)
        ).coerceIn(0f, 1f)

        return ChartRegion(
            isValid,
            left,
            top,
            right,
            bottom,
            width,
            height,
            confidence,
            if (isValid) {
                "Possible chart region detected"
            } else {
                "Chart region not reliable yet"
            }
        )
    }
}
