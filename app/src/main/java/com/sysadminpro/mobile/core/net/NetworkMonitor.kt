package com.sysadminpro.mobile.core.net

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.sysadminpro.mobile.MainActivity
import com.sysadminpro.mobile.R
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Tracks the default network so sessions can roam (Mosh), pause reconnects while offline, and resume when back online. */
@Singleton
class NetworkMonitor @Inject constructor(@ApplicationContext private val context: Context) {
    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val _online = MutableStateFlow(isOnlineNow())
    val online: StateFlow<Boolean> = _online.asStateFlow()
    private val _changes = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** Emits a description ("Wi-Fi", "Mobile data"…) whenever the default network changes. */
    val changes: SharedFlow<String> = _changes
    private var current: Network? = null

    init {
        try {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val changed = current != null && current != network
                    current = network
                    _online.value = true
                    if (changed) _changes.tryEmit(describe(network))
                    else _changes.tryEmit("online")
                }
                override fun onLost(network: Network) {
                    if (network == current) { current = null; _online.value = isOnlineNow() }
                }
            })
        } catch (_: Exception) { /* missing permission or restricted: assume online */ }
    }

    private fun isOnlineNow(): Boolean = try {
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    } catch (_: Exception) { true }

    fun describe(n: Network? = cm.activeNetwork): String {
        val caps = try { cm.getNetworkCapabilities(n) } catch (_: Exception) { null } ?: return "offline"
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile data"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            else -> "network"
        }
    }
}

/** User-facing alerts for interrupted sessions/transfers, shown only while the app is in the background. */
object Alerts {
    const val CHANNEL = "alerts"
    private var nextId = 2000

    fun appInBackground(): Boolean = !ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Connection alerts", NotificationManager.IMPORTANCE_DEFAULT))
        }
    }

    fun post(context: Context, title: String, text: String, onlyInBackground: Boolean = true) {
        if (onlyInBackground && !appInBackground()) return
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        ensureChannel(context)
        val pi = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true).setContentIntent(pi).build()
        try { NotificationManagerCompat.from(context).notify(nextId++, n) } catch (_: SecurityException) {}
    }
}
