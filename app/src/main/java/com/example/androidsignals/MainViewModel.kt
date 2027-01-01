package com.example.androidsignals

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = SignalRepository.getInstance(application)

    val wifiState: StateFlow<SignalState> = repository.wifiState
    val cellularState: StateFlow<SignalState> = repository.cellularState
    val satelliteState: StateFlow<SignalState> = repository.satelliteState
    val isTracking: StateFlow<Boolean> = repository.isTracking
    val isBackgroundServiceRunning: StateFlow<Boolean> = repository.isBackgroundServiceRunning
    val trackedPath: StateFlow<List<TrackedPoint>> = repository.trackedPath

    private val _showSplash = MutableStateFlow(true)
    val showSplash: StateFlow<Boolean> = _showSplash.asStateFlow()

    fun dismissSplash() {
        _showSplash.value = false
    }

    fun startMonitoring() {
        repository.startMonitoring()
    }

    fun toggleTracking() {
        repository.toggleTracking()
    }

    fun setTracking(enabled: Boolean) {
        repository.setTracking(enabled)
    }

    fun clearTracking() {
        repository.clearTrackingHistory()
    }
}
