package com.deividpapps.fluxdl.data

import java.net.URLDecoder
import java.util.Locale

// Preguiçosos (nunca no <clinit>): ver ErrorText.
private val PHONE_REGEX by lazy { Regex("\\+?[0-9]{5,15}") }
private val PACKAGE_ID_REGEX by lazy {
    Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")
}
private val SCHEME_NAME_REGEX by lazy { Regex("[a-z][a-z0-9+.-]*") }

/**
 * Destino resumido e avisos de uma confirmação do navegador (puro/JVM).
 *
 * Confirmação cega ("abrir whatsapp?") não protege ninguém: o usuário
 * precisa ver PARA ONDE vai — host, porta fora do padrão, rede local,
 * downgrade https->http, credencial embutida na URL, host punycode/
 * não-ASCII (homógrafo) — sem o resumo vazar segredo: userinfo, query e
 * fragmento NUNCA aparecem (token assinado não vai pra tela/screenshot).
 */
enum class BrowserDestinationWarning {
    /** https -> http: a conexão perde a criptografia. */
    DOWNGRADE,

    /** Destino http puro (sem criptografia). */
    INSECURE_HTTP,

    /** Rede local/privada a partir de página pública. */
    LOCAL_NETWORK,

    /** Porta fora do padrão do esquema. */
    NON_STANDARD_PORT,

    /** URL com usuário:senha@ embutidos (disfarce clássico). */
    EMBEDDED_CREDENTIALS,

    /** Host punycode (xn--) ou não-ASCII: pode imitar outro site. */
    LOOKALIKE_HOST,

    /** Esquema interno bloqueado dentro de intent:// (file/content/js). */
    BLOCKED_INNER_SCHEME
}

data class BrowserDestinationSummary(
    /** Destino legível, sem userinfo/query/fragmento. */
    val destination: String,
    val warnings: List<BrowserDestinationWarning>
)

/** Authority crua (com userinfo) de uma URL com //, ou null. */
private fun rawAuthority(url: String): String? {
    val trimmed = url.trim()
    val schemeEnd = trimmed.indexOf("://")
    if (schemeEnd < 0) return null
    return trimmed.substring(schemeEnd + 3)
        .substringBefore('/').substringBefore('?').substringBefore('#')
        .takeIf { it.isNotEmpty() }
}

private fun hasEmbeddedCredentials(url: String): Boolean =
    rawAuthority(url)?.contains('@') == true

private fun isLookalikeHost(host: String?): Boolean {
    val h = host ?: return false
    return h.split('.').any { it.startsWith("xn--") } ||
        h.any { it.code > 127 }
}

/**
 * Resumo de destino pra diálogo de confirmação. [sourceUrl] é a página
 * que pediu (downgrade/rede local só fazem sentido em relação a ela).
 */
