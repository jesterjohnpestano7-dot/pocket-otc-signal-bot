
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
        val message: String
    )

    private data class ColumnData(
        var greenCount: Int = 0,
        var redCount: Int = 0,
        var greenTop: Int = Int.MAX_VALUE,
        var greenBottom: Int = -1,
        var redTop: Int = Int.MAX_VALUE,
        var redBottom: Int = -1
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

        val step = 1
        val columns = ArrayList<ColumnData>()

        var x = startX

        while (x < endX) {

            val column = ColumnData()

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
                    column.greenCount++
                    column.greenTop = minOf(column.greenTop, y)
                    column.greenBottom = maxOf(column.greenBottom, y)
                }

                if (isRed) {
                    column.redCount++
                    column.redTop = minOf(column.redTop, y)
                    column.redBottom = maxOf(column.redBottom, y)
                }

                y += step
            }

            columns.add(column)
            x += step
        }

        val candidates = ArrayList<CandleCandidate>()

        detectGroups(
            columns,
            startX,
            step,
            true,
            candidates
        )

        detectGroups(
            columns,
            startX,
            step,
            false,
            candidates
        )

        val greenCount =
            candidates.count { it.color == "GREEN" }

        val redCount =
            candidates.count { it.color == "RED" }

        val message = when {
            candidates.isEmpty() ->
                "No candle candidates detected"

            else ->
                "Possible groups: ${candidates.size}"
        }

        return DetectionResult(
            candidates = candidates,
            greenCount = greenCount,
            redCount = redCount,
            message = message
        )
    }

    private fun detectGroups(
        columns: List<ColumnData>,
        startX: Int,
        step: Int,
        green: Boolean,
        output: MutableList<CandleCandidate>
    ) {

        var groupStart = -1
        var groupEnd = -1

        var top = Int.MAX_VALUE
        var bottom = -1

        var totalPixels = 0

        fun finishGroup() {

            if (groupStart < 0) return

            val width =
                (groupEnd - groupStart) * step + 1

            val height =
                if (bottom >= top) bottom - top + 1 else 0

            if (totalPixels >= 3 && width >= 3 && height >= 4) {

                output.add(
                    CandleCandidate(
                        color = if (green) "GREEN" else "RED",
                        left = startX + groupStart * step,
                        right = startX + groupEnd * step,
                        top = top,
                        bottom = bottom,
                        width = width,
                        height = height
                    )
                )
            }

            groupStart = -1
            groupEnd = -1
            top = Int.MAX_VALUE
            bottom = -1
            totalPixels = 0
        }

        for (i in columns.indices) {

            val column = columns[i]

            val count =
                if (green) column.greenCount else column.redCount

            val columnTop =
                if (green) column.greenTop else column.redTop

            val columnBottom =
                if (green) column.greenBottom else column.redBottom

            if (count >= 2) {

                if (groupStart < 0) {
                    groupStart = i
                }

                groupEnd = i
                totalPixels += count

                top = minOf(top, columnTop)
                bottom = maxOf(bottom, columnBottom)

            } else if (
                groupStart >= 0 &&
                i - groupEnd > 1
            ) {
                finishGroup()
            }
        }

        finishGroup()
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
