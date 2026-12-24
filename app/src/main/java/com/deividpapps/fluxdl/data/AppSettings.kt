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
    val browserHistory: String = "",
    /** Guias do navegador codificadas (ver BrowserTabs); "" = nenhuma.
     *  Guia anônima nunca entra aqui. */
    val browserTabs: String = "",
    /** Favoritos do navegador codificados (ver BrowserFavorites). */
    val browserFavorites: String = "",
    /** Torrent: semear (upload) depois de concluir. */
    val torrentSeed: Boolean = true,
    /** Torrent: limites em B/s (0 = sem limite). Valem para torrents
     *  novos e para a próxima abertura (limite da librqbit 8.0). */
    val torrentDownloadBps: Long = 0L,
    val torrentUploadBps: Long = 0L,
    /** Clipboard inteligente: oferecer link copiado ao voltar ao app. */
    val clipboardCapture: Boolean = true,
    /** Hashes (SHA-256) de links do clipboard que o usuário ignorou,
     *  em ordem LRU (mais antigo primeiro): nunca oferecer de novo.
     *  Hash, não o link — nada de token em disco. */
    val ignoredClipboardHashes: List<String> = emptyList(),
    /** Automação: janela de horário recorrente para todos (DEFAULT). */
    val automationEnabled: Boolean = false,
    /** Minuto do dia em que a janela abre/fecha (0..1439). */
    val automationStartMinute: Int = 0,
    val automationEndMinute: Int = 6 * 60,
    /** Pausar com bateria baixa (limiar) e retomar ao carregar. */
    val batteryGuardEnabled: Boolean = false,
    val batteryThresholdPercent: Int = 20,
    /** Modo por download codificado (ver AutomationPolicy). */
    val automationModes: String = "",
    /** Chaves seguradas pela automação (esperando janela/Wi-Fi/
     *  bateria): persistido para a espera sobreviver à morte do
     *  processo sem retomar o que o usuário pausou à mão. */
    val automationHeldKeys: Set<String> = emptySet()
)

