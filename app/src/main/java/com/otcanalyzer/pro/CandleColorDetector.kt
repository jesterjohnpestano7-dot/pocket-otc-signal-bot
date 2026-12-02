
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
val chartHeight = endY - startY

        val regionWidth = endX - startX
        val regionHeight = endY - startY
        val totalPixels = regionWidth * regionHeight

        val colors = ByteArray(totalPixels)
        val visited = BooleanArray(totalPixels)
        val queue = IntArray(totalPixels)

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

        // Step 2: Find connected pixel groups.

        val candidates = ArrayList<CandleCandidate>()
        var leftmostCandle = endX
var rightmostCandle = startX

        for (start in 0 until totalPixels) {

            val color = colors[start].toInt()

            if (color == 0 || visited[start]) {
                continue
            }

            var head = 0
            var tail = 0

            queue[tail++] = start
            visited[start] = true

            var minX = regionWidth
            var maxX = 0
            var minY = regionHeight
            var maxY = 0

            var pixelCount = 0
val directions = arrayOf(
    intArrayOf(0, -1),
    intArrayOf(0, 1),
    intArrayOf(-1, 0),
    intArrayOf(1, 0)
)
            while (head < tail) {

                val current = queue[head++]

                val currentX = current % regionWidth
                val currentY = current / regionWidth

                pixelCount++

                minX = minOf(minX, currentX)
                maxX = maxOf(maxX, currentX)
                minY = minOf(minY, currentY)
                maxY = maxOf(maxY, currentY)

                

for (direction in directions) {
    val dy = direction[1]
    val dx = direction[0]

                        

                        val nx = currentX + dx
                        val ny = currentY + dy

                        if (
                            nx < 0 ||
                            nx >= regionWidth ||
                            ny < 0 ||
                            ny >= regionHeight
                        ) {
                            continue
                        }

                        val neighbor = ny * regionWidth + nx

                                                if (
                            !visited[neighbor] &&
                            colors[neighbor].toInt() == color
                        ) {
                            visited[neighbor] = true
                            queue[tail++] = neighbor
                        }
                    }
                }

            val width = maxX - minX + 1
            val height = maxY - minY + 1

            // Step 3: Filter tiny colored groups.

            if (
    pixelCount >= 6 &&
    width >= 2 &&
    height >= 4
) {

    leftmostCandle = minOf(leftmostCandle, startX + minX)
    rightmostCandle = maxOf(rightmostCandle, startX + maxX)

    candidates.add(
                    CandleCandidate(
                        color = if (color == 1) "GREEN" else "RED",
                        left = startX + minX,
                        right = startX + maxX,
                        top = startY + minY,
                        bottom = startY + maxY,
                        width = width,
                        height = height
                    )
                )
            }
        }
val candleRegionWidth =
    if (candidates.isNotEmpty()) {
        rightmostCandle - leftmostCandle + 1
    } else {
        0
    }

val occupiedWidthPercent =
    if (chartWidth > 0) {
        (candleRegionWidth * 100) / chartWidth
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
    message = "2D groups detected: ${candidates.size}",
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
