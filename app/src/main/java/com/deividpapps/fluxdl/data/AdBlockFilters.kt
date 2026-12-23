package com.deividpapps.fluxdl.data

import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale

// Classe explícita: \s é Unicode no ICU e ASCII na JVM.
private val WHITESPACE_REGEX by lazy { Regex("[ \\t\\n\\f\\r\u00A0]+") }

/**
 * Filtros do bloqueador de anúncios: parser puro (JVM, sem android.*) de um
 * subconjunto honesto do formato EasyList/Adblock e snapshot imutável de
 * consulta pro caminho quente do WebView.
 *
 * Suportado:
 * - comentários `!` (inclui `! Title:`) e cabeçalho `[Adblock Plus]`;
 * - `||dominio^` e `||dominio/caminho` (prefixo literal de caminho);
 * - exceções `@@||dominio^` / `@@||dominio/caminho` / `@@dominio`;
 * - opções `$third-party` / `$first-party` (e negações `~`), sozinhas;
 * - domínio simples (`dominio`, `*.dominio`) e formato hosts
 *   (`0.0.0.0 dominio`, `127.0.0.1 dominio`).
 *
 * NÃO suportado (contado como ignorado e mostrado na tela, nunca fingido):
 * regras cosméticas (`##`, `#@#`, `#?#`, `#$#`), regex, `|url` ancorada,
 * opções `$` além de third/first-party (ex.: `$domain=`, `$important`,
 * `$script`), curingas no meio do caminho e regras só de caminho.
 */

const val AD_FILTER_MAX_BYTES: Int = 10 * 1024 * 1024
const val AD_FILTER_MAX_SUPPORTED_RULES: Int = 250_000
const val AD_FILTER_MAX_LINE_CHARS: Int = 4_096
const val AD_FILTER_MAX_LISTS: Int = 20
const val AD_FILTER_MAX_TOTAL_BYTES: Long = 50L * 1024 * 1024

/**
 * Teto AGREGADO de regras suportadas parseadas (todas as listas
 * instaladas somadas; o snapshot ativo respeita o mesmo teto). Sem
 * ele, 20 listas x 250 mil regras = 5 milhões de strings parseadas em
 * memória. Ao exceder: instalar/atualizar é recusado com o número na
 * mensagem (cache bom fica), lista já salva além do teto não carrega
 * (erro no card dela) e o snapshot trunca contando o excedente pra
 * tela mostrar — nunca estoura memória nem finge que protege tudo.
 * 400 mil cobre EasyList + EasyPrivacy + annoyance com folga.
 */
const val AD_FILTER_MAX_TOTAL_RULES: Int = 400_000
const val AD_FILTER_STALE_MS: Long = 7L * 24 * 60 * 60 * 1000

/**
 * Sufixos públicos conhecidos (aproximação de PSL sem lista gigante):
 * regra `||co.uk^` ou `||github.io^` bloquearia todos os sites sob o
 * sufixo, então o domínio da regra nunca pode ser o próprio sufixo —
 * `||example.co.uk^` e `||user.github.io^` continuam válidos. Também
 * serve ao domínio registrável do mesmo-site no navegador.
 */
val KNOWN_PUBLIC_SUFFIXES: Set<String> = setOf(
    // Segundo nível geográfico comum.
    "co.uk", "org.uk", "ac.uk", "gov.uk", "me.uk",
    "com.br", "net.br", "org.br", "gov.br", "edu.br",
    "com.au", "net.au", "org.au", "co.jp", "or.jp", "co.kr", "or.kr",
    "com.mx", "com.ar", "com.co", "com.pe", "com.ve", "com.cl",
    "co.in", "com.tr", "com.cn", "com.tw", "com.hk", "com.sg",
    "co.nz", "co.za", "com.pl", "com.ua", "co.il", "com.eg",
    "com.ng", "com.pk", "com.bd", "com.vn", "com.ph", "com.my",
    "co.id", "co.th", "com.sa", "com.ae", "com.qa", "com.kw",
    // Hospedagem compartilhada: cada subdomínio é um site de outra pessoa.
    "github.io", "gitlab.io", "bitbucket.io", "netlify.app",
    "vercel.app", "herokuapp.com", "appspot.com", "blogspot.com",
    "wordpress.com", "tumblr.com", "s3.amazonaws.com",
    "azurewebsites.net", "cloudfront.net", "firebaseapp.com",
    "web.app", "pages.dev", "workers.dev", "glitch.me", "repl.co",
    "surge.sh", "onrender.com", "fly.dev", "deno.dev"
)

/** Escopo de uma regra em relação à página que fez a requisição. */
enum class FilterScope { ALL, THIRD_PARTY, FIRST_PARTY }

/** Metadados de uma lista instalada (persistidos; o texto fica em arquivo). */
data class FilterListInfo(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean = true,
    val updatedAtMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val blockRuleCount: Int = 0,
    val exceptionRuleCount: Int = 0,
    val ignoredRuleCount: Int = 0,
    val cosmeticRuleCount: Int = 0,
    val lastError: String? = null
) {
    val supportedRuleCount: Int get() = blockRuleCount + exceptionRuleCount
}

