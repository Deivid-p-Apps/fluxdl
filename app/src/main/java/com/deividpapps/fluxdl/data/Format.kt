package com.deividpapps.fluxdl.data

import java.util.Locale

/** Formata bytes de forma compacta (ex.: "12,4 MB"). Locale pt-BR via padrão. */
fun formatBytes(bytes: Long): String {
    if (bytes < 0) return "—"
    val units = arrayOf("B", "KB", "MB", "GB", "TB", "PB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    return if (unit == 0) {
        "${bytes} B"
    } else {
        String.format(Locale.getDefault(), "%.1f %s", value, units[unit])
    }
}

fun formatSpeed(bytesPerSecond: Long): String =
    if (bytesPerSecond <= 0) "0 B/s" else "${formatBytes(bytesPerSecond)}/s"

/** Segundos -> "45s", "3m20s", "2h05m". -1 (desconhecido) -> "—". */
fun formatDuration(totalSeconds: Long): String {
    if (totalSeconds < 0) return "—"
    val h = totalSeconds / 3600
    val m = (totalSeconds % 3600) / 60
    val s = totalSeconds % 60
    return when {
        h > 0 -> String.format(Locale.getDefault(), "%dh%02dm", h, m)
        m > 0 -> String.format(Locale.getDefault(), "%dm%02ds", m, s)
        else -> "${s}s"
    }
}

enum class DownloadCategory {
    VIDEO, AUDIO, DOCUMENT, ARCHIVE, APK, OTHER
}

private val EXTENSIONS: Map<DownloadCategory, Set<String>> = mapOf(
    DownloadCategory.VIDEO to setOf("mp4", "mkv", "webm", "avi", "mov", "3gp", "ts"),
    DownloadCategory.AUDIO to setOf("mp3", "m4a", "ogg", "wav", "flac", "opus", "aac"),
    DownloadCategory.DOCUMENT to setOf("pdf", "doc", "docx", "txt", "md", "xls", "xlsx", "ppt", "pptx", "odt", "csv", "json"),
    DownloadCategory.ARCHIVE to setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "apk.zip"),
    DownloadCategory.APK to setOf("apk", "xapk", "apks")
)

fun categoryOf(fileName: String): DownloadCategory {
    val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
    if (ext.isEmpty()) return DownloadCategory.OTHER
    for ((cat, exts) in EXTENSIONS) {
        if (ext in exts) return cat
    }
    return DownloadCategory.OTHER
}

fun fileNameFromUrl(url: String): String {
    val path = url.substringBefore('?').substringBefore('#')
    val schemeEnd = path.indexOf("://")
    val afterScheme = if (schemeEnd >= 0) path.substring(schemeEnd + 3) else path
    val slash = afterScheme.indexOf('/')
    // URL sem caminho (ex.: https://example.com) não tem nome de arquivo: o
    // host não pode virar nome do download.
    if (slash < 0) return "download"
    val last = afterScheme.substring(slash + 1).substringAfterLast('/').ifBlank { "download" }
    return try {
        // '+' em caminho de URL é literal; URLDecoder o trataria como espaço.
        java.net.URLDecoder.decode(last.replace("+", "%2B"), "UTF-8")
    } catch (_: Exception) {
        last
    }
}

/**
 * Mesmo contrato do `sanitize_file_name` do Rust (controle vira `_`,
 * teto de 180 BYTES UTF-8 preservando a extensão): o nome é usado
 * para CRIAR o arquivo (SAF/MediaStore/pasta) antes de o motor
 * sanitizar o dele — nome de 300 caracteres ou com controle falhava
 * na criação ou criava arquivo com nome diferente do exibido.
 */
