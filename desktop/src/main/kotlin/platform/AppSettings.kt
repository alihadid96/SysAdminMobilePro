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

    private fun load(): Settings {
        val s = try { if (file.exists()) json.decodeFromString(Settings.serializer(), file.readText()) else Settings(theme = "light") } catch (_: Exception) { Settings(theme = "light") }
        // Windows UI v2 defaults to the light Windows look (one-time switch for installs made with the first version).
        val marker = File(file.parentFile, ".ui2")
        return if (!marker.exists()) { runCatching { marker.parentFile.mkdirs(); marker.writeText("1") }; s.copy(theme = "light") } else s
    }

    @Synchronized
    fun update(block: (Settings) -> Settings) {
        val s = block(_state.value)
        _state.value = s
        try { file.writeText(json.encodeToString(Settings.serializer(), s)) } catch (_: Exception) {}
    }
}
