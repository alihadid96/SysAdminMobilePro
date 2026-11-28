package com.sysadminpro.mobile.core.di

import android.content.Context
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.prefs.AppSettings
import com.sysadminpro.mobile.core.security.KeystoreCrypto
import com.sysadminpro.mobile.core.security.VaultRepository
import com.sysadminpro.mobile.core.util.ActivityLogger
import com.sysadminpro.mobile.core.util.AppFiles
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides @Singleton fun crypto(@ApplicationContext c: Context) = KeystoreCrypto(c)
    @Provides @Singleton fun db(@ApplicationContext c: Context, crypto: KeystoreCrypto) = AppDatabase.create(c, crypto)
    @Provides @Singleton fun settings(@ApplicationContext c: Context) = AppSettings(c)
    @Provides @Singleton fun files(@ApplicationContext c: Context) = AppFiles(c)
    @Provides @Singleton fun activity(db: AppDatabase) = ActivityLogger(db.activity())
    @Provides @Singleton fun vault(db: AppDatabase, crypto: KeystoreCrypto, s: AppSettings, a: ActivityLogger) =
        VaultRepository(db.credentials(), crypto, s, a)
}
