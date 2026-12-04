
package com.otcanalyzer.pro

import android.graphics.Bitmap


object ChartGeometryAnalyzer {

    data class GeometryResult(
        val isValid: Boolean,
        val chartWidth: Int,
        val chartHeight: Int,
        val visibleColumnCount: Int,
        val averageColumnWidth: Int,
        val averageColumnSpacing: Int,
        val partialLeftColumn: Boolean,
        val partialRightColumn: Boolean,
        val zoomLevel: String,
        val message: String
    )

    fun analyze(bitmap: Bitmap): GeometryResult {

        if (
            bitmap.isRecycled ||
            bitmap.width < 100 ||
            bitmap.height < 100
        ) {
            return failed("Image too small")
        }

        
        val detection = CandleColorDetector.analyze(bitmap)
        val candidates = detection.candidates.sortedBy { it.left }

        if (candidates.isEmpty()) {
            return failed("No colored chart groups detected")
        }

        val startX = bitmap.width / 20
        val endX = bitmap.width * 19 / 20
        val startY = bitmap.height / 4
        val endY = bitmap.height * 3 / 4

        val chartWidth = endX - startX
        val chartHeight = endY - startY

        val averageWidth =
            candidates.map { it.width }.average().toInt()

        val gaps = candidates.zipWithNext { first, second ->
            (second.left - first.right - 1).coerceAtLeast(0)
        }

        val averageSpacing =
            if (gaps.isNotEmpty()) {
                gaps.average().toInt()
            } else {
                0
            }

        val zoomLevel = when {
            averageWidth <= 18 -> "ZOOMED_OUT"
            averageWidth <= 60 -> "MEDIUM"
            else -> "ZOOMED_IN"
        }

        return GeometryResult(
            isValid = true,
            chartWidth = chartWidth,
            chartHeight = chartHeight,
            visibleColumnCount = candidates.size,
            averageColumnWidth = averageWidth,
            averageColumnSpacing = averageSpacing,
            partialLeftColumn = candidates.first().left <= startX,
            partialRightColumn = candidates.last().right >= endX - 1,
            zoomLevel = zoomLevel,
            message = "Geometry measured using ${candidates.size} color groups"
        )

    }

    private fun failed(message: String): GeometryResult {
        return GeometryResult(
            isValid = false,
            chartWidth = 0,
            chartHeight = 0,
            visibleColumnCount = 0,
            averageColumnWidth = 0,
            averageColumnSpacing = 0,
            partialLeftColumn = false,
            partialRightColumn = false,
            zoomLevel = "UNKNOWN",
            message = message
        )
    }
}
