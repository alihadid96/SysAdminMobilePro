package com.sysadminpro.mobile

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.sysadminpro.mobile.core.prefs.AppSettings
import com.sysadminpro.mobile.core.security.VaultRepository
import com.sysadminpro.mobile.core.work.Schedules
import com.sysadminpro.mobile.feature.session.SessionService
import dagger.hilt.android.HiltAndroidApp
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.Security
import javax.inject.Inject

@HiltAndroidApp
class SysAdminApp : Application() {
    @Inject lateinit var vault: VaultRepository
    @Inject lateinit var settings: AppSettings

    override fun onCreate() {
        super.onCreate()
        // Replace Android's stripped-down BouncyCastle with the full provider required by SSHJ.
        Security.removeProvider("BC")
        Security.addProvider(BouncyCastleProvider())
        SessionService.ensureChannel(this)
        Schedules.enqueue(this)
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) {
                if (settings.value.lockOnBackground) vault.lock()
                AppLock.markBackground()
            }
        })
    }
}

/** App-level lock state (biometric on launch / return from background). */
object AppLock {
    @Volatile var locked = true
    private var backgroundAt = 0L
    fun markBackground() { backgroundAt = System.currentTimeMillis() }
    fun shouldLockOnResume(): Boolean = backgroundAt != 0L && System.currentTimeMillis() - backgroundAt > 30_000
}