fun sanitizeFileName(name: String): String {
    val cleaned = name.map {
        if (it == '/' || it == '\\' || it.isISOControl()) '_' else it
    }.joinToString("").trim().trim('.')
    if (cleaned.isBlank()) return "download"
    val maxBytes = 180
    if (cleaned.toByteArray(Charsets.UTF_8).size <= maxBytes) return cleaned
    val dot = cleaned.lastIndexOf('.')
    val ext = if (dot > 0) cleaned.substring(dot + 1) else ""
    val stem = if (dot > 0 && ext.length <= 16) cleaned.substring(0, dot) else cleaned
    val suffix = if (dot > 0 && ext.length <= 16) ".$ext" else ""
    var cut = stem
    while (cut.isNotEmpty() &&
        (cut + suffix).toByteArray(Charsets.UTF_8).size > maxBytes
    ) {
        // Corte por CODE POINT, não por char: dropLast(1) partia o par
        // surrogate de emoji/caractere astral e o UTF-8 resultante
        // virava '?' (nome corrompido no destino).
        cut = cut.substring(
            0, Character.offsetByCodePoints(cut, cut.length, -1)
        )
    }
    return (cut.trim().trim('.') + suffix).ifBlank { "download" }
}

/** SHA-256 esperado válido: vazio (opcional) ou 64 hexadecimais. */
fun isValidSha256(text: String): Boolean {
    val t = text.trim()
    return t.isEmpty() || (t.length == 64 && t.all {
        it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F'
    })
}

/**
 * Proxy aceito pelo motor (reqwest `Proxy::all`): vazio = direto;
 * senão esquema http/https/socks5/socks5h, host presente, porta
 * 1..65535 quando informada, sem caminho/query. Validar ao salvar
 * evita "salvo" com proxy que só falha no próximo download.
 */
fun isValidProxy(text: String): Boolean {
    val t = text.trim()
    if (t.isEmpty()) return true
    if (t.any { it.isWhitespace() || it.isISOControl() }) return false
    val uri = try {
        java.net.URI(t)
    } catch (_: Exception) {
        return false
    }
    if (uri.scheme?.lowercase(Locale.ROOT) !in
        setOf("http", "https", "socks5", "socks5h")
    ) {
        return false
    }
    if (uri.host.isNullOrBlank()) return false
    if (uri.port != -1 && uri.port !in 1..65535) return false
    val path = uri.path.orEmpty()
    return (path.isEmpty() || path == "/") &&
        uri.query == null && uri.fragment == null
}

/**
 * URL carrega o marcador `***` de redação (query, userinfo ou
 * segmento de caminho inteiro, inclusive o ÚLTIMO)? Espelha
 * `url_contains_redacted_marker` do Rust: salvar a URL mascarada
 * destruiria o token real.
 */
fun containsRedactedMarker(url: String): Boolean {
    var rest = url
    while (true) {
        val i = rest.indexOf("=***")
        if (i < 0) break
        val after = rest.substring(i + 4)
        if (after.isEmpty() || after[0] == '&' || after[0] == '#') return true
        rest = rest.substring(i + 1)
    }
    if (":***@" in url || "://***@" in url) return true
    val afterScheme = url.substringAfter("://", "")
    val slash = afterScheme.indexOf('/')
    if (slash < 0) return false
    val path = afterScheme.substring(slash)
        .substringBefore('?').substringBefore('#')
    return path.split('/').any { it == "***" }
}

/**
 * Pasta legível para Detalhes: nunca o `content://...` cru nem o
 * caminho absoluto inteiro (dado interno, ilegível). MediaStore vira
 * "Download/FluxDL", SAF vira o caminho do documento, arquivo comum
 * vira a pasta pai.
 */
