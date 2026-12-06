package com.otcanalyzer.pro

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect

object ChartRegionDetector {

    private const val SCAN_STEP = 4

    data class ChartRegion(
        val isValid: Boolean,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val width: Int,
        val height: Int,
        val confidence: Float,
        val message: String,
        val isCleanChart: Boolean = true,
        val backgroundColor: Int = Color.rgb(22, 27, 38)
    ) {
        fun toRect(): Rect = Rect(left, top, right, bottom)
    }

    internal fun isBullishGreen(pixel: Int): Boolean {
        val red = Color.red(pixel)
        val green = Color.green(pixel)
        val blue = Color.blue(pixel)
        return green > 95 &&
            green > red * 1.18 &&
            green > blue * 1.08
    }

    internal fun isBearishRed(pixel: Int): Boolean {
        val red = Color.red(pixel)
        val green = Color.green(pixel)
        val blue = Color.blue(pixel)
        return red > 120 &&
            red > green * 1.22 &&
            red > blue * 1.12
    }

    private fun isCandleColor(pixel: Int): Boolean {
        return isBullishGreen(pixel) || isBearishRed(pixel)
    }

    private fun countCandlePixels(
        bitmap: Bitmap,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
    ): Int {
        var count = 0
        val startX = left.coerceIn(0, bitmap.width)
        val endX = right.coerceIn(0, bitmap.width)
        val startY = top.coerceIn(0, bitmap.height)
        val endY = bottom.coerceIn(0, bitmap.height)

        for (y in startY until endY step SCAN_STEP) {
            for (x in startX until endX step SCAN_STEP) {
                if (isCandleColor(bitmap.getPixel(x, y))) {
                    count++
                }
            }
        }
        return count
    }

    private fun scanHorizontalActivity(
        bitmap: Bitmap,
        startX: Int,
        endX: Int,
        startY: Int,
        endY: Int
    ): Pair<Int, List<Int>> {
        val activity = mutableListOf<Int>()
        val safeStartX = startX.coerceIn(0, bitmap.width)
        val safeEndX = endX.coerceIn(0, bitmap.width)
        val safeStartY = startY.coerceIn(0, bitmap.height)
        val safeEndY = endY.coerceIn(0, bitmap.height)

        for (x in safeStartX until safeEndX step SCAN_STEP) {
            var count = 0
            for (y in safeStartY until safeEndY step SCAN_STEP) {
                if (isCandleColor(bitmap.getPixel(x, y))) {
                    count++
                }
            }
            activity.add(count)
        }
        return safeStartX to activity
    }

    private fun scanVerticalActivity(
        bitmap: Bitmap,
        startX: Int,
        endX: Int,
        startY: Int,
        endY: Int
    ): Pair<Int, List<Int>> {
        val activity = mutableListOf<Int>()
        val safeStartX = startX.coerceIn(0, bitmap.width)
        val safeEndX = endX.coerceIn(0, bitmap.width)
        val safeStartY = startY.coerceIn(0, bitmap.height)
        val safeEndY = endY.coerceIn(0, bitmap.height)

        for (y in safeStartY until safeEndY step SCAN_STEP) {
            var count = 0
            for (x in safeStartX until safeEndX step SCAN_STEP) {
                if (isCandleColor(bitmap.getPixel(x, y))) {
                    count++
                }
            }
            activity.add(count)
        }
        return safeStartY to activity
    }

    fun analyze(bitmap: Bitmap): ChartRegion {
        return analyze(bitmap, null)
    }

