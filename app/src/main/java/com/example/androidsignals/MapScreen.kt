package com.example.androidsignals

import android.content.Context
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.compose.foundation.layout.*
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

enum class SignalTarget { WIFI, CELLULAR, SATELLITE }

@Composable
fun MapScreen(trackedPath: List<TrackedPoint>) {
    val context = LocalContext.current
    var selectedTarget by remember { mutableStateOf(SignalTarget.CELLULAR) }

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

                // Draw larger points with a blurry radial gradient for a heatmap effect
                // They will overlap and create a smooth visual average
                trackedPath.forEach { point ->
                    val signalValue = when (selectedTarget) {
                        SignalTarget.WIFI -> point.wifiStrength
                        SignalTarget.CELLULAR -> point.cellStrength
                        SignalTarget.SATELLITE -> point.satelliteStrength
                    }

                    if (signalValue != null) {
                        val colorInt = when (selectedTarget) {
                            SignalTarget.WIFI -> when {
                                signalValue >= -60 -> android.graphics.Color.GREEN
                                signalValue >= -70 -> android.graphics.Color.YELLOW
                                signalValue >= -80 -> android.graphics.Color.rgb(255, 165, 0)
                                else -> android.graphics.Color.RED
                            }
                            SignalTarget.CELLULAR -> when {
                                signalValue >= -85 -> android.graphics.Color.GREEN
                                signalValue >= -95 -> android.graphics.Color.YELLOW
                                signalValue >= -105 -> android.graphics.Color.rgb(255, 165, 0)
                                else -> android.graphics.Color.RED
                            }
                            SignalTarget.SATELLITE -> when {
                                signalValue >= -95 -> android.graphics.Color.GREEN
                                signalValue >= -105 -> android.graphics.Color.YELLOW
                                signalValue >= -115 -> android.graphics.Color.rgb(255, 165, 0)
                                else -> android.graphics.Color.RED
                            }
                        }

                        val polygon = Polygon().apply {
                            // 25m radius gives a nice large overlap area for the heatmap effect
                            val radiusMeters = 25.0
                            points = Polygon.pointsAsCircle(GeoPoint(point.latitude, point.longitude), radiusMeters)
                            
                            val transparentColor = android.graphics.Color.argb(0, android.graphics.Color.red(colorInt), android.graphics.Color.green(colorInt), android.graphics.Color.blue(colorInt))
                            
                            // Radial gradient for fading edge
                            fillPaint.shader = RadialGradient(
                                0f, 0f, 100f, // Center and radius relative to screen space rough estimate
                                intArrayOf(colorInt, transparentColor),
                                floatArrayOf(0.0f, 1.0f),
                                Shader.TileMode.CLAMP
                            )
                            fillPaint.alpha = 150
                            
                            // Disable the hard outline so it looks like a soft heatmap blob
                            outlinePaint.color = android.graphics.Color.TRANSPARENT
                            outlinePaint.strokeWidth = 0f
                        }
                        map.overlays.add(polygon)
                    }
                }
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
                Row(modifier = Modifier.padding(4.dp)) {
                    SignalTarget.values().forEach { target ->
                        val isSelected = target == selectedTarget
                        androidx.compose.material3.FilterChip(
                            selected = isSelected,
                            onClick = { selectedTarget = target },
                            label = { Text(target.name) },
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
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
