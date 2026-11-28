package com.sysadminpro.mobile.core.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.sysadminpro.mobile.R
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.prefs.AppSettings
import com.sysadminpro.mobile.core.security.VaultRepository
import com.sysadminpro.mobile.core.util.Fmt
import com.sysadminpro.mobile.feature.network.NetTools
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@EntryPoint
@InstallIn(SingletonComponent::class)
interface WorkerEntryPoint {
    fun statusChecker(): StatusChecker
    fun vault(): VaultRepository
    fun settings(): AppSettings
}

/** TCP reachability check of every saved SSH/RDP profile (no authentication performed). */
@Singleton
class StatusChecker @Inject constructor(private val db: AppDatabase) {
    suspend fun checkAll(): Pair<Int, Int> = withContext(Dispatchers.IO) {
        val conns = db.connections().all()
        val sem = Semaphore(8)
        val results = coroutineScope {
            conns.map { c ->
                async {
                    sem.withPermit {
                        val r = NetTools.tcpConnect(Fmt.cleanHost(c.host), c.port, 3000)
                        db.connections().updateStatus(c.id, if (r.open) "ONLINE" else "OFFLINE", System.currentTimeMillis(), if (r.open) r.timeMs else null)
                        r.open
                    }
                }
            }.awaitAll()
        }
        results.count { it } to results.count { !it }
    }
}

class StatusWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val ep = EntryPointAccessors.fromApplication(applicationContext, WorkerEntryPoint::class.java)
        if (!ep.settings().value.statusCheckEnabled) return Result.success()
        ep.statusChecker().checkAll()
        return Result.success()
    }
}

class RotationWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val ep = EntryPointAccessors.fromApplication(applicationContext, WorkerEntryPoint::class.java)
        val due = ep.vault().dueForRotation()
        if (due.isEmpty()) return Result.success()
        val ctx = applicationContext
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return Result.success()
        }
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL) == null) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Credential rotation", NotificationManager.IMPORTANCE_DEFAULT))
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Credential rotation due")
            .setContentText("${due.size} credential(s) exceed their rotation period: " + due.take(3).joinToString { it.name })
            .setAutoCancel(true).build()
        nm.notify(2001, n)
        return Result.success()
    }
    companion object { const val CHANNEL = "rotation" }
}

object Schedules {
    fun enqueue(context: Context) {
        val wm = WorkManager.getInstance(context)
        wm.enqueueUniquePeriodicWork("status", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<StatusWorker>(30, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
        wm.enqueueUniquePeriodicWork("rotation", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<RotationWorker>(1, TimeUnit.DAYS).build())
    }
}