fun folderDisplayName(
    outputUri: String?,
    outputPath: String?,
    // Rótulo genérico da pasta SAF sem caminho legível: vem de
    // strings.xml na tela (pt-BR/en); padrão mantém testes/legado.
    chosenFolderLabel: String = "Pasta escolhida"
): String {
    if (!outputPath.isNullOrBlank()) {
        val parent = outputPath.replace('\\', '/').substringBeforeLast('/', "")
        val name = parent.substringAfterLast('/')
        return name.ifBlank { "—" }
    }
    if (outputUri.isNullOrBlank()) return "—"
    val decoded = try {
        // '+' em id de documento é literal, não espaço.
        java.net.URLDecoder.decode(outputUri.replace("+", "%2B"), "UTF-8")
    } catch (_: Exception) {
        outputUri
    }
    // MediaStore não carrega o caminho na URI: é sempre
    // Download/FluxDL. SAF cai na extração abaixo — o atalho antigo
    // por `contains` exibia "Download/FluxDL" também para subpasta
    // aninhada (Download/FluxDL/2024), escondendo a pasta real; a
    // extração já devolve "Download/FluxDL" quando é ela mesma.
    if (outputUri.startsWith("content://media/")) {
        return "Download/FluxDL"
    }
    // URI de documento SAF: .../tree/<treeId>/document/<docId> (ou só
    // /document/<docId>); URI de árvore: .../tree/<treeId>. Extrair de
    // /document/ OU /tree/ — encadear os dois substringAfter zerava a
    // string (o segundo não achava "/tree/" depois do documento) e a
    // pasta SAF nunca aparecia, só o genérico.
    val fromDocument = "/document/" in decoded
    val docId = if (fromDocument) {
        decoded.substringAfter("/document/")
    } else {
        decoded.substringAfter("/tree/", "")
    }
    // docId é "<volume>:<caminho>"; sem ':' é id opaco de provedor.
    val rel = docId.substringAfter(':', "")
    val path = if (fromDocument) {
        // Documento: a pasta é o pai (raiz do volume = sem pai legível).
        rel.substringBeforeLast('/', "")
    } else {
        // Árvore: o caminho É a pasta escolhida.
        rel
    }
    return path.trim('/').ifBlank { chosenFolderLabel }
}

/**
 * [outputUri] é filho (ou a própria) árvore SAF [treeUri]? Usado
 * antes de liberar o grant persistível da pasta antiga — liberar com
 * download existente apontando para ela quebra retomar/apagar/abrir
 * esse download. Por isso a dúvida resolve para "é filho" (não
 * libera): falso-positivo só acumula um grant a mais; falso-negativo
 * quebra arquivo existente.
 *
 * Formas reais de URI SAF:
 * - árvore: `.../tree/<treeId>`
 * - filho: `.../tree/<treeId>/document/<docId>` ou só
 *   `.../document/<docId>`
 * Ids do ExternalStorageProvider são `<volume>:<caminho>`
 * (`primary:Filmes/a.mkv`, raiz do volume é `primary:`); provedores
 * opacos usam ids sem `:` (`ROOT123`/`DOC999`), onde só o trecho
 * `/tree/` do filho prova a filiação.
 */
