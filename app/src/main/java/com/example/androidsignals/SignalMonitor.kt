package com.example.androidsignals

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.telephony.CellInfo
import android.telephony.CellSignalStrengthLte
import android.telephony.CellSignalStrengthNr
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow

data class SignalState(
    val type: SignalType,
    val strengthDbm: Int? = null,
    val isConnected: Boolean = false,
    val description: String = "Unknown",
    val satelliteDetails: SatelliteDetails? = null,
    val history: List<Int?> = emptyList(),
    val linkSpeedDownMbps: Int? = null,
    val linkSpeedUpMbps: Int? = null
)

enum class SignalType {
    WIFI, CELLULAR, SATELLITE
}

data class SatelliteDetails(
    val plmn: String? = null,
    val isNtn: Boolean = false
)

class SignalMonitor(private val context: Context) {

    private val telephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
    private val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    private fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasReadPhoneStatePermission(): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
    }

    fun getWifiSignal(): Flow<SignalState> = callbackFlow {
        // Simple polling approach or NetworkCallback. We'll poll for simplicity in this baseline.
        // In a production app, use ConnectivityManager.NetworkCallback.
        val runnable = object : Runnable {
            override fun run() {
                val wifiInfo = wifiManager.connectionInfo
                val rssi = wifiInfo.rssi
                val isConnected = rssi != -127 && wifiInfo.networkId != -1
                
                var dlSpeed: Int? = null
                var ulSpeed: Int? = null
                
                if (isConnected && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    dlSpeed = wifiInfo.rxLinkSpeedMbps
                    ulSpeed = wifiInfo.txLinkSpeedMbps
                }

                trySend(SignalState(
                    type = SignalType.WIFI,
                    strengthDbm = if (isConnected) rssi else null,
                    isConnected = isConnected,
                    description = if (isConnected) "Connected to SSID: ${wifiInfo.ssid ?: "Unknown"}" else "Disconnected",
                    linkSpeedDownMbps = dlSpeed,
                    linkSpeedUpMbps = ulSpeed
                ))
            }
        }
        
        val thread = Thread {
            while (!isClosedForSend) {
                runnable.run()
                Thread.sleep(2000)
            }
        }
        thread.start()
        
        awaitClose { thread.interrupt() }
    }

    fun getCellularAndSatelliteSignal(): Flow<SignalState> = callbackFlow {
        if (!hasLocationPermission() || !hasReadPhoneStatePermission()) {
            trySend(SignalState(type = SignalType.CELLULAR, description = "Missing Permissions"))
            awaitClose { }
            return@callbackFlow
        }

        // Helper to process properties
        fun processTelephonyInfo(overrideServiceState: android.telephony.ServiceState? = null) {
            try {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return

                val allCellInfo = telephonyManager.allCellInfo ?: return
                
                // Determine if we are on an NTN (Satellite) network - Requires API 35+
                var isSatellite = false
                var networkOperator = telephonyManager.networkOperatorName

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                    val ss = overrideServiceState ?: telephonyManager.serviceState
                    isSatellite = ss?.isUsingNonTerrestrialNetwork == true
                }

                val targetType = if (isSatellite) SignalType.SATELLITE else SignalType.CELLULAR
                
                // Find registered cell info
                val registeredCell = allCellInfo.firstOrNull { it.isRegistered }
                
                var dlSpeed: Int? = null
                var ulSpeed: Int? = null
                
                // Get bandwidth estimation from active network if it matches cell/satellite transport
                connectivityManager.allNetworks.forEach { net ->
                    val caps = connectivityManager.getNetworkCapabilities(net)
                    if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                        dlSpeed = caps.linkDownstreamBandwidthKbps / 1000
                        ulSpeed = caps.linkUpstreamBandwidthKbps / 1000
                    }
                }

                if (registeredCell != null) {
                    var dbm: Int? = null
                    
                    val networkTypeStr = when (registeredCell) {
                        is android.telephony.CellInfoNr -> "5G (NR)"
                        is android.telephony.CellInfoLte -> "4G (LTE)"
                        is android.telephony.CellInfoWcdma -> "3G (WCDMA)"
                        is android.telephony.CellInfoGsm -> "2G (GSM)"
                        is android.telephony.CellInfoCdma -> "3G (CDMA)"
                        else -> "Unknown"
                    }
                    
                    var connDetails = "Connected to $networkOperator ($networkTypeStr)"
                    
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        dbm = registeredCell.cellSignalStrength.dbm
                    }

                    trySend(SignalState(
                        type = targetType,
                        strengthDbm = dbm,
                        isConnected = true,
                        description = connDetails,
                        satelliteDetails = if (isSatellite) SatelliteDetails(plmn = telephonyManager.networkOperator, isNtn = true) else null,
                        linkSpeedDownMbps = dlSpeed,
                        linkSpeedUpMbps = ulSpeed
                    ))
                } else {
                    trySend(SignalState(
                        type = targetType,
                        isConnected = false,
                        description = "No registered cell"
                    ))
                }

            } catch (e: SecurityException) {
                // Ignore missing permissions at runtime
            }
        }

        val telephonyCallback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            object : TelephonyCallback(), TelephonyCallback.SignalStrengthsListener, TelephonyCallback.ServiceStateListener {
                override fun onSignalStrengthsChanged(signalStrength: android.telephony.SignalStrength) {
                    processTelephonyInfo()
                }

                override fun onServiceStateChanged(serviceState: android.telephony.ServiceState) {
                    processTelephonyInfo(serviceState)
                }
            }
        } else {
            null
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && telephonyCallback != null) {
            telephonyManager.registerTelephonyCallback(context.mainExecutor, telephonyCallback)
        }

        // Initial fetch
        processTelephonyInfo()

        awaitClose {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && telephonyCallback != null) {
                telephonyManager.unregisterTelephonyCallback(telephonyCallback)
            }
        }
    }
}
