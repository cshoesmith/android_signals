package com.example.androidsignals

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val monitor = SignalMonitor(application)

    private val _wifiState = MutableStateFlow(SignalState(SignalType.WIFI))
    val wifiState: StateFlow<SignalState> = _wifiState.asStateFlow()

    private val _cellularState = MutableStateFlow(SignalState(SignalType.CELLULAR))
    val cellularState: StateFlow<SignalState> = _cellularState.asStateFlow()

    private val _satelliteState = MutableStateFlow(SignalState(SignalType.SATELLITE))
    val satelliteState: StateFlow<SignalState> = _satelliteState.asStateFlow()

    fun startMonitoring() {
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
            }
        }
    }
}
