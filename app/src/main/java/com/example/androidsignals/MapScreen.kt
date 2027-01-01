package com.example.androidsignals

import android.content.Context
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourcePolicy
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.CopyrightOverlay
import org.osmdroid.views.overlay.Overlay
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

private const val OSM_PREFS_NAME = "osmdroid"
private const val PREF_KEY_TILE_CACHE_MIGRATED = "tile_cache_ua_migrated_v3"
private var osmdroidConfigured = false

/**
 * OpenStreetMap Standard tile source using our descriptive User-Agent (without
 * FLAG_USER_AGENT_NORMALIZED, which forces osmdroid to send `com.example.androidsignals/...`
 * and triggers OSM's `com.example.*` 403 block).
 */
private val OSM_STANDARD_TILE_SOURCE = XYTileSource(
    "OSMStandard",
    0,
    19,
    256,
    ".png",
    arrayOf("https://tile.openstreetmap.org/"),
    "© OpenStreetMap contributors",
    TileSourcePolicy(
        2,
        TileSourcePolicy.FLAG_NO_BULK or
            TileSourcePolicy.FLAG_NO_PREVENTIVE or
            TileSourcePolicy.FLAG_USER_AGENT_MEANINGFUL
    )
)

fun configureOsmdroid(context: Context) {
    if (osmdroidConfigured) return
    val appContext = context.applicationContext
    val prefs = appContext.getSharedPreferences(OSM_PREFS_NAME, Context.MODE_PRIVATE)
    val config = Configuration.getInstance()

    config.load(appContext, prefs)

    // OpenStreetMap blocks generic and com.example.* User-Agents under its Tile Usage Policy.
    val versionName = try {
        @Suppress("DEPRECATION")
        appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName ?: "1.0.3"
    } catch (_: Exception) {
        "1.0.3"
    }
    config.userAgentValue = "AndroidSignals/$versionName (https://craftbeers.app)"

    // Keep tile cache in app-scoped internal cacheDir so Android 11-15 Scoped Storage never blocks writes.
    val basePath = File(appContext.cacheDir, "osmdroid")
    val tileCache = File(basePath, "tiles")
    if (!tileCache.exists()) {
        tileCache.mkdirs()
    }
    config.osmdroidBasePath = basePath
    config.osmdroidTileCache = tileCache

    // Respect OSM Tile Usage Policy (max 2 concurrent tile download threads).
    config.tileDownloadThreads = 2.toShort()
    config.tileDownloadMaxQueueSize = 40.toShort()

    // One-time purge of any previously cached "Access blocked" tiles from the old User-Agent.
    if (!prefs.getBoolean(PREF_KEY_TILE_CACHE_MIGRATED, false)) {
        tileCache.listFiles()?.forEach { it.deleteRecursively() }
        prefs.edit().putBoolean(PREF_KEY_TILE_CACHE_MIGRATED, true).apply()
    }

    config.save(appContext, prefs)
    osmdroidConfigured = true
}

enum class SignalTarget(val label: String, val signalType: SignalType, val radiusMeters: Float) {
    WIFI("Wi-Fi", SignalType.WIFI, 30f),
    MOBILE("Mobile", SignalType.CELLULAR, 60f),
    SATELLITE("Satellite", SignalType.SATELLITE, 300f)
}

/**
 * High-performance heatmap overlay that reuses up to 4 cached RadialGradient shaders per zoom
 * level via canvas translation instead of allocating a new Shader object per point per frame.
 */
class HeatmapOverlay(
    private val points: List<TrackedPoint>,
    private val target: SignalTarget
) : Overlay() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        alpha = 150
    }
    private val screenPt = android.graphics.Point()
    private val shaderCache = HashMap<Int, RadialGradient>(4)
    private var cachedRadiusPx: Int = -1

    private fun getShader(colorInt: Int, radiusPx: Float): RadialGradient {
        val quantized = radiusPx.roundToInt().coerceAtLeast(1)
        if (quantized != cachedRadiusPx) {
            shaderCache.clear()
            cachedRadiusPx = quantized
        }
        return shaderCache.getOrPut(colorInt) {
            RadialGradient(
                0f,
                0f,
                quantized.toFloat(),
                colorInt,
                android.graphics.Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )
        }
    }

    override fun draw(canvas: android.graphics.Canvas, mapView: MapView, shadow: Boolean) {
        if (shadow || points.isEmpty()) return

        val projection = mapView.projection
        val boundingBox = projection.boundingBox
        val radiusPx = projection.metersToEquatorPixels(target.radiusMeters).coerceIn(22f, 180f)

        points.forEach { point ->
            if (!boundingBox.contains(point.latitude, point.longitude)) return@forEach

            val dbm = when (target) {
                SignalTarget.WIFI -> point.wifiStrength
                SignalTarget.MOBILE -> point.cellStrength
                SignalTarget.SATELLITE -> point.satelliteStrength
            } ?: return@forEach

            val quality = determineSignalQuality(target.signalType, dbm, isConnected = true)
            if (quality == SignalQuality.NONE) return@forEach

            projection.toPixels(GeoPoint(point.latitude, point.longitude), screenPt)
            paint.shader = getShader(quality.heatmapColorInt, radiusPx)

            canvas.save()
            canvas.translate(screenPt.x.toFloat(), screenPt.y.toFloat())
            canvas.drawCircle(0f, 0f, radiusPx, paint)
            canvas.restore()
        }
    }
}

