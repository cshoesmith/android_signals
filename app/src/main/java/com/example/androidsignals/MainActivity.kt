package com.example.androidsignals

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.times
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.draw.clipToBounds
import androidx.core.content.ContextCompat

enum class SignalQuality(val label: String, val color: Color) {
    EXCELLENT("Excellent", Color(0xFF81C784)), // Green
    GOOD("Good", Color(0xFFDCE775)),      // Light Green / Yellowish
    BAD("Bad", Color(0xFFFFB74D)),        // Orange
    TERRIBLE("Terrible", Color(0xFFE57373)), // Red
    NONE("None", Color(0xFFE0E0E0))       // Gray
}

fun determineSignalQuality(type: SignalType, dbm: Int?, isConnected: Boolean): SignalQuality {
    if (!isConnected || dbm == null) return SignalQuality.NONE
    return when (type) {
        SignalType.WIFI -> when {
            dbm >= -50 -> SignalQuality.EXCELLENT
            dbm >= -60 -> SignalQuality.GOOD
            dbm >= -70 -> SignalQuality.BAD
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

@Composable
fun AboutDialog(onDismiss: () -> Unit) {
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("About Android Signals") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Author: Chris Shoesmith", style = MaterialTheme.typography.bodyMedium)
                Text("Publish Date: April 12, 2026", style = MaterialTheme.typography.bodyMedium)
                Text("Version: 1.0.3", style = MaterialTheme.typography.bodyMedium)

                Spacer(modifier = Modifier.height(4.dp))

                TextButton(
                    onClick = { uriHandler.openUri("https://opensource.org/licenses/MIT") },
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Text(
                        "License: MIT License",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    private val requestPermissionLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        if (permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true || 
            permissions[Manifest.permission.READ_PHONE_STATE] == true) {
            viewModel.startMonitoring()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        requestPermissionsIfNecessary()

        setContent {
            var showSplash by remember { mutableStateOf(true) }

            LaunchedEffect(Unit) {
                kotlinx.coroutines.delay(3000)
                showSplash = false
            }

            MaterialTheme {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(androidx.compose.ui.graphics.Color.Black)
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxSize()
                            .windowInsetsPadding(WindowInsets.statusBars)
                            .padding(top = 20.dp), // ~3mm lowering
                        color = MaterialTheme.colorScheme.background
                    ) {
                        if (showSplash) {
                            AnimatedSplashScreen()
                        } else {
                            SignalDashboard(viewModel)
                        }
                    }
                }
            }
        }
    }

    private fun requestPermissionsIfNecessary() {
        val permissionsToRequest = arrayOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.ACCESS_WIFI_STATE,
            Manifest.permission.ACCESS_NETWORK_STATE
        )

        val ungranted = permissionsToRequest.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (ungranted.isNotEmpty()) {
            requestPermissionLauncher.launch(ungranted.toTypedArray())
        } else {
            viewModel.startMonitoring()
        }
    }
}

@Composable
fun SignalDashboard(viewModel: MainViewModel) {
    val wifiState by viewModel.wifiState.collectAsState()
    val cellularState by viewModel.cellularState.collectAsState()
    val satelliteState by viewModel.satelliteState.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        var showAboutDialog by remember { mutableStateOf(false) }
        var showMap by remember { mutableStateOf(false) }

        val isTracking by viewModel.isTracking.collectAsState()
        val trackedPath by viewModel.trackedPath.collectAsState()

// Automatically keep tracking active while the dashboard is composed
        LaunchedEffect(Unit) {
            if (!viewModel.isTracking.value) {
                viewModel.toggleTracking()
            }
        }

        if (showAboutDialog) {
            AboutDialog(onDismiss = { showAboutDialog = false })
        }

        if (showMap) {
            androidx.activity.compose.BackHandler { showMap = false }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
            ) {
                Text("Signal Coverage Map", style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = { showMap = false }) {
                    Icon(Icons.Default.Close, contentDescription = "Close Map")
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(Color.Gray.copy(alpha = 0.2f))
                    .clipToBounds()
            ) {
                MapScreen(trackedPath, wifiState, cellularState, satelliteState)
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
            ) {
                Text("Network Signals Dashboard", style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = { showAboutDialog = true }) {
                    Icon(imageVector = Icons.Default.Info, contentDescription = "About", tint = Color.Gray)
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SignalCard(title = "WiFi Signal", state = wifiState)
                SignalCard(title = "Cellular Signal", state = cellularState)        

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                    SignalCard(title = "Satellite (NTN) Signal", state = satelliteState)
                } else {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "Satellite monitoring requires Android 15+",     
                            modifier = Modifier.padding(16.dp),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }

            Button(
                onClick = { showMap = true },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp)
                    .height(56.dp)
            ) {
                Icon(Icons.Default.Place, contentDescription = "Map")
                Spacer(modifier = Modifier.width(8.dp))
                Text("Open Network Coverage Map", fontSize = 16.sp)
            }
        }
    }
}

@Composable
fun SignalCard(title: String, state: SignalState) {
    val quality = determineSignalQuality(state.type, state.strengthDbm, state.isConnected)

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = quality.color)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = Color.Black)
                Text(
                    text = state.strengthDbm?.let { "$it dBm" } ?: "N/A",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.Black
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Status: ${quality.label}", color = Color.Black, style = MaterialTheme.typography.bodyMedium)
                Text(if (state.isConnected) "Connected" else "Disconnected", color = Color.Black, style = MaterialTheme.typography.bodySmall)
            }
            
            Text("Details: ${state.description}", color = Color.Black, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)

            state.satelliteDetails?.let { ntn ->
                Text("NTN Provider: ${ntn.plmn ?: "Unknown"}", color = Color(0xFF333333), style = MaterialTheme.typography.bodySmall)
            }
            
            Spacer(modifier = Modifier.height(4.dp))
            SignalChart(history = state.history)
        }
    }
}

