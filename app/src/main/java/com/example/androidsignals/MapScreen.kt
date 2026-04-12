package com.example.androidsignals

import android.content.Context
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Polygon

import org.osmdroid.views.overlay.Overlay

class HeatmapOverlay(private val points: List<TrackedPoint>, private val target: SignalTarget) : Overlay() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    override fun draw(canvas: android.graphics.Canvas, mapView: MapView, shadow: Boolean) {
        if (shadow || points.isEmpty()) return
        
        val projection = mapView.projection
        val screenPt = android.graphics.Point()
        val boundingBox = projection.boundingBox // Only draw points currently visible on screen

        // Use larger radii for the radar-cloud blend effect
        val baseRadiusMeters = when (target) {
            SignalTarget.WIFI -> 30f
            SignalTarget.MOBILE -> 60f
            SignalTarget.SATELLITE -> 300f
        }

        points.forEach { point ->
            if (!boundingBox.contains(point.latitude, point.longitude)) return@forEach

            val valToUse = when (target) {
                SignalTarget.WIFI -> point.wifiStrength
                SignalTarget.MOBILE -> point.cellStrength
                SignalTarget.SATELLITE -> point.satelliteStrength
            } ?: return@forEach

            val colorInt = when (target) {
                SignalTarget.WIFI -> when {
                    valToUse >= -60 -> android.graphics.Color.GREEN
                    valToUse >= -70 -> android.graphics.Color.YELLOW
                    valToUse >= -80 -> android.graphics.Color.rgb(255, 165, 0)
                    else -> android.graphics.Color.RED
                }
                SignalTarget.MOBILE -> when {
                    valToUse >= -85 -> android.graphics.Color.GREEN
                    valToUse >= -95 -> android.graphics.Color.YELLOW
                    valToUse >= -105 -> android.graphics.Color.rgb(255, 165, 0)
                    else -> android.graphics.Color.RED
                }
                SignalTarget.SATELLITE -> when {
                    valToUse >= -95 -> android.graphics.Color.GREEN
                    valToUse >= -105 -> android.graphics.Color.YELLOW
                    valToUse >= -115 -> android.graphics.Color.rgb(255, 165, 0)
                    else -> android.graphics.Color.RED
                }
            }

            projection.toPixels(GeoPoint(point.latitude, point.longitude), screenPt)
            
            var radiusPx = projection.metersToEquatorPixels(baseRadiusMeters)
            // Ensure the weather radar blob remains visible even when heavily zoomed out 
            radiusPx = maxOf(radiusPx, 50f) 

            paint.shader = RadialGradient(
                screenPt.x.toFloat(), screenPt.y.toFloat(), radiusPx,
                colorInt, android.graphics.Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )
            paint.alpha = 160 // Allow overlapping radial intensities to sum naturally

            canvas.drawCircle(screenPt.x.toFloat(), screenPt.y.toFloat(), radiusPx, paint)
        }
    }
}