/** Resultado do parse de uma lista: regras por escopo + contagens honestas. */
data class ParsedFilterList(
    val title: String?,
    val blockDomains: Map<FilterScope, Set<String>>,
    val exceptionDomains: Map<FilterScope, Set<String>>,
    val blockPaths: Map<FilterScope, Map<String, List<String>>>,
    val exceptionPaths: Map<FilterScope, Map<String, List<String>>>,
    val cosmeticRuleCount: Int,
    val unsupportedRuleCount: Int,
    val duplicateRuleCount: Int
) {
    val blockRuleCount: Int
        get() = blockDomains.values.sumOf { it.size } +
            blockPaths.values.sumOf { paths -> paths.values.sumOf { it.size } }
    val exceptionRuleCount: Int
        get() = exceptionDomains.values.sumOf { it.size } +
            exceptionPaths.values.sumOf { paths -> paths.values.sumOf { it.size } }
    val supportedRuleCount: Int get() = blockRuleCount + exceptionRuleCount
    val ignoredRuleCount: Int
        get() = cosmeticRuleCount + unsupportedRuleCount
}

/** Domínios embutidos (anúncio/tracker + popunder) como uma lista só. */
val BUILTIN_FILTER_DOMAINS: Set<String> =
    BROWSER_AD_TRACKER_DOMAINS + BROWSER_POPUNDER_TRACKER_DOMAINS

/**
 * Snapshot imutável consultado por sub-requisição: conjuntos pré-compilados,
 * consulta subindo os rótulos do host (O(níveis)), sem IO, sem lock e sem
 * varrer lista nenhuma. Trocar de snapshot é uma escrita volátil no store.
 */
class AdBlockSnapshot(
    val enabled: Boolean,
    private val blockDomains: Map<FilterScope, Set<String>>,
    private val exceptionDomains: Map<FilterScope, Set<String>>,
    private val blockPaths: Map<FilterScope, Map<String, List<String>>>,
    private val exceptionPaths: Map<FilterScope, Map<String, List<String>>>,
    /** Listas que compõem este snapshot (embutida conta 1); 0 desligado. */
    val activeListCount: Int = 0,
    /**
     * Regras ativas que ficaram FORA deste snapshot pelo teto agregado
     * ([AD_FILTER_MAX_TOTAL_RULES]). >0 a tela de filtros mostra: o
     * bloqueio está parcial e o usuário decide o que remover/desativar.
     */
    val truncatedRuleCount: Int = 0
) {
    /** Regras de bloqueio ativas neste snapshot (pra tela de filtros). */
    val activeBlockRuleCount: Int =
        if (!enabled) 0 else blockDomains.values.sumOf { it.size } +
            blockPaths.values.sumOf { paths -> paths.values.sumOf { it.size } }

    /**
     * True se [host]/[path] deve ser bloqueado vindo de uma página em
     * [pageHost] (null = sem página, ex.: primeira navegação). Exceção
     * vence bloqueio e o geral desligado não bloqueia nada aqui —
     * popunder conhecido no frame principal e fora do sniff é proteção
     * de navegação separada e continua valendo mesmo desligado.
     *
     * Host essencial (download/CDN/desafio) protege o host exato e os
     * subdomínios contra regra AMPLA (no domínio essencial ou acima:
     * `||cloudflare.com^` não derruba o CDN/desafio), mas NÃO anula
     * regra explícita mais específica que o domínio essencial
     * (`||ads.cloudflare.com^` de lista instalada bloqueia esse
     * subdomínio). Antes o pai essencial anulava qualquer regra do
     * usuário em subdomínio de anúncio. Host exato essencial
     * (accounts.google.com etc.) continua intocável mesmo com regra
     * explícita nele: é o login/download em si, declarado na tela.
     *
     * Caminho quente: uma única subida pelos rótulos do host conferindo
     * nunca-bloquear, exceções e bloqueios dos dois escopos aplicáveis
     * (ALL + third/first-party), sem lista de escopos nem subidas
     * repetidas. Bloqueio achado num nível só decide no fim da subida,
     * porque exceção num domínio pai ainda vence — exceto ao cruzar o
     * domínio essencial, onde o bloqueio mais específico já achado
     * decide na hora (regra no nível essencial ou acima não conta).
     */
    fun shouldBlock(host: String?, path: String, pageHost: String?): Boolean {
        if (!enabled) return false
        val h = host?.trim()?.lowercase(Locale.ROOT)?.trimEnd('.')
            ?.takeIf { it.isNotEmpty() } ?: return false
        if (h in BROWSER_NEVER_BLOCK_EXACT_HOSTS) return false
        val page = pageHost?.trim()?.lowercase(Locale.ROOT)?.trimEnd('.')
            ?.takeIf { it.isNotEmpty() }
        // Sem página, só regras ALL; com página, ALL + o escopo do caso.
        val extraScope = when {
            page == null -> null
            isSameSiteNormalizedHost(h, page) -> FilterScope.FIRST_PARTY
            else -> FilterScope.THIRD_PARTY
        }
        val cleanPath = path.ifEmpty { "/" }
        var blockFound = false
        var candidate = h
        while (true) {
            // Domínio essencial: só o bloqueio JÁ achado em nível mais
            // específico (subdomínio explícito) vence a proteção; o
            // nível essencial em si ainda não foi conferido como regra
            // de bloqueio, então regra ampla nele/acima nunca derruba o
            // essencial. Exceção NO nível essencial ainda vence o
            // bloqueio específico (@@ explícito do usuário manda).
            if (candidate in BROWSER_NEVER_BLOCK_DOMAINS) {
                val excepted =
                    domainRuleMatches(candidate, exceptionDomains, extraScope) ||
                        pathRuleMatches(
                            candidate, cleanPath, exceptionPaths, extraScope
                        )
                return blockFound && !excepted
            }
            if (domainRuleMatches(candidate, exceptionDomains, extraScope) ||
                pathRuleMatches(candidate, cleanPath, exceptionPaths, extraScope)
            ) {
                return false
            }
            if (!blockFound &&
                (domainRuleMatches(candidate, blockDomains, extraScope) ||
                    pathRuleMatches(candidate, cleanPath, blockPaths, extraScope))
            ) {
                blockFound = true
            }
            val dot = candidate.indexOf('.')
            if (dot < 0) break
            candidate = candidate.substring(dot + 1)
            if (candidate.isEmpty()) break
        }
        return blockFound
    }

    private fun domainRuleMatches(
        candidate: String,
        rules: Map<FilterScope, Set<String>>,
        extraScope: FilterScope?
    ): Boolean =
        rules[FilterScope.ALL]?.contains(candidate) == true ||
            (extraScope != null && rules[extraScope]?.contains(candidate) == true)

    private fun pathRuleMatches(
        candidate: String,
        path: String,
        rules: Map<FilterScope, Map<String, List<String>>>,
        extraScope: FilterScope?
    ): Boolean {
        rules[FilterScope.ALL]?.get(candidate)?.let { prefixes ->
            if (prefixes.any { path.startsWith(it) }) return true
        }
        if (extraScope != null) {
            rules[extraScope]?.get(candidate)?.let { prefixes ->
                if (prefixes.any { path.startsWith(it) }) return true
            }
        }
        return false
    }

    companion object {
        // Singletons: o padrão das funções puras do navegador é avaliado
        // por sub-requisição; snapshot novo a cada chamada era alocação
        // pura no caminho quente.
        private val BUILTIN_ONLY = AdBlockSnapshot(
            enabled = true,
            blockDomains = mapOf(FilterScope.ALL to BUILTIN_FILTER_DOMAINS),
            exceptionDomains = emptyMap(),
            blockPaths = emptyMap(),
            exceptionPaths = emptyMap(),
            activeListCount = 1
        )
        private val DISABLED = AdBlockSnapshot(
            enabled = false,
            blockDomains = emptyMap(),
            exceptionDomains = emptyMap(),
            blockPaths = emptyMap(),
            exceptionPaths = emptyMap(),
            activeListCount = 0
        )
        private val EMPTY_ENABLED = AdBlockSnapshot(
            enabled = true,
            blockDomains = emptyMap(),
            exceptionDomains = emptyMap(),
            blockPaths = emptyMap(),
            exceptionPaths = emptyMap(),
            activeListCount = 0
        )

        /** Só a lista embutida (estado inicial e padrão das funções puras). */
        fun builtinOnly(enabled: Boolean = true): AdBlockSnapshot =
            if (enabled) BUILTIN_ONLY else DISABLED

        /** Geral desligado: nenhuma regra, estatística zero. */
        fun disabled(): AdBlockSnapshot = DISABLED

        /** Ligado, mas sem embutida nem lista ativa: nada bloqueia. */
        fun emptyEnabled(): AdBlockSnapshot = EMPTY_ENABLED
    }
}