    fun analyze(
        bitmap: Bitmap,
        priceLabels: List<PriceAxisOCR.PriceLabel>?
    ): ChartRegion {
        if (bitmap.isRecycled || bitmap.width < 100 || bitmap.height < 100) {
            return ChartRegion(
                false, 0, 0, 0, 0,
                0, 0, 0f,
                "Screenshot is too small"
            )
        }

        val isLandscape = bitmap.width > bitmap.height

        // Mask out top header, bottom trade/time panel, and right price axis / BUY-SELL trade panel
        val searchLeft = (bitmap.width * 0.02).toInt()
        val ocrAxisLeft = priceLabels?.minOfOrNull { it.bounds.left }
        val defaultRight = if (isLandscape) {
            (bitmap.width * 0.61).toInt()
        } else {
            (bitmap.width * 0.80).toInt()
        }
        val searchRight = if (ocrAxisLeft != null && ocrAxisLeft > bitmap.width * 0.45) {
            (ocrAxisLeft - 6).coerceAtMost(defaultRight + (bitmap.width * 0.04).toInt())
        } else {
            defaultRight
        }

        // In portrait, exclude the bottom BUY/SELL buttons (y >= 67%); in landscape, exclude bottom time axis (y >= 88%)
        val searchTop = if (isLandscape) (bitmap.height * 0.14).toInt() else (bitmap.height * 0.13).toInt()
        val searchBottom = if (isLandscape) (bitmap.height * 0.88).toInt() else (bitmap.height * 0.67).toInt()

        val (offsetX, horizontal) = scanHorizontalActivity(
            bitmap, searchLeft, searchRight, searchTop, searchBottom
        )

        val maxHorizontal = horizontal.maxOrNull() ?: 0
        val horizontalThreshold = maxOf(1, (maxHorizontal * 0.12f).toInt())
        val activeColumns = horizontal.indices.filter { horizontal[it] >= horizontalThreshold }

        val (offsetY, vertical) = scanVerticalActivity(
            bitmap, searchLeft, searchRight, searchTop, searchBottom
        )

        val maxVertical = vertical.maxOrNull() ?: 0
        val verticalThreshold = maxOf(1, (maxVertical * 0.12f).toInt())
        val activeRows = vertical.indices.filter { vertical[it] >= verticalThreshold }

        if (activeColumns.isEmpty() || activeRows.isEmpty()) {
            return ChartRegion(
                false, 0, 0, 0, 0,
                0, 0, 0f,
                "No chart-colored activity detected"
            )
        }

        val pad = 12
        val left = (offsetX + activeColumns.first() * SCAN_STEP - pad)
            .coerceAtLeast(searchLeft)
        val right = (offsetX + activeColumns.last() * SCAN_STEP + SCAN_STEP + pad)
            .coerceAtMost(searchRight)
        val top = (offsetY + activeRows.first() * SCAN_STEP - pad)
            .coerceAtLeast(searchTop)
        val bottom = (offsetY + activeRows.last() * SCAN_STEP + SCAN_STEP + pad)
            .coerceAtMost(searchBottom)

        val width = right - left
        val height = bottom - top

        val candlePixels = countCandlePixels(bitmap, left, top, right, bottom)
        val (bgColor, isClean) = evaluateCanvasCleanliness(bitmap, left, top, right, bottom)

        val isValid =
            width >= bitmap.width * 0.25f &&
            height >= bitmap.height * 0.20f &&
            candlePixels >= 10

        val confidence = (
            candlePixels.toFloat() /
            ((width * height) / (SCAN_STEP * SCAN_STEP)).coerceAtLeast(1)
        ).coerceIn(0f, 1f)

        val message = when {
            !isValid -> "Chart region not reliable yet"
            !isClean -> "Chart detected (warning: indicator overlays may block candles)"
            else -> "Clean chart region isolated (${width}x${height})"
        }

        return ChartRegion(
            isValid = isValid,
            left = left,
            top = top,
            right = right,
            bottom = bottom,
            width = width,
            height = height,
            confidence = confidence,
            message = message,
            isCleanChart = isClean,
            backgroundColor = bgColor
        )
    }

    private fun evaluateCanvasCleanliness(
        bitmap: Bitmap,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
    ): Pair<Int, Boolean> {
        var darkBgCount = 0
        var clutterCount = 0
        var totalSamples = 0
        var sumR = 0L
        var sumG = 0L
        var sumB = 0L

        for (y in top until bottom step 6) {
            for (x in left until right step 6) {
                val p = bitmap.getPixel(x, y)
                val r = Color.red(p)
                val g = Color.green(p)
                val b = Color.blue(p)
                val maxCh = maxOf(r, g, b)
                val minCh = minOf(r, g, b)

                totalSamples++
                if (maxCh < 65 && (maxCh - minCh) < 20) {
                    darkBgCount++
                    sumR += r
                    sumG += g
                    sumB += b
                } else if (!isCandleColor(p) && (maxCh - minCh) > 45 && maxCh > 90) {
                    clutterCount++
                }
            }
        }

        val bgColor = if (darkBgCount > 0) {
            Color.rgb(
                (sumR / darkBgCount).toInt(),
                (sumG / darkBgCount).toInt(),
                (sumB / darkBgCount).toInt()
            )
        } else {
            Color.rgb(22, 27, 38)
        }

        val clutterRatio = if (totalSamples > 0) clutterCount.toFloat() / totalSamples else 0f
        return bgColor to (clutterRatio < 0.08f)
    }
}