fun browserDestinationSummary(
    targetUrl: String,
    sourceUrl: String? = null
): BrowserDestinationSummary {
    val target = targetUrl.trim()
    val warnings = mutableListOf<BrowserDestinationWarning>()
    val scheme = rawSchemeFromUrl(target)
    val host = hostFromUrl(target)
    val sourceScheme = sourceUrl?.let { schemeFromUrl(it) }
    val targetScheme = schemeFromUrl(target)
    if (sourceScheme == "https" && targetScheme == "http") {
        warnings += BrowserDestinationWarning.DOWNGRADE
    } else if (targetScheme == "http") {
        warnings += BrowserDestinationWarning.INSECURE_HTTP
    }
    val sourceLocal = sourceUrl?.let {
        isLocalOrPrivateHost(hostFromUrl(it))
    } ?: false
    // LOCAL só pra alvo http(s): host de esquema externo ("send" do
    // whatsapp://, "details" do market://) não é aparelho da rede.
    if (targetScheme != null && host != null &&
        isLocalOrPrivateHost(host) && !sourceLocal
    ) {
        warnings += BrowserDestinationWarning.LOCAL_NETWORK
    }
    // Fallback web do intent carrega os avisos dele: confirmar "app"
    // não pode cair em LAN/http calado se o app não existir.
    if (scheme == "intent") {
        val parsed = parseBrowserIntentUrl(target)
        parsed?.fallbackUrl?.let { fallback ->
            browserDestinationSummary(fallback, sourceUrl).warnings
                .forEach { if (it !in warnings) warnings += it }
        }
        // Destino interno (scheme= + host do intent://) também avisa:
        // intent://192.168.0.1#Intent;scheme=http não cai na LAN calado.
        val inner = parsed?.innerScheme
        if (inner != null && inner in setOf(
                "javascript", "file", "content", "view-source",
                "filesystem"
            )
        ) {
            warnings += BrowserDestinationWarning.BLOCKED_INNER_SCHEME
        }
        if (inner != null && (inner == "http" || inner == "https") &&
            host != null
        ) {
            val authority = rawAuthority(target).orEmpty()
                .substringAfterLast('@')
            val portPart = if (authority.startsWith("[")) {
                authority.substringAfter(']', "")
            } else {
                // Host já vem em minúsculas; authority pode não vir.
                val idx = authority.lowercase(Locale.ROOT)
                    .indexOf(host)
                if (idx >= 0) {
                    authority.substring(idx + host.length)
                } else {
                    ""
                }
            }
            val hostPart = if (host.contains(':')) "[$host]" else host
            browserDestinationSummary(
                "$inner://$hostPart$portPart/", sourceUrl
            ).warnings.forEach {
                if (it !in warnings) warnings += it
            }
        }
    }
    val port = effectivePortFromUrl(target)
    if (port != null && targetScheme != null &&
        port != if (targetScheme == "https") 443 else 80
    ) {
        warnings += BrowserDestinationWarning.NON_STANDARD_PORT
    }
    if (hasEmbeddedCredentials(target)) {
        warnings += BrowserDestinationWarning.EMBEDDED_CREDENTIALS
    }
    if (isLookalikeHost(host)) {
        warnings += BrowserDestinationWarning.LOOKALIKE_HOST
    }
    val destination = when {
        scheme == "intent" -> intentDestinationText(target)
        isHttpUrl(target) && host != null -> {
            val hostPart = if (host.contains(':')) "[$host]" else host
            val portPart = if (port != null && targetScheme != null &&
                port != if (targetScheme == "https") 443 else 80
            ) {
                ":$port"
            } else {
                ""
            }
            val path = pathFromUrl(target).let {
                if (it.length > 48) it.take(48) + "…" else it
            }
            "$targetScheme://$hostPart$portPart$path"
        }
        scheme != null -> externalDestinationText(target, scheme)
        else -> target.take(80)
    }
    return BrowserDestinationSummary(destination, warnings)
}

/**
 * Destino de esquema externo (whatsapp://send?phone=..., tel:, mailto:,
 * market://details?id=...): esquema + host/caminho, query e fragmento
 * fora. O número/endereço do caminho aparece (é o destino que o usuário
 * precisa reconhecer); parâmetro de query não (pode ser token/texto).
 */
private fun externalDestinationText(url: String, scheme: String): String {
    val rest = url.substringAfter(':', "").trim()
    val noQuery = rest.substringBefore('?').substringBefore('#')
    val hasAuthority = noQuery.startsWith("//")
    val cleaned = noQuery.removePrefix("//")
    val authority = if (hasAuthority) cleaned.substringBefore('/') else ""
    val hostPart = authority.substringAfterLast('@')
    val path = if (hasAuthority) {
        cleaned.substringAfter('/', "")
    } else {
        cleaned
    }
    val shown = when {
        hostPart.isNotBlank() && path.isNotBlank() ->
            "$scheme://$hostPart/${path.take(48)}"
        hostPart.isNotBlank() -> "$scheme://$hostPart"
        path.isNotBlank() -> "$scheme:${path.take(64)}"
        else -> scheme
    }
    // Identidade que mora na query, allowlist validada: número do
    // whatsapp (phone só dígitos/+) e pacote da loja (id formato de
    // pacote). Resto da query continua fora (texto/token).
    val query = rest.substringAfter('?', "").substringBefore('#')
    // Duplicado divergente não mostra nenhum: o app pode abrir o
    // segundo e o resumo teria mentido. "+" literal preservado antes
    // de decodificar (URLDecoder viraria espaço).
    val identities = query.split('&').mapNotNull { pair ->
        val key = pair.substringBefore('=')
        val rawValue = pair.substringAfter('=', "")
            .replace("+", "%2B")
        val value = try {
            URLDecoder.decode(rawValue, "UTF-8")
        } catch (_: Exception) {
            ""
        }
        when {
            key == "phone" && value.matches(PHONE_REGEX) ->
                value
            key == "id" && value.matches(
                PACKAGE_ID_REGEX
            ) -> value
            else -> null
        }
    }.distinct()
    val identity = identities.singleOrNull()
    return if (identity != null) "$shown ($identity)" else shown
}