/**
 * Monta o snapshot ativo: geral liga/desliga tudo, embutida entra só se
 * ativada e cada lista instalada ativada soma suas regras. Conjuntos novos
 * a cada rebuild — snapshot publicado nunca é mutado depois.
 */
fun buildAdBlockSnapshot(
    enabled: Boolean,
    builtinEnabled: Boolean,
    activeLists: List<ParsedFilterList>,
    maxTotalRules: Int = AD_FILTER_MAX_TOTAL_RULES
): AdBlockSnapshot {
    // Desligado não monta conjunto nenhum: estatística zero e rebuild
    // barato; religar reconstrói do parse em memória.
    if (!enabled) return AdBlockSnapshot.disabled()
    if (!builtinEnabled && activeLists.isEmpty()) {
        return AdBlockSnapshot.emptyEnabled()
    }
    if (builtinEnabled && activeLists.isEmpty()) {
        return AdBlockSnapshot.builtinOnly()
    }
    val blockDomains = mutableMapOf<FilterScope, MutableSet<String>>()
    val exceptionDomains = mutableMapOf<FilterScope, MutableSet<String>>()
    val blockPaths =
        mutableMapOf<FilterScope, MutableMap<String, MutableSet<String>>>()
    val exceptionPaths =
        mutableMapOf<FilterScope, MutableMap<String, MutableSet<String>>>()

    // Teto agregado do snapshot: embutida entra inteira (é pequena e é
    // a proteção mínima), listas instaladas somam até o teto na ordem
    // recebida (determinística: ordem das listas, ordem do arquivo) e
    // o excedente é CONTADO pra tela mostrar bloqueio parcial — nunca
    // truncamento silencioso. Regra duplicada entre listas não consome
    // orçamento nem conta como truncada.
    var budget = maxTotalRules
    var truncated = 0

    fun addDomains(
        target: MutableMap<FilterScope, MutableSet<String>>,
        source: Map<FilterScope, Set<String>>
    ) {
        for ((scope, domains) in source) {
            val set = target.getOrPut(scope) { mutableSetOf() }
            for (domain in domains) {
                when {
                    domain in set -> Unit
                    budget > 0 -> { set.add(domain); budget-- }
                    else -> truncated++
                }
            }
        }
    }

    fun addPaths(
        target: MutableMap<String, MutableSet<String>>,
        source: Map<String, List<String>>
    ) {
        for ((domain, prefixes) in source) {
            val set = target.getOrPut(domain) { mutableSetOf() }
            for (prefix in prefixes) {
                when {
                    prefix in set -> Unit
                    budget > 0 -> { set.add(prefix); budget-- }
                    else -> truncated++
                }
            }
        }
    }

    if (builtinEnabled) {
        val builtin = BUILTIN_FILTER_DOMAINS
        blockDomains.getOrPut(FilterScope.ALL) { mutableSetOf() }
            .addAll(builtin)
        budget -= builtin.size
    }
    for (list in activeLists) {
        addDomains(blockDomains, list.blockDomains)
        addDomains(exceptionDomains, list.exceptionDomains)
        for ((scope, paths) in list.blockPaths) {
            addPaths(blockPaths.getOrPut(scope) { mutableMapOf() }, paths)
        }
        for ((scope, paths) in list.exceptionPaths) {
            addPaths(exceptionPaths.getOrPut(scope) { mutableMapOf() }, paths)
        }
    }

    fun freezeDomains(
        source: Map<FilterScope, MutableSet<String>>
    ): Map<FilterScope, Set<String>> =
        source.mapValues { (_, domains) -> domains.toSet() }

    fun freezePaths(
        source: Map<FilterScope, MutableMap<String, MutableSet<String>>>
    ): Map<FilterScope, Map<String, List<String>>> =
        source.mapValues { (_, byDomain) ->
            byDomain.mapValues { (_, prefixes) -> prefixes.toList() }
        }

    return AdBlockSnapshot(
        enabled = enabled,
        blockDomains = freezeDomains(blockDomains),
        exceptionDomains = freezeDomains(exceptionDomains),
        blockPaths = freezePaths(blockPaths),
        exceptionPaths = freezePaths(exceptionPaths),
        activeListCount = activeLists.size + if (builtinEnabled) 1 else 0,
        truncatedRuleCount = truncated
    )
}

