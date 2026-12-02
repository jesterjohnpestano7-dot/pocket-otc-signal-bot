
package com.otcanalyzer.pro

import android.graphics.Bitmap

object CandleColorDetector {

    data class CandleCandidate(
        val color: String,
        val left: Int,
        val right: Int,
        val top: Int,
        val bottom: Int,
        val width: Int,
        val height: Int
    )

    data class DetectionResult(
    val candidates: List<CandleCandidate>,
    val greenCount: Int,
    val redCount: Int,
    val message: String,
    val chartWidth: Int = 0,
    val candleRegionWidth: Int = 0,
    val occupiedWidthPercent: Int = 0
)

    fun analyze(bitmap: Bitmap): DetectionResult {

        if (bitmap.isRecycled ||
            bitmap.width < 100 ||
            bitmap.height < 100
        ) {
            return failed("Image too small")
        }

        val startX = bitmap.width / 20
val endX = bitmap.width * 19 / 20

val startY = bitmap.height / 4
val endY = bitmap.height * 3 / 4

val chartWidth = endX - startX


        val regionWidth = endX - startX
        val regionHeight = endY - startY
        val totalPixels = regionWidth * regionHeight

        val colors = ByteArray(totalPixels)
        

        // Step 1: Identify green and red pixels.

        for (y in 0 until regionHeight) {
            for (x in 0 until regionWidth) {

                val pixel = bitmap.getPixel(
                    startX + x,
                    startY + y
                )

                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF

                val index = y * regionWidth + x

                val isGreen =
                    g > 70 &&
                    g > r * 1.15 &&
                    g > b * 1.10

                val isRed =
                    r > 70 &&
                    r > g * 1.15 &&
                    r > b * 1.10

                if (isGreen) {
                    colors[index] = 1
                } else if (isRed) {
                    colors[index] = 2
                }
            }
        }

        // Step 2: Group colored pixels by horizontal candle columns.

        val columnColors = ByteArray(regionWidth)
        

        for (x in 0 until regionWidth) {
            var greenPixels = 0
            var redPixels = 0

            for (y in 0 until regionHeight) {
                val index = y * regionWidth + x

                if (colors[index].toInt() == 1) {
                    greenPixels++
                } else if (colors[index].toInt() == 2) {
                    redPixels++
                }
            }

            if (greenPixels >= redPixels && greenPixels >= 3) {
                columnColors[x] = 1
                
            } else if (redPixels > greenPixels && redPixels >= 3) {
                columnColors[x] = 2
                
            }
        }

        val candidates = mutableListOf<CandleCandidate>()

        var x = 0

        while (x < regionWidth) {
            val color = columnColors[x]

            if (color == 0.toByte()) {
                x++
                continue
            }

            val groupStart = x
            var groupEnd = x

            while (
                groupEnd + 1 < regionWidth &&
                columnColors[groupEnd + 1] == color
            ) {
                groupEnd++
            }

            var minY = regionHeight
            var maxY = -1
            var pixelCount = 0

            for (groupX in groupStart..groupEnd) {
                for (y in 0 until regionHeight) {
                    val index = y * regionWidth + groupX

                    if (colors[index] == color) {
                        minY = minOf(minY, y)
                        maxY = maxOf(maxY, y)
                        pixelCount++
                    }
                }
            }

            if (maxY >= minY && pixelCount >= 4) {
                candidates.add(
                    CandleCandidate(
                        color = if (color == 1.toByte()) "GREEN" else "RED",
                        left = startX + groupStart,
                        right = startX + groupEnd,
                        top = startY + minY,
                        bottom = startY + maxY,
                        width = groupEnd - groupStart + 1,
                        height = maxY - minY + 1
                    )
                )
            }

            x = groupEnd + 1
        }

        val candleRegionWidth = candidates.sumOf { it.width }

        val occupiedWidthPercent =
            if (chartWidth > 0) {
                (candleRegionWidth * 100 / chartWidth).coerceIn(0, 100)
            } else {
                0
            }


        val greenCount =
            candidates.count { it.color == "GREEN" }

        val redCount =
            candidates.count { it.color == "RED" }

        return DetectionResult(
    candidates = candidates,
    greenCount = greenCount,
    redCount = redCount,
    message = "Horizontal color groups detected: ${candidates.size}",
    chartWidth = chartWidth,
    candleRegionWidth = candleRegionWidth,
    occupiedWidthPercent = occupiedWidthPercent
)
    }

    private fun failed(message: String): DetectionResult {
        return DetectionResult(
            candidates = emptyList(),
            greenCount = 0,
            redCount = 0,
            message = message
        )
    }
}