fun outputUriUnderTree(outputUri: String?, treeUri: String?): Boolean {
    if (outputUri.isNullOrBlank() || treeUri.isNullOrBlank()) return false
    fun authority(uri: String): String =
        uri.substringAfter("://", "").substringBefore('/')
    fun decode(text: String): String = try {
        // '+' em id de documento é literal, não espaço.
        java.net.URLDecoder.decode(text.replace("+", "%2B"), "UTF-8")
    } catch (_: Exception) {
        text
    }
    fun segment(uri: String, marker: String): String? {
        val idx = uri.indexOf(marker)
        if (idx < 0) return null
        return decode(
            uri.substring(idx + marker.length)
                .substringBefore("/document/")
                .substringBefore("/children")
                .substringBefore('?')
                .substringBefore('#')
        ).trimEnd('/')
    }
    // `<volume>:<caminho>`: filho é igual, está sob `treeId/` ou a
    // árvore é a raiz do volume (`primary:` cobre `primary:a.mkv`).
    // Comparação SEM caixa de propósito (rodada 4): em FAT/exFAT
    // (cartão SD comum) `primary:filmes/a.mkv` sob a árvore
    // `primary:Filmes` É o mesmo arquivo — a comparação exata provava
    // "não é filho" e liberava o grant com download existente. Em
    // filesystem sensível a caixa, `Filmes`/`filmes` distintos viram
    // falso-positivo (grant acumulado), que é o lado seguro. O
    // vizinho `Filmes2` continua fora: nem igual sem caixa, nem sob
    // `Filmes/` (a barra separa).
    fun isUnder(childId: String, treeId: String): Boolean =
        childId.equals(treeId, ignoreCase = true) ||
            childId.startsWith("$treeId/", ignoreCase = true) ||
            (treeId.endsWith(':') &&
                childId.startsWith(treeId, ignoreCase = true))
    fun isPathForm(id: String): Boolean = ':' in id

    val outputAuthority = authority(outputUri)
    val treeAuthority = authority(treeUri)
    if (outputAuthority.isEmpty() || treeAuthority.isEmpty()) {
        return outputUri == treeUri
    }
    if (!outputAuthority.equals(treeAuthority, ignoreCase = true)) {
        return false
    }
    val treeId = segment(treeUri, "/tree/") ?: return outputUri == treeUri
    val childTreeId = segment(outputUri, "/tree/")
    val childDocId = segment(outputUri, "/document/")

    // Trecho /tree/ do filho igual/descendente da árvore prova a
    // filiação mesmo com docId opaco (provedor opaco).
    if (childTreeId != null && isUnder(childTreeId, treeId)) return true
    if (childDocId != null && isUnder(childDocId, treeId)) return true

    // Não provou filiação. Só é "não é filho" quando dá para PROVAR:
    if (childTreeId != null && childDocId == null) return false
    if (childDocId != null && isPathForm(childDocId) &&
        isPathForm(treeId)
    ) {
        // Ambos `<volume>:<caminho>` e a comparação acima falhou:
        // pasta vizinha (Filmes2) ou outro volume, provado.
        return false
    }
    if (childTreeId != null && !isPathForm(childTreeId) &&
        !isPathForm(treeId)
    ) {
        // Filho ancorado em outra árvore opaca: o grant dela é que
        // sustenta esta URI, não o da árvore comparada.
        return false
    }
    // Resto é dúvida na mesma autoridade (docId opaco sem trecho
    // /tree/, formas de id misturadas, URI sem marcadores): não
    // liberar o grant.
    return true
}

private val LOG_LINE_REGEX by lazy { Regex("""^\[([0-9]+)\][ \t]?(.*)$""") }

/** Log do motor com hora legível em vez de epoch cru `[1734...]`. */
fun formatLogText(logText: String): String =
    logText.lineSequence().joinToString("\n") { line ->
        val match = LOG_LINE_REGEX.matchEntire(line.trim())
        val ts = match?.groupValues?.get(1)?.toLongOrNull()
        if (match == null || ts == null || ts <= 0) {
            line
        } else {
            val time = java.text.DateFormat.getTimeInstance(
                java.text.DateFormat.MEDIUM, Locale.getDefault()
            ).format(java.util.Date(ts))
            "$time  ${match.groupValues[2]}"
        }
    }

/**
 * Porta de URL http: 1–65535. Numérica fora da faixa
 * (`http://ok.com:99999`) não é link utilizável — o motor recusaria
 * na conexão; rejeitar aqui deixa a extração achar um link válido
 * depois da candidata quebrada.
 */
private fun isValidHttpPort(port: String): Boolean {
    if (port.isEmpty() || !port.all { it.isDigit() }) return false
    // Zeros à esquerda são porta válida (`:000080` = 80): o teto de
    // 5 dígitos é sobre o valor sem os zeros, não sobre o texto.
    val significant = port.trimStart('0')
    return significant.isNotEmpty() && significant.length <= 5 &&
        (significant.toIntOrNull() ?: 0) in 1..65535
}

/**
 * Literal IPv6 dentro dos colchetes: grupos hex de 1–4 dígitos,
 * no máximo um `::`, cauda IPv4 opcional (`::ffff:192.168.0.1`),
 * zone id `%25eth0` opcional. `[1]` (sem `:`) não é IPv6.
 */