@Composable
fun SignalChart(history: List<Int?>) {
    val minDbm = -130f
    val maxDbm = -30f

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(60.dp)
            .padding(vertical = 2.dp)
            .background(
                color = Color.White.copy(alpha = 0.25f),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp)
            )
            .padding(4.dp)
    ) {
        // Y-axis layout for labels
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .align(androidx.compose.ui.Alignment.CenterEnd),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Text("-30", color = Color.Black.copy(alpha = 0.6f), style = MaterialTheme.typography.labelSmall)
            Text("-80", color = Color.Black.copy(alpha = 0.6f), style = MaterialTheme.typography.labelSmall)
            Text("-130", color = Color.Black.copy(alpha = 0.6f), style = MaterialTheme.typography.labelSmall)
        }

        androidx.compose.foundation.Canvas(
            modifier = Modifier
                .fillMaxSize()
                .padding(end = 32.dp, top = 8.dp, bottom = 8.dp) // Leave right margin for text
        ) {
            val width = size.width
            val height = size.height

            // Draw dashed background grid lines
            listOf(-30f, -80f, -130f).forEach { level ->
                val y = height - ((level - minDbm) / (maxDbm - minDbm)) * height
                drawLine(
                    color = Color.Black.copy(alpha = 0.15f),
                    start = androidx.compose.ui.geometry.Offset(0f, y),
                    end = androidx.compose.ui.geometry.Offset(width, y),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(10f, 10f))
                )
            }

            if (history.isEmpty()) return@Canvas

            val path = androidx.compose.ui.graphics.Path()
            val fillPath = androidx.compose.ui.graphics.Path()
            val stepX = width / 59f // Fit exactly 60 points max 

            var started = false
            var lastX = -1f

            history.forEachIndexed { index, dbm ->
                // Shift graph so the rightmost point is always the newest measurement
                val x = width - ((history.size - 1 - index) * stepX)
                
                if (dbm != null) {
                    val y = height - ((dbm.toFloat().coerceIn(minDbm, maxDbm) - minDbm) / (maxDbm - minDbm)) * height

                    if (!started) {
                        path.moveTo(x, y)
                        fillPath.moveTo(x, height)
                        fillPath.lineTo(x, y)
                        started = true
                    } else {
                        path.lineTo(x, y)
                        fillPath.lineTo(x, y)
                    }
                    lastX = x
                } else {
                    if (started) {
                        fillPath.lineTo(lastX, height)
                        fillPath.close()
                        drawPath(
                            path = fillPath,
                            brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                                colors = listOf(Color.Black.copy(alpha = 0.2f), Color.Transparent),
                                startY = 0f,
                                endY = height
                            )
                        )
                        fillPath.reset()
                    }
                    started = false
                }
            }

            if (started) {
                fillPath.lineTo(lastX, height)
                fillPath.close()
                // Draw gradient underneath the active line segment
                drawPath(
                    path = fillPath,
                    brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                        colors = listOf(Color.Black.copy(alpha = 0.3f), Color.Transparent),
                        startY = 0f,
                        endY = height
                    )
                )
            }

            // Draw the solid trace line on top
            drawPath(
                path = path,
                color = Color.Black.copy(alpha = 0.8f),
                style = androidx.compose.ui.graphics.drawscope.Stroke(
                    width = 2.5.dp.toPx(),
                    join = androidx.compose.ui.graphics.StrokeJoin.Round,
                    cap = androidx.compose.ui.graphics.StrokeCap.Round
                )
            )
        }
    }
}

@Composable
fun AnimatedSplashScreen() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        contentAlignment = androidx.compose.ui.Alignment.Center
    ) {
        Column(
            horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            // Simple animated logo using scale
            val infiniteTransition = rememberInfiniteTransition(label = "pulse")
            val scale by infiniteTransition.animateFloat(
                initialValue = 1f,
                targetValue = 1.2f,
                animationSpec = infiniteRepeatable(
                    animation = tween(1000),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "scale"
            )

            Text(
                text = "📡",
                fontSize = 80.sp * scale
            )
            
            Spacer(modifier = Modifier.height(24.dp))
            
            Text(
                "Android Signals",
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
            )
            
            Spacer(modifier = Modifier.height(8.dp))
            
            Text(
                "by craftbeers.app",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
            )
        }
    }
}
