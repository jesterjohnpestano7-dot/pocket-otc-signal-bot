
package com.otcanalyzer.pro

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

object PriceAxisOCR {

    data class PriceLabel(
        val text: String,
        val price: Double,
        val centerY: Int,
        val bounds: Rect
    )

    data class OCRResult(
        val labels: List<PriceLabel>,
        val message: String
    )

    private val recognizer by lazy {
        TextRecognition.getClient(
            TextRecognizerOptions.DEFAULT_OPTIONS
        )
    }

    fun analyze(
        bitmap: Bitmap,
        onComplete: (OCRResult) -> Unit
    ) {

        if (
            bitmap.isRecycled ||
            bitmap.width < 100 ||
            bitmap.height < 100
        ) {
            onComplete(
                OCRResult(
                    emptyList(),
                    "Image too small"
                )
            )
            return
        }

        // Focus on the right-side price axis.
        val startX = bitmap.width * 78 / 100
        val endX = bitmap.width * 99 / 100
        val startY = bitmap.height * 10 / 100
        val endY = bitmap.height * 85 / 100

        val crop = Bitmap.createBitmap(
            bitmap,
            startX,
            startY,
            endX - startX,
            endY - startY
        )

        val image = InputImage.fromBitmap(crop, 0)

        recognizer.process(image)
            .addOnSuccessListener { visionText ->

                val labels = extractLabels(
                    visionText,
                    startX,
                    startY
                )

                onComplete(
                    OCRResult(
                        labels = labels,
                        message = if (labels.isNotEmpty()) {
                            "Price labels detected: ${labels.size}"
                        } else {
                            "No price labels recognized"
                        }
                    )
                )

                crop.recycle()
            }
            .addOnFailureListener {

                onComplete(
                    OCRResult(
                        emptyList(),
                        "OCR recognition failed"
                    )
                )

                crop.recycle()
            }
    }

    private fun extractLabels(
        visionText: Text,
        offsetX: Int,
        offsetY: Int
    ): List<PriceLabel> {

        val labels = mutableListOf<PriceLabel>()

        for (block in visionText.textBlocks) {
            for (line in block.lines) {

                val bounds = line.boundingBox ?: continue
                val cleaned = line.text
                    .trim()
                    .replace(" ", "")
                    .replace(",", ".")

                val match = Regex(
                    "^\\d{1,7}(?:\\.\\d{1,8})?$"
                ).matchEntire(cleaned) ?: continue

                val price = match.value.toDoubleOrNull()
                    ?: continue

                labels.add(
                    PriceLabel(
                        text = line.text,
                        price = price,
                        centerY = offsetY + bounds.centerY(),
                        bounds = Rect(
                            bounds.left + offsetX,
                            bounds.top + offsetY,
                            bounds.right + offsetX,
                            bounds.bottom + offsetY
                        )
                    )
                )
            }
        }

        return labels.sortedBy { it.centerY }
    }
}
