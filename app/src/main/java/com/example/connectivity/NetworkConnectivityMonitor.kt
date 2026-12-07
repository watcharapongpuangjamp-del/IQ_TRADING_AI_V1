package com.example.connectivity

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import com.example.model.InternetConnectionStatus
import com.example.model.NetworkTransportType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Observes real-time Android internet connectivity, network validation state,
 * and active transport type (Wi-Fi, Cellular, Ethernet, VPN, or Offline)
 * using ConnectivityManager + NetworkCallback.
 */
class NetworkConnectivityMonitor(context: Context) {

    private val appContext = context.applicationContext
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _status = MutableStateFlow(readCurrentStatus())
    val status: StateFlow<InternetConnectionStatus> = _status.asStateFlow()

    private var callbackRegistered = false
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            refreshNow()
        }

        override fun onLost(network: Network) {
            refreshNow()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            _status.value = mapCapabilities(networkCapabilities)
        }

        override fun onUnavailable() {
            refreshNow()
        }
    }

    init {
        registerCallbackSafely()
    }

    fun refreshNow(): InternetConnectionStatus {
        val current = readCurrentStatus()
        _status.value = current
        return current
    }

    fun stop() {
        val cm = connectivityManager ?: return
        if (callbackRegistered) {
            runCatching { cm.unregisterNetworkCallback(networkCallback) }
            callbackRegistered = false
        }
    }

    private fun registerCallbackSafely() {
        val cm = connectivityManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                cm.registerDefaultNetworkCallback(networkCallback)
            } else {
                val request = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
                cm.registerNetworkCallback(request, networkCallback)
            }
            callbackRegistered = true
        }
    }

    private fun readCurrentStatus(): InternetConnectionStatus {
        val cm = connectivityManager
            ?: return InternetConnectionStatus(
                isConnected = false,
                isValidated = false,
                isMetered = false,
                transportType = NetworkTransportType.NONE,
                labelTh = "ไม่มีบริการเครือข่าย",
                detailTh = "ไม่พบ ConnectivityManager บนอุปกรณ์",
                checkedAtMillis = System.currentTimeMillis()
            )

        val activeNetwork = cm.activeNetwork
            ?: return InternetConnectionStatus(
                isConnected = false,
                isValidated = false,
                isMetered = false,
                transportType = NetworkTransportType.NONE,
                labelTh = "ออฟไลน์ (ไม่มีอินเทอร์เน็ต)",
                detailTh = "ไม่พบเครือข่ายที่ใช้งานอยู่ กรุณาเปิด Wi-Fi หรือ Mobile Data",
                checkedAtMillis = System.currentTimeMillis()
            )

        val caps = cm.getNetworkCapabilities(activeNetwork)
            ?: return InternetConnectionStatus(
                isConnected = false,
                isValidated = false,
                isMetered = false,
                transportType = NetworkTransportType.NONE,
                labelTh = "ออฟไลน์ (รอเชื่อมต่อเครือข่าย)",
                detailTh = "ไม่สามารถอ่านสถานะ NetworkCapabilities ได้",
                checkedAtMillis = System.currentTimeMillis()
            )

        return mapCapabilities(caps)
    }

    companion object {
        fun mapCapabilities(caps: NetworkCapabilities): InternetConnectionStatus {
            val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            val isValidated = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            } else {
                hasInternet
            }
            val isNotMetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)

            val transport = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> NetworkTransportType.VPN
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkTransportType.WIFI
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkTransportType.CELLULAR
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkTransportType.ETHERNET
                else -> NetworkTransportType.OTHER
            }

            val connected = hasInternet
            val labelTh = when {
                !connected -> "ออฟไลน์ (ไม่มีอินเทอร์เน็ต)"
                isValidated -> "ออนไลน์ (${transport.labelTh})"
                else -> "เชื่อมต่อ ${transport.labelTh} (รอยืนยันเน็ต)"
            }
            val detailTh = when {
                !connected -> "อุปกรณ์ไม่ได้เชื่อมต่ออินเทอร์เน็ต (Standalone Sim ยังใช้งานได้)"
                isValidated && !isNotMetered -> "อินเทอร์เน็ตใช้งานได้ผ่าน ${transport.labelTh} (Metered)"
                isValidated -> "อินเทอร์เน็ตเสถียรพร้อมใช้งานผ่าน ${transport.labelTh}"
                else -> "เชื่อมต่อ ${transport.labelTh} แล้ว แต่อาจต้องยืนยัน Captive Portal หรือสัญญาณอ่อน"
            }

            return InternetConnectionStatus(
                isConnected = connected,
                isValidated = isValidated,
                isMetered = !isNotMetered,
                transportType = if (connected) transport else NetworkTransportType.NONE,
                labelTh = labelTh,
                detailTh = detailTh,
                checkedAtMillis = System.currentTimeMillis()
            )
        }
    }
}
