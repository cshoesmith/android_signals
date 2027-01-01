package com.example.androidsignals

import androidx.compose.ui.graphics.Color

enum class SignalType {
    WIFI, CELLULAR, SATELLITE
}

enum class SignalQuality(
    val label: String,
    val lightCardColor: Color,
    val darkCardColor: Color,
    val heatmapColorInt: Int
) {
    EXCELLENT(
        label = "Excellent",
        lightCardColor = Color(0xFF81C784),
        darkCardColor = Color(0xFF2E6B34),
        heatmapColorInt = 0xFF2ECC71.toInt()
    ),
    GOOD(
        label = "Good",
        lightCardColor = Color(0xFFDCE775),
        darkCardColor = Color(0xFF6D7320),
        heatmapColorInt = 0xFFF1C40F.toInt()
    ),
    BAD(
        label = "Bad",
        lightCardColor = Color(0xFFFFB74D),
        darkCardColor = Color(0xFF8C5311),
        heatmapColorInt = 0xFFFF9100.toInt()
    ),
    TERRIBLE(
        label = "Terrible",
        lightCardColor = Color(0xFFE57373),
        darkCardColor = Color(0xFF8C2D2D),
        heatmapColorInt = 0xFFE74C3C.toInt()
    ),
    NONE(
        label = "None",
        lightCardColor = Color(0xFFE0E0E0),
        darkCardColor = Color(0xFF3A3A3D),
        heatmapColorInt = 0xFF888888.toInt()
    );

    fun cardColor(isDarkTheme: Boolean): Color = if (isDarkTheme) darkCardColor else lightCardColor
}

data class SatelliteDetails(
    val plmn: String? = null,
    val isNtn: Boolean = false
)

data class SignalState(
    val type: SignalType,
    val strengthDbm: Int? = null,
    val isConnected: Boolean = false,
    val networkName: String? = null,
    val description: String = "Disconnected",
    val satelliteDetails: SatelliteDetails? = null,
    val history: List<Int?> = emptyList(),
    val linkSpeedDownMbps: Int? = null,
    val linkSpeedUpMbps: Int? = null
)

data class TrackedPoint(
    val latitude: Double,
    val longitude: Double,
    val wifiStrength: Int?,
    val cellStrength: Int?,
    val satelliteStrength: Int?,
    val wifiNetwork: String?,
    val cellNetwork: String?,
    val timestampMillis: Long = System.currentTimeMillis()
)

data class GridKey(val latGrid: Int, val lonGrid: Int)

/**
 * Quantizes latitude/longitude to ~11 m cells (4 decimal places).
 * Uses truncation to remain compatible with existing SQLite `lat_grid`/`lon_grid` keys.
 */
fun toGridKey(latitude: Double, longitude: Double): GridKey =
    GridKey((latitude * 10000).toInt(), (longitude * 10000).toInt())

fun TrackedPoint.gridKey(): GridKey = toGridKey(latitude, longitude)

/**
 * Unified RF signal grading thresholds shared across dashboard cards and heatmap overlays.
 */
fun determineSignalQuality(type: SignalType, dbm: Int?, isConnected: Boolean): SignalQuality {
    if (!isConnected || dbm == null) return SignalQuality.NONE
    return when (type) {
        SignalType.WIFI -> when {
            dbm >= -55 -> SignalQuality.EXCELLENT
            dbm >= -67 -> SignalQuality.GOOD
            dbm >= -75 -> SignalQuality.BAD
            else -> SignalQuality.TERRIBLE
        }
        SignalType.CELLULAR -> when {
            dbm >= -85 -> SignalQuality.EXCELLENT
            dbm >= -95 -> SignalQuality.GOOD
            dbm >= -105 -> SignalQuality.BAD
            else -> SignalQuality.TERRIBLE
        }
        SignalType.SATELLITE -> when {
            dbm >= -95 -> SignalQuality.EXCELLENT
            dbm >= -105 -> SignalQuality.GOOD
            dbm >= -115 -> SignalQuality.BAD
            else -> SignalQuality.TERRIBLE
        }
    }
}

fun sanitizeSsid(rawSsid: String?): String? {
    val cleaned = rawSsid?.trim()?.removeSurrounding("\"")?.trim()
    if (cleaned.isNullOrEmpty() || cleaned.equals("<unknown ssid>", ignoreCase = true) || cleaned == "0x") {
        return null
    }
    return cleaned
}

