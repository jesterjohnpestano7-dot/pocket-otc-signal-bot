package com.otcanalyzer.pro

import android.graphics.Bitmap

object VerticalScaleDetector {

    data class ScaleResult(
        val isReadable: Boolean,
        val averageVerticalDetail: Double,
        val message: String
    )

    fun analyze(bitmap: Bitmap): ScaleResult {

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

        var totalChanges = 0
        var totalSamples = 0

        var x = startX

        while (x < endX) {

            var previousBrightness = -1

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

                if (previousBrightness >= 0) {

                    val difference =
                        kotlin.math.abs(
                            brightness - previousBrightness
                        )

                    if (difference > 25) {
                        totalChanges++
                    }

                    totalSamples++
                }

                previousBrightness = brightness
                y += 2
            }

            x += 4
        }

        val detail =
            if (totalSamples > 0) {
                totalChanges.toDouble() / totalSamples * 100
            } else {
                0.0
            }

        val readable = detail > 1.0

        val message = if (readable) {
            "Vertical image details detected"
        } else {
            "Insufficient vertical details"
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
