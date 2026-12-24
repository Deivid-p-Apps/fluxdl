package com.deividpapps.fluxdl.data

import java.util.Locale

/**
 * Backup/restauração do FluxDL (lógica pura, testável em JVM).
 *
 * Arquivo JSON versionado escolhido pelo usuário via SAF. Entra:
 * configurações (subset abaixo), favoritos e listas de filtros
 * instaladas POR ENDEREÇO (nome/URL/ativada — nunca o conteúdo).
 *
 * NUNCA entra, por desenho (a UI declara isso antes de exportar):
 * proxy (pode conter senha), cookie/header/token, histórico e guias
 * do navegador, pasta SAF (permissão é deste aparelho), downloads
 * fixados e hashes do clipboard ignorado. Campo sensível presente
 * num arquivo adulterado é ignorado na importação, nunca aplicado.
 *
 * JSON é escrito/lido aqui, sem org.json: org.json é stub do Android
 * e não roda em teste JVM — parser próprio, estrito e com tetos
 * (tamanho, profundidade, itens) pra arquivo hostil não travar o app.
 */
const val BACKUP_VERSION = 1
const val BACKUP_MAX_CHARS = 512 * 1024

/** Teto de leitura do arquivo: acima disso a importação recusa
 *  (TOO_LARGE) sem ler inteiro. Exportar nunca grava acima dele. */
const val BACKUP_MAX_FILE_BYTES = 1024 * 1024
private const val BACKUP_MAX_DEPTH = 8

/** Subset de [AppSettings] que viaja no backup (sem segredo). */
data class BackupSettings(
    val themeMode: String = "SYSTEM",
    val accent: String = "VERDE",
    val wifiOnly: Boolean = false,
    val maxConcurrent: Int = 3,
    val defaultConnections: Int = 8,
    val globalSpeedBps: Long = 0L,
    val notifications: Boolean = true,
    val autoResume: Boolean = true,
    val browserDesktopMode: Boolean = false,
    val torrentSeed: Boolean = true,
    val torrentDownloadBps: Long = 0L,
    val torrentUploadBps: Long = 0L,
    // Tetos de seed/fila viajam; quem espera é deste aparelho.
    val torrentSeedRatioCapX100: Int = 0,
    val torrentSeedTimeCapMinutes: Int = 0,
    val torrentMaxActiveDownloads: Int = 0,
    val clipboardCapture: Boolean = true,
    // Automação global viaja; modo por download e itens segurados
    // são deste aparelho/downloads e ficam fora (como fixados).
    val automationEnabled: Boolean = false,
    val automationStartMinute: Int = 0,
    val automationEndMinute: Int = 6 * 60,
    val batteryGuardEnabled: Boolean = false,
    val batteryThresholdPercent: Int = 20
)

/** Lista de filtros por endereço: conteúdo é baixado na restauração
 *  só após confirmação explícita (nunca baixar sozinho). */
data class BackupFilterList(
    val name: String,
    val url: String,
    val enabled: Boolean = true
)

data class FluxBackup(
    val exportedAtMs: Long = 0L,
    val settings: BackupSettings = BackupSettings(),
    val favorites: List<BrowserFavorite> = emptyList(),
    val adBlockEnabled: Boolean = true,
    val adBlockBuiltinEnabled: Boolean = true,
    val filterLists: List<BackupFilterList> = emptyList(),
    /** Itens inválidos/acima do teto descartados na leitura. */
    val droppedFavorites: Int = 0,
    val droppedFilterLists: Int = 0
)

enum class BackupError {
    /** Não é um backup do FluxDL. */
    NOT_BACKUP,

    /** Versão mais nova que a suportada (ou inválida). */
    UNSUPPORTED_VERSION,

    /** JSON quebrado ou campo com tipo errado. */
    MALFORMED,

    /** Arquivo grande demais pra ser backup. */
    TOO_LARGE
}

sealed interface BackupDecodeResult {
    data class Success(val backup: FluxBackup) : BackupDecodeResult
    data class Failure(val error: BackupError) : BackupDecodeResult
}

fun backupSettingsFrom(settings: AppSettings): BackupSettings = BackupSettings(
    themeMode = settings.themeMode,
    accent = settings.accent,
    wifiOnly = settings.wifiOnly,
    maxConcurrent = settings.maxConcurrent,
    defaultConnections = settings.defaultConnections,
    globalSpeedBps = settings.globalSpeedBps,
    notifications = settings.notifications,
    autoResume = settings.autoResume,
    browserDesktopMode = settings.browserDesktopMode,
    torrentSeed = settings.torrentSeed,
    torrentDownloadBps = settings.torrentDownloadBps,
    torrentUploadBps = settings.torrentUploadBps,
    torrentSeedRatioCapX100 = settings.torrentSeedRatioCapX100,
    torrentSeedTimeCapMinutes = settings.torrentSeedTimeCapMinutes,
    torrentMaxActiveDownloads = settings.torrentMaxActiveDownloads,
    clipboardCapture = settings.clipboardCapture,
    automationEnabled = settings.automationEnabled,
    automationStartMinute = settings.automationStartMinute,
    automationEndMinute = settings.automationEndMinute,
    batteryGuardEnabled = settings.batteryGuardEnabled,
    batteryThresholdPercent = settings.batteryThresholdPercent
)

