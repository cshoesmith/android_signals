package com.example.androidsignals

import android.app.Application
import android.location.Location
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class TrackedPoint(
    val latitude: Double,
    val longitude: Double,
    val wifiStrength: Int?,
    val cellStrength: Int?,
    val satelliteStrength: Int?,
    val wifiNetwork: String?,
    val cellNetwork: String?
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val monitor = SignalMonitor(application)
    private val locationMonitor = LocationMonitor(application)
    private val dbHelper = SignalDatabaseHelper(application)

    init {
        viewModelScope.launch(Dispatchers.IO) {
            dbHelper.pruneOldData()
            val cachedPoints = dbHelper.getAllPoints()
            withContext(Dispatchers.Main) {
                _trackedPath.value = cachedPoints
            }
        }
    }

    private val _wifiState = MutableStateFlow(SignalState(SignalType.WIFI))
    val wifiState: StateFlow<SignalState> = _wifiState.asStateFlow()

    private val _cellularState = MutableStateFlow(SignalState(SignalType.CELLULAR))
    val cellularState: StateFlow<SignalState> = _cellularState.asStateFlow()

    private val _satelliteState = MutableStateFlow(SignalState(SignalType.SATELLITE))
    val satelliteState: StateFlow<SignalState> = _satelliteState.asStateFlow()

    private val _isTracking = MutableStateFlow(false)
    val isTracking: StateFlow<Boolean> = _isTracking.asStateFlow()

    private val _trackedPath = MutableStateFlow<List<TrackedPoint>>(emptyList())
    val trackedPath: StateFlow<List<TrackedPoint>> = _trackedPath.asStateFlow()

    private var currentLocation: Location? = null

    fun toggleTracking() {
        _isTracking.value = !_isTracking.value
    }

    fun clearTracking() {
        _trackedPath.value = emptyList()
        _isTracking.value = false
    }

    fun startMonitoring() {
        viewModelScope.launch {
            locationMonitor.getLocationFlow().collect { loc ->
                currentLocation = loc
                if (_isTracking.value) {
                    recordTrackingPoint(loc)
                }
            }
        }
        
        viewModelScope.launch {
            monitor.getWifiSignal().collect {
                val newHistory = (_wifiState.value.history + it.strengthDbm).takeLast(60)
                _wifiState.value = it.copy(history = newHistory)
            }
        }
        viewModelScope.launch {
            monitor.getCellularAndSatelliteSignal().collect { state ->
                if (state.type == SignalType.SATELLITE) {
                    val newHistory = (_satelliteState.value.history + state.strengthDbm).takeLast(60)
                    _satelliteState.value = state.copy(history = newHistory)
                } else {
                    val newHistory = (_cellularState.value.history + state.strengthDbm).takeLast(60)
                    _cellularState.value = state.copy(history = newHistory)
                }
                if (_isTracking.value && currentLocation != null) {
                    recordTrackingPoint(currentLocation!!)
                }
            }
        }
    }

    private fun recordTrackingPoint(loc: Location) {
        val newPoint = TrackedPoint(
            latitude = loc.latitude,
            longitude = loc.longitude,
            wifiStrength = _wifiState.value.strengthDbm,
            cellStrength = _cellularState.value.strengthDbm,
            satelliteStrength = _satelliteState.value.strengthDbm,
            wifiNetwork = if (_wifiState.value.isConnected) _wifiState.value.description.replace("Connected to SSID: ", "").replace("\"", "") else null,
            cellNetwork = if (_cellularState.value.isConnected) _cellularState.value.description.substringBefore(" (").replace("Connected to ", "") else null
        )

        // Store to cache asynchronously and then update the UI trace
        viewModelScope.launch(Dispatchers.IO) {
            dbHelper.insertOrUpdateSignal(newPoint)
            
            withContext(Dispatchers.Main) {
                // Keep the live rendering queue populated
                if (_trackedPath.value.lastOrNull() != newPoint) {
                    _trackedPath.value = _trackedPath.value + newPoint
                }
            }
        }
    }
}
