package com.example.androidsignals

import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Polygon

@Composable
fun MapScreen(trackedPath: List<TrackedPoint>) {
    val context = LocalContext.current

    // Initialize osmdroid
    val sharedPreferences = context.getSharedPreferences("osmdroid", Context.MODE_PRIVATE)
    Configuration.getInstance().load(context, sharedPreferences)
    Configuration.getInstance().userAgentValue = context.packageName // Required by OSMDroid

    val mapView = remember {
        MapView(context).apply {
            // Reverted back to Mapnik because Nearmap API requires a real auth key to show tiles
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            controller.setZoom(17.0)
            
            // Set initial center if we have data
            if (trackedPath.isNotEmpty()) {
                controller.setCenter(GeoPoint(trackedPath.last().latitude, trackedPath.last().longitude))
            } else {
                 controller.setCenter(GeoPoint(0.0, 0.0)) // Default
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

            // Draw tracked points focusing on cellular coverage for this example
            trackedPath.forEach { point ->
                val polygon = Polygon().apply {
                    points = Polygon.pointsAsCircle(GeoPoint(point.latitude, point.longitude), 5.0)
                    
                    // Determine color based on cellular signal. (Similar logic to determineSignalQuality)
                    val colorInt = when {
                        point.cellStrength == null -> android.graphics.Color.GRAY
                        point.cellStrength >= -85 -> android.graphics.Color.GREEN
                        point.cellStrength >= -95 -> android.graphics.Color.YELLOW
                        point.cellStrength >= -105 -> android.graphics.Color.rgb(255, 165, 0) // Orange
                        else -> android.graphics.Color.RED
                    }
                    
                    fillPaint.color = colorInt
                    fillPaint.alpha = 150 // Semi-transparent
                    outlinePaint.color = colorInt
                }
                map.overlays.add(polygon)
            }
            map.invalidate()
        }
    )
}
