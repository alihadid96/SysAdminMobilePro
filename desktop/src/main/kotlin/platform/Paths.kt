package com.sysadminpro.mobile.core.util

import java.io.File

/** Where the Windows app keeps its data: %APPDATA%\SysAdminPro (override with SYSADMINPRO_HOME for tests). */
object AppPaths {
    val isWindows = System.getProperty("os.name").lowercase().contains("win")
    val home: File by lazy {
        val override = System.getenv("SYSADMINPRO_HOME")
        val base = when {
            !override.isNullOrBlank() -> File(override)
            isWindows -> File(System.getenv("APPDATA") ?: System.getProperty("user.home"), "SysAdminPro")
            else -> File(System.getProperty("user.home"), ".sysadminpro")
        }
        base.apply { mkdirs() }
    }
}
