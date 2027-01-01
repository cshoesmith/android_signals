package com.example.androidsignals

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.times
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay

@Composable
fun AndroidSignalsTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = colorScheme, content = content)
}

@Composable
fun AboutDialog(onDismiss: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    val versionName = remember(context) {
        try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0.4"
        } catch (_: Exception) {
            "1.0.4"
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("About Android Signals") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Author: Chris Shoesmith", style = MaterialTheme.typography.bodyMedium)
                Text("Version: $versionName", style = MaterialTheme.typography.bodyMedium)

                Spacer(modifier = Modifier.height(4.dp))

                TextButton(
                    onClick = { uriHandler.openUri("https://opensource.org/licenses/MIT") },
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Text(
                        "License: MIT License",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        textDecoration = TextDecoration.Underline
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

@Composable
fun ClearHistoryDialog(
    pointCount: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Clear Map History?") },
        text = {
            Text(
                "This will permanently delete all $pointCount mapped signal cells from local storage."
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("Clear", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        if (permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true ||
            permissions[Manifest.permission.READ_PHONE_STATE] == true
        ) {
            viewModel.startMonitoring()
        }
    }

    private val requestNotificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        // Start foreground tracking service regardless; Android allows foreground services even if notification is muted
        SignalTrackingService.start(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        configureOsmdroid(this)
        requestPermissionsIfNecessary()

        setContent {
            val darkTheme = isSystemInDarkTheme()
            val showSplash by viewModel.showSplash.collectAsState()

            LaunchedEffect(showSplash) {
                if (showSplash) {
                    delay(1200L)
                    viewModel.dismissSplash()
                }
            }

            AndroidSignalsTheme(darkTheme = darkTheme) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    if (showSplash) {
                        AnimatedSplashScreen(onSkip = { viewModel.dismissSplash() })
                    } else {
                        SignalDashboard(
                            viewModel = viewModel,
                            isDarkTheme = darkTheme,
                            onToggleBackgroundTracking = { enable ->
                                handleBackgroundTrackingToggle(enable)
                            }
                        )
                    }
                }
            }
        }
    }

    private fun handleBackgroundTrackingToggle(enable: Boolean) {
        if (!enable) {
            SignalTrackingService.stop(this)
            return
        }

        val hasLocation = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED || ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasLocation) {
            Toast.makeText(this, "Location permission is required for background tracking", Toast.LENGTH_SHORT).show()
            requestPermissionsIfNecessary()
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            SignalTrackingService.start(this)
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
fun SignalDashboard(
    viewModel: MainViewModel,
    isDarkTheme: Boolean,
    onToggleBackgroundTracking: (Boolean) -> Unit
) {
    val wifiState by viewModel.wifiState.collectAsState()
    val cellularState by viewModel.cellularState.collectAsState()
    val satelliteState by viewModel.satelliteState.collectAsState()
    val isTracking by viewModel.isTracking.collectAsState()
    val isBackgroundRunning by viewModel.isBackgroundServiceRunning.collectAsState()
    val trackedPath by viewModel.trackedPath.collectAsState()
    val context = LocalContext.current

    var showAboutDialog by remember { mutableStateOf(false) }
    var showClearDialog by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var showMap by remember { mutableStateOf(false) }

    if (showAboutDialog) {
        AboutDialog(onDismiss = { showAboutDialog = false })
    }

    if (showClearDialog) {
        ClearHistoryDialog(
            pointCount = trackedPath.size,
            onConfirm = {
                viewModel.clearTracking()
                showClearDialog = false
                Toast.makeText(context, "Map history cleared", Toast.LENGTH_SHORT).show()
            },
            onDismiss = { showClearDialog = false }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (showMap) {
            BackHandler { showMap = false }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Signal Coverage Map", style = MaterialTheme.typography.titleLarge)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = {
                            if (!SignalExporter.shareExport(context, trackedPath, ExportFormat.GEOJSON)) {
                                Toast.makeText(context, "No mapped points to export yet", Toast.LENGTH_SHORT).show()
                            }
                        }
                    ) {
                        Icon(Icons.Default.Share, contentDescription = "Export GeoJSON")
                    }
                    IconButton(onClick = { showMap = false }) {
                        Icon(Icons.Default.Close, contentDescription = "Close Map")
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clipToBounds()
            ) {
                MapScreen(trackedPath, wifiState, cellularState, satelliteState)
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Network Signals", style = MaterialTheme.typography.titleLarge)
                Box {
                    IconButton(onClick = { showMenu = true }) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "More options"
                        )
                    }
                    DropdownMenu(
                        expanded = showMenu,
                        onDismissRequest = { showMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Export CSV (${trackedPath.size})") },
                            leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                if (!SignalExporter.shareExport(context, trackedPath, ExportFormat.CSV)) {
                                    Toast.makeText(context, "No mapped points to export yet", Toast.LENGTH_SHORT).show()
                                }
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Export GeoJSON (${trackedPath.size})") },
                            leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                if (!SignalExporter.shareExport(context, trackedPath, ExportFormat.GEOJSON)) {
                                    Toast.makeText(context, "No mapped points to export yet", Toast.LENGTH_SHORT).show()
                                }
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Clear Map History") },
                            leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null) },
                            enabled = trackedPath.isNotEmpty(),
                            onClick = {
                                showMenu = false
                                showClearDialog = true
                            }
                        )
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("About") },
                            leadingIcon = { Icon(Icons.Default.Info, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                showAboutDialog = true
                            }
                        )
                    }
                }
            }

            // Tracking & Background Logging Controls
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = isTracking,
                        onClick = { viewModel.toggleTracking() },
                        label = { Text(if (isTracking) "Logging On" else "Logging Paused") }
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Background",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Switch(
                            checked = isBackgroundRunning,
                            onCheckedChange = onToggleBackgroundTracking
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SignalCard(title = "Wi-Fi Signal", state = wifiState, isDarkTheme = isDarkTheme)
                SignalCard(title = "Cellular Signal", state = cellularState, isDarkTheme = isDarkTheme)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                    SignalCard(title = "Satellite (NTN) Signal", state = satelliteState, isDarkTheme = isDarkTheme)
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
                    .padding(vertical = 4.dp)
                    .height(54.dp)
            ) {
                Icon(Icons.Default.Place, contentDescription = "Map")
                Spacer(modifier = Modifier.width(8.dp))
                val suffix = if (trackedPath.isNotEmpty()) " (${trackedPath.size})" else ""
                Text("Open Network Coverage Map$suffix", fontSize = 16.sp)
            }
        }
    }
}

