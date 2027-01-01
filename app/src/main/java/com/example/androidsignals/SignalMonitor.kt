package com.example.androidsignals

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.telephony.CellInfo
import android.telephony.CellInfoCdma
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.ServiceState
import android.telephony.SignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class RadioSnapshot(
    val cellular: SignalState,
    val satellite: SignalState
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

    private fun isValidDbm(dbm: Int): Boolean {
        return dbm != CellInfo.UNAVAILABLE && dbm in -150..-10
    }

    /**
     * Combines ConnectivityManager.NetworkCallback (for instant connect/disconnect)
     * with coroutine-based 2-second RSSI & link-speed refresh (no raw Thread or InterruptedException).
     */
    fun getWifiSignal(): Flow<SignalState> = callbackFlow {
        var latestCallbackWifiInfo: WifiInfo? = null

        fun emitWifiSnapshot(overrideWifiInfo: WifiInfo? = null) {
            try {
                if (overrideWifiInfo != null) {
                    latestCallbackWifiInfo = overrideWifiInfo
                }

                val activeCaps = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork)
                val wifiCaps = if (activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
                    activeCaps
                } else {
                    connectivityManager.allNetworks
                        .mapNotNull { connectivityManager.getNetworkCapabilities(it) }
                        .firstOrNull { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) }
                }

                val transportWifiInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    wifiCaps?.transportInfo as? WifiInfo
                } else {
                    null
                }

                @Suppress("DEPRECATION")
                val legacyWifiInfo = wifiManager.connectionInfo
                val wifiInfo = overrideWifiInfo ?: latestCallbackWifiInfo ?: transportWifiInfo ?: legacyWifiInfo
                val rssi = wifiInfo?.rssi ?: legacyWifiInfo?.rssi ?: -127
                @Suppress("DEPRECATION")
                val hasWifiTransport = wifiCaps != null || (legacyWifiInfo != null && legacyWifiInfo.networkId != -1)
                val isConnected = hasWifiTransport && rssi != -127 && isValidDbm(rssi)

                var dlSpeed: Int? = null
                var ulSpeed: Int? = null
                if (isConnected) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && wifiInfo != null) {
                        val rx = wifiInfo.rxLinkSpeedMbps
                        val tx = wifiInfo.txLinkSpeedMbps
                        dlSpeed = if (rx > 0) rx else null
                        ulSpeed = if (tx > 0) tx else null
                    }
                    if (dlSpeed == null && wifiInfo != null && wifiInfo.linkSpeed > 0) {
                        dlSpeed = wifiInfo.linkSpeed
                    }
                }

                val cleanSsid = if (isConnected) {
                    sanitizeSsid(overrideWifiInfo?.ssid)
                        ?: sanitizeSsid(latestCallbackWifiInfo?.ssid)
                        ?: sanitizeSsid(legacyWifiInfo?.ssid)
                        ?: sanitizeSsid(transportWifiInfo?.ssid)
                } else {
                    null
                }
                val description = when {
                    !isConnected -> "Disconnected"
                    cleanSsid != null -> "Connected to $cleanSsid"
                    else -> "Connected (SSID hidden)"
                }

                trySend(
                    SignalState(
                        type = SignalType.WIFI,
                        strengthDbm = if (isConnected) rssi else null,
                        isConnected = isConnected,
                        networkName = cleanSsid,
                        description = description,
                        linkSpeedDownMbps = dlSpeed,
                        linkSpeedUpMbps = ulSpeed
                    )
                )
            } catch (_: SecurityException) {
                trySend(SignalState(type = SignalType.WIFI, description = "Missing Permissions"))
            }
        }

        val networkRequest = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()

        val callback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    emitWifiSnapshot(networkCapabilities.transportInfo as? WifiInfo)
                }

                override fun onLost(network: Network) {
                    latestCallbackWifiInfo = null
                    emitWifiSnapshot()
                }
            }
        } else {
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = emitWifiSnapshot()
                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) = emitWifiSnapshot()
                override fun onLost(network: Network) {
                    latestCallbackWifiInfo = null
                    emitWifiSnapshot()
                }
            }
        }

        try {
            connectivityManager.registerNetworkCallback(networkRequest, callback)
        } catch (_: SecurityException) {
            // Fall back to polling below
        }

        val pollJob = launch {
            while (isActive) {
                emitWifiSnapshot()
                delay(2000L)
            }
        }

        awaitClose {
            pollJob.cancel()
            try {
                connectivityManager.unregisterNetworkCallback(callback)
            } catch (_: Exception) {
                // Ignore if already unregistered
            }
        }
    }

    /**
     * Emits coordinated Cellular and Satellite (NTN) states so switching radios properly marks
     * the inactive transport disconnected. Supports TelephonyCallback on API 31+ and periodic
     * coroutine refresh across all supported API levels (26-35).
     */
    @SuppressLint("MissingPermission")
    fun getCellularAndSatelliteSignal(): Flow<RadioSnapshot> = callbackFlow {
        if (!hasLocationPermission() || !hasReadPhoneStatePermission()) {
            trySend(
                RadioSnapshot(
                    cellular = SignalState(type = SignalType.CELLULAR, description = "Missing Permissions"),
                    satellite = SignalState(type = SignalType.SATELLITE, description = "Missing Permissions")
                )
            )
            awaitClose { }
            return@callbackFlow
        }

        var latestServiceState: ServiceState? = null
        var latestSignalStrength: SignalStrength? = null

        fun buildAndSend(cellInfoList: List<CellInfo>?) {
            try {
                if (!hasLocationPermission()) return

                val allCells = cellInfoList ?: telephonyManager.allCellInfo ?: emptyList()
                val registeredCell = allCells.firstOrNull { it.isRegistered }

                var isSatellite = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                    val ss = latestServiceState ?: telephonyManager.serviceState
                    isSatellite = ss?.isUsingNonTerrestrialNetwork == true
                }

                val operatorName = sanitizeNetworkName(telephonyManager.networkOperatorName)
                val plmn = sanitizeNetworkName(telephonyManager.networkOperator)

                var dlSpeed: Int? = null
                var ulSpeed: Int? = null
                connectivityManager.allNetworks.forEach { net ->
                    val caps = connectivityManager.getNetworkCapabilities(net)
                    if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                        val downMbps = caps.linkDownstreamBandwidthKbps / 1000
                        val upMbps = caps.linkUpstreamBandwidthKbps / 1000
                        if (downMbps > 0) dlSpeed = downMbps
                        if (upMbps > 0) ulSpeed = upMbps
                    }
                }

                val liveCallbackDbm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    latestSignalStrength?.cellSignalStrengths
                        ?.map { it.dbm }
                        ?.firstOrNull { isValidDbm(it) }
                } else {
                    null
                }

                val cellInfoDbm = extractCellDbm(registeredCell)
                val dbm = liveCallbackDbm ?: cellInfoDbm

                val networkTypeStr = when (registeredCell) {
                    is CellInfoNr -> "5G (NR)"
                    is CellInfoLte -> "4G (LTE)"
                    is CellInfoWcdma -> "3G (WCDMA)"
                    is CellInfoGsm -> "2G (GSM)"
                    is CellInfoCdma -> "3G (CDMA)"
                    else -> null
                }

                val isRegistered = registeredCell != null || dbm != null
                val displayCarrier = operatorName ?: plmn ?: "Unknown Carrier"
                val connDetails = if (networkTypeStr != null) {
                    "$displayCarrier ($networkTypeStr)"
                } else {
                    displayCarrier
                }

                if (isSatellite) {
                    val satState = SignalState(
                        type = SignalType.SATELLITE,
                        strengthDbm = if (isRegistered) dbm else null,
                        isConnected = isRegistered,
                        networkName = operatorName ?: plmn,
                        description = if (isRegistered) "Connected to $connDetails" else "Satellite searching",
                        satelliteDetails = SatelliteDetails(plmn = plmn, isNtn = true),
                        linkSpeedDownMbps = dlSpeed,
                        linkSpeedUpMbps = ulSpeed
                    )
                    val cellState = SignalState(
                        type = SignalType.CELLULAR,
                        isConnected = false,
                        description = "Inactive (using Satellite)"
                    )
                    trySend(RadioSnapshot(cellular = cellState, satellite = satState))
                } else {
                    val cellState = SignalState(
                        type = SignalType.CELLULAR,
                        strengthDbm = if (isRegistered) dbm else null,
                        isConnected = isRegistered,
                        networkName = operatorName,
                        description = if (isRegistered) "Connected to $connDetails" else "No registered cell",
                        linkSpeedDownMbps = dlSpeed,
                        linkSpeedUpMbps = ulSpeed
                    )
                    val satState = SignalState(
                        type = SignalType.SATELLITE,
                        isConnected = false,
                        description = "Standby (terrestrial active)"
                    )
                    trySend(RadioSnapshot(cellular = cellState, satellite = satState))
                }
            } catch (_: SecurityException) {
                // Ignore if permission revoked at runtime
            }
        }

        fun requestFreshCellInfo() {
            try {
                if (!hasLocationPermission()) return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    telephonyManager.requestCellInfoUpdate(
                        context.mainExecutor,
                        object : TelephonyManager.CellInfoCallback() {
                            override fun onCellInfo(cellInfo: MutableList<CellInfo>) {
                                buildAndSend(cellInfo)
                            }
                        }
                    )
                } else {
                    buildAndSend(telephonyManager.allCellInfo)
                }
            } catch (_: SecurityException) {
                // Ignore
            }
        }

        val telephonyCallback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            object : TelephonyCallback(),
                TelephonyCallback.SignalStrengthsListener,
                TelephonyCallback.ServiceStateListener {
                override fun onSignalStrengthsChanged(signalStrength: SignalStrength) {
                    latestSignalStrength = signalStrength
                    buildAndSend(null)
                }

                override fun onServiceStateChanged(serviceState: ServiceState) {
                    latestServiceState = serviceState
                    buildAndSend(null)
                }
            }
        } else {
            null
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && telephonyCallback != null) {
            try {
                telephonyManager.registerTelephonyCallback(context.mainExecutor, telephonyCallback)
            } catch (_: SecurityException) {
                // Fall back to polling below
            }
        }

        // Initial snapshot + periodic refresh (keeps API 26-30 live and prevents stale cached cell info)
        val pollJob = launch {
            while (isActive) {
                requestFreshCellInfo()
                delay(3000L)
            }
        }

        awaitClose {
            pollJob.cancel()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && telephonyCallback != null) {
                try {
                    telephonyManager.unregisterTelephonyCallback(telephonyCallback)
                } catch (_: Exception) {
                    // Ignore
                }
            }
        }
    }

    private fun extractCellDbm(cellInfo: CellInfo?): Int? {
        if (cellInfo == null) return null
        val rawDbm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            cellInfo.cellSignalStrength.dbm
        } else {
            when (cellInfo) {
                is CellInfoLte -> cellInfo.cellSignalStrength.dbm
                is CellInfoWcdma -> cellInfo.cellSignalStrength.dbm
                is CellInfoGsm -> cellInfo.cellSignalStrength.dbm
                is CellInfoCdma -> cellInfo.cellSignalStrength.dbm
                else -> CellInfo.UNAVAILABLE
            }
        }
        return if (isValidDbm(rawDbm)) rawDbm else null
    }
}