/** intent://...#Intent;...;end já parseado (sem android.*). */
data class BrowserIntentTarget(
    /** Pacote declarado (package=), quando houver. */
    val packageName: String?,
    /** Esquema interno declarado (scheme=), quando houver. */
    val innerScheme: String?,
    /** Ação declarada (action=), quando houver. */
    val action: String?,
    /** Fallback web declarado, só http(s) válido. */
    val fallbackUrl: String?,
    /** Componente explícito declarado — NUNCA lançado como veio. */
    val hasExplicitComponent: Boolean
)

/**
 * Parse puro de intent://host/path#Intent;scheme=x;package=y;
 * S.browser_fallback_url=z;end. Não é intent:// -> null. O lançamento
 * (UI) usa Intent.parseUri e REMOVE componente/seletor: página web não
 * escolhe Activity interna de outro app; sem app pro intent, o
 * [BrowserIntentTarget.fallbackUrl] http(s) abre na guia.
 */
fun parseBrowserIntentUrl(url: String): BrowserIntentTarget? {
    val trimmed = url.trim()
    if (rawSchemeFromUrl(trimmed) != "intent") return null
    val fragment = trimmed.substringAfter("#Intent;", "")
    if (fragment.isEmpty()) {
        return BrowserIntentTarget(null, null, null, null, false)
    }
    var packageName: String? = null
    var innerScheme: String? = null
    var action: String? = null
    var fallback: String? = null
    var component = false
    for (part in fragment.split(';')) {
        val entry = part.trim()
        if (entry.isEmpty() || entry == "end") continue
        val eq = entry.indexOf('=')
        if (eq <= 0) continue
        val key = entry.substring(0, eq)
        val value = try {
            URLDecoder.decode(entry.substring(eq + 1), "UTF-8")
        } catch (_: Exception) {
            entry.substring(eq + 1)
        }
        when (key) {
            "package" -> packageName = value.takeIf {
                it.matches(PACKAGE_ID_REGEX)
            }
            "scheme" -> innerScheme = value.lowercase(Locale.ROOT)
                .takeIf { it.matches(SCHEME_NAME_REGEX) }
            "action" -> action = value.take(80)
            "component" -> component = true
            "S.browser_fallback_url" -> fallback =
                value.takeIf { isHttpUrl(it) }
        }
    }
    return BrowserIntentTarget(
        packageName, innerScheme, action, fallback, component
    )
}

private fun intentDestinationText(url: String): String {
    val parsed = parseBrowserIntentUrl(url)
    val base = externalDestinationText(url, "intent")
    val hasQuery = url.substringBefore('#').contains('?')
    val extras = listOfNotNull(
        parsed?.packageName?.let { "app $it" },
        parsed?.innerScheme?.let { "esquema $it" },
        parsed?.action?.let { "ação $it" },
        if (hasQuery) "com parâmetros" else null,
        parsed?.fallbackUrl?.let {
            "reserva ${browserDestinationSummary(it).destination}"
        }
    )
    return if (extras.isEmpty()) base else base + " (" +
        extras.joinToString(", ") + ")"
}