/** Preferências simples em SharedPreferences (sem dependência extra). */
class SettingsStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("fluxdl_settings", Context.MODE_PRIVATE)

    private val _flow = MutableStateFlow(load())
    val flow: StateFlow<AppSettings> = _flow.asStateFlow()

    val current: AppSettings get() = _flow.value

    private fun load(): AppSettings = sanitizeSettings(AppSettings(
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
        browserHistory = prefs.getString("browserHistory", "") ?: "",
        browserTabs = prefs.getString("browserTabs", "") ?: "",
        browserFavorites = prefs.getString("browserFavorites", "") ?: "",
        torrentSeed = prefs.getBoolean("torrentSeed", true),
        torrentDownloadBps = prefs.getLong("torrentDownloadBps", 0L),
        torrentUploadBps = prefs.getLong("torrentUploadBps", 0L),
        clipboardCapture = prefs.getBoolean("clipboardCapture", true),
        ignoredClipboardHashes = (prefs.getString(
            "ignoredClipboardHashesCsv", ""
        ) ?: "").split(',').filter { it.isNotBlank() },
        automationEnabled = prefs.getBoolean("automationEnabled", false),
        automationStartMinute = prefs.getInt("automationStartMinute", 0),
        automationEndMinute = prefs.getInt("automationEndMinute", 6 * 60),
        batteryGuardEnabled = prefs.getBoolean("batteryGuardEnabled", false),
        batteryThresholdPercent = prefs.getInt("batteryThresholdPercent", 20),
        automationModes = prefs.getString("automationModes", "") ?: "",
        automationHeldKeys = prefs.getStringSet(
            "automationHeldKeys", emptySet()
        )?.toSet() ?: emptySet()
    ))


    private val updateLock = Any()

    fun update(transform: (AppSettings) -> AppSettings) {
        // Lock: histórico do navegador, pin e settings podem atualizar de
        // threads diferentes; sem ele, uma escrita apaga a outra.
        synchronized(updateLock) {
            val before = _flow.value
            val next = transform(before)
            if (next == before) return
            _flow.value = next
            // Só o que mudou: antes cada toque reescrevia os 13 campos
            // (inclusive o histórico inteiro) no SharedPreferences.
            val edit = prefs.edit()
            for (key in changedSettingsKeys(before, next)) {
                when (key) {
                    "themeMode" -> edit.putString(key, next.themeMode)
                    "accent" -> edit.putString(key, next.accent)
                    "wifiOnly" -> edit.putBoolean(key, next.wifiOnly)
                    "maxConcurrent" -> edit.putInt(key, next.maxConcurrent)
                    "defaultConnections" -> edit.putInt(key, next.defaultConnections)
                    "globalSpeedBps" -> edit.putLong(key, next.globalSpeedBps)
                    "notifications" -> edit.putBoolean(key, next.notifications)
                    "proxy" -> edit.putString(key, next.proxy)
                    "autoResume" -> edit.putBoolean(key, next.autoResume)
                    "pinnedIds" -> edit.putStringSet(key, next.pinnedIds)
                    "safTreeUri" -> edit.putString(key, next.safTreeUri)
                    "browserDesktopMode" -> edit.putBoolean(key, next.browserDesktopMode)
                    "browserHistory" -> edit.putString(key, next.browserHistory)
                    "browserTabs" -> edit.putString(key, next.browserTabs)
                    "browserFavorites" -> edit.putString(key, next.browserFavorites)
                    "torrentSeed" -> edit.putBoolean(key, next.torrentSeed)
                    "torrentDownloadBps" -> edit.putLong(key, next.torrentDownloadBps)
                    "torrentUploadBps" -> edit.putLong(key, next.torrentUploadBps)
                    "clipboardCapture" -> edit.putBoolean(key, next.clipboardCapture)
                    "ignoredClipboardHashes" -> edit.putString(
                        "ignoredClipboardHashesCsv",
                        next.ignoredClipboardHashes.joinToString(",")
                    )
                    "automationEnabled" ->
                        edit.putBoolean(key, next.automationEnabled)
                    "automationStartMinute" ->
                        edit.putInt(key, next.automationStartMinute)
                    "automationEndMinute" ->
                        edit.putInt(key, next.automationEndMinute)
                    "batteryGuardEnabled" ->
                        edit.putBoolean(key, next.batteryGuardEnabled)
                    "batteryThresholdPercent" ->
                        edit.putInt(key, next.batteryThresholdPercent)
                    "automationModes" ->
                        edit.putString(key, next.automationModes)
                    "automationHeldKeys" ->
                        edit.putStringSet(key, next.automationHeldKeys)
                }
            }
            edit.apply()
        }
    }
}

/** Chaves persistidas que mudaram entre duas configurações (puro, testado). */
fun changedSettingsKeys(before: AppSettings, next: AppSettings): List<String> {
    val keys = mutableListOf<String>()
    if (before.themeMode != next.themeMode) keys += "themeMode"
    if (before.accent != next.accent) keys += "accent"
    if (before.wifiOnly != next.wifiOnly) keys += "wifiOnly"
    if (before.maxConcurrent != next.maxConcurrent) keys += "maxConcurrent"
    if (before.defaultConnections != next.defaultConnections) keys += "defaultConnections"
    if (before.globalSpeedBps != next.globalSpeedBps) keys += "globalSpeedBps"
    if (before.notifications != next.notifications) keys += "notifications"
    if (before.proxy != next.proxy) keys += "proxy"
    if (before.autoResume != next.autoResume) keys += "autoResume"
    if (before.pinnedIds != next.pinnedIds) keys += "pinnedIds"
    if (before.safTreeUri != next.safTreeUri) keys += "safTreeUri"
    if (before.browserDesktopMode != next.browserDesktopMode) keys += "browserDesktopMode"
    if (before.browserHistory != next.browserHistory) keys += "browserHistory"
    if (before.browserTabs != next.browserTabs) keys += "browserTabs"
    if (before.browserFavorites != next.browserFavorites) keys += "browserFavorites"
    if (before.torrentSeed != next.torrentSeed) keys += "torrentSeed"
    if (before.torrentDownloadBps != next.torrentDownloadBps) keys += "torrentDownloadBps"
    if (before.torrentUploadBps != next.torrentUploadBps) keys += "torrentUploadBps"
    if (before.clipboardCapture != next.clipboardCapture) keys += "clipboardCapture"
    if (before.ignoredClipboardHashes != next.ignoredClipboardHashes) {
        keys += "ignoredClipboardHashes"
    }
    if (before.automationEnabled != next.automationEnabled) {
        keys += "automationEnabled"
    }
    if (before.automationStartMinute != next.automationStartMinute) {
        keys += "automationStartMinute"
    }
    if (before.automationEndMinute != next.automationEndMinute) {
        keys += "automationEndMinute"
    }
    if (before.batteryGuardEnabled != next.batteryGuardEnabled) {
        keys += "batteryGuardEnabled"
    }
    if (before.batteryThresholdPercent != next.batteryThresholdPercent) {
        keys += "batteryThresholdPercent"
    }
    if (before.automationModes != next.automationModes) {
        keys += "automationModes"
    }
    if (before.automationHeldKeys != next.automationHeldKeys) {
        keys += "automationHeldKeys"
    }
    return keys
}