/** Monta o backup do estado atual, já saneado e sem segredo. */
fun fluxBackupFromState(
    settings: AppSettings,
    favorites: List<BrowserFavorite>,
    adBlockEnabled: Boolean,
    adBlockBuiltinEnabled: Boolean,
    filterLists: List<FilterListInfo>,
    exportedAtMs: Long
): FluxBackup = FluxBackup(
    exportedAtMs = exportedAtMs.coerceAtLeast(0L),
    settings = backupSettingsFrom(sanitizeSettings(settings)),
    favorites = sanitizeFavorites(favorites),
    adBlockEnabled = adBlockEnabled,
    adBlockBuiltinEnabled = adBlockBuiltinEnabled,
    filterLists = filterLists.mapNotNull { info ->
        backupFilterList(info.name, info.url, info.enabled)
    }.distinctBy { it.url }.take(AD_FILTER_MAX_LISTS)
)

/**
 * Lista válida pro backup, ou null: só http/https, sem usuário/senha,
 * parâmetro sensível de query/matrix removido e endereço CANÔNICO
 * (host em minúsculas sem ponto final, porta padrão fora) pra dedupe
 * e casamento com a instalada não dependerem de caixa/porta.
 *
 * Limite declarado: segredo embutido no CAMINHO do endereço da
 * lista ("/token/abc/lista.txt") não é detectável sem quebrar o
 * endereço — ele viaja como está (a UI avisa pra guardar o arquivo
 * em lugar seguro). Query sensível nunca viaja.
 */
fun backupFilterList(
    name: String,
    rawUrl: String,
    enabled: Boolean
): BackupFilterList? {
    if (rawUrl.length > BROWSER_FAVORITE_URL_MAX) return null
    val validated = validateFilterListUrl(rawUrl, allowHttp = true)
        .getOrNull() ?: return null
    val cleanUrl = canonicalBackupListUrl(
        sanitizeBrowserHistoryUrl(validated)
    ) ?: return null
    if (!isHttpUrl(cleanUrl)) return null
    // Mesmo saneamento de nome de favorito (URL embutida e
    // userinfo solto fora); nome vazio ganha o nome do arquivo/host.
    val cleanName = if (name.isBlank()) {
        fallbackFilterListName(cleanUrl)
    } else {
        sanitizeFavoriteName(name, cleanUrl)
    }
    return BackupFilterList(cleanName, cleanUrl, enabled)
}

/** Host sem ponto final e porta padrão fora, resto intacto. */
private fun canonicalBackupListUrl(url: String): String? {
    val schemeEnd = url.indexOf("://")
    if (schemeEnd < 0) return null
    val scheme = url.substring(0, schemeEnd).lowercase(Locale.ROOT)
    val rest = url.substring(schemeEnd + 3)
    val authorityEnd = rest.indexOfAny(charArrayOf('/', '?'))
        .let { if (it < 0) rest.length else it }
    val authority = rest.substring(0, authorityEnd)
        .substringAfterLast('@')
    val tail = rest.substring(authorityEnd)
    val hostPort = if (authority.startsWith("[")) {
        val close = authority.indexOf(']')
        if (close < 0) return null
        val host = authority.substring(0, close + 1)
            .lowercase(Locale.ROOT)
        val port = authority.substring(close + 1).removePrefix(":")
        host to port
    } else {
        val colon = authority.lastIndexOf(':')
        if (colon >= 0) {
            authority.substring(0, colon) to authority.substring(colon + 1)
        } else {
            authority to ""
        }
    }
    var host = hostPort.first.lowercase(Locale.ROOT)
    if (!host.startsWith("[")) host = host.trimEnd('.')
    if (host.isBlank()) return null
    val port = hostPort.second.toIntOrNull()
    if (hostPort.second.isNotEmpty() &&
        (port == null || port !in 1..65535)
    ) {
        return null
    }
    val defaultPort = if (scheme == "https") 443 else 80
    val portPart = if (port != null && port != defaultPort) {
        ":$port"
    } else {
        ""
    }
    val pathAndQuery = when {
        tail.isEmpty() -> "/"
        tail.startsWith("?") -> "/$tail"
        else -> tail
    }
    return "$scheme://$host$portPart$pathAndQuery"
}

/**
 * Aplica o backup sobre as configurações atuais preservando tudo que
 * fica fora dele (proxy, histórico, guias, pasta, fixados...).
 * Favoritos são SUBSTITUÍDOS pelos do backup (restaurar é isso; a
 * prévia mostra o que sai antes de confirmar).
 */
fun applyBackupSettings(
    current: AppSettings,
    backup: FluxBackup
): AppSettings {
    val s = backup.settings
    return sanitizeSettings(
        current.copy(
            themeMode = s.themeMode,
            accent = s.accent,
            wifiOnly = s.wifiOnly,
            maxConcurrent = s.maxConcurrent,
            defaultConnections = s.defaultConnections,
            globalSpeedBps = s.globalSpeedBps,
            notifications = s.notifications,
            autoResume = s.autoResume,
            browserDesktopMode = s.browserDesktopMode,
            torrentSeed = s.torrentSeed,
            torrentDownloadBps = s.torrentDownloadBps,
            torrentUploadBps = s.torrentUploadBps,
            torrentSeedRatioCapX100 = s.torrentSeedRatioCapX100,
            torrentSeedTimeCapMinutes = s.torrentSeedTimeCapMinutes,
            torrentMaxActiveDownloads = s.torrentMaxActiveDownloads,
            // Teto de seed restaurado diferente do atual: isenção de
            // quem retomou à mão morre, como ao mudar nas
            // Configurações — o teto do backup vale pra todos.
            torrentSeedExemptKeys = if (
                s.torrentSeedRatioCapX100 !=
                current.torrentSeedRatioCapX100 ||
                s.torrentSeedTimeCapMinutes !=
                current.torrentSeedTimeCapMinutes
            ) {
                emptySet()
            } else {
                current.torrentSeedExemptKeys
            },
            clipboardCapture = s.clipboardCapture,
            automationEnabled = s.automationEnabled,
            automationStartMinute = s.automationStartMinute,
            automationEndMinute = s.automationEndMinute,
            batteryGuardEnabled = s.batteryGuardEnabled,
            batteryThresholdPercent = s.batteryThresholdPercent,
            browserFavorites = encodeBrowserFavorites(backup.favorites)
        )
    )
}

