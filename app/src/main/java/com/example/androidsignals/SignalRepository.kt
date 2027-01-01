package com.example.androidsignals

import android.content.Context
import android.location.Location
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Process-scoped repository shared by [MainViewModel] and [SignalTrackingService].
 * Prevents duplicate radio/location collectors on configuration changes and keeps
 * in-memory heatmap points deduplicated by the same ~11 m grid cells as SQLite.
 */
class SignalRepository private constructor(appContext: Context) {

    private val monitor = SignalMonitor(appContext)
    private val locationMonitor = LocationMonitor(appContext)
    private val dbHelper = SignalDatabaseHelper(appContext)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val gridMutex = Mutex()
    private val pointsByGrid = LinkedHashMap<GridKey, TrackedPoint>()
    private val monitoringStarted = AtomicBoolean(false)

    private val _wifiState = MutableStateFlow(SignalState(SignalType.WIFI))
    val wifiState: StateFlow<SignalState> = _wifiState.asStateFlow()

    private val _cellularState = MutableStateFlow(SignalState(SignalType.CELLULAR))
    val cellularState: StateFlow<SignalState> = _cellularState.asStateFlow()

    private val _satelliteState = MutableStateFlow(SignalState(SignalType.SATELLITE))
    val satelliteState: StateFlow<SignalState> = _satelliteState.asStateFlow()

    private val _isTracking = MutableStateFlow(true)
    val isTracking: StateFlow<Boolean> = _isTracking.asStateFlow()

    private val _isBackgroundServiceRunning = MutableStateFlow(false)
    val isBackgroundServiceRunning: StateFlow<Boolean> = _isBackgroundServiceRunning.asStateFlow()

    private val _trackedPath = MutableStateFlow<List<TrackedPoint>>(emptyList())
    val trackedPath: StateFlow<List<TrackedPoint>> = _trackedPath.asStateFlow()

    @Volatile
    private var currentLocation: Location? = null

    init {
        scope.launch(Dispatchers.IO) {
            dbHelper.pruneOldData()
            val cachedPoints = dbHelper.getAllPoints()
            gridMutex.withLock {
                pointsByGrid.clear()
                cachedPoints.forEach { pt ->
                    pointsByGrid[pt.gridKey()] = pt
                }
                _trackedPath.value = pointsByGrid.values.toList()
            }
        }
    }

    fun startMonitoring() {
        if (!monitoringStarted.compareAndSet(false, true)) return

        scope.launch {
            locationMonitor.getLocationFlow().collect { loc ->
                currentLocation = loc
                if (_isTracking.value) {
                    recordTrackingPoint(loc)
                }
            }
        }

        scope.launch {
            monitor.getWifiSignal().collect { state ->
                val newHistory = (_wifiState.value.history + state.strengthDbm).takeLast(60)
                _wifiState.value = state.copy(history = newHistory)
            }
        }

        scope.launch {
            monitor.getCellularAndSatelliteSignal().collect { snapshot ->
                val newCellHistory = (_cellularState.value.history + snapshot.cellular.strengthDbm).takeLast(60)
                _cellularState.value = snapshot.cellular.copy(history = newCellHistory)

                val newSatHistory = (_satelliteState.value.history + snapshot.satellite.strengthDbm).takeLast(60)
                _satelliteState.value = snapshot.satellite.copy(history = newSatHistory)

                val loc = currentLocation
                if (_isTracking.value && loc != null) {
                    recordTrackingPoint(loc)
                }
            }
        }
    }

    fun setTracking(enabled: Boolean) {
        _isTracking.value = enabled
    }

    fun toggleTracking() {
        _isTracking.value = !_isTracking.value
    }

    fun setBackgroundServiceRunning(running: Boolean) {
        _isBackgroundServiceRunning.value = running
    }

    fun clearTrackingHistory() {
        scope.launch(Dispatchers.IO) {
            dbHelper.clearAllPoints()
            gridMutex.withLock {
                pointsByGrid.clear()
                _trackedPath.value = emptyList()
            }
        }
    }

    private fun recordTrackingPoint(loc: Location) {
        val wifi = _wifiState.value
        val cell = _cellularState.value
        val sat = _satelliteState.value

        val incoming = TrackedPoint(
            latitude = loc.latitude,
            longitude = loc.longitude,
            wifiStrength = if (wifi.isConnected) wifi.strengthDbm else null,
            cellStrength = if (cell.isConnected) cell.strengthDbm else null,
            satelliteStrength = if (sat.isConnected) sat.strengthDbm else null,
            wifiNetwork = if (wifi.isConnected) wifi.networkName else null,
            cellNetwork = if (cell.isConnected) cell.networkName else null,
            timestampMillis = System.currentTimeMillis()
        )

        // Skip recording completely empty points (no connected radio readings)
        if (incoming.wifiStrength == null && incoming.cellStrength == null && incoming.satelliteStrength == null) {
            return
        }

        scope.launch(Dispatchers.IO) {
            val persisted = dbHelper.insertOrUpdateSignal(incoming) ?: return@launch
            gridMutex.withLock {
                pointsByGrid[persisted.gridKey()] = persisted
                _trackedPath.value = pointsByGrid.values.toList()
            }
        }
    }

    companion object {
        @Volatile
        private var instance: SignalRepository? = null

        fun getInstance(context: Context): SignalRepository {
            return instance ?: synchronized(this) {
                instance ?: SignalRepository(context.applicationContext).also { instance = it }
            }
        }
    }
}