/** Domínio válido pra regra: rótulos ASCII, sem curinga, com ponto ou localhost. */
fun normalizeFilterDomain(raw: String): String? {
    var domain = raw.trim().lowercase(Locale.ROOT).trimEnd('.')
    if (domain.startsWith("*.")) domain = domain.substring(2)
    if (domain.isEmpty() || domain.length > 253) return null
    if (domain == "localhost") return domain
    if (!domain.contains('.')) return null
    // Sufixo público sozinho bloquearia todos os sites sob ele
    // (||co.uk^, ||github.io^); subdomínio registrável continua válido.
    if (domain in KNOWN_PUBLIC_SUFFIXES) return null
    // IP literal não é domínio de filtro (hosts usa 0.0.0.0 como destino,
    // nunca como regra; bloquear IP por lista é outro desenho).
    if (domain.all { it.isDigit() || it == '.' }) return null
    for (label in domain.split('.')) {
        if (label.isEmpty() || label.length > 63) return null
        if (label.first() == '-' || label.last() == '-') return null
        if (!label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' }) {
            return null
        }
    }
    return domain
}

/** Escopo das opções `$...`: null = opção não suportada (regra ignorada). */
private fun scopeFromOptions(options: String?): FilterScope? {
    if (options == null) return FilterScope.ALL
    val parts = options.split(',').map { it.trim().lowercase(Locale.ROOT) }
        .filter { it.isNotEmpty() }
    if (parts.isEmpty()) return null
    var scope: FilterScope? = null
    for (part in parts) {
        val partScope = when (part) {
            "third-party", "~first-party" -> FilterScope.THIRD_PARTY
            "first-party", "~third-party" -> FilterScope.FIRST_PARTY
            else -> return null
        }
        if (scope != null && scope != partScope) return null
        scope = partScope
    }
    return scope
}

private sealed interface ParsedRule {
    data class Domain(
        val exception: Boolean,
        val scope: FilterScope,
        val domain: String
    ) : ParsedRule

    data class Path(
        val exception: Boolean,
        val scope: FilterScope,
        val domain: String,
        val prefix: String
    ) : ParsedRule

    data object Cosmetic : ParsedRule
    data object Unsupported : ParsedRule
    data object Ignored : ParsedRule // comentário, cabeçalho, linha vazia
}