fun sanitizeNetworkName(rawName: String?): String? {
    val cleaned = rawName?.trim()
    if (cleaned.isNullOrEmpty() || cleaned.equals("Unknown", ignoreCase = true)) {
        return null
    }
    return cleaned
}

/**
 * Merges an incoming reading into an existing grid-cell point, preserving prior readings
 * for radios that are currently null so multi-layer coverage isn't erased.
 * Returns null if no signal or network value changed (deduplication).
 */
fun mergeTrackedPoint(existing: TrackedPoint?, incoming: TrackedPoint): TrackedPoint? {
    if (existing == null) return incoming

    val mergedWifi = incoming.wifiStrength ?: existing.wifiStrength
    val mergedCell = incoming.cellStrength ?: existing.cellStrength
    val mergedSat = incoming.satelliteStrength ?: existing.satelliteStrength
    val mergedWifiNet = incoming.wifiNetwork ?: existing.wifiNetwork
    val mergedCellNet = incoming.cellNetwork ?: existing.cellNetwork

    val changed = mergedWifi != existing.wifiStrength ||
        mergedCell != existing.cellStrength ||
        mergedSat != existing.satelliteStrength ||
        mergedWifiNet != existing.wifiNetwork ||
        mergedCellNet != existing.cellNetwork

    if (!changed) return null

    return TrackedPoint(
        latitude = incoming.latitude,
        longitude = incoming.longitude,
        wifiStrength = mergedWifi,
        cellStrength = mergedCell,
        satelliteStrength = mergedSat,
        wifiNetwork = mergedWifiNet,
        cellNetwork = mergedCellNet,
        timestampMillis = incoming.timestampMillis
    )
}

fun exportTrackedPointsToCsv(points: List<TrackedPoint>): String {
    val sb = StringBuilder()
    sb.append("timestamp_ms,latitude,longitude,wifi_dbm,wifi_network,cell_dbm,cell_network,satellite_dbm\n")
    points.forEach { p ->
        sb.append(p.timestampMillis).append(',')
        sb.append(p.latitude).append(',')
        sb.append(p.longitude).append(',')
        sb.append(p.wifiStrength?.toString() ?: "").append(',')
        sb.append(escapeCsv(p.wifiNetwork)).append(',')
        sb.append(p.cellStrength?.toString() ?: "").append(',')
        sb.append(escapeCsv(p.cellNetwork)).append(',')
        sb.append(p.satelliteStrength?.toString() ?: "")
        sb.append('\n')
    }
    return sb.toString()
}

private fun escapeCsv(value: String?): String {
    if (value == null) return ""
    val needsQuotes = value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
    return if (needsQuotes) "\"${value.replace("\"", "\"\"")}\"" else value
}

fun exportTrackedPointsToGeoJson(points: List<TrackedPoint>): String {
    val sb = StringBuilder()
    sb.append("{\n  \"type\": \"FeatureCollection\",\n  \"features\": [")
    points.forEachIndexed { index, p ->
        if (index > 0) sb.append(',')
        sb.append("\n    {\n")
        sb.append("      \"type\": \"Feature\",\n")
        sb.append("      \"geometry\": { \"type\": \"Point\", \"coordinates\": [")
            .append(p.longitude).append(", ").append(p.latitude).append("] },\n")
        sb.append("      \"properties\": {")
        val props = mutableListOf<String>()
        props.add("\"timestamp_ms\": ${p.timestampMillis}")
        p.wifiStrength?.let { props.add("\"wifi_dbm\": $it") }
        p.wifiNetwork?.let { props.add("\"wifi_network\": \"${escapeJson(it)}\"") }
        p.cellStrength?.let { props.add("\"cell_dbm\": $it") }
        p.cellNetwork?.let { props.add("\"cell_network\": \"${escapeJson(it)}\"") }
        p.satelliteStrength?.let { props.add("\"satellite_dbm\": $it") }
        sb.append(props.joinToString(", "))
        sb.append("}\n    }")
    }
    if (points.isNotEmpty()) sb.append("\n  ")
    sb.append("]\n}\n")
    return sb.toString()
}

private fun escapeJson(value: String): String {
    val out = StringBuilder(value.length)
    for (ch in value) {
        when (ch) {
            '\\' -> out.append("\\\\")
            '"' -> out.append("\\\"")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\t' -> out.append("\\t")
            else -> if (ch.code < 0x20) {
                out.append(String.format("\\u%04x", ch.code))
            } else {
                out.append(ch)
            }
        }
    }
    return out.toString()
}
