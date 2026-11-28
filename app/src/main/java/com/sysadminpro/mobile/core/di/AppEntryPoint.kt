package com.sysadminpro.mobile.core.di

import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.feature.files.TransferManager
import com.sysadminpro.mobile.feature.ssh.SshManager
import com.sysadminpro.mobile.feature.tunnels.TunnelManager
import com.sysadminpro.mobile.feature.vnc.VncManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Access to app singletons from non-Hilt code (on-device instrumentation tests). */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface AppEntryPoint {
    fun db(): AppDatabase
    fun ssh(): SshManager
    fun vnc(): VncManager
    fun tunnels(): TunnelManager
    fun transfers(): TransferManager
}