/** Valor de configuração pra prévia mostrar direção (atual → backup)
 *  sem a camada de dados formatar texto: a tela traduz/formata. */
sealed interface BackupSettingValue {
    data class Bool(val value: Boolean) : BackupSettingValue
    data class Number(val value: Long) : BackupSettingValue
    data class Text(val value: String) : BackupSettingValue
}

/** Uma configuração que muda, com os dois valores. */
data class BackupSettingChange(
    val key: String,
    val current: BackupSettingValue,
    val backup: BackupSettingValue
)

/** Favorito que continua (mesma URL) mas muda de nome. */
data class BackupFavoriteRename(
    val url: String,
    val currentName: String,
    val backupName: String
)

/** Lista já instalada cuja ativada/desativada muda, com direção. */
data class BackupFilterListEnabledChange(
    val list: BackupFilterList,
    val currentEnabled: Boolean
)

/** Lista já instalada que muda de nome na restauração. */
data class BackupFilterListRename(
    val list: BackupFilterList,
    val currentName: String
)

/**
 * Resumo de favorito pra prévia: domínio + caminho resumido, SEM
 * query/fragmento/userinfo — token de query nunca aparece na
 * prévia (e caminho longo corta com reticências). Nome sozinho não
 * distinguia dois favoritos do mesmo site saindo da lista.
 */
fun backupPreviewFavoriteSummary(rawUrl: String): String =
    formatAddressForDisplay(sanitizeBrowserHistoryUrl(rawUrl.trim()))

/**
 * O que muda se restaurar: a tela mostra isto e só aplica no sim.
 * Prévia INFORMADA: configuração com valor atual → valor do backup,
 * lista com nome e endereço, favorito renomeado/reordenado conta
 * como mudança (mesma URL não é "nada muda" se nome/ordem mudam).
 * Lista HTTP fica FORA das instaláveis e não ocupa vaga do teto:
 * ela é pendência manual declarada, nunca download automático.
 */
data class BackupPreview(
    val settingsChanges: List<BackupSettingChange>,
    val favoritesCurrent: Int,
    val favoritesBackup: Int,
    val favoritesAdded: List<BrowserFavorite>,
    val favoritesRemoved: List<BrowserFavorite>,
    val favoritesRenamed: List<BackupFavoriteRename>,
    /** Ordem relativa dos favoritos que continuam muda. */
    val favoritesOrderChanged: Boolean,
    /** Valor do backup quando difere do atual; null = não muda. */
    val adBlockEnabledChange: Boolean?,
    val adBlockBuiltinEnabledChange: Boolean?,
    /** Listas HTTPS faltantes que baixam após o sim (nome/endereço). */
    val filterListsToInstall: List<BackupFilterList>,
    /** Listas HTTP faltantes: NÃO baixam sozinhas nem ocupam vaga
     *  do teto; ficam pra instalar à mão com a confirmação de HTTP
     *  da tela de filtros. */
    val filterListsHttpPending: List<BackupFilterList>,
    val filterListsAlreadyInstalled: Int,
    /** Já instaladas cuja ativada/desativada muda, com direção. */
    val filterListsEnabledChanges: List<BackupFilterListEnabledChange>,
    /** Já instaladas que mudam de nome (declarado e aplicado). */
    val filterListsRenamed: List<BackupFilterListRename>,
    /** HTTPS que não cabem no teto de listas instaladas. */
    val filterListsSkippedOverLimit: List<BackupFilterList>,
    val droppedFavorites: Int,
    val droppedFilterLists: Int
) {
    val settingsChangedKeys: List<String>
        get() = settingsChanges.map { it.key }

    val adBlockTogglesChanged: Boolean
        get() = adBlockEnabledChange != null ||
            adBlockBuiltinEnabledChange != null

    /** Mudança que a restauração de fato aplica. HTTP pendente e
     *  lista fora do teto são declarados à parte: não são aplicados,
     *  mas a tela nunca diz "igual ao atual" com eles presentes. */
    val hasAnyChange: Boolean
        get() = settingsChanges.isNotEmpty() ||
            favoritesAdded.isNotEmpty() || favoritesRemoved.isNotEmpty() ||
            favoritesRenamed.isNotEmpty() || favoritesOrderChanged ||
            adBlockTogglesChanged || filterListsToInstall.isNotEmpty() ||
            filterListsEnabledChanges.isNotEmpty() ||
            filterListsRenamed.isNotEmpty()
}

