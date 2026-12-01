
package com.otcanalyzer.pro

import android.graphics.Bitmap
import kotlin.math.abs

object ChartQualityDetector {

    data class QualityResult(
        val isReadable: Boolean,
        val brightness: Double,
        val contrast: Double,
        val detailLevel: Double,
        val message: String
    )

    fun analyze(bitmap: Bitmap): QualityResult {

        if (bitmap.isRecycled ||
            bitmap.width < 100 ||
            bitmap.height < 100
        ) {
            return failed("Image too small or unavailable")
        }

        val step = 8
        var totalBrightness = 0.0
        var totalBrightnessSquared = 0.0
        var pixelCount = 0

        var edgeCount = 0
        var comparisons = 0

        var previousRow = DoubleArray(0)

        var y = 0

        while (y < bitmap.height) {

            val currentRow = ArrayList<Double>()
            var x = 0

            while (x < bitmap.width) {

                val pixel = bitmap.getPixel(x, y)

                val red = (pixel shr 16) and 0xFF
                val green = (pixel shr 8) and 0xFF
                val blue = pixel and 0xFF

                val brightness =
                    0.299 * red +
                    0.587 * green +
                    0.114 * blue

                totalBrightness += brightness
                totalBrightnessSquared +=
                    brightness * brightness

                pixelCount++
                currentRow.add(brightness)

                if (currentRow.size > 1) {
                    val difference = abs(
                        brightness - currentRow[currentRow.size - 2]
                    )

                    if (difference > 15) {
                        edgeCount++
                    }

                    comparisons++
                }

                if (previousRow.isNotEmpty()) {
                    val index = currentRow.size - 1

                    if (index < previousRow.size) {
                        val difference = abs(
                            brightness - previousRow[index]
                        )

                        if (difference > 15) {
                            edgeCount++
                        }

                        comparisons++
                    }
                }

                x += step
            }

            previousRow = currentRow.toDoubleArray()
            y += step
        }

        if (pixelCount == 0) {
            return failed("No image data")
        }

        val mean = totalBrightness / pixelCount

        val variance =
            (totalBrightnessSquared / pixelCount) -
            (mean * mean)

        val contrast = kotlin.math.sqrt(
            variance.coerceAtLeast(0.0)
        )

        val detailLevel =
            if (comparisons > 0) {
                edgeCount.toDouble() / comparisons * 100.0
            } else {
                0.0
            }

        val readable =
            mean > 8 &&
            mean < 248 &&
            contrast > 12 &&
            detailLevel > 1.0

        val message = when {
            mean <= 8 -> "Image too dark"
            mean >= 248 -> "Image too bright"
            contrast <= 12 -> "Image has insufficient contrast"
            detailLevel <= 1.0 -> "Image has insufficient detail"
            else -> "Basic image quality passed"
        }

        return QualityResult(
            isReadable = readable,
            brightness = mean,
            contrast = contrast,
            detailLevel = detailLevel,
            message = message
        )
    }

    private fun failed(message: String): QualityResult {
        return QualityResult(
            isReadable = false,
            brightness = 0.0,
            contrast = 0.0,
            detailLevel = 0.0,
            message = message
        )
    }
}