private fun isValidIpv6Literal(text: String): Boolean {
    if (':' !in text) return false
    var addr = text
    val zoneIdx = text.indexOf('%')
    if (zoneIdx >= 0) {
        val zone = text.substring(zoneIdx)
        if (!zone.startsWith("%25") || zone.length <= 3 ||
            !zone.substring(3).all { it.isLetterOrDigit() || it in "-._~" }
        ) {
            return false
        }
        addr = text.substring(0, zoneIdx)
        if (':' !in addr) return false
    }
    fun groupCount(groups: List<String>, ipv4AllowedAtEnd: Boolean): Int? {
        var count = 0
        for ((i, group) in groups.withIndex()) {
            if (group.isEmpty()) return null
            if ('.' in group) {
                if (!ipv4AllowedAtEnd || i != groups.lastIndex) return null
                val parts = group.split('.')
                if (parts.size != 4 || parts.any {
                        it.isEmpty() || it.length > 3 ||
                            !it.all { c -> c.isDigit() } ||
                            (it.toIntOrNull() ?: 256) > 255
                    }
                ) {
                    return null
                }
                count += 2
            } else {
                if (group.length > 4 ||
                    !group.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
                ) {
                    return null
                }
                count += 1
            }
        }
        return count
    }
    val halves = addr.split("::")
    return when (halves.size) {
        1 -> {
            // Sem compressão: exatamente 8 grupos (IPv4 final vale 2).
            groupCount(addr.split(':'), ipv4AllowedAtEnd = true) == 8
        }
        2 -> {
            val left = if (halves[0].isEmpty()) {
                emptyList()
            } else {
                halves[0].split(':')
            }
            val right = if (halves[1].isEmpty()) {
                emptyList()
            } else {
                halves[1].split(':')
            }
            // IPv4 só como último grupo do endereço inteiro: à
            // esquerda do `::` ele nunca é o último (`[1.2.3.4::]`
            // era aceito — o `::` põe zeros DEPOIS do IPv4).
            val leftCount = groupCount(left, ipv4AllowedAtEnd = false)
            val rightCount = groupCount(right, ipv4AllowedAtEnd = true)
            leftCount != null && rightCount != null &&
                // `::` representa pelo menos um grupo de zeros.
                leftCount + rightCount <= 7
        }
        else -> false
    }
}

/**
 * Host de URL http bem-formado: `[userinfo@]host[:porta]` com porta
 * 1–65535, ou literal IPv6 válido entre colchetes. Rejeita host
 * vazio, userinfo vazio (`http://@ok.com`, `http://:pass@ok.com`),
 * `@` sobrando, porta vazia/não-numérica/fora da faixa e `:` sobrando
 * (segundo esquema aninhado `http://https://x` cai aqui: host
 * `https`, porta vazia). Declarado: rótulo vazio (`ok..com`) e
 * underscore (`ok_com`) passam — validar DNS aqui duplicaria o
 * resolvedor; o motor falha honesto na conexão e o erro aparece.
 */
private fun isValidHttpHost(authority: String): Boolean {
    if (authority.isEmpty()) return false
    if (authority.count { it == '@' } > 1) return false
    val userinfo = authority.substringBefore('@', "")
    if ('@' in authority &&
        (userinfo.isEmpty() || userinfo.substringBefore(':').isEmpty())
    ) {
        return false
    }
    val hostPort = authority.substringAfterLast('@')
    if (hostPort.isEmpty()) return false
    if (hostPort.startsWith("[")) {
        val close = hostPort.indexOf(']')
        if (close <= 1) return false
        if (!isValidIpv6Literal(hostPort.substring(1, close))) return false
        val rest = hostPort.substring(close + 1)
        return rest.isEmpty() ||
            (rest.startsWith(":") && isValidHttpPort(rest.substring(1)))
    }
    if ('[' in hostPort || ']' in hostPort) return false
    val colon = hostPort.indexOf(':')
    if (colon < 0) return true
    if (colon == 0 || colon != hostPort.lastIndexOf(':')) return false
    return isValidHttpPort(hostPort.substring(colon + 1))
}