private fun backupSettingValues(
    settings: BackupSettings
): List<Pair<String, BackupSettingValue>> = listOf(
    "themeMode" to BackupSettingValue.Text(settings.themeMode),
    "accent" to BackupSettingValue.Text(settings.accent),
    "wifiOnly" to BackupSettingValue.Bool(settings.wifiOnly),
    "maxConcurrent" to
        BackupSettingValue.Number(settings.maxConcurrent.toLong()),
    "defaultConnections" to
        BackupSettingValue.Number(settings.defaultConnections.toLong()),
    "globalSpeedBps" to BackupSettingValue.Number(settings.globalSpeedBps),
    "notifications" to BackupSettingValue.Bool(settings.notifications),
    "autoResume" to BackupSettingValue.Bool(settings.autoResume),
    "browserDesktopMode" to
        BackupSettingValue.Bool(settings.browserDesktopMode),
    "torrentSeed" to BackupSettingValue.Bool(settings.torrentSeed),
    "torrentDownloadBps" to
        BackupSettingValue.Number(settings.torrentDownloadBps),
    "torrentUploadBps" to
        BackupSettingValue.Number(settings.torrentUploadBps),
    "torrentSeedRatioCapX100" to
        BackupSettingValue.Number(settings.torrentSeedRatioCapX100.toLong()),
    "torrentSeedTimeCapMinutes" to
        BackupSettingValue.Number(
            settings.torrentSeedTimeCapMinutes.toLong()
        ),
    "torrentMaxActiveDownloads" to
        BackupSettingValue.Number(
            settings.torrentMaxActiveDownloads.toLong()
        ),
    "clipboardCapture" to BackupSettingValue.Bool(settings.clipboardCapture),
    "automationEnabled" to
        BackupSettingValue.Bool(settings.automationEnabled),
    "automationStartMinute" to
        BackupSettingValue.Number(settings.automationStartMinute.toLong()),
    "automationEndMinute" to
        BackupSettingValue.Number(settings.automationEndMinute.toLong()),
    "batteryGuardEnabled" to
        BackupSettingValue.Bool(settings.batteryGuardEnabled),
    "batteryThresholdPercent" to
        BackupSettingValue.Number(settings.batteryThresholdPercent.toLong())
)

/** Chave canônica de lista instalada pra casar com a do backup
 *  (caixa do host, ponto final, porta padrão e token de query não
 *  fazem a mesma lista parecer outra). */
fun backupFilterListKey(rawUrl: String): String =
    backupFilterList("", rawUrl, true)?.url
        ?: sanitizeBrowserHistoryUrl(rawUrl.trim())

fun backupPreview(
    current: AppSettings,
    currentFavorites: List<BrowserFavorite>,
    adBlockEnabled: Boolean,
    adBlockBuiltinEnabled: Boolean,
    currentFilterLists: List<FilterListInfo>,
    backup: FluxBackup
): BackupPreview {
    val applied = applyBackupSettings(current, backup)
    val currentValues = backupSettingValues(backupSettingsFrom(current))
    val backupValues = backupSettingValues(backupSettingsFrom(applied))
        .toMap()
    val settingsChanges = currentValues.mapNotNull { (key, currentValue) ->
        val backupValue = backupValues[key] ?: return@mapNotNull null
        if (backupValue == currentValue) {
            null
        } else {
            BackupSettingChange(key, currentValue, backupValue)
        }
    }

    val cleanCurrentFavorites = sanitizeFavorites(currentFavorites)
    val cleanBackupFavorites = sanitizeFavorites(backup.favorites)
    val currentByUrl = cleanCurrentFavorites.associateBy { it.url }
    val backupByUrl = cleanBackupFavorites.associateBy { it.url }
    val favoritesAdded = cleanBackupFavorites.filter {
        it.url !in currentByUrl
    }
    val favoritesRemoved = cleanCurrentFavorites.filter {
        it.url !in backupByUrl
    }
    val favoritesRenamed = cleanBackupFavorites.mapNotNull { favorite ->
        val existing = currentByUrl[favorite.url] ?: return@mapNotNull null
        if (existing.name == favorite.name) {
            null
        } else {
            BackupFavoriteRename(
                url = favorite.url,
                currentName = existing.name,
                backupName = favorite.name
            )
        }
    }
    // Ordem só dos que continuam: adicionar/remover já é declarado
    // à parte; reordenar os mesmos é mudança própria.
    val commonCurrentOrder = cleanCurrentFavorites
        .map { it.url }.filter { it in backupByUrl }
    val commonBackupOrder = cleanBackupFavorites
        .map { it.url }.filter { it in currentByUrl }
    val favoritesOrderChanged = commonCurrentOrder != commonBackupOrder

    val installedByKey = currentFilterLists.associateBy {
        backupFilterListKey(it.url)
    }
    val cleanBackupLists = backup.filterLists.mapNotNull {
        backupFilterList(it.name, it.url, it.enabled)
    }.distinctBy { it.url }
    val missing = cleanBackupLists.filter { it.url !in installedByKey }
    // HTTP fora das instaláveis e sem ocupar vaga: vaga do teto é
    // só de quem de fato baixa na restauração (HTTPS).
    val httpPending = missing.filter { isPlainHttpFilterUrl(it.url) }
    val httpsMissing = missing.filterNot { isPlainHttpFilterUrl(it.url) }
    val slots = (AD_FILTER_MAX_LISTS - currentFilterLists.size)
        .coerceAtLeast(0)
    val toInstall = httpsMissing.take(slots)
    val enabledChanges = cleanBackupLists.mapNotNull { list ->
        val installed = installedByKey[list.url] ?: return@mapNotNull null
        if (installed.enabled == list.enabled) {
            null
        } else {
            BackupFilterListEnabledChange(list, installed.enabled)
        }
    }
    // Nome da instalada também é estado restaurável: se o backup
    // chama de outro nome, a prévia declara e a restauração aplica
    // (antes a diferença sumia e "já instalada" escondia a mudança).
    val renamedLists = cleanBackupLists.mapNotNull { list ->
        val installed = installedByKey[list.url] ?: return@mapNotNull null
        if (installed.name == list.name) {
            null
        } else {
            BackupFilterListRename(list, installed.name)
        }
    }
    return BackupPreview(
        settingsChanges = settingsChanges,
        favoritesCurrent = cleanCurrentFavorites.size,
        favoritesBackup = cleanBackupFavorites.size,
        favoritesAdded = favoritesAdded,
        favoritesRemoved = favoritesRemoved,
        favoritesRenamed = favoritesRenamed,
        favoritesOrderChanged = favoritesOrderChanged,
        adBlockEnabledChange = backup.adBlockEnabled
            .takeIf { it != adBlockEnabled },
        adBlockBuiltinEnabledChange = backup.adBlockBuiltinEnabled
            .takeIf { it != adBlockBuiltinEnabled },
        filterListsToInstall = toInstall,
        filterListsHttpPending = httpPending,
        filterListsAlreadyInstalled =
            cleanBackupLists.size - missing.size,
        filterListsEnabledChanges = enabledChanges,
        filterListsRenamed = renamedLists,
        filterListsSkippedOverLimit = httpsMissing.drop(slots),
        droppedFavorites = backup.droppedFavorites,
        droppedFilterLists = backup.droppedFilterLists
    )
}

