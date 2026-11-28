package com.sysadminpro.mobile.feature.session

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.sysadminpro.mobile.MainActivity
import com.sysadminpro.mobile.R
import java.util.concurrent.CopyOnWriteArrayList

/** Foreground service that keeps user-initiated SSH/RDP sessions alive while the app is in the background. */
class SessionService : Service() {
    private var wakeLock: android.os.PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    /** Optional CPU wake lock so sessions keep exchanging keep-alives with the screen off. Released when sessions end. */
    private fun updateWakeLock(active: Boolean) {
        val wanted = active && getSharedPreferences("app_settings", MODE_PRIVATE).getBoolean("keepConnectionsAlive", true)
        if (wanted) {
            val wl = wakeLock ?: (getSystemService(POWER_SERVICE) as android.os.PowerManager)
                .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "SysAdminPro:sessions").also { it.setReferenceCounted(false); wakeLock = it }
            wl.acquire(2 * 60 * 60 * 1000L) // refreshed on every session change; bounded for safety
        } else {
            wakeLock?.let { if (it.isHeld) it.release() }
            wakeLock = null
        }
    }

    override fun onDestroy() { isRunning = false; updateWakeLock(false); super.onDestroy() }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val count = activeCount()
        if (count == 0) { updateWakeLock(false); stopSelf(); return START_NOT_STICKY }
        updateWakeLock(true)
        ensureChannel(this)
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val n: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("SysAdmin Mobile Pro")
            .setContentText("$count active session${if (count == 1) "" else "s"} / tunnel${if (count == 1) "" else "s"}")
            .setOngoing(true)
            .setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, 1001, n, type)
        isRunning = true
        return START_NOT_STICKY
    }

    companion object {
        const val CHANNEL = "sessions"
        val providers = CopyOnWriteArrayList<() -> Int>()
        @Volatile var isRunning = false
        fun activeCount() = providers.sumOf { it() }

        fun ensureChannel(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "Active sessions", NotificationManager.IMPORTANCE_LOW))
            }
        }

        fun refresh(context: Context) {
            val intent = Intent(context, SessionService::class.java)
            try {
                // Stopping the service also releases its wake lock (onDestroy).
                if (activeCount() > 0) ContextCompat.startForegroundService(context, intent)
                else if (isRunning) context.stopService(intent)
            } catch (_: Exception) {
                // Foreground start can be refused when the app is not in the foreground; sessions still run.
            }
        }
    }
}
