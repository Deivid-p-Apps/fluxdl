package com.deividpapps.fluxdl.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AppSettings(
    /** SYSTEM, LIGHT ou DARK */
    val themeMode: String = "SYSTEM",
    /** VERDE, AZUL, ROXO ou AMBAR */
    val accent: String = "VERDE",
    val wifiOnly: Boolean = false,
    val maxConcurrent: Int = 3,
    val defaultConnections: Int = 8,
    val globalSpeedBps: Long = 0L,
    val notifications: Boolean = true,
    val proxy: String = "",
    val autoResume: Boolean = true,
    val pinnedIds: Set<String> = emptySet(),
    /** Árvore SAF escolhida pelo usuário ("" = Downloads padrão). */
    val safTreeUri: String = "",
    /** Navegador interno: true = User-Agent desktop. */
    val browserDesktopMode: Boolean = false,
    /** Histórico do navegador codificado (ver BrowserUtils); "" = vazio. */
    val browserHistory: String = ""
)

/** Preferências simples em SharedPreferences (sem dependência extra). */
class SettingsStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("fluxdl_settings", Context.MODE_PRIVATE)

    private val _flow = MutableStateFlow(load())
    val flow: StateFlow<AppSettings> = _flow.asStateFlow()

    val current: AppSettings get() = _flow.value

    private fun load(): AppSettings = AppSettings(
        themeMode = prefs.getString("themeMode", "SYSTEM") ?: "SYSTEM",
        accent = prefs.getString("accent", "VERDE") ?: "VERDE",
        wifiOnly = prefs.getBoolean("wifiOnly", false),
        maxConcurrent = prefs.getInt("maxConcurrent", 3),
        defaultConnections = prefs.getInt("defaultConnections", 8),
        globalSpeedBps = prefs.getLong("globalSpeedBps", 0L),
        notifications = prefs.getBoolean("notifications", true),
        proxy = prefs.getString("proxy", "") ?: "",
        autoResume = prefs.getBoolean("autoResume", true),
        pinnedIds = prefs.getStringSet("pinnedIds", emptySet())?.toSet() ?: emptySet(),
        safTreeUri = prefs.getString("safTreeUri", "") ?: "",
        browserDesktopMode = prefs.getBoolean("browserDesktopMode", false),
        browserHistory = prefs.getString("browserHistory", "") ?: ""
    )

    fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_flow.value)
        _flow.value = next
        prefs.edit()
            .putString("themeMode", next.themeMode)
            .putString("accent", next.accent)
            .putBoolean("wifiOnly", next.wifiOnly)
            .putInt("maxConcurrent", next.maxConcurrent)
            .putInt("defaultConnections", next.defaultConnections)
            .putLong("globalSpeedBps", next.globalSpeedBps)
            .putBoolean("notifications", next.notifications)
            .putString("proxy", next.proxy)
            .putBoolean("autoResume", next.autoResume)
            .putStringSet("pinnedIds", next.pinnedIds)
            .putString("safTreeUri", next.safTreeUri)
            .putBoolean("browserDesktopMode", next.browserDesktopMode)
            .putString("browserHistory", next.browserHistory)
            .apply()
    }
}