// ---------------------------------------------------------------------------
// Escrita JSON (só os campos do schema; nada sensível tem como sair)
// ---------------------------------------------------------------------------

/**
 * Escreve o backup SANITIZANDO na própria função: mesmo um
 * [FluxBackup] montado à mão com token em favorito/lista, nome com
 * userinfo ou configuração fora da faixa sai limpo e dentro dos
 * tetos — quem chama não precisa lembrar de sanear antes.
 */
fun encodeBackup(rawBackup: FluxBackup): String {
    val backup = rawBackup.copy(
        exportedAtMs = rawBackup.exportedAtMs.coerceAtLeast(0L),
        settings = backupSettingsFrom(
            applyBackupSettings(AppSettings(), rawBackup)
        ),
        favorites = sanitizeFavorites(rawBackup.favorites),
        filterLists = rawBackup.filterLists.mapNotNull { list ->
            backupFilterList(list.name, list.url, list.enabled)
        }.distinctBy { it.url }.take(AD_FILTER_MAX_LISTS),
        droppedFavorites = 0,
        droppedFilterLists = 0
    )
    val s = backup.settings
    val out = StringBuilder()
    out.append("{\n")
    out.append("  \"app\": \"fluxdl\",\n")
    out.append("  \"kind\": \"backup\",\n")
    out.append("  \"version\": ").append(BACKUP_VERSION).append(",\n")
    out.append("  \"exportedAtMs\": ").append(backup.exportedAtMs).append(",\n")
    out.append("  \"settings\": {\n")
    val settingsFields = listOf(
        "\"themeMode\": ${jsonString(s.themeMode)}",
        "\"accent\": ${jsonString(s.accent)}",
        "\"wifiOnly\": ${s.wifiOnly}",
        "\"maxConcurrent\": ${s.maxConcurrent}",
        "\"defaultConnections\": ${s.defaultConnections}",
        "\"globalSpeedBps\": ${s.globalSpeedBps}",
        "\"notifications\": ${s.notifications}",
        "\"autoResume\": ${s.autoResume}",
        "\"browserDesktopMode\": ${s.browserDesktopMode}",
        "\"torrentSeed\": ${s.torrentSeed}",
        "\"torrentDownloadBps\": ${s.torrentDownloadBps}",
        "\"torrentUploadBps\": ${s.torrentUploadBps}",
        "\"torrentSeedRatioCapX100\": ${s.torrentSeedRatioCapX100}",
        "\"torrentSeedTimeCapMinutes\": ${s.torrentSeedTimeCapMinutes}",
        "\"torrentMaxActiveDownloads\": ${s.torrentMaxActiveDownloads}",
        "\"clipboardCapture\": ${s.clipboardCapture}",
        "\"automationEnabled\": ${s.automationEnabled}",
        "\"automationStartMinute\": ${s.automationStartMinute}",
        "\"automationEndMinute\": ${s.automationEndMinute}",
        "\"batteryGuardEnabled\": ${s.batteryGuardEnabled}",
        "\"batteryThresholdPercent\": ${s.batteryThresholdPercent}"
    )
    out.append(settingsFields.joinToString(",\n") { "    $it" })
    out.append("\n  },\n")
    out.append("  \"favorites\": [")
    if (backup.favorites.isNotEmpty()) {
        out.append("\n")
        out.append(
            backup.favorites.joinToString(",\n") { favorite ->
                "    {\"name\": ${jsonString(favorite.name)}, " +
                    "\"url\": ${jsonString(favorite.url)}, " +
                    "\"createdAtMs\": ${favorite.createdAtMs}}"
            }
        )
        out.append("\n  ")
    }
    out.append("],\n")
    out.append("  \"adBlock\": {\n")
    out.append("    \"enabled\": ").append(backup.adBlockEnabled).append(",\n")
    out.append("    \"builtinEnabled\": ")
        .append(backup.adBlockBuiltinEnabled).append(",\n")
    out.append("    \"lists\": [")
    if (backup.filterLists.isNotEmpty()) {
        out.append("\n")
        out.append(
            backup.filterLists.joinToString(",\n") { list ->
                "      {\"name\": ${jsonString(list.name)}, " +
                    "\"url\": ${jsonString(list.url)}, " +
                    "\"enabled\": ${list.enabled}}"
            }
        )
        out.append("\n    ")
    }
    out.append("]\n  }\n}\n")
    return out.toString()
}

/**
 * Backup pronto pra gravar, ou null se NÃO caberia na importação.
 * Roundtrip garantido por construção: o JSON tem que ficar dentro
 * dos tetos que a leitura impõe (caracteres e bytes UTF-8) E
 * decodificar de volta — exportar arquivo que o próprio app
 * recusaria na volta é arquivo morto. Quem chama recusa com aviso
 * ANTES de abrir o destino (nada de truncar arquivo anterior pra
 * descobrir depois). Extremo real: 100 favoritos + 20 listas com
 * URL perto do teto e escape JSON (aspas/barra no caminho) estoura
 * o teto de caracteres mesmo com cada item válido sozinho.
 */
