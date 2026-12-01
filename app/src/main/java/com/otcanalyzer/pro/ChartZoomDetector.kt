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
        val startY = bitmap.height / 4
        val endY = bitmap.height * 3 / 4

        val candleColumns = ArrayList<Int>()

        var x = startX

        while (x < endX) {

            var coloredPixels = 0
            var verticalPixels = 0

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

                if (y > startY) {
                    val previousPixel =
                        bitmap.getPixel(x, y - 1)

                    val pr = (previousPixel shr 16) and 0xFF
                    val pg = (previousPixel shr 8) and 0xFF
                    val pb = previousPixel and 0xFF

                    if (
                        abs(red - pr) +
                        abs(green - pg) +
                        abs(blue - pb) > 80
                    ) {
                        verticalPixels++
                    }
                }

                y += 2
            }

            if (coloredPixels >= 2 || verticalPixels >= 5) {
                candleColumns.add(x)
            }

            x += 2
        }

        if (candleColumns.isEmpty()) {
            return failed("No candle-like details detected")
        }

        var groups = 1
        var totalWidth = 0
        var groupStart = candleColumns[0]
        var previousX = candleColumns[0]

        for (i in 1 until candleColumns.size) {

            val currentX = candleColumns[i]

            if (currentX - previousX > 14) {
                totalWidth += previousX - groupStart
                groups++
                groupStart = currentX
            }

            previousX = currentX
        }

        totalWidth += previousX - groupStart

        val averageWidth =
            totalWidth.toDouble() / groups

        val enoughDetail = groups >= 3

        val message = when {
            groups < 3 ->
                "Too few candle-like details"

            averageWidth < 2 ->
                "Possible chart zoomed too far out"

            averageWidth > 35 ->
                "Possible chart zoomed too far in"

            else ->
                "Candle-like details detected - verification needed"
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