@Composable
fun SignalCard(title: String, state: SignalState, isDarkTheme: Boolean) {
    val quality = determineSignalQuality(state.type, state.strengthDbm, state.isConnected)
    val contentColor = if (isDarkTheme) Color.White else Color.Black
    val secondaryColor = contentColor.copy(alpha = 0.78f)

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = quality.cardColor(isDarkTheme))
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = contentColor)
                Text(
                    text = state.strengthDbm?.let { "$it dBm" } ?: "N/A",
                    style = MaterialTheme.typography.titleMedium,
                    color = contentColor
                )
            }
            Spacer(modifier = Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Status: ${quality.label}", color = contentColor, style = MaterialTheme.typography.bodyMedium)
                Text(
                    if (state.isConnected) "Connected" else "Disconnected",
                    color = secondaryColor,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            Text(
                text = "Details: ${state.description}",
                color = contentColor,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            state.satelliteDetails?.let { ntn ->
                Text(
                    text = "NTN Provider: ${ntn.plmn ?: "Unknown"}",
                    color = secondaryColor,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            if (state.isConnected && (state.linkSpeedDownMbps != null || state.linkSpeedUpMbps != null)) {
                val dlMbps = state.linkSpeedDownMbps ?: 0
                val ulMbps = state.linkSpeedUpMbps ?: 0
                if (dlMbps > 0 || ulMbps > 0) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Speed: ↓ $dlMbps Mbps  ↑ $ulMbps Mbps",
                        color = secondaryColor,
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            SignalChart(history = state.history, contentColor = contentColor, isDarkTheme = isDarkTheme)
        }
    }
}

@Composable
fun SignalChart(history: List<Int?>, contentColor: Color, isDarkTheme: Boolean) {
    val minDbm = -130f
    val maxDbm = -30f
    val chartBg = if (isDarkTheme) Color.Black.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.25f)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(60.dp)
            .padding(vertical = 2.dp)
            .background(
                color = chartBg,
                shape = RoundedCornerShape(8.dp)
            )
            .padding(4.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .align(Alignment.CenterEnd),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Text("-30", color = contentColor.copy(alpha = 0.65f), style = MaterialTheme.typography.labelSmall)
            Text("-80", color = contentColor.copy(alpha = 0.65f), style = MaterialTheme.typography.labelSmall)
            Text("-130", color = contentColor.copy(alpha = 0.65f), style = MaterialTheme.typography.labelSmall)
        }

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .padding(end = 32.dp, top = 8.dp, bottom = 8.dp)
        ) {
            val width = size.width
            val height = size.height

            listOf(-30f, -80f, -130f).forEach { level ->
                val y = height - ((level - minDbm) / (maxDbm - minDbm)) * height
                drawLine(
                    color = contentColor.copy(alpha = 0.18f),
                    start = Offset(0f, y),
                    end = Offset(width, y),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 10f))
                )
            }

            if (history.isEmpty()) return@Canvas

            val path = Path()
            val fillPath = Path()
            val stepX = width / 59f

            var started = false
            var lastX = -1f

            history.forEachIndexed { index, dbm ->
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
                            brush = Brush.verticalGradient(
                                colors = listOf(contentColor.copy(alpha = 0.22f), Color.Transparent),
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
                drawPath(
                    path = fillPath,
                    brush = Brush.verticalGradient(
                        colors = listOf(contentColor.copy(alpha = 0.30f), Color.Transparent),
                        startY = 0f,
                        endY = height
                    )
                )
            }

            drawPath(
                path = path,
                color = contentColor.copy(alpha = 0.85f),
                style = Stroke(
                    width = 2.5.dp.toPx(),
                    join = StrokeJoin.Round,
                    cap = StrokeCap.Round
                )
            )
        }
    }
}

@Composable
fun AnimatedSplashScreen(onSkip: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable(onClick = onSkip)
            .padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            val infiniteTransition = rememberInfiniteTransition(label = "pulse")
            val scale by infiniteTransition.animateFloat(
                initialValue = 1f,
                targetValue = 1.2f,
                animationSpec = infiniteRepeatable(
                    animation = tween(900),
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
                fontWeight = FontWeight.Bold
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