fun encodeBackupForExport(rawBackup: FluxBackup): String? {
    val encoded = encodeBackup(rawBackup)
    if (encoded.length > BACKUP_MAX_CHARS) return null
    if (encoded.encodeToByteArray().size > BACKUP_MAX_FILE_BYTES) {
        return null
    }
    return encoded.takeIf { decodeBackup(it) is BackupDecodeResult.Success }
}

private fun jsonString(value: String): String {
    val out = StringBuilder(value.length + 2)
    out.append('"')
    for (ch in value) {
        when (ch) {
            '"' -> out.append("\\\"")
            '\\' -> out.append("\\\\")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\t' -> out.append("\\t")
            '\b' -> out.append("\\b")
            '\u000C' -> out.append("\\f")
            else -> if (ch < ' ') {
                out.append("\\u")
                out.append(ch.code.toString(16).padStart(4, '0'))
            } else {
                out.append(ch)
            }
        }
    }
    out.append('"')
    return out.toString()
}

// ---------------------------------------------------------------------------
// Leitura/validação
// ---------------------------------------------------------------------------

/**
 * Leitura ESTRITA do schema v1: seção ausente (settings/favorites/
 * adBlock/lists) é arquivo danificado, tipo errado em qualquer campo
 * conhecido rejeita o arquivo inteiro (não chuta nem descarta em
 * silêncio), versão tem que ser inteiro, número gigante nem parseia.
 * Campo DESCONHECIDO é ignorado (proxy/cookie de arquivo adulterado
 * nunca é aplicado). Item semanticamente inválido (URL que não é
 * endereço, duplicado, acima do teto) é descartado e CONTADO pra
 * prévia declarar — estrutura errada é que rejeita.
 */
fun decodeBackup(text: String): BackupDecodeResult {
    if (text.length > BACKUP_MAX_CHARS) {
        return BackupDecodeResult.Failure(BackupError.TOO_LARGE)
    }
    // BOM UTF-8 de editor que regravou o arquivo não é dano:
    // aceita um BOM inicial (o resto continua estrito).
    val cleanText = text.removePrefix("\uFEFF")
    val root = try {
        BackupJsonParser(cleanText).parse()
    } catch (_: BackupJsonException) {
        return BackupDecodeResult.Failure(BackupError.MALFORMED)
    }
    val obj = root as? Map<*, *>
        ?: return BackupDecodeResult.Failure(BackupError.MALFORMED)
    if (obj["app"] != "fluxdl" || obj["kind"] != "backup") {
        return BackupDecodeResult.Failure(BackupError.NOT_BACKUP)
    }
    // Versão inteira de verdade: 1.0, 1e0 e "1" são danificados.
    val version = obj["version"] as? Long
        ?: return BackupDecodeResult.Failure(BackupError.MALFORMED)
    if (version < 1 || version > BACKUP_VERSION) {
        return BackupDecodeResult.Failure(BackupError.UNSUPPORTED_VERSION)
    }
    val exportedAtMs = obj["exportedAtMs"] as? Long
        ?: return BackupDecodeResult.Failure(BackupError.MALFORMED)
    if (exportedAtMs < 0) {
        return BackupDecodeResult.Failure(BackupError.MALFORMED)
    }
    val settingsObj = obj["settings"] as? Map<*, *>
        ?: return BackupDecodeResult.Failure(BackupError.MALFORMED)
    val settings = decodeBackupSettings(settingsObj)
        ?: return BackupDecodeResult.Failure(BackupError.MALFORMED)

    val favoritesArray = obj["favorites"] as? List<*>
        ?: return BackupDecodeResult.Failure(BackupError.MALFORMED)
    var droppedFavorites = 0
    val favorites = mutableListOf<BrowserFavorite>()
    val seenFavoriteUrls = HashSet<String>()
    for ((index, item) in favoritesArray.withIndex()) {
        if (favorites.size >= BROWSER_MAX_FAVORITES) {
            // Teto cheio: o resto é descarte contado sem validar um
            // a um (arquivo hostil com 10 mil itens não vira 10 mil
            // validações de URL).
            droppedFavorites += favoritesArray.size - index
            break
        }
        val itemObj = item as? Map<*, *>
            ?: return BackupDecodeResult.Failure(BackupError.MALFORMED)
        val name = itemObj["name"] as? String
            ?: return BackupDecodeResult.Failure(BackupError.MALFORMED)
        val url = itemObj["url"] as? String
            ?: return BackupDecodeResult.Failure(BackupError.MALFORMED)
        val createdAt = if ("createdAtMs" in itemObj) {
            itemObj["createdAtMs"] as? Long
                ?: return BackupDecodeResult.Failure(
                    BackupError.MALFORMED
                )
        } else {
            0L
        }
        val favorite = browserFavorite(name, url, createdAt)
        if (favorite == null || !seenFavoriteUrls.add(favorite.url)) {
            droppedFavorites++
        } else {
            favorites += favorite
        }
    }

    val adBlockObj = obj["adBlock"] as? Map<*, *>
        ?: return BackupDecodeResult.Failure(BackupError.MALFORMED)
    val adBlockEnabled = strictBoolean(adBlockObj, "enabled", true)
        ?: return BackupDecodeResult.Failure(BackupError.MALFORMED)
    val adBlockBuiltinEnabled =
        strictBoolean(adBlockObj, "builtinEnabled", true)
            ?: return BackupDecodeResult.Failure(BackupError.MALFORMED)
    val listsArray = adBlockObj["lists"] as? List<*>
        ?: return BackupDecodeResult.Failure(BackupError.MALFORMED)
    var droppedFilterLists = 0
    val filterLists = mutableListOf<BackupFilterList>()
    val seenListUrls = HashSet<String>()
    for ((index, item) in listsArray.withIndex()) {
        if (filterLists.size >= AD_FILTER_MAX_LISTS) {
            droppedFilterLists += listsArray.size - index
            break
        }
        val itemObj = item as? Map<*, *>
            ?: return BackupDecodeResult.Failure(BackupError.MALFORMED)
        val name = itemObj["name"] as? String
            ?: return BackupDecodeResult.Failure(BackupError.MALFORMED)
        val url = itemObj["url"] as? String
            ?: return BackupDecodeResult.Failure(BackupError.MALFORMED)
        val enabled = strictBoolean(itemObj, "enabled", true)
            ?: return BackupDecodeResult.Failure(BackupError.MALFORMED)
        val list = backupFilterList(name, url, enabled)
        if (list == null || !seenListUrls.add(list.url)) {
            droppedFilterLists++
        } else {
            filterLists += list
        }
    }

    return BackupDecodeResult.Success(
        FluxBackup(
            exportedAtMs = exportedAtMs,
            // Faixas conferidas já na leitura: prévia nunca promete
            // valor que o sanitizeSettings cortaria depois.
            settings = backupSettingsFrom(
                applyBackupSettings(
                    AppSettings(),
                    FluxBackup(settings = settings)
                )
            ),
            favorites = favorites,
            adBlockEnabled = adBlockEnabled,
            adBlockBuiltinEnabled = adBlockBuiltinEnabled,
            filterLists = filterLists,
            droppedFavorites = droppedFavorites,
            droppedFilterLists = droppedFilterLists
        )
    )
}