/**
 * Primeira URL http/https de um texto compartilhado/colado, sem a
 * pontuação que costuma fechar a frase (`(veja https://x/a).`).
 * Esquema em qualquer caixa.
 */
fun extractHttpUrl(text: String?): String? {
    if (text.isNullOrBlank()) return null
    val lower = text.lowercase(Locale.ROOT)
    var searchFrom = 0
    while (searchFrom < text.length) {
        val start = listOf("https://", "http://")
            .mapNotNull { scheme ->
                lower.indexOf(scheme, searchFrom).takeIf { it >= 0 }
            }
            .minOrNull() ?: return null
        val end = text.indexOfAny(
            charArrayOf(' ', '\n', '\t', '\r'), start
        )
        var url = (if (end < 0) {
            text.substring(start)
        } else {
            text.substring(start, end)
        }).trim()
        // Fecha parênteses/colchetes só quando não há abertura dentro
        // da URL.
        while (url.isNotEmpty() && url.last() in ".,;:!?\"')]}") {
            val last = url.last()
            val opener = when (last) {
                ')' -> '('
                ']' -> '['
                '}' -> '{'
                else -> null
            }
            if (opener != null && url.count { it == opener } >=
                url.count { it == last }
            ) {
                break
            }
            url = url.dropLast(1)
        }
        // Válida = host presente e bem-formado depois do esquema
        // (http://a vale; o teto antigo de >8 chars rejeitava host de
        // 1 letra). Porta, se houver, é numérica — `http://https://x`
        // tem host "https:" (porta vazia/segundo esquema aninhado) e
        // é bogus, não link. Candidata inválida (http:// solto,
        // http:///caminho) não encerra a busca: um link válido depois
        // dela ainda é achado — exceto o aninhado, que é descartado
        // inteiro para não "resgatar" o esquema de dentro dele.
        val host = url.substringAfter("://")
            .substringBefore('/').substringBefore('?')
            .substringBefore('#')
        if (isValidHttpHost(host)) return url
        searchFrom = if ("://" in url.substringAfter("://")) {
            start + url.length
        } else {
            start + "http://".length
        }
    }
    return null
}

/**
 * Fração 0..1 da barra, ou null quando o total é desconhecido e o download
 * ainda não concluiu (barra indeterminada em vez de um 0% mentiroso).
 */
fun progressFraction(downloadedBytes: Long, totalBytes: Long, status: String): Float? = when {
    status == "COMPLETED" -> 1f
    totalBytes > 0 -> (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
    else -> null
}

/** Percentual curto e estável: "0%", "42,5%", "100%". */
fun formatPercent(percent: Float): String {
    val safe = if (percent.isNaN()) 0f else percent.coerceIn(0f, 100f)
    return when {
        safe >= 99.95f -> "100%"
        safe < 0.05f -> "0%"
        else -> {
            String.format(Locale.getDefault(), "%.1f%%", safe)
        }
    }
}

/**
 * Espera antes da próxima tentativa de retomada por Wi-Fi após
 * [failedAttempts] falhas seguidas (fd SAF revogado etc.), ou null
 * quando desiste: backoff dobrando de 10 s até o teto de 5 min e
 * teto de 20 tentativas (~75 min no total). Sem isto, uma falha
 * permanente retentava a cada 10 s para sempre, segurando o lock de
 * pausa/cancelamento manual e logando sem parar (rodada 4).
 * Desistir deixa o download PAUSED para o usuário retomar na mão —
 * nunca cancela nem apaga nada.
 */
fun wifiResumeRetryDelayMs(failedAttempts: Int): Long? {
    if (failedAttempts >= 20) return null
    val shift = (failedAttempts - 1).coerceIn(0, 5)
    return minOf(10_000L shl shift, 300_000L)
}
