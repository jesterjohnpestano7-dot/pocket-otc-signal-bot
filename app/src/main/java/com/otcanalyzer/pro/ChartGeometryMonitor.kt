
package com.otcanalyzer.pro

import android.graphics.Bitmap
import kotlin.math.abs

object ChartGeometryMonitor {

    data class GeometrySnapshot(
    val isValid: Boolean,
    val chartLeft: Int,
    val chartRight: Int,
    val chartTop: Int,
    val chartBottom: Int,
    val horizontalActivity: Int,
    val estimatedColumnSpacing: Int,
    val activeColumnPositions: List<Int>,
    val message: String
)

    fun analyze(bitmap: Bitmap): GeometrySnapshot {

        if (
            bitmap.isRecycled ||
            bitmap.width < 100 ||
            bitmap.height < 100
        ) {
            return failed("Image too small")
        }

        val startX = bitmap.width / 20
        val endX = bitmap.width * 19 / 20
        val startY = bitmap.height / 4
        val endY = bitmap.height * 3 / 4

        val stepX = 8
        val stepY = 8

        val activeColumns = mutableListOf<Int>()

        var x = startX

        while (x < endX) {

            var activity = 0
            var y = startY

            while (y < endY) {

                val pixel = bitmap.getPixel(x, y)

                val red = (pixel shr 16) and 0xFF
                val green = (pixel shr 8) and 0xFF
                val blue = pixel and 0xFF

                val isColored =
                    (green > red * 1.15 &&
                     green > blue * 1.10 &&
                     green > 70) ||
                    (red > green * 1.15 &&
                     red > blue * 1.10 &&
                     red > 70)

                if (isColored) {
                    activity++
                }

                y += stepY
            }

            if (activity >= 2) {
                activeColumns.add(x)
            }

            x += stepX
        }

        if (activeColumns.isEmpty()) {
            return failed("No chart activity detected")
        }

        val groups = mutableListOf<MutableList<Int>>()

for (position in activeColumns) {

    if (groups.isEmpty()) {
        groups.add(mutableListOf(position))
        continue
    }

    val currentGroup = groups.last()

    if (position - currentGroup.last() <= stepX * 2) {
        currentGroup.add(position)
    } else {
        groups.add(mutableListOf(position))
    }
}

val groupCenters = groups.map { group ->
    (group.first() + group.last()) / 2
}

val groupGaps = groupCenters.zipWithNext { first, second ->
    second - first
}

val averageSpacing =
    if (groupGaps.isNotEmpty()) {
        groupGaps.average().toInt()
    } else {
        0
    }

        return GeometrySnapshot(
            isValid = true,
            chartLeft = startX,
            chartRight = endX,
            chartTop = startY,
            chartBottom = endY,
            horizontalActivity = activeColumns.size,
            estimatedColumnSpacing = averageSpacing,
activeColumnPositions = activeColumns,
            message = "Geometry activity detected"
        )
    }
fun hasChanged(
    previous: GeometrySnapshot,
    current: GeometrySnapshot
): Boolean {

    if (!previous.isValid || !current.isValid) {
        return true
    }

    val activityChanged =
        abs(previous.horizontalActivity - current.horizontalActivity)

    val spacingChanged =
        abs(previous.estimatedColumnSpacing - current.estimatedColumnSpacing)

    val activityThreshold =
        maxOf(3, previous.horizontalActivity / 5)

    val spacingThreshold = 8

    val boundaryChanged =
        abs(previous.chartLeft - current.chartLeft) > 5 ||
        abs(previous.chartRight - current.chartRight) > 5 ||
        abs(previous.chartTop - current.chartTop) > 5 ||
        abs(previous.chartBottom - current.chartBottom) > 5

    val previousPositions = previous.activeColumnPositions
    val currentPositions = current.activeColumnPositions

    val positionChanged =
        if (
            previousPositions.isNotEmpty() &&
            currentPositions.isNotEmpty()
        ) {
            abs(previousPositions.first() - currentPositions.first()) > 16 ||
            abs(previousPositions.last() - currentPositions.last()) > 16
        } else {
            true
        }

    return activityChanged > activityThreshold ||
        spacingChanged > spacingThreshold ||
        boundaryChanged ||
        positionChanged
}
    private fun failed(message: String): GeometrySnapshot {
        return GeometrySnapshot(
            isValid = false,
            chartLeft = 0,
            chartRight = 0,
            chartTop = 0,
            chartBottom = 0,
            horizontalActivity = 0,
            estimatedColumnSpacing = 0,
activeColumnPositions = emptyList(),
            message = message
        )
    }
}
