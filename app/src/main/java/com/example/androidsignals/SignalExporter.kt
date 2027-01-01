package com.example.androidsignals

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ExportFormat(val extension: String, val mimeType: String, val label: String) {
    CSV("csv", "text/csv", "CSV"),
    GEOJSON("geojson", "application/geo+json", "GeoJSON")
}

object SignalExporter {

    fun shareExport(context: Context, points: List<TrackedPoint>, format: ExportFormat): Boolean {
        if (points.isEmpty()) return false

        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(exportDir, "android_signals_$timestamp.${format.extension}")

        val payload = when (format) {
            ExportFormat.CSV -> exportTrackedPointsToCsv(points)
            ExportFormat.GEOJSON -> exportTrackedPointsToGeoJson(points)
        }
        file.writeText(payload, Charsets.UTF_8)

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = format.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Android Signals Coverage Export (${points.size} points)")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        val chooser = Intent.createChooser(shareIntent, "Export coverage as ${format.label}")
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
        return true
    }
}
