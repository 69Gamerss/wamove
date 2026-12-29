package app.wamove

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import app.wamove.core.Hotspot
import java.net.Socket

/** A hotspot of the old phone that only the two phones use. It has no internet. */
class HotspotHost(context: Context) {
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null

    /** Calls [onResult] with null when Android refuses, and again with null when the hotspot ends by itself. */
    @SuppressLint("MissingPermission") // Asked for right before. A refusal arrives as a SecurityException.
    fun open(onResult: (Hotspot?) -> Unit) {
        val callback = object : WifiManager.LocalOnlyHotspotCallback() {
            override fun onStarted(started: WifiManager.LocalOnlyHotspotReservation) {
                reservation = started
                onResult(describe(started))
            }

            override fun onStopped() {
                reservation = null
                onResult(null)
            }

            override fun onFailed(reason: Int) = onResult(null)
        }
        try {
            wifi.startLocalOnlyHotspot(callback, Handler(Looper.getMainLooper()))
        } catch (e: SecurityException) {
            refused(e, onResult)
        } catch (e: IllegalStateException) { // One is open already.
            refused(e, onResult)
        }
    }

    private fun refused(e: Exception, onResult: (Hotspot?) -> Unit) {
        Log.w("WaMove", "No hotspot", e)
        onResult(null)
    }

    @Suppress("DEPRECATION")
    private fun describe(started: WifiManager.LocalOnlyHotspotReservation): Hotspot? {
        val (name, password) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            started.softApConfiguration.let { it.ssid to it.passphrase }
        } else {
            started.wifiConfiguration.let { it?.SSID to it?.preSharedKey }
        }
        return if (name == null || password == null) null else Hotspot(name, password)
    }

    fun close() {
        reservation?.close()
        reservation = null
    }
}

/** The new phone's way to the old one: its hotspot, or the Wi-Fi both are in. */
class WifiPath(context: Context) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private var joining: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var hotspot: Network? = null

    @RequiresApi(Build.VERSION_CODES.Q)
    fun join(target: Hotspot, onResult: (Boolean) -> Unit) {
        leave()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(WifiNetworkSpecifier.Builder().setSsid(target.name).setWpa2Passphrase(target.password).build())
            .build()
        var answered = false
        val callback = object : ConnectivityManager.NetworkCallback() {
            // Also called when the phone finds its way back after the connection was lost.
            override fun onAvailable(network: Network) {
                hotspot = network
                if (!answered) {
                    answered = true
                    onResult(true)
                }
            }

            override fun onLost(network: Network) {
                if (hotspot == network) hotspot = null
            }

            override fun onUnavailable() {
                if (!answered) {
                    answered = true
                    onResult(false)
                }
            }
        }
        joining = callback
        try {
            connectivity.requestNetwork(request, callback, Handler(Looper.getMainLooper()), 60_000)
        } catch (e: SecurityException) {
            Log.w("WaMove", "Could not ask for the hotspot", e)
            joining = null
            onResult(false)
        }
    }

    fun leave() {
        joining?.let(connectivity::unregisterNetworkCallback)
        joining = null
        hotspot = null
    }

    /** A Wi-Fi without internet is not the phone's default network, so the socket has to be put there on purpose. */
    @Suppress("DEPRECATION") // allNetworks: a one-time look is all that is needed.
    fun newSocket(): Socket {
        val network = hotspot ?: connectivity.allNetworks.firstOrNull {
            connectivity.getNetworkCapabilities(it)?.run {
                hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            } == true
        }
        return network?.socketFactory?.createSocket() ?: Socket()
    }
}
