
package com.otcanalyzer.pro

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.min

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
        val message: String
    )

    fun analyze(bitmap: Bitmap): DetectionResult {

        if (bitmap.isRecycled ||
            bitmap.width < 100 ||
            bitmap.height < 100
        ) {
            return DetectionResult(
                emptyList(),
                "Image too small"
            )
        }

        val startX = bitmap.width / 10
        val endX = bitmap.width * 9 / 10
        val startY = bitmap.height / 4
        val endY = bitmap.height * 3 / 4

        val step = 2

        val candidates = ArrayList<CandleCandidate>()

        var x = startX

        while (x < endX) {

            var greenCount = 0
            var redCount = 0

            var greenTop = endY
            var greenBottom = startY

            var redTop = endY
            var redBottom = startY

            var y = startY

            while (y < endY) {

                val pixel = bitmap.getPixel(x, y)

                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF

                val isGreen =
                    g > 70 &&
                    g > r * 1.15 &&
                    g > b * 1.10

                val isRed =
                    r > 70 &&
                    r > g * 1.15 &&
                    r > b * 1.10

                if (isGreen) {
                    greenCount++
                    greenTop = min(greenTop, y)
                    greenBottom = max(greenBottom, y)
                }

                if (isRed) {
                    redCount++
                    redTop = min(redTop, y)
                    redBottom = max(redBottom, y)
                }

                y += step
            }

            if (greenCount >= 3) {
                candidates.add(
                    CandleCandidate(
                        color = "GREEN",
                        left = x,
                        right = x,
                        top = greenTop,
                        bottom = greenBottom,
                        width = 1,
                        height = greenBottom - greenTop + 1
                    )
                )
            }

            if (redCount >= 3) {
                candidates.add(
                    CandleCandidate(
                        color = "RED",
                        left = x,
                        right = x,
                        top = redTop,
                        bottom = redBottom,
                        width = 1,
                        height = redBottom - redTop + 1
                    )
                )
            }

            x += step
        }

        val message = if (candidates.isEmpty()) {
            "No colored candle candidates detected"
        } else {
            "${candidates.size} colored column candidates detected"
        }

        return DetectionResult(
            candidates = candidates,
            message = message
        )
    }
}
