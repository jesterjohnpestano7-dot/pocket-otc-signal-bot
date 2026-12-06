package com.otcanalyzer.pro

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.roundToInt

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

    data class ReconstructedCandle(
        val index: Int,
        val centerX: Int,
        val bodyTopY: Int,
        val bodyBottomY: Int,
        val wickHighY: Int,
        val wickLowY: Int,
        val open: Double,
        val high: Double,
        val low: Double,
        val close: Double,
        val isBullish: Boolean,
        val isDoji: Boolean
    )

    data class DetectionResult(
        val candidates: List<CandleCandidate>,
        val greenCount: Int,
        val redCount: Int,
        val message: String,
        val chartWidth: Int = 0,
        val candleRegionWidth: Int = 0,
        val occupiedWidthPercent: Int = 0,
        val candles: List<ReconstructedCandle> = emptyList()
    )

    fun analyze(bitmap: Bitmap): DetectionResult {
        return reconstructCandles(bitmap, null, null)
    }

    fun reconstructCandles(
        bitmap: Bitmap,
        chartRegion: ChartRegionDetector.ChartRegion?,
        ruler: VerticalScaleDetector.LinearRuler?
    ): DetectionResult {
        if (bitmap.isRecycled || bitmap.width < 100 || bitmap.height < 100) {
            return failed("Image too small")
        }

        val startX = if (chartRegion != null && chartRegion.isValid) {
            chartRegion.left.coerceIn(0, bitmap.width - 1)
        } else {
            bitmap.width / 20
        }
        val endX = if (chartRegion != null && chartRegion.isValid) {
            chartRegion.right.coerceIn(startX + 1, bitmap.width)
        } else {
            bitmap.width * 19 / 20
        }
        val startY = if (chartRegion != null && chartRegion.isValid) {
            chartRegion.top.coerceIn(0, bitmap.height - 1)
        } else {
            bitmap.height / 4
        }
        val endY = if (chartRegion != null && chartRegion.isValid) {
            chartRegion.bottom.coerceIn(startY + 1, bitmap.height)
        } else {
            bitmap.height * 3 / 4
        }

        val regionWidth = endX - startX
        val regionHeight = endY - startY
        if (regionWidth < 20 || regionHeight < 20) {
            return failed("Chart region too narrow")
        }

        val isLandscape = bitmap.width > bitmap.height
        val minBodyWidth = if (isLandscape) 2 else 3

        val (bodyColors, wickColors) = classifyRegionPixels(
            bitmap, startX, startY, regionWidth, regionHeight
        )
        val bodies = detectSolidBodies(bodyColors, regionWidth, regionHeight, minBodyWidth)

        val candidates = mutableListOf<CandleCandidate>()
        val reconstructed = mutableListOf<ReconstructedCandle>()

        for ((idx, body) in bodies.withIndex()) {
            val centerX = (body.left + body.right) / 2
            val (wickTop, wickBottom) = traceCenterWick(
                wickColors = wickColors,
                regionWidth = regionWidth,
                regionHeight = regionHeight,
                centerX = centerX,
                bodyTop = body.top,
                bodyBottom = body.bottom,
                colorCode = body.colorCode
            )

            val isBullish = body.colorCode == 1.toByte()
            val bodyHeightPx = body.bottom - body.top + 1
            val wickSpanPx = wickBottom - wickTop + 1
            val isDoji = bodyHeightPx <= 2 ||
                (wickSpanPx >= 8 && bodyHeightPx.toFloat() / wickSpanPx < 0.14f)

            val absLeft = startX + body.left
            val absRight = startX + body.right
            val absWickTop = startY + wickTop
            val absWickBottom = startY + wickBottom
            val absBodyTop = startY + body.top
            val absBodyBottom = startY + body.bottom

            candidates.add(
                CandleCandidate(
                    color = if (isBullish) "GREEN" else "RED",
                    left = absLeft,
                    right = absRight,
                    top = absWickTop,
                    bottom = absWickBottom,
                    width = body.right - body.left + 1,
                    height = absWickBottom - absWickTop + 1
                )
            )

            if (ruler != null && ruler.isValid) {
                val highPrice = ruler.yToPrice(absWickTop.toFloat())
                val lowPrice = ruler.yToPrice(absWickBottom.toFloat())
                val topBodyPrice = ruler.yToPrice(absBodyTop.toFloat())
                val bottomBodyPrice = ruler.yToPrice(absBodyBottom.toFloat())

                val openPrice = if (isBullish) bottomBodyPrice else topBodyPrice
                val closePrice = if (isBullish) topBodyPrice else bottomBodyPrice

                reconstructed.add(
                    ReconstructedCandle(
                        index = idx,
                        centerX = startX + centerX,
                        bodyTopY = absBodyTop,
                        bodyBottomY = absBodyBottom,
                        wickHighY = absWickTop,
                        wickLowY = absWickBottom,
                        open = openPrice,
                        high = maxOf(highPrice, openPrice, closePrice),
                        low = minOf(lowPrice, openPrice, closePrice),
                        close = closePrice,
                        isBullish = isBullish,
                        isDoji = isDoji
                    )
                )
            }
        }

        val candleRegionWidth = candidates.sumOf { it.width }
        val occupiedWidthPercent = if (regionWidth > 0) {
            (candleRegionWidth * 100 / regionWidth).coerceIn(0, 100)
        } else {
            0
        }

        val greenCount = candidates.count { it.color == "GREEN" }
        val redCount = candidates.count { it.color == "RED" }

        val msg = if (reconstructed.isNotEmpty()) {
            "Reconstructed ${reconstructed.size} OHLC candles (G:$greenCount R:$redCount)"
        } else {
            "Detected ${candidates.size} candle bodies (G:$greenCount R:$redCount)"
        }

        return DetectionResult(
            candidates = candidates,
            greenCount = greenCount,
            redCount = redCount,
            message = msg,
            chartWidth = regionWidth,
            candleRegionWidth = candleRegionWidth,
            occupiedWidthPercent = occupiedWidthPercent,
            candles = reconstructed
        )
    }

    private data class RawBody(
        val colorCode: Byte,
        val left: Int,
        val right: Int,
        val top: Int,
        val bottom: Int
    )
    private fun classifyRegionPixels(
        bitmap: Bitmap,
        startX: Int,
        startY: Int,
        regionWidth: Int,
        regionHeight: Int
    ): Pair<ByteArray, ByteArray> {
        val totalPixels = regionWidth * regionHeight
        val pixels = IntArray(totalPixels)
        bitmap.getPixels(pixels, 0, regionWidth, startX, startY, regionWidth, regionHeight)

        val bodyColors = ByteArray(totalPixels)
        val wickColors = ByteArray(totalPixels)

        for (i in 0 until totalPixels) {
            val pixel = pixels[i]
            val r = (pixel shr 16) and 0xFF
            val g = (pixel shr 8) and 0xFF
            val b = pixel and 0xFF

            // Ignore pure-white trade labels (e.g., ▲₱50 / ▲$100) and crosshair text
            if (r > 215 && g > 215 && b > 215) continue

            val greenExcess = g - max(r, b)
            val redExcess = r - max(g, b)

            if (greenExcess >= 18 && g > 62) {
                bodyColors[i] = 1
                wickColors[i] = 1
            } else if (redExcess >= 18 && r > 62) {
                bodyColors[i] = 2
                wickColors[i] = 2
            } else if (greenExcess >= 11 && g > 48) {
                wickColors[i] = 1
            } else if (redExcess >= 11 && r > 48) {
                wickColors[i] = 2
            }
        }

        // Erase 1px horizontal open-trade entry lines so they never bridge candles
        val lineThreshold = (regionWidth * 0.28f).roundToInt()
        for (y in 1 until regionHeight - 1) {
            var rowColored = 0
            val rowOffset = y * regionWidth
            for (x in 0 until regionWidth) {
                if (bodyColors[rowOffset + x] != 0.toByte()) rowColored++
            }
            if (rowColored >= lineThreshold) {
                for (x in 0 until regionWidth) {
                    val above = bodyColors[(y - 1) * regionWidth + x]
                    val below = bodyColors[(y + 1) * regionWidth + x]
                    if (above == 0.toByte() && below == 0.toByte()) {
                        bodyColors[rowOffset + x] = 0
                        wickColors[rowOffset + x] = 0
                    }
                }
            }
        }

        return bodyColors to wickColors
    }

    private fun detectSolidBodies(
        colors: ByteArray,
        regionWidth: Int,
        regionHeight: Int,
        minBodyWidth: Int
    ): List<RawBody> {
        val colColor = ByteArray(regionWidth)
        val colTop = IntArray(regionWidth) { -1 }
        val colBottom = IntArray(regionWidth) { -1 }

        for (x in 0 until regionWidth) {
            var greenCount = 0
            var redCount = 0
            for (y in 0 until regionHeight) {
                val c = colors[y * regionWidth + x].toInt()
                if (c == 1) greenCount++ else if (c == 2) redCount++
            }

            val dominant: Byte = when {
                greenCount >= redCount && greenCount >= 2 -> 1
                redCount > greenCount && redCount >= 2 -> 2
                else -> 0
            }
            if (dominant == 0.toByte()) continue

            var bestRunStart = -1
            var bestRunEnd = -1
            var bestRunPixels = 0

            var curStart = -1
            var curPixels = 0
            var gapCount = 0

            for (y in 0 until regionHeight) {
                val isMatch = colors[y * regionWidth + x] == dominant
                if (isMatch) {
                    if (curStart == -1) curStart = y
                    curPixels++
                    gapCount = 0
                    if (curPixels > bestRunPixels) {
                        bestRunPixels = curPixels
                        bestRunStart = curStart
                        bestRunEnd = y
                    }
                } else if (curStart != -1) {
                    gapCount++
                    if (gapCount > 2) {
                        curStart = -1
                        curPixels = 0
                        gapCount = 0
                    }
                }
            }

            if (bestRunStart >= 0 && bestRunPixels >= 2) {
                colColor[x] = dominant
                colTop[x] = bestRunStart
                colBottom[x] = bestRunEnd
            }
        }

        val rawGroups = mutableListOf<Triple<Byte, Int, Int>>()
        var x = 0
        while (x < regionWidth) {
            val c = colColor[x]
            if (c == 0.toByte()) {
                x++
                continue
            }
            val groupStart = x
            var groupEnd = x
            while (groupEnd + 1 < regionWidth && colColor[groupEnd + 1] == c) {
                groupEnd++
            }
            val width = groupEnd - groupStart + 1
            if (width >= minBodyWidth) {
                rawGroups.add(Triple(c, groupStart, groupEnd))
            }
            x = groupEnd + 1
        }

        if (rawGroups.isEmpty()) return emptyList()

        val widths = rawGroups.map { it.third - it.second + 1 }.sorted()
        val medianWidth = widths[widths.size / 2].coerceAtLeast(minBodyWidth)
        val splitThreshold = max(minBodyWidth * 2 + 2, (medianWidth * 2.2f).roundToInt())

        val bodies = mutableListOf<RawBody>()
        for ((c, groupStart, groupEnd) in rawGroups) {
            val totalW = groupEnd - groupStart + 1
            val subCount = if (totalW >= splitThreshold) {
                (totalW.toFloat() / (medianWidth + 1)).roundToInt().coerceIn(2, 6)
            } else {
                1
            }

            for (part in 0 until subCount) {
                val subStart = groupStart + (totalW * part) / subCount
                val subEnd = if (part == subCount - 1) {
                    groupEnd
                } else {
                    (groupStart + (totalW * (part + 1)) / subCount - 1).coerceAtLeast(subStart)
                }

                val tops = mutableListOf<Int>()
                val bottoms = mutableListOf<Int>()
                for (gx in subStart..subEnd) {
                    if (colTop[gx] >= 0) tops.add(colTop[gx])
                    if (colBottom[gx] >= 0) bottoms.add(colBottom[gx])
                }
                if (tops.isEmpty() || bottoms.isEmpty()) continue
                tops.sort()
                bottoms.sort()

                val bodyTop = tops[tops.size / 2]
                val bodyBottom = bottoms[bottoms.size / 2]
                if (bodyBottom >= bodyTop) {
                    bodies.add(RawBody(c, subStart, subEnd, bodyTop, bodyBottom))
                }
            }
        }
        return bodies
    }

    private fun traceCenterWick(
        wickColors: ByteArray,
        regionWidth: Int,
        regionHeight: Int,
        centerX: Int,
        bodyTop: Int,
        bodyBottom: Int,
        colorCode: Byte
    ): Pair<Int, Int> {
        val minWickX = (centerX - 1).coerceIn(0, regionWidth - 1)
        val maxWickX = (centerX + 1).coerceIn(0, regionWidth - 1)

        var wickTop = bodyTop
        var upGap = 0
        for (y in (bodyTop - 1) downTo 0) {
            var hit = false
            for (wx in minWickX..maxWickX) {
                if (wickColors[y * regionWidth + wx] == colorCode) {
                    hit = true
                    break
                }
            }
            if (hit) {
                wickTop = y
                upGap = 0
            } else {
                upGap++
                if (upGap > 2) break
            }
        }

        var wickBottom = bodyBottom
        var downGap = 0
        for (y in (bodyBottom + 1) until regionHeight) {
            var hit = false
            for (wx in minWickX..maxWickX) {
                if (wickColors[y * regionWidth + wx] == colorCode) {
                    hit = true
                    break
                }
            }
            if (hit) {
                wickBottom = y
                downGap = 0
            } else {
                downGap++
                if (downGap > 2) break
            }
        }

        return wickTop to wickBottom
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
