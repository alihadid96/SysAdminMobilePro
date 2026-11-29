package com.sysadminpro.mobile.core.prefs

import com.sysadminpro.mobile.core.util.AppPaths
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import java.io.File

/** Settings persisted as JSON in the app folder (same [Settings] model as Android). */
class AppSettings(private val file: File = File(AppPaths.home, "settings.json")) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val _state = MutableStateFlow(load())
    val state: StateFlow<Settings> = _state.asStateFlow()
    val value: Settings get() = _state.value

    private fun load(): Settings = try { if (file.exists()) json.decodeFromString(Settings.serializer(), file.readText()) else Settings() } catch (_: Exception) { Settings() }

    @Synchronized
    fun update(block: (Settings) -> Settings) {
        val s = block(_state.value)
        _state.value = s
        try { file.writeText(json.encodeToString(Settings.serializer(), s)) } catch (_: Exception) {}
    }
}