/** Uma linha de lista -> regra suportada, cosmética, não suportada ou nada. */
private fun parseFilterLine(rawLine: String): ParsedRule {
    val line = rawLine.trim()
    if (line.isEmpty()) return ParsedRule.Ignored
    if (line.startsWith("!")) return ParsedRule.Ignored
    if (line.startsWith("[") && line.endsWith("]")) return ParsedRule.Ignored
    // Cosmética (##, #@#, #?#, #$#, #%#): esconder elemento da página não é
    // bloqueio de requisição; contamos e ignoramos, sem fingir suporte.
    if (line.contains("##") || line.contains("#@#") ||
        line.contains("#?#") || line.contains("#$#") || line.contains("#%#")
    ) {
        return ParsedRule.Cosmetic
    }

    var rest = line
    var exception = false
    if (rest.startsWith("@@")) {
        exception = true
        rest = rest.substring(2)
    }

    // Opções $... no fim (fora de caminho com $ literal é raro; o subset
    // trata o primeiro $ como separador, como o formato manda).
    var options: String? = null
    val dollar = rest.indexOf('$')
    if (dollar >= 0) {
        options = rest.substring(dollar + 1)
        rest = rest.substring(0, dollar)
    }
    val scope = scopeFromOptions(options) ?: return ParsedRule.Unsupported

    if (rest.startsWith("||")) {
        val body = rest.substring(2)
        // Fim da parte de domínio: ^, / ou fim da linha. Porta (:8080) e
        // curinga no meio não são suportados (seria bloquear mais largo
        // do que a regra pede).
        val domainEnd = body.indexOfFirst { it == '^' || it == '/' }
            .let { if (it < 0) body.length else it }
        val domainPart = body.substring(0, domainEnd)
        if (domainPart.contains(':') || domainPart.contains('*') &&
            !domainPart.startsWith("*.")
        ) {
            return ParsedRule.Unsupported
        }
        val domain = normalizeFilterDomain(domainPart)
            ?: return ParsedRule.Unsupported
        val tail = body.substring(domainEnd)
        return when {
            tail.isEmpty() || tail == "^" ->
                ParsedRule.Domain(exception, scope, domain)
            tail.startsWith("/") -> {
                // Prefixo literal até * ou ^; ?/# e curinga no meio ficam
                // de fora (query não entra no match de caminho).
                val prefix = tail.substringBefore('*').substringBefore('^')
                if (prefix.length < 2 || prefix.contains('?') ||
                    prefix.contains('#') || prefix.contains(' ') ||
                    tail.removePrefix(prefix).let {
                        it.isNotEmpty() && it != "*" && it != "^" && it != "*^"
                    }
                ) {
                    ParsedRule.Unsupported
                } else {
                    ParsedRule.Path(exception, scope, domain, prefix)
                }
            }
            else -> ParsedRule.Unsupported
        }
    }

    // Regex /.../ e âncora de URL |http://...: fora do subset.
    if (rest.startsWith("/") || rest.startsWith("|")) {
        return ParsedRule.Unsupported
    }

    if (!exception) {
        // Formato hosts: 0.0.0.0 dominio [dominio...] [# comentário]
        val tokens = rest.substringBefore('#').trim()
            .split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
        if (tokens.size >= 2 &&
            (tokens[0] == "0.0.0.0" || tokens[0] == "127.0.0.1" ||
                tokens[0] == "::1" || tokens[0] == "::")
        ) {
            // Uma linha hosts pode ter vários domínios; o parser de lista
            // trata o primeiro aqui e os demais viram regras irmãs via
            // expansão em parseFilterList (ver hostsDomainsOf).
            val domain = normalizeFilterDomain(tokens[1])
            return if (domain != null && scope == FilterScope.ALL) {
                ParsedRule.Domain(false, scope, domain)
            } else {
                ParsedRule.Unsupported
            }
        }
    }

    // Domínio simples (com ou sem @@): nada de caminho/espaço/curinga solto.
    if (rest.contains('/') || rest.contains(' ') || rest.contains('^')) {
        return ParsedRule.Unsupported
    }
    val domain = normalizeFilterDomain(rest) ?: return ParsedRule.Unsupported
    return ParsedRule.Domain(exception, scope, domain)
}

/** Domínios extras de uma linha hosts (além do primeiro), se houver. */
private fun extraHostsDomains(rawLine: String): List<String> {
    val line = rawLine.trim()
    if (line.startsWith("!") || line.startsWith("@@") || line.contains('$')) {
        return emptyList()
    }
    val tokens = line.substringBefore('#').trim()
        .split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
    if (tokens.size < 3) return emptyList()
    if (tokens[0] !in setOf("0.0.0.0", "127.0.0.1", "::1", "::")) {
        return emptyList()
    }
    return tokens.drop(2).mapNotNull { normalizeFilterDomain(it) }
}

/**
 * Parseia o texto inteiro de uma lista. Sem regex sobre o conteúdo (só
 * varredura linear por linha), com teto de regras suportadas: acima do
 * teto, o excedente conta como não suportado em vez de estourar memória.
 */
