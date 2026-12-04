
package com.otcanalyzer.pro

import android.graphics.Bitmap

object ChartZoomDetector {

    data class ZoomResult(
        val hasEnoughVerticalDetail: Boolean,
        val detectedColumns: Int,
        val averageColumnWidth: Double,
        val message: String
    )

    fun analyze(bitmap: Bitmap): ZoomResult {

        if (
            bitmap.isRecycled ||
            bitmap.width < 100 ||
            bitmap.height < 100
        ) {
            return failed("Image too small")
        }

        val startX = bitmap.width / 10
        val endX = bitmap.width * 9 / 10
        val startY = bitmap.height / 4
        val endY = bitmap.height * 3 / 4

        val activeColumns = ArrayList<Int>()

        var x = startX

        while (x < endX) {

            var coloredPixels = 0
            var y = startY

            while (y < endY) {

                val pixel = bitmap.getPixel(x, y)

                val red = (pixel shr 16) and 0xFF
                val green = (pixel shr 8) and 0xFF
                val blue = pixel and 0xFF

                val isGreen =
                    green > red * 1.15 &&
                    green > blue * 1.10 &&
                    green > 70

                val isRed =
                    red > green * 1.15 &&
                    red > blue * 1.10 &&
                    red > 70

                if (isGreen || isRed) {
                    coloredPixels++
                }

                y += 2
            }

            if (coloredPixels >= 2) {
                activeColumns.add(x)
            }

            x += 2
        }

        if (activeColumns.isEmpty()) {
            return failed("No candle-like details detected")
        }

        val groupWidths = ArrayList<Int>()

        var groupStart = activeColumns[0]
        var previousX = activeColumns[0]

        val maximumGap = 8

        for (i in 1 until activeColumns.size) {

            val currentX = activeColumns[i]

            if (currentX - previousX > maximumGap) {

                groupWidths.add(previousX - groupStart + 2)

                groupStart = currentX
            }

            previousX = currentX
        }

        groupWidths.add(previousX - groupStart + 2)

        val averageWidth =
            groupWidths.average()

        val enoughDetail =
            groupWidths.size >= 3

        val message = when {
            !enoughDetail ->
                "Insufficient candle details"

            else ->
                "Candle details detected - zoom not calibrated"
        }

        return ZoomResult(
            hasEnoughVerticalDetail = enoughDetail,
            detectedColumns = groupWidths.size,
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