/** Boolean presente com tipo errado (inclusive null) = danificado;
 *  ausente usa o padrão. */
private fun strictBoolean(
    obj: Map<*, *>,
    key: String,
    default: Boolean
): Boolean? {
    if (key !in obj) return default
    return obj[key] as? Boolean
}

/**
 * Campo presente com tipo errado (inclusive null e número não
 * inteiro) = arquivo danificado, não chute. Campo ausente usa o
 * padrão; desconhecido é ignorado (nunca aplicado).
 */
private fun decodeBackupSettings(obj: Map<*, *>): BackupSettings? {
    fun string(key: String, default: String): String? {
        if (key !in obj) return default
        return obj[key] as? String
    }
    fun boolean(key: String, default: Boolean): Boolean? =
        strictBoolean(obj, key, default)
    fun int(key: String, default: Int): Int? {
        if (key !in obj) return default
        val number = obj[key] as? Long ?: return null
        // Fora da faixa de Int é danificado, não clamp silencioso de
        // número gigante; dentro dela, sanitizeSettings limita.
        if (number < Int.MIN_VALUE || number > Int.MAX_VALUE) return null
        return number.toInt()
    }
    fun long(key: String, default: Long): Long? {
        if (key !in obj) return default
        return obj[key] as? Long
    }
    val defaults = BackupSettings()
    return BackupSettings(
        themeMode = string("themeMode", defaults.themeMode) ?: return null,
        accent = string("accent", defaults.accent) ?: return null,
        wifiOnly = boolean("wifiOnly", defaults.wifiOnly) ?: return null,
        maxConcurrent = int("maxConcurrent", defaults.maxConcurrent)
            ?: return null,
        defaultConnections = int(
            "defaultConnections", defaults.defaultConnections
        ) ?: return null,
        globalSpeedBps = long("globalSpeedBps", defaults.globalSpeedBps)
            ?: return null,
        notifications = boolean("notifications", defaults.notifications)
            ?: return null,
        autoResume = boolean("autoResume", defaults.autoResume)
            ?: return null,
        browserDesktopMode = boolean(
            "browserDesktopMode", defaults.browserDesktopMode
        ) ?: return null,
        torrentSeed = boolean("torrentSeed", defaults.torrentSeed)
            ?: return null,
        torrentDownloadBps = long(
            "torrentDownloadBps", defaults.torrentDownloadBps
        ) ?: return null,
        torrentUploadBps = long(
            "torrentUploadBps", defaults.torrentUploadBps
        ) ?: return null,
        torrentSeedRatioCapX100 = int(
            "torrentSeedRatioCapX100", defaults.torrentSeedRatioCapX100
        ) ?: return null,
        torrentSeedTimeCapMinutes = int(
            "torrentSeedTimeCapMinutes", defaults.torrentSeedTimeCapMinutes
        ) ?: return null,
        torrentMaxActiveDownloads = int(
            "torrentMaxActiveDownloads", defaults.torrentMaxActiveDownloads
        ) ?: return null,
        clipboardCapture = boolean(
            "clipboardCapture", defaults.clipboardCapture
        ) ?: return null,
        automationEnabled = boolean(
            "automationEnabled", defaults.automationEnabled
        ) ?: return null,
        automationStartMinute = int(
            "automationStartMinute", defaults.automationStartMinute
        ) ?: return null,
        automationEndMinute = int(
            "automationEndMinute", defaults.automationEndMinute
        ) ?: return null,
        batteryGuardEnabled = boolean(
            "batteryGuardEnabled", defaults.batteryGuardEnabled
        ) ?: return null,
        batteryThresholdPercent = int(
            "batteryThresholdPercent", defaults.batteryThresholdPercent
        ) ?: return null
    )
}

private class BackupJsonException : Exception()

/**
 * Parser JSON mínimo e estrito (objeto/array/string/número/bool/null),
 * com teto de profundidade. Qualquer desvio lança [BackupJsonException]
 * — quem chama traduz pra erro humano, nunca mostra o texto cru.
 */