fun parseFilterList(text: String): ParsedFilterList {
    var title: String? = null
    var cosmetic = 0
    var unsupported = 0
    var duplicates = 0
    val blockDomains = mutableMapOf<FilterScope, MutableSet<String>>()
    val exceptionDomains = mutableMapOf<FilterScope, MutableSet<String>>()
    val blockPaths =
        mutableMapOf<FilterScope, MutableMap<String, MutableSet<String>>>()
    val exceptionPaths =
        mutableMapOf<FilterScope, MutableMap<String, MutableSet<String>>>()

    // Contador mantido à mão: somar os mapas a cada regra seria O(n²)
    // numa lista de dezenas de milhares de domínios.
    var supportedSoFar = 0

    fun addDomain(exception: Boolean, scope: FilterScope, domain: String) {
        val target = if (exception) exceptionDomains else blockDomains
        val set = target.getOrPut(scope) { mutableSetOf() }
        when {
            domain in set -> duplicates++
            supportedSoFar >= AD_FILTER_MAX_SUPPORTED_RULES -> unsupported++
            else -> { set.add(domain); supportedSoFar++ }
        }
    }

    fun addPath(
        exception: Boolean,
        scope: FilterScope,
        domain: String,
        prefix: String
    ) {
        val target = if (exception) exceptionPaths else blockPaths
        val set = target.getOrPut(scope) { mutableMapOf() }
            .getOrPut(domain) { mutableSetOf() }
        when {
            prefix in set -> duplicates++
            supportedSoFar >= AD_FILTER_MAX_SUPPORTED_RULES -> unsupported++
            else -> { set.add(prefix); supportedSoFar++ }
        }
    }

    // BOM UTF-8 no início não pode quebrar o título nem a primeira regra.
    for (rawLine in text.removePrefix("\uFEFF").lineSequence()) {
        if (rawLine.length > AD_FILTER_MAX_LINE_CHARS) {
            unsupported++
            continue
        }
        val line = rawLine.trim()
        if (title == null && line.startsWith("!")) {
            val comment = line.removePrefix("!").trim()
            if (comment.startsWith("Title:", ignoreCase = true)) {
                title = comment.substringAfter(':').trim()
                    .take(120).ifBlank { null }
            }
            continue
        }
        when (val rule = parseFilterLine(rawLine)) {
            is ParsedRule.Domain -> {
                addDomain(rule.exception, rule.scope, rule.domain)
                for (extra in extraHostsDomains(rawLine)) {
                    addDomain(false, FilterScope.ALL, extra)
                }
            }
            is ParsedRule.Path ->
                addPath(rule.exception, rule.scope, rule.domain, rule.prefix)
            ParsedRule.Cosmetic -> cosmetic++
            ParsedRule.Unsupported -> unsupported++
            ParsedRule.Ignored -> Unit
        }
    }

    fun freezeDomains(
        source: Map<FilterScope, MutableSet<String>>
    ): Map<FilterScope, Set<String>> =
        source.mapValues { (_, domains) -> domains.toSet() }

    fun freezePaths(
        source: Map<FilterScope, MutableMap<String, MutableSet<String>>>
    ): Map<FilterScope, Map<String, List<String>>> =
        source.mapValues { (_, byDomain) ->
            byDomain.mapValues { (_, prefixes) -> prefixes.toList() }
        }

    return ParsedFilterList(
        title = title,
        blockDomains = freezeDomains(blockDomains),
        exceptionDomains = freezeDomains(exceptionDomains),
        blockPaths = freezePaths(blockPaths),
        exceptionPaths = freezePaths(exceptionPaths),
        cosmeticRuleCount = cosmetic,
        unsupportedRuleCount = unsupported,
        duplicateRuleCount = duplicates
    )
}

/**
 * Valida e normaliza a URL de uma lista. HTTPS sempre; HTTP só com
 * [allowHttp] (confirmação explícita na tela, porque lista em HTTP pode
 * ser trocada no caminho). Sem credencial embutida, sem fragmento, host
 * obrigatório — file/content/javascript nunca chegam ao download.
 */
fun validateFilterListUrl(raw: String, allowHttp: Boolean): Result<String> {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) {
        return Result.failure(IllegalArgumentException("Informe o link da lista."))
    }
    if (trimmed.any { it.isWhitespace() }) {
        return Result.failure(
            IllegalArgumentException("O link não pode ter espaços.")
        )
    }
    val uri = try {
        URI(trimmed)
    } catch (_: Exception) {
        return Result.failure(IllegalArgumentException("Link inválido."))
    }
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    if (scheme != "https" && !(allowHttp && scheme == "http")) {
        return Result.failure(
            IllegalArgumentException(
                if (scheme == "http") {
                    "Link HTTP precisa de confirmação."
                } else {
                    "Use um link HTTPS de lista de filtros."
                }
            )
        )
    }
    if (uri.userInfo != null) {
        return Result.failure(
            IllegalArgumentException("Link com usuário/senha não é aceito.")
        )
    }
    val host = uri.host?.lowercase(Locale.ROOT)
    // Host de lista pode ser domínio, localhost ou IP literal (público ou
    // da rede local, se foi o usuário quem colou). Sufixo público sozinho
    // e host com caractere inválido não passam.
    if (host.isNullOrBlank() ||
        (normalizeFilterDomain(host) == null && host != "localhost" &&
            !isIpLiteralHost(host))
    ) {
        return Result.failure(
            IllegalArgumentException(
                "Link sem host válido. Confira o endereço " +
                    "(domínio com ponto, localhost ou IP)."
            )
        )
    }
    // Normalização manual com rawPath/rawQuery: o construtor URI de
    // várias partes recodifica '%' e quebraria caminho/query já
    // percent-encoded (my%20list.txt viraria my%2520list.txt).
    val hostPart = if (host.contains(':')) "[$host]" else host
    val portPart = if (uri.port >= 0) ":${uri.port}" else ""
    val pathPart = uri.rawPath?.ifEmpty { "/" } ?: "/"
    val queryPart = uri.rawQuery?.let { "?$it" }.orEmpty()
    return Result.success("$scheme://$hostPart$portPart$pathPart$queryPart")
}

/** Host da URL já validada (minúsculas, sem colchetes), ou null. */
fun filterListUrlHost(url: String): String? = try {
    URI(url.trim()).host?.lowercase(Locale.ROOT)
} catch (_: Exception) {
    null
}

/** True se [host] é IP literal IPv4 válido ou IPv6 (sem colchetes). */
fun isIpLiteralHost(host: String): Boolean {
    val h = host.trim().trim('[', ']').lowercase(Locale.ROOT)
    if (h.contains(':')) {
        // IPv6: hexadecimais, ':' e '.' (mapeado); validação fina é do
        // parser URI/conexão, aqui só separa de nome de domínio.
        return h.length >= 2 && h.all {
            it in '0'..'9' || it in 'a'..'f' || it == ':' || it == '.'
        } && h.count { it == ':' } >= 2
    }
    val parts = h.split('.')
    if (parts.size != 4) return false
    return parts.all { part ->
        part.isNotEmpty() && part.length <= 3 &&
            part.all { it.isDigit() } &&
            (part.length == 1 || part.first() != '0') &&
            part.toInt() in 0..255
    }
}