/**
 * Referer que pode viajar pro destino: mesmo host sem downgrade mantém
 * caminho (anti-hotlink) sem userinfo/fragmento; cross-host reduz à
 * ORIGEM (caminho/query da página — token de sessão na URL — não vaza
 * pra outro site); downgrade https->http suprime inteiro.
 */
fun refererForDestination(referer: String?, destinationUrl: String): String? {
    val ref = referer?.trim()?.takeIf { it.isNotBlank() } ?: return null
    if (!isHttpUrl(ref) || !isHttpUrl(destinationUrl)) return null
    if (schemeFromUrl(ref) == "https" &&
        schemeFromUrl(destinationUrl) == "http"
    ) {
        return null
    }
    if (isSameHostNoDowngrade(ref, destinationUrl)) {
        val scheme = schemeFromUrl(ref) ?: return null
        val host = hostFromUrl(ref) ?: return null
        val hostPart = if (host.contains(':')) "[$host]" else host
        val port = effectivePortFromUrl(ref)
        val portPart = if (port != null &&
            port != if (scheme == "https") 443 else 80
        ) {
            ":$port"
        } else {
            ""
        }
        val pathAndQuery = ref.substringAfter("://")
            .substringAfter('/', "").let { rest ->
                if (rest.isEmpty()) "/" else "/" +
                    rest.substringBefore('#')
            }
        return "$scheme://$hostPart$portPart$pathAndQuery"
    }
    val scheme = schemeFromUrl(ref) ?: return null
    val host = hostFromUrl(ref) ?: return null
    val hostPart = if (host.contains(':')) "[$host]" else host
    val port = effectivePortFromUrl(ref)
    val portPart = if (port != null &&
        port != if (scheme == "https") 443 else 80
    ) {
        ":$port"
    } else {
        ""
    }
    return "$scheme://$hostPart$portPart/"
}

/**
 * Prévia (MediaPlayer) pode buscar este vídeo? Página pública nunca
 * alcança rede local pela prévia — o toque em "Prévia" não é
 * confirmação informada de destino LAN plantado pela página. Vídeo de
 * página local (dev server) continua tocável.
 */
fun browserPreviewAllowed(videoUrl: String, pageUrl: String): Boolean {
    if (!isHttpUrl(videoUrl)) return false
    // Cleartext pela política única: página https não prévia vídeo
    // http (downgrade); página http que o usuário abriu prévia vídeo
    // http no mesmo contexto sem criptografia já aceito.
    if (!cleartextFetchAllowed(videoUrl, pageUrl)) return false
    val videoLocal = isLocalOrPrivateHost(hostFromUrl(videoUrl))
    if (!videoLocal) return true
    return isLocalOrPrivateHost(hostFromUrl(pageUrl))
}

/**
 * Headers da prévia: SEM Cookie. O MediaPlayer só fala com o proxy
 * loopback (nunca recebe URL/header real), e o proxy reaplica a
 * política a cada salto — mesmo assim cookie não entra: prévia não é
 * download autenticado e host de redirect não recebe credencial que
 * nunca aprovamos. UA + Referer já reduzido por destino. Prévia que
 * exigia login falha com erro honesto; baixar (motor, com política de
 * redirect) continua com cookie escopado.
 */
fun previewHeaders(headers: Map<String, String>): Map<String, String> =
    headers.filterKeys { !it.equals("Cookie", ignoreCase = true) }

/**
 * Prefixo de corpo é playlist HLS/DASH disfarçada? Magic bytes com
 * BOM/espaços/comentário XML iniciais pulados (ver
 * [playlistPrefixVerdict]). Puro pra teste; quem lê o prefixo de
 * verdade continua lendo enquanto o veredito é NEED_MORE, até o teto
 * de varredura — prefixo fixo curto escapava com padding.
 */
fun isPlaylistBodyPrefix(prefix: String): Boolean =
    playlistPrefixVerdict(prefix, endOfBody = false) ==
        PlaylistPrefixVerdict.PLAYLIST
