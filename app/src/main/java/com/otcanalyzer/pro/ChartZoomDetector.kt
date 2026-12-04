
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

        // Reuse the same candle candidates as the
        // CandleColorDetector.

        val candleResult = CandleColorDetector.analyze(bitmap)

        val candidates = candleResult.candidates

        if (candidates.isEmpty()) {
            return failed("No candle candidates detected")
        }

        // Measure the average width of detected candidates.

        val averageWidth = candidates
            .map { it.width }
            .average()

        val enoughDetails = candidates.size >= 3

        val message = when {
            !enoughDetails ->
                "Insufficient candle details"

            else ->
                "Candle candidates detected - zoom not calibrated"
        }

        return ZoomResult(
            hasEnoughVerticalDetail = enoughDetails,
            detectedColumns = candidates.size,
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