@Composable
fun MapScreen(
    trackedPath: List<TrackedPoint>,
    wifiState: SignalState,
    mobileState: SignalState,
    satelliteState: SignalState
) {
    val context = LocalContext.current
    var selectedTarget by remember { mutableStateOf(SignalTarget.MOBILE) }
    var selectedNetworkFilter by remember { mutableStateOf<String?>(null) }
    var currentBoundingBox by remember { mutableStateOf<org.osmdroid.util.BoundingBox?>(null) }
    var tappedPoint by remember { mutableStateOf<TrackedPoint?>(null) }

    val filteredPath = remember(trackedPath, selectedTarget, selectedNetworkFilter) {
        if (selectedNetworkFilter == null) {
            trackedPath
        } else {
            trackedPath.filter { point ->
                when (selectedTarget) {
                    SignalTarget.WIFI -> point.wifiNetwork == selectedNetworkFilter
                    SignalTarget.MOBILE -> point.cellNetwork == selectedNetworkFilter
                    SignalTarget.SATELLITE -> true
                }
            }
        }
    }

    val availableNetworks = remember(trackedPath, selectedTarget, currentBoundingBox) {
        val visiblePath = if (currentBoundingBox != null) {
            trackedPath.filter { currentBoundingBox!!.contains(it.latitude, it.longitude) }
        } else {
            trackedPath
        }
        val uniqueNets = when (selectedTarget) {
            SignalTarget.WIFI -> visiblePath.mapNotNull { it.wifiNetwork }.distinct()
            SignalTarget.MOBILE -> visiblePath.mapNotNull { it.cellNetwork }.distinct()
            SignalTarget.SATELLITE -> emptyList()
        }
        uniqueNets.sorted()
    }

    // Ensure osmdroid is configured once (proper User-Agent + app-scoped tile cache)
    remember(context) { configureOsmdroid(context) }

    val lifecycleOwner = LocalLifecycleOwner.current
    var hasCenteredOnData by remember { mutableStateOf(trackedPath.isNotEmpty()) }

    Box(modifier = Modifier.fillMaxSize()) {
        val mapView = remember {
            MapView(context).apply {
                setTileSource(OSM_STANDARD_TILE_SOURCE)
                setMultiTouchControls(true)
                setUseDataConnection(true)
                isTilesScaledToDpi = true
                minZoomLevel = 3.0
                maxZoomLevel = 20.0
                controller.setZoom(16.0)

                addMapListener(object : org.osmdroid.events.MapListener {
                    override fun onScroll(event: org.osmdroid.events.ScrollEvent?): Boolean {
                        currentBoundingBox = boundingBox
                        return false
                    }
                    override fun onZoom(event: org.osmdroid.events.ZoomEvent?): Boolean {
                        currentBoundingBox = boundingBox
                        return false
                    }
                })

                if (trackedPath.isNotEmpty()) {
                    controller.setCenter(GeoPoint(trackedPath.last().latitude, trackedPath.last().longitude))
                } else {
                    controller.setCenter(GeoPoint(0.0, 0.0))
                }

                post { currentBoundingBox = boundingBox }
            }
        }

        // Auto-center once when the first GPS point arrives if the map opened before a fix
        LaunchedEffect(trackedPath.isNotEmpty()) {
            if (!hasCenteredOnData && trackedPath.isNotEmpty()) {
                val lastPoint = trackedPath.last()
                mapView.controller.setCenter(GeoPoint(lastPoint.latitude, lastPoint.longitude))
                mapView.controller.setZoom(16.0)
                hasCenteredOnData = true
            }
        }

        // Forward Android lifecycle events so osmdroid tile loading & rendering stay active
        DisposableEffect(lifecycleOwner, mapView) {
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> mapView.onResume()
                    Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                    else -> Unit
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            mapView.onResume()
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
                mapView.onPause()
                mapView.onDetach()
            }
        }

        // Rebuild overlays only when filtered heatmap points or selected signal layer changes
        LaunchedEffect(filteredPath, selectedTarget) {
            mapView.overlays.clear()

            val mapEventsReceiver = object : org.osmdroid.events.MapEventsReceiver {
                override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean {
                    if (p != null) {
                        var nearestPoint: TrackedPoint? = null
                        var minRadius = Float.MAX_VALUE
                        val dist = FloatArray(1)

                        filteredPath.forEach { pt ->
                            val hasLayerData = when (selectedTarget) {
                                SignalTarget.WIFI -> pt.wifiStrength != null
                                SignalTarget.MOBILE -> pt.cellStrength != null
                                SignalTarget.SATELLITE -> pt.satelliteStrength != null
                            }
                            if (!hasLayerData) return@forEach

                            android.location.Location.distanceBetween(
                                p.latitude,
                                p.longitude,
                                pt.latitude,
                                pt.longitude,
                                dist
                            )
                            if (dist[0] < minRadius) {
                                minRadius = dist[0]
                                nearestPoint = pt
                            }
                        }

                        tappedPoint = if (minRadius <= selectedTarget.radiusMeters * 1.5f) nearestPoint else null
                    } else {
                        tappedPoint = null
                    }
                    return true
                }

                override fun longPressHelper(p: GeoPoint?): Boolean = false
            }
            mapView.overlays.add(org.osmdroid.views.overlay.MapEventsOverlay(mapEventsReceiver))
            mapView.overlays.add(HeatmapOverlay(filteredPath, selectedTarget))
            mapView.overlays.add(CopyrightOverlay(context))
            mapView.invalidate()
        }

        AndroidView(
            factory = { mapView },
            modifier = Modifier.fillMaxSize()
        )

        // Top overlay layer selector & network filter
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
                .align(Alignment.TopCenter),
            horizontalArrangement = Arrangement.Center
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                shape = RoundedCornerShape(24.dp),
                shadowElevation = 4.dp
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Row(modifier = Modifier.padding(horizontal = 4.dp)) {
                        SignalTarget.entries.forEach { target ->
                            val isSelected = target == selectedTarget
                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    selectedTarget = target
                                    selectedNetworkFilter = null
                                    tappedPoint = null
                                },
                                label = { Text(target.label) },
                                modifier = Modifier.padding(horizontal = 4.dp)
                            )
                        }
                    }

                    var expanded by remember { mutableStateOf(false) }

                    val liveNetworkText = when (selectedTarget) {
                        SignalTarget.WIFI -> wifiState.networkName
                        SignalTarget.MOBILE -> mobileState.networkName
                        SignalTarget.SATELLITE -> satelliteState.networkName
                    }

                    val textToShow = when {
                        selectedNetworkFilter != null -> selectedNetworkFilter!!
                        availableNetworks.size == 1 -> availableNetworks.first()
                        availableNetworks.isNotEmpty() -> "All Networks (${availableNetworks.size})"
                        !liveNetworkText.isNullOrBlank() -> liveNetworkText
                        else -> null
                    }

                    if (textToShow != null) {
                        Box {
                            Text(
                                text = textToShow,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .padding(bottom = 4.dp)
                                    .clickable(onClick = { expanded = true })
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            )

                            DropdownMenu(
                                expanded = expanded,
                                onDismissRequest = { expanded = false }
                            ) {
                                DropdownMenuItem(
                                    onClick = {
                                        selectedNetworkFilter = null
                                        expanded = false
                                    },
                                    text = { Text("All Networks") }
                                )
                                availableNetworks.forEach { netName ->
                                    DropdownMenuItem(
                                        onClick = {
                                            selectedNetworkFilter = netName
                                            expanded = false
                                        },
                                        text = { Text(netName) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Bottom-left mapped cell count pill (kept clear of OSM attribution line)
        Surface(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 16.dp, bottom = 44.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
            shape = RoundedCornerShape(16.dp),
            shadowElevation = 2.dp
        ) {
            Text(
                text = "${filteredPath.size} mapped cells",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }

        // Tap-to-inspect signal card
        tappedPoint?.let { pt ->
            val networkName = when (selectedTarget) {
                SignalTarget.WIFI -> pt.wifiNetwork ?: "Unknown Wi-Fi"
                SignalTarget.MOBILE -> pt.cellNetwork ?: "Unknown Carrier"
                SignalTarget.SATELLITE -> "Satellite (NTN)"
            }
            val rawDbm = when (selectedTarget) {
                SignalTarget.WIFI -> pt.wifiStrength
                SignalTarget.MOBILE -> pt.cellStrength
                SignalTarget.SATELLITE -> pt.satelliteStrength
            }
            val quality = determineSignalQuality(selectedTarget.signalType, rawDbm, rawDbm != null)
            val signalStrength = rawDbm?.let { "$it dBm (${quality.label})" } ?: "N/A"
            val coords = String.format(Locale.US, "%.5f, %.5f", pt.latitude, pt.longitude)

            Card(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 84.dp, start = 16.dp, end = 16.dp),
                elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = selectedTarget.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(text = networkName, style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(text = "Signal: $signalStrength", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = coords,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Center on GPS position button
        FloatingActionButton(
            onClick = {
                if (trackedPath.isNotEmpty()) {
                    val lastPoint = trackedPath.last()
                    mapView.controller.animateTo(GeoPoint(lastPoint.latitude, lastPoint.longitude))
                    mapView.controller.zoomTo(16.0)
                }
            },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp),
            containerColor = MaterialTheme.colorScheme.primaryContainer
        ) {
            Icon(Icons.Default.LocationOn, contentDescription = "Center Map")
        }
    }
}