enum class SignalTarget { WIFI, MOBILE, SATELLITE }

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

    val filteredPath = remember(trackedPath, selectedTarget, selectedNetworkFilter) {
        if (selectedNetworkFilter == null) {
            trackedPath
        } else {
            trackedPath.filter { point ->
                when (selectedTarget) {
                    SignalTarget.WIFI -> point.wifiNetwork == selectedNetworkFilter
                    SignalTarget.MOBILE -> point.cellNetwork == selectedNetworkFilter
                    SignalTarget.SATELLITE -> true // No network filtering for Satellite yet
                }
            }
        }
    }

    val availableNetworks = remember(trackedPath, selectedTarget) {
        val uniqueNets = when (selectedTarget) {
            SignalTarget.WIFI -> trackedPath.mapNotNull { it.wifiNetwork }.distinct()
            SignalTarget.MOBILE -> trackedPath.mapNotNull { it.cellNetwork }.distinct()
            SignalTarget.SATELLITE -> emptyList()
        }
        uniqueNets.sorted()
    }

    // Initialize osmdroid
    val sharedPreferences = context.getSharedPreferences("osmdroid", Context.MODE_PRIVATE)
    Configuration.getInstance().load(context, sharedPreferences)
    Configuration.getInstance().userAgentValue = context.packageName // Required by OSMDroid

    Box(modifier = Modifier.fillMaxSize()) {
        val mapView = remember {
            MapView(context).apply {
                setTileSource(TileSourceFactory.MAPNIK)
                setMultiTouchControls(true)
                controller.setZoom(17.0)

                if (trackedPath.isNotEmpty()) {
                    controller.setCenter(GeoPoint(trackedPath.last().latitude, trackedPath.last().longitude))
                } else {
                     controller.setCenter(GeoPoint(0.0, 0.0))
                }
            }
        }

        DisposableEffect(Unit) {
            onDispose {
                mapView.onDetach()
            }
        }

        AndroidView(
            factory = { mapView },
            modifier = Modifier.fillMaxSize(),
            update = { map ->
                map.overlays.clear()

                // Add the custom RadialGradient overlay applying to the filtered path
                map.overlays.add(HeatmapOverlay(filteredPath, selectedTarget))

                map.invalidate()
            }
        )

        // Overlay Radio Buttons (XOR) for layer selection
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .align(androidx.compose.ui.Alignment.TopCenter),
            horizontalArrangement = Arrangement.Center
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
                shadowElevation = 4.dp
            ) {
                Column(
                    horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Row(modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 0.dp)) {
                        SignalTarget.values().forEach { target ->
                            val isSelected = target == selectedTarget
                            
                            androidx.compose.material3.FilterChip(
                                selected = isSelected,
                                onClick = { 
                                    selectedTarget = target
                                    selectedNetworkFilter = null 
                                },
                                label = { Text(target.name) },
                                modifier = Modifier.padding(horizontal = 4.dp)
                            )
                        }
                    }
                    
                    var expanded by remember { mutableStateOf(false) }

                    // We always want to show the filter button if there are any networks recorded on the map,
                    // or fallback to the current live network text if nothing is cached yet.
                    val liveNetworkText = when (selectedTarget) {
                        SignalTarget.WIFI -> wifiState.description.replace("Connected to SSID: ", "").replace("\"", "")
                        SignalTarget.MOBILE -> mobileState.description.substringBefore(" (").replace("Connected to ", "")
                        SignalTarget.SATELLITE -> satelliteState.description.substringBefore(" (").replace("Connected to ", "")
                    }
                    
                    val textToShow = if (selectedNetworkFilter != null) {
                        selectedNetworkFilter
                    } else if (availableNetworks.size == 1) {
                        availableNetworks.first()
                    } else if (availableNetworks.isNotEmpty()) {
                        "All Networks (${availableNetworks.size})"
                    } else if (liveNetworkText.isNotBlank() && liveNetworkText != "Disconnected" && liveNetworkText != "Unknown") {
                        liveNetworkText
                    } else {
                        "No Networks"
                    }

                    if (textToShow != null && textToShow != "No Networks") {
                        Box {
                            Text(
                                text = textToShow,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .padding(bottom = 8.dp)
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

        // Center on GPS Position Button
        FloatingActionButton(
            onClick = {
                if (trackedPath.isNotEmpty()) {
                    val lastPoint = trackedPath.last()
                    mapView.controller.animateTo(GeoPoint(lastPoint.latitude, lastPoint.longitude))
                    // Zoom level 15/16 is roughly ~1km view horizontally on a phone screen
                    mapView.controller.zoomTo(16.0)
                }
            },
            modifier = Modifier
                .align(androidx.compose.ui.Alignment.BottomEnd)
                .padding(16.dp),
            containerColor = MaterialTheme.colorScheme.primaryContainer
        ) {
            Icon(Icons.Default.LocationOn, contentDescription = "Center Map")
        }
    }
}
