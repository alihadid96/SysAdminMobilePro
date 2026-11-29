package com.sysadminpro.mobile.feature.session

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.CopyOnWriteArrayList

/** Desktop counterpart of the Android foreground service: tracks how many sessions/tunnels are active (tray tooltip). */
object SessionService {
    val providers = CopyOnWriteArrayList<() -> Int>()
    val active = MutableStateFlow(0)
    fun activeCount() = providers.sumOf { runCatching { it() }.getOrDefault(0) }
    fun refresh(context: Context) { active.value = activeCount() }
}