/**
 * Faixas válidas das configurações (puro, testado): prefs de versão
 * antiga, backup restaurado ou edição manual não podem pôr o motor
 * com 999 simultâneos, velocidade negativa ou tema inexistente.
 */
fun sanitizeSettings(s: AppSettings): AppSettings = s.copy(
    themeMode = s.themeMode.takeIf { it in setOf("SYSTEM", "LIGHT", "DARK") }
        ?: "SYSTEM",
    accent = s.accent.takeIf { it in setOf("VERDE", "AZUL", "ROXO", "AMBAR") }
        ?: "VERDE",
    maxConcurrent = s.maxConcurrent.coerceIn(1, 8),
    defaultConnections = s.defaultConnections.coerceIn(1, 32),
    globalSpeedBps = s.globalSpeedBps.coerceAtLeast(0L),
    torrentDownloadBps = s.torrentDownloadBps.coerceAtLeast(0L),
    torrentUploadBps = s.torrentUploadBps.coerceAtLeast(0L),
    pinnedIds = s.pinnedIds.take(512).toSet(),
    // Favoritos relidos já saneados (dedupe/teto/sem token): prefs de
    // versão antiga ou backup adulterado não ressuscita URL com token.
    browserFavorites = encodeBrowserFavorites(
        decodeBrowserFavorites(s.browserFavorites)
    ),
    // Só hash hex de 64 chars entra; teto LRU (mais recentes ficam)
    // evita prefs inchando para sempre sem despejar o recém-ignorado.
    ignoredClipboardHashes = s.ignoredClipboardHashes
        .filter { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
        .distinct().takeLast(200),
    automationStartMinute = ((s.automationStartMinute % 1440) + 1440) % 1440,
    automationEndMinute = ((s.automationEndMinute % 1440) + 1440) % 1440,
    batteryThresholdPercent = s.batteryThresholdPercent.coerceIn(5, 80),
    // Modo/espera relidos saneados: chave inválida ou modo
    // desconhecido de prefs/backup adulterado não entra.
    automationModes = encodeAutomationModes(
        decodeAutomationModes(s.automationModes)
    ),
    automationHeldKeys = sanitizeAutomationKeys(s.automationHeldKeys)
)

/** Regras globais de automação a partir das configurações. */
fun AppSettings.automationRules(): AutomationRules = AutomationRules(
    windowEnabled = automationEnabled,
    windowStartMinute = automationStartMinute,
    windowEndMinute = automationEndMinute,
    batteryGuardEnabled = batteryGuardEnabled,
    batteryThresholdPercent = batteryThresholdPercent,
    wifiOnly = wifiOnly
)

/** Modo de automação de um item (DEFAULT quando não gravado). */
fun AppSettings.automationModeFor(key: String): ItemAutomationMode =
    decodeAutomationModes(automationModes)[key]
        ?: ItemAutomationMode.DEFAULT
