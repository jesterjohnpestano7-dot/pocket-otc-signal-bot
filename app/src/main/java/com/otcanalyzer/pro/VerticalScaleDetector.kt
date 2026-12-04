
package com.otcanalyzer.pro

import android.graphics.Bitmap
import kotlin.math.abs

object VerticalScaleDetector {

    data class ScaleResult(
        val isReadable: Boolean,
        val averageVerticalDetail: Double,
        val message: String
    )

    fun analyze(bitmap: Bitmap): ScaleResult {

        if (
            bitmap.isRecycled ||
            bitmap.width < 100 ||
            bitmap.height < 100
        ) {
            return failed("Image too small")
        }

        // Focus on the right-side price-scale area.

        val startX = bitmap.width * 82 / 100
        val endX = bitmap.width * 99 / 100

        // Avoid the top and bottom interface areas.

        val startY = bitmap.height * 15 / 100
        val endY = bitmap.height * 70 / 100

        var brightPixels = 0
        var horizontalTransitions = 0
        var totalSamples = 0

        for (y in startY until endY step 2) {

            var previousBrightness = -1

            for (x in startX until endX step 2) {

                val pixel = bitmap.getPixel(x, y)

                val red = (pixel shr 16) and 0xFF
                val green = (pixel shr 8) and 0xFF
                val blue = pixel and 0xFF

                val brightness = (
                    0.299 * red +
                    0.587 * green +
                    0.114 * blue
                ).toInt()

                if (brightness > 170) {
                    brightPixels++
                }

                if (previousBrightness >= 0) {

                    if (
                        abs(brightness - previousBrightness) > 35
                    ) {
                        horizontalTransitions++
                    }
                }

                previousBrightness = brightness
                totalSamples++
            }
        }

        val detail = if (totalSamples > 0) {
            horizontalTransitions.toDouble() /
                totalSamples * 100
        } else {
            0.0
        }

        val readable =
            brightPixels >= 8 &&
            detail > 0.5

        val message = when {
            readable ->
                "Price-scale visual details detected"

            else ->
                "Insufficient price-scale visual details"
        }

        return ScaleResult(
            isReadable = readable,
            averageVerticalDetail = detail,
            message = message
        )
    }

    private fun failed(message: String): ScaleResult {
        return ScaleResult(
            isReadable = false,
            averageVerticalDetail = 0.0,
            message = message
        )
    }
}
