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

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val count = activeCount()
        if (count == 0) { stopSelf(); return START_NOT_STICKY }
        ensureChannel(this)
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val n: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("SysAdmin Mobile Pro")
            .setContentText("$count active remote session${if (count == 1) "" else "s"}")
            .setOngoing(true)
            .setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, 1001, n, type)
        return START_NOT_STICKY
    }

    companion object {
        const val CHANNEL = "sessions"
        val providers = CopyOnWriteArrayList<() -> Int>()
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
                if (activeCount() > 0) ContextCompat.startForegroundService(context, intent)
                else context.stopService(intent)
            } catch (_: Exception) {
                // Foreground start can be refused when the app is not in the foreground; sessions still run.
            }
        }
    }
}