private class BackupJsonParser(private val text: String) {
    private var pos = 0

    fun parse(): Any? {
        val value = readValue(0)
        skipWhitespace()
        if (pos != text.length) throw BackupJsonException()
        return value
    }

    private fun skipWhitespace() {
        while (pos < text.length && text[pos] in " \t\n\r") pos++
    }

    private fun peek(): Char {
        skipWhitespace()
        if (pos >= text.length) throw BackupJsonException()
        return text[pos]
    }

    private fun readValue(depth: Int): Any? {
        if (depth > BACKUP_MAX_DEPTH) throw BackupJsonException()
        return when (peek()) {
            '{' -> readObject(depth)
            '[' -> readArray(depth)
            '"' -> readString()
            't' -> readLiteral("true", true)
            'f' -> readLiteral("false", false)
            'n' -> readLiteral("null", null)
            else -> readNumber()
        }
    }

    private fun readObject(depth: Int): Map<String, Any?> {
        pos++ // '{'
        val out = LinkedHashMap<String, Any?>()
        if (peek() == '}') {
            pos++
            return out
        }
        while (true) {
            if (peek() != '"') throw BackupJsonException()
            val key = readString()
            // Chave duplicada é ambiguidade hostil ("app" duas
            // vezes): rejeita em vez de "última vence".
            if (key in out) throw BackupJsonException()
            if (out.size > 4096) throw BackupJsonException()
            if (peek() != ':') throw BackupJsonException()
            pos++
            out[key] = readValue(depth + 1)
            when (peek()) {
                ',' -> pos++
                '}' -> {
                    pos++
                    return out
                }
                else -> throw BackupJsonException()
            }
        }
    }

    private fun readArray(depth: Int): List<Any?> {
        pos++ // '['
        val out = mutableListOf<Any?>()
        if (peek() == ']') {
            pos++
            return out
        }
        while (true) {
            out += readValue(depth + 1)
            // Teto de itens por array: favorito/lista têm tetos bem
            // menores; array gigante é arquivo hostil, não backup.
            if (out.size > 10_000) throw BackupJsonException()
            when (peek()) {
                ',' -> pos++
                ']' -> {
                    pos++
                    return out
                }
                else -> throw BackupJsonException()
            }
        }
    }

    private fun readString(): String {
        pos++ // aspas iniciais (peek já conferiu)
        val out = StringBuilder()
        while (true) {
            if (pos >= text.length) throw BackupJsonException()
            val ch = text[pos++]
            when {
                ch == '"' -> return out.toString()
                ch == '\\' -> {
                    if (pos >= text.length) throw BackupJsonException()
                    when (val esc = text[pos++]) {
                        '"' -> out.append('"')
                        '\\' -> out.append('\\')
                        '/' -> out.append('/')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> out.append(readUnicodeEscape())
                        else -> throw BackupJsonException()
                    }
                }
                ch < ' ' -> throw BackupJsonException()
                else -> out.append(ch)
            }
        }
    }

    private fun readUnicodeEscape(): String {
        fun hex4(): Int {
            if (pos + 4 > text.length) throw BackupJsonException()
            val hex = text.substring(pos, pos + 4)
            pos += 4
            return hex.toIntOrNull(16) ?: throw BackupJsonException()
        }
        val first = hex4()
        // Par surrogate: junta se o próximo escape for o complementar.
        if (first in 0xD800..0xDBFF &&
            pos + 6 <= text.length &&
            text[pos] == '\\' && text[pos + 1] == 'u'
        ) {
            val saved = pos
            pos += 2
            val second = hex4()
            if (second in 0xDC00..0xDFFF) {
                return String(charArrayOf(first.toChar(), second.toChar()))
            }
            pos = saved
        }
        return first.toChar().toString()
    }

    private fun readLiteral(word: String, value: Any?): Any? {
        if (!text.startsWith(word, pos)) throw BackupJsonException()
        pos += word.length
        return value
    }

    private fun readNumber(): Number {
        val start = pos
        if (pos < text.length && text[pos] == '-') pos++
        var digits = 0
        var firstDigit: Char? = null
        while (pos < text.length && text[pos].isDigit()) {
            if (firstDigit == null) firstDigit = text[pos]
            pos++
            digits++
        }
        if (digits == 0) throw BackupJsonException()
        // JSON não tem zero à esquerda ("01" é danificado).
        if (digits > 1 && firstDigit == '0') throw BackupJsonException()
        var isDouble = false
        if (pos < text.length && text[pos] == '.') {
            isDouble = true
            pos++
            var fractionDigits = 0
            while (pos < text.length && text[pos].isDigit()) {
                pos++
                fractionDigits++
            }
            if (fractionDigits == 0) throw BackupJsonException()
        }
        if (pos < text.length && (text[pos] == 'e' || text[pos] == 'E')) {
            isDouble = true
            pos++
            if (pos < text.length && (text[pos] == '+' || text[pos] == '-')) {
                pos++
            }
            var expDigits = 0
            while (pos < text.length && text[pos].isDigit()) {
                pos++
                expDigits++
            }
            if (expDigits == 0) throw BackupJsonException()
        }
        val raw = text.substring(start, pos)
        // Número gigante é danificado, não "aproxima": literal
        // longo demais, inteiro fora de Long e double não finito
        // (1e999) rejeitam o arquivo.
        if (raw.length > 32) throw BackupJsonException()
        return if (isDouble) {
            raw.toDoubleOrNull()?.takeIf { it.isFinite() }
                ?: throw BackupJsonException()
        } else {
            raw.toLongOrNull() ?: throw BackupJsonException()
        }
    }
}