/**
 * True se [host] é local/privado: localhost, mDNS `.local`, loopback,
 * rede privada, link-local ou reservado. Redirect de lista pública pra
 * cá é barrado no download (servidor público não manda o app bater na
 * rede do usuário); lista local colada pelo usuário continua permitida.
 */
fun isLocalOrPrivateFilterHost(host: String?): Boolean {
    val h = host?.trim()?.lowercase(Locale.ROOT)?.trimEnd('.')
        ?.trim('[', ']') ?: return false
    if (h.isEmpty()) return false
    if (h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local")) {
        return true
    }
    if (h.contains(':')) {
        // IPv4 mapeado em IPv6 (::ffff:192.168.0.1) julga pelo IPv4.
        val mapped = h.substringAfterLast(':')
        if (mapped.contains('.')) return isLocalOrPrivateFilterHost(mapped)
        // Loopback/unspecified em qualquer forma expandida ou comprimida.
        val segments = h.split(':').filter { it.isNotEmpty() }
            .map { it.toIntOrNull(16) ?: return false }
        if (segments.all { it == 0 }) return true
        if ((h.startsWith("::") || segments.size == 8) &&
            segments.isNotEmpty() &&
            segments.dropLast(1).all { it == 0 } && segments.last() == 1
        ) {
            return true
        }
        // Link-local fe80::/10 e ULA fc00::/7 pelo primeiro segmento.
        val firstValue = h.substringBefore(':').toIntOrNull(16)
            ?: return false
        return firstValue in 0xfe80..0xfebf || firstValue in 0xfc00..0xfdff
    }
    if (!isIpLiteralHost(h)) return false
    val octets = h.split('.').map { it.toInt() }
    val (a, b) = octets[0] to octets[1]
    return a == 0 || a == 10 || a == 127 ||
        (a == 172 && b in 16..31) ||
        (a == 192 && b == 168) ||
        (a == 169 && b == 254) ||
        (a == 100 && b in 64..127)
}

/**
 * Redirect pra host local/privado só é permitido se o salto ATUAL já
 * é local (lista da rede do usuário redirecionando dentro dela).
 * Julgar só pela URL inicial abriria a porta: local -> público ->
 * local faria o servidor público mandar o app bater na rede do
 * usuário. Cada salto é julgado pelo host de onde ele parte.
 */
fun filterRedirectToLocalAllowed(currentUrl: String, nextUrl: String): Boolean =
    !isLocalOrPrivateFilterHost(filterListUrlHost(nextUrl)) ||
        isLocalOrPrivateFilterHost(filterListUrlHost(currentUrl))

/**
 * O download pede `Accept-Encoding: identity` e não descompacta
 * manualmente. Servidor que ignora e manda gzip/deflate/br recebe
 * erro claro em vez de "conteúdo binário" genérico — e o corpo
 * compactado nunca é tratado como texto da lista.
 */
fun filterContentEncodingError(contentEncoding: String?): String? {
    val encoding = contentEncoding?.trim()?.lowercase(Locale.ROOT)
    if (encoding.isNullOrEmpty() || encoding == "identity") return null
    return "O servidor enviou a lista compactada ($encoding), " +
        "formato não suportado; a lista salva foi mantida. " +
        "Use o link da lista em texto puro."
}

/** True se a URL (já validada) é HTTP sem criptografia. */
fun isPlainHttpFilterUrl(raw: String): Boolean =
    raw.trim().startsWith("http://", ignoreCase = true)

/** Nome amigável a partir da URL quando a lista não traz `! Title:`. */
fun fallbackFilterListName(url: String): String {
    val uri = try {
        URI(url)
    } catch (_: Exception) {
        return "Lista de filtros"
    }
    val file = uri.path?.substringAfterLast('/')?.substringBefore('.')
        ?.replace('-', ' ')?.replace('_', ' ')?.trim().orEmpty()
    val host = uri.host.orEmpty()
    return when {
        file.isNotBlank() && file.length >= 3 ->
            file.replaceFirstChar { it.titlecase(Locale.ROOT) }
        host.isNotBlank() -> host
        else -> "Lista de filtros"
    }.take(80)
}

/**
 * Teto agregado na instalação/atualização: [otherListsRules] é a soma
 * das regras parseadas das OUTRAS listas instaladas (a que está sendo
 * substituída não conta duas vezes). O teto conta TODAS as listas
 * instaladas, ativadas ou não (o parse desativado também ocupa
 * memória): desativar não libera teto de instalação, só remover —
 * a mensagem diz exatamente isso. Exceder recusa com os números, o
 * cache bom fica; nunca instala truncando escondido. Null = dentro.
 */
/**
 * Regras das OUTRAS listas pro teto de instalação: por lista, o maior
 * entre parse em memória e metadado salvo. Durante a carga inicial o
 * parse ainda não existe (contar só ele lia zero e instalava acima do
 * teto); metadado sozinho pode estar velho. O maior dos dois fecha a
 * janela sem subcontar — e quem instala ainda espera a carga terminar
 * (ver AdBlockFilterStore), isto é a rede de segurança.
 */
fun filterCapOtherRules(
    otherListIds: Collection<String>,
    parsedRuleCounts: Map<String, Int>,
    metadataRuleCounts: Map<String, Int>
): Int = otherListIds.sumOf { id ->
    maxOf(parsedRuleCounts[id] ?: 0, metadataRuleCounts[id] ?: 0)
}

