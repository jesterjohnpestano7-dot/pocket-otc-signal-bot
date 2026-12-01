
package com.otcanalyzer.pro

import android.graphics.Bitmap
import kotlin.math.abs

object ChartZoomDetector {

    data class ZoomResult(
        val hasEnoughVerticalDetail: Boolean,
        val detectedColumns: Int,
        val averageColumnWidth: Double,
        val message: String
    )

    fun analyze(bitmap: Bitmap): ZoomResult {

        if (bitmap.isRecycled ||
            bitmap.width < 100 ||
            bitmap.height < 100
        ) {
            return failed("Image too small")
        }

        val startX = bitmap.width / 10
        val endX = bitmap.width * 9 / 10
        val startY = bitmap.height / 5
        val endY = bitmap.height * 4 / 5

        val stepX = 2
        val stepY = 3

        val activeColumns = ArrayList<Int>()

        var x = startX

        while (x < endX) {

            var minimum = 255
            var maximum = 0

            var y = startY

            while (y < endY) {

                val pixel = bitmap.getPixel(x, y)

                val red = (pixel shr 16) and 0xFF
                val green = (pixel shr 8) and 0xFF
                val blue = pixel and 0xFF

                val brightness = (
                    0.299 * red +
                    0.587 * green +
                    0.114 * blue
                ).toInt()

                minimum = minOf(minimum, brightness)
                maximum = maxOf(maximum, brightness)

                y += stepY
            }

            val contrast = maximum - minimum

            if (contrast > 45) {
                activeColumns.add(x)
            }

            x += stepX
        }

        if (activeColumns.isEmpty()) {
            return failed("No clear vertical details detected")
        }

        var groups = 1
        var totalWidth = 0

        var previousX = activeColumns[0]
        var groupStart = previousX

        for (i in 1 until activeColumns.size) {

            val currentX = activeColumns[i]

            if (currentX - previousX > 12) {
                totalWidth += previousX - groupStart
                groups++
                groupStart = currentX
            }

            previousX = currentX
        }

        totalWidth += previousX - groupStart

        val averageWidth =
            if (groups > 0) {
                totalWidth.toDouble() / groups
            } else {
                0.0
            }

        val enoughDetail = groups >= 3

        val message = if (enoughDetail) {
            "Vertical chart details detected - needs candle verification"
        } else {
            "Insufficient vertical details"
        }

        return ZoomResult(
            hasEnoughVerticalDetail = enoughDetail,
            detectedColumns = groups,
            averageColumnWidth = averageWidth,
            message = message
        )
    }

    private fun failed(message: String): ZoomResult {
        return ZoomResult(
            hasEnoughVerticalDetail = false,
            detectedColumns = 0,
            averageColumnWidth = 0.0,
            message = message
        )
    }
}
