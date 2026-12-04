
package com.otcanalyzer.pro

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

object AnalysisLogger {

    data class AnalysisEntry(
        val timeframe: String = "Unknown",
        val expiry: String = "Unknown",
        val quality: String = "Unknown",
        val zoom: String = "Unknown",
        val scale: String = "Unknown",
        val candleSummary: String = "Unknown",
        val regionSummary: String = "Unknown",
        val ocrSummary: String = "Unknown",
        val processingMs: Long = 0L,
        val status: String = "Completed"
    )

    private val executor = Executors.newSingleThreadExecutor()

    fun log(
        context: Context,
        entry: AnalysisEntry
    ) {
        val appContext = context.applicationContext

        executor.execute {
            try {
                val record = JSONObject().apply {
                    put("timestamp", System.currentTimeMillis())
                    put("timeframe", entry.timeframe)
                    put("expiry", entry.expiry)
                    put("quality", entry.quality)
                    put("zoom", entry.zoom)
                    put("scale", entry.scale)
                    put("candles", entry.candleSummary)
                    put("region", entry.regionSummary)
                    put("ocr", entry.ocrSummary)
                    put("processingMs", entry.processingMs)
                    put("status", entry.status)
                }

                val file = File(
                    appContext.filesDir,
                    "analysis_history.jsonl"
                )

                file.appendText(record.toString() + "\n")

            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun readLatest(
        context: Context,
        limit: Int = 20
    ): List<String> {

        val file = File(
            context.applicationContext.filesDir,
            "analysis_history.jsonl"
        )

        if (!file.exists()) {
            return emptyList()
        }

        return try {
            file.readLines()
                .filter { it.isNotBlank() }
                .takeLast(limit)
                .reversed()
        } catch (e: Exception) {
            emptyList()
        }
    }
}