fun filterTotalRulesError(otherListsRules: Int, newListRules: Int): String? {
    val total = otherListsRules + newListRules
    if (total <= AD_FILTER_MAX_TOTAL_RULES) return null
    return "Limite total de regras atingido: as listas instaladas " +
        "somariam $total regras (máximo $AD_FILTER_MAX_TOTAL_RULES). " +
        "Remova uma lista para instalar esta; a salva foi mantida."
}

/** Lista vencida pra atualização automática ao abrir a tela (> 7 dias). */
fun isFilterListStale(info: FilterListInfo, nowMs: Long): Boolean =
    info.enabled && nowMs - info.updatedAtMs > AD_FILTER_STALE_MS

/**
 * Estado ativado após baixar uma lista: atualização (manual, em lote ou
 * automática) PRESERVA o que o usuário escolheu — atualizar lista
 * desativada nunca reativa sozinho. Só instalação/reinstalação explícita
 * na tela ativa, e lista nova nasce ativada.
 */
fun enabledAfterFilterListDownload(
    existingEnabled: Boolean?,
    explicitInstall: Boolean
): Boolean = when {
    explicitInstall -> true
    existingEnabled != null -> existingEnabled
    else -> true
}

/**
 * Integridade da resposta do download da lista: só HTTP 200 inteiro
 * substitui cache bom. 206 (parcial), 204 e afins são erro, e corpo
 * com tamanho diferente do Content-Length declarado é truncado/excesso
 * — nunca vira arquivo definitivo. [downloadedBytes] null confere só o
 * status (antes de ler o corpo); declarado -1 é chunked, sem promessa.
 * Devolve a mensagem de erro, ou null se íntegro.
 */
fun filterDownloadIntegrityError(
    statusCode: Int,
    declaredLength: Long,
    downloadedBytes: Int?
): String? {
    if (statusCode != 200) {
        return if (statusCode == 206) {
            "O servidor respondeu conteúdo parcial (HTTP 206); " +
                "a lista salva foi mantida."
        } else {
            "O servidor respondeu HTTP $statusCode ao baixar a lista."
        }
    }
    if (downloadedBytes != null && declaredLength >= 0 &&
        declaredLength != downloadedBytes.toLong()
    ) {
        return "Download incompleto da lista " +
            "($downloadedBytes de $declaredLength bytes); " +
            "a lista salva foi mantida."
    }
    return null
}

/** Linhas com conteúdo de regra (fora comentário/cabeçalho/vazia). */
fun meaningfulFilterLineCount(text: String): Int =
    text.removePrefix("\uFEFF").lineSequence().count { raw ->
        val line = raw.trim()
        line.isNotEmpty() && !line.startsWith("!") &&
            !(line.startsWith("[") && line.endsWith("]"))
    }

/**
 * Piso de sanidade do conteúdo baixado, antes de substituir o cache:
 * - queda drástica de regras numa atualização (servidor trocou a lista
 *   por página de erro/manutenção com algumas linhas parseáveis) é
 *   erro e mantém o cache; quem quiser mesmo assim remove e instala.
 * - conteúdo com muitas linhas e quase nenhuma regra suportada não é
 *   lista de bloqueio de requisição (HTML disfarçado, lista só
 *   cosmética) e não entra fingindo que protege.
 * Devolve a mensagem de erro, ou null se são.
 */
fun filterListSanityError(
    existingSupportedRules: Int,
    newSupportedRules: Int,
    meaningfulLines: Int
): String? {
    if (existingSupportedRules >= 100 &&
        newSupportedRules < existingSupportedRules / 2
    ) {
        return "A lista nova tem muito menos regras que a salva " +
            "($newSupportedRules contra $existingSupportedRules); " +
            "a salva foi mantida. Se a redução for intencional, " +
            "remova a lista e instale de novo."
    }
    if (meaningfulLines >= 100 && newSupportedRules * 20 < meaningfulLines) {
        return "O conteúdo baixado quase não tem regras suportadas " +
            "($newSupportedRules em $meaningfulLines linhas); " +
            "não parece uma lista de filtros de bloqueio."
    }
    return null
}

/**
 * Decodifica o texto baixado: BOM UTF-8 é removido, binário/zip não
 * vira "lista" por acidente e página HTML de erro/login com HTTP 200
 * é rejeitada pelos marcadores no início do conteúdo.
 */
fun decodeFilterListText(bytes: ByteArray): Result<String> {
    if (bytes.any { it == 0.toByte() }) {
        return Result.failure(
            IllegalStateException(
                "O conteúdo baixado não é uma lista de texto."
            )
        )
    }
    val decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
    val text = decoder.decode(ByteBuffer.wrap(bytes)).toString()
        .removePrefix("\uFEFF")
    val replacements = text.count { it == '�' }
    if (text.isNotEmpty() && replacements > text.length / 100 + 8) {
        return Result.failure(
            IllegalStateException(
                "O conteúdo baixado não parece texto UTF-8 válido."
            )
        )
    }
    // Marcadores HTML em qualquer ponto do começo (comentário/script
    // antes do <html> não disfarça página de erro de lista).
    val head = text.take(4096).lowercase(Locale.ROOT)
    if ("<!doctype" in head || "<html" in head || "<head" in head ||
        "<body" in head || "<title" in head
    ) {
        return Result.failure(
            IllegalStateException(
                "O link retornou uma página web, não uma lista de filtros."
            )
        )
    }
    return Result.success(text)
}
