package com.deividpapps.fluxdl.data

/**
 * Humanizador central de erros (PT-BR).
 *
 * Regra de ouro: texto cru de exceção/motor NUNCA chega à tela. A exceção
 * UniFFI carrega `Throwable.message = "msg=<texto>"` (o campo chama `msg`
 * porque `message` colide no Kotlin gerado) e foi isso que vazou no
 * snackbar "msg=download não encontrado". Aqui todo erro vira frase
 * humana com próximo passo, sem `msg=`, sem nome de classe, sem caminho
 * absoluto e sem URL/token.
 */
enum class UserAction {
    GENERIC, PAUSE, RESUME, RETRY, CANCEL, DELETE, UPDATE_URL,
    ADD, PROBE, OPEN_FILE, FILTER, SETTINGS, BACKUP
}

// Fronteira de palavra é lookaround ASCII explícito
// (?<![A-Za-z0-9_]) / (?![A-Za-z0-9_]): a fronteira do ICU é
// Unicode e a da JVM é ASCII — a mesma palavra acentuada casava
// diferente nos dois motores. Lookbehind fixo de 1 classe é
// suportado igual nos dois (trava em RegexIcuAuditTest).
// Regex preguiçosas: compilam uma vez no primeiro uso e nunca
// envenenam o <clinit> (regex inválido no ICU do Android já
// derrubou pause/detalhe de download comum — QA 23/12).
private val WAIT_REGEX by lazy { Regex("""aguardando ([0-9]+)s para tentar de novo""") }
private val HTTP_CODE_REGEX by lazy { Regex("""(?<![A-Za-z0-9_])http[/ ]?([0-9]{3})(?![A-Za-z0-9_])""") }
// Só erro HTTP de verdade (4xx/5xx): "código 123" de outro contexto
// não é resposta de servidor e não pode virar "servidor respondeu (123)".
private val STATUS_CODE_REGEX by lazy {
    Regex("""(?<![A-Za-z0-9_])(?:status|código|codigo)[: ]+([45][0-9]{2})(?![A-Za-z0-9_])""")
}
private val DOTTED_NAME_REGEX by lazy { Regex("""(?<![A-Za-z0-9_])[a-z]+(\.[a-z]+){2,}(?![A-Za-z0-9_])""") }
private val SNAKE_CASE_REGEX by lazy { Regex("""^[A-Za-z]+(_[A-Za-z]+)+""") }
private val LONG_ALNUM_REGEX by lazy { Regex("""[A-Za-z0-9]{16,}""") }
private val WORD_REGEX by lazy { Regex("""[a-zà-ÿ]+""") }
private val LONG_DIGITS_REGEX by lazy { Regex("""[0-9]{4,}""") }
private val IPV4_REGEX by lazy { Regex("""(?<![A-Za-z0-9_])[0-9]{1,3}(\.[0-9]{1,3}){3}(?![A-Za-z0-9_])""") }
// Host (exemplo.com, sub.exemplo.com.br) e arquivo (relatorio.pdf):
// palavra.palavra sem espaço nunca é frase humana.
private val HOST_OR_FILE_REGEX by lazy {
    Regex("""(?<![A-Za-z0-9_])[a-z0-9][a-z0-9-]*(\.[a-z0-9][a-z0-9-]*)+(?![A-Za-z0-9_])""")
}
private val SENSITIVE_WORD_REGEX by lazy { Regex(
    """(?<![A-Za-z0-9_])(senhas?|password|pin|código|codigo|verificação|verificacao|""" +
        """cpf|telefone|e-mail|email|segredos?|chaves?|""" +
        """cartão|cartao|cartões|cartoes|cookies?|""" +
        """autorização|autorizacao|authorization|sessão|sessao|sessões|sessoes|""" +
        """login|bearer)(?![A-Za-z0-9_])"""
) }
// Dado pessoal nomeado pelo dono: "nome/endereço/conta do usuário é…".
// "endereço" sozinho NÃO barra (mensagem própria: "endereço não
// permitido", "Confira o endereço") — só a frase com dono.
private val SENSITIVE_OWNER_REGEX by lazy { Regex(
    """(?<![A-Za-z0-9_])(nome|endereço|endereco|conta)[ \t\n\f\r]+(do|da|de)[ \t\n\f\r]+""" +
        """(usuário|usuario|usuária|usuaria|cliente|titular)(?![A-Za-z0-9_])"""
) }
// Mensagens próprias do store de filtros que contêm palavra/forma que o
// sanitize barraria em texto desconhecido ("usuário/senha", EasyList/hosts)
// ou números dinâmicos de 4+ dígitos (contagens). Só passam por template
// exato ancorado: qualquer dado a mais cai nas barreiras normais.
private val OWN_STORE_EXACT = setOf(
    "Link com usuário/senha não é aceito.",
    "Nenhuma regra suportada encontrada. Confira se o link " +
        "é de uma lista de filtros (EasyList/hosts)."
)
private val OWN_STORE_TEMPLATES by lazy { listOf(
    Regex(
        """^A lista nova tem muito menos regras que a salva """ +
            """\([0-9]+ contra [0-9]+\); a salva foi mantida\. """ +
            """Se a redução for intencional, remova a lista e """ +
            """instale de novo\.$"""
    ),
    Regex(
        """^O conteúdo baixado quase não tem regras suportadas """ +
            """\([0-9]+ em [0-9]+ linhas\); não parece uma lista de """ +
            """filtros de bloqueio\.$"""
    ),
    Regex(
        """^Download incompleto da lista \([0-9]+ de [0-9]+ bytes\); """ +
            """a lista salva foi mantida\.$"""
    )
 ) }

// Mensagens próprias do HLS (parser/motor): contagem de segmentos de
// 4+ dígitos e "Mb/s" cairiam nas barreiras genéricas. Só passam por
// template ancorado exato; qualquer dado a mais cai no fallback.
private val OWN_HLS_TEMPLATES by lazy { listOf(
    Regex(
        """^Vídeo HLS em partes: segmento [0-9]+ de [0-9]+""" +
            """( • [A-Za-zÀ-ÿ0-9×.,+ /-]{1,40}){1,4}$"""
    ),
    Regex(
        """^Esta playlist HLS está num formato que o FluxDL não """ +
            """consegue baixar \([^()]{1,80}\)\. Tente outro link """ +
            """ou outra qualidade\.$"""
    ),
    Regex(
        """^O servidor recusou um pedaço do vídeo \([0-9]{3}\)\. O link """ +
            """pode ter expirado ou exigir login; exclua este item e """ +
            """baixe de novo pela página\.$"""
    ),
    Regex(
        """^Um pedaço do vídeo não existe mais no servidor \([0-9]{3}\)\. """ +
            """Exclua este item e baixe de novo pela página\.$"""
    ),
    Regex(
        """^O servidor falhou ao entregar um pedaço do vídeo \([0-9]{3}\)\. """ +
            """Toque em tentar de novo em instantes\.$"""
    ),
    Regex(
        """^O servidor respondeu com erro \([0-9]{3}\) num pedaço do """ +
            """vídeo\. Toque em tentar de novo\.$"""
    ),
    Regex(
        """^Pausado porque o proxy foi ligado nas Configurações e o """ +
            """vídeo HLS ainda não baixa pelo proxy, para não vazar """ +
            """fora dele\. Desligue o proxy e retome\.$"""
    )
 ) }

// Mensagens próprias do HLS com "chave" (palavra sensível genérica)
// ou longas: só passam exatas, qualquer dado a mais cai no fallback.
private val OWN_HLS_EXACT = setOf(
    "A chave deste vídeo HLS veio num tamanho que o FluxDL não " +
        "reconhece. Tente outra qualidade.",
    "A chave deste vídeo HLS se perdeu. Toque em tentar de novo " +
        "para buscar os pedaços que faltam.",
    "Um pedaço deste vídeo não abriu com a chave da playlist. " +
        "Toque em tentar de novo; se repetir, pegue um link novo " +
        "na página.",
    "Esta playlist HLS troca de chave vezes demais para baixar " +
        "com segurança.",
    "Nesta qualidade o áudio vem separado do vídeo e o FluxDL " +
        "ainda não junta as duas trilhas. Escolha outra qualidade.",
    "Um pedaço deste vídeo veio inválido e foi descartado. Toque " +
        "em tentar de novo para baixá-lo de novo.",
    "A inicialização deste vídeo veio inválida e foi descartada. " +
        "Toque em tentar de novo para baixá-la de novo.",
    "O primeiro pedaço deste vídeo não parece vídeo (pode ser uma " +
        "página de erro do servidor). Ele foi descartado; toque em " +
        "tentar de novo e, se repetir, baixe de novo pela página.",
    "O primeiro pedaço deste vídeo não parece vídeo (pode ser uma " +
        "página de erro do servidor). Exclua este item e baixe de " +
        "novo pela página.",
    "Um pedaço do vídeo veio inválido (pode ser uma página de " +
        "erro do servidor) e foi descartado. Toque em tentar de " +
        "novo; se repetir, baixe de novo pela página."
)

private fun fallback(action: UserAction): String = when (action) {
    UserAction.PAUSE -> "Não foi possível pausar agora. Tente de novo."
    UserAction.RESUME -> "Não foi possível retomar agora. Tente de novo."
    UserAction.RETRY -> "Não foi possível tentar de novo agora. Tente em instantes."
    UserAction.CANCEL -> "Não foi possível cancelar agora. Tente de novo."
    UserAction.DELETE -> "Não foi possível excluir agora. Tente de novo em instantes."
    UserAction.UPDATE_URL -> "Não foi possível atualizar o link. Confira e tente de novo."
    UserAction.ADD -> "Não foi possível adicionar o download. Confira o link e tente de novo."
    UserAction.PROBE -> "Não foi possível falar com o servidor. Confira o link e tente de novo."
    UserAction.OPEN_FILE ->
        "Não foi possível abrir o arquivo. Ele pode ter sido movido ou apagado."
    UserAction.FILTER -> "Não foi possível concluir a ação na lista. Tente de novo."
    UserAction.SETTINGS -> "Não foi possível salvar agora. Tente de novo."
    UserAction.BACKUP ->
        "Não foi possível concluir o backup. Confira o arquivo e tente de novo."
    UserAction.GENERIC -> "Algo não deu certo. Tente de novo."
}

/** Extrai o texto real da exceção, inclusive o campo `msg` do UniFFI. */
private fun rawMessage(t: Throwable?): String? {
    if (t == null) return null
    // UniFFI: subclasses de EngineError têm propriedade `msg`; ler por
    // reflexão evita depender do nome da classe gerada aqui.
    val fromMsg = runCatching {
        t.javaClass.methods
            .firstOrNull { it.name == "getMsg" && it.parameterCount == 0 }
            ?.apply { isAccessible = true }
            ?.invoke(t) as? String
    }.getOrNull()
    if (!fromMsg.isNullOrBlank()) return fromMsg
    val message = t.message
    if (!message.isNullOrBlank()) return message
    return t.cause?.let { rawMessage(it) }
}

/** Código tipado da exceção UniFFI (`getCode`), se houver. */
fun errorCodeOf(t: Throwable?): String? {
    if (t == null) return null
    val code = runCatching {
        t.javaClass.methods
            .firstOrNull { it.name == "getCode" && it.parameterCount == 0 }
            ?.apply { isAccessible = true }
            ?.invoke(t) as? String
    }.getOrNull()
    return code?.takeIf { it.isNotBlank() } ?: t.cause?.let { errorCodeOf(it) }
}

fun humanizeError(t: Throwable?, action: UserAction = UserAction.GENERIC): String =
    humanizeCodedError(errorCodeOf(t), rawMessage(t), action)

/**
 * Erro com código tipado do motor: a categoria decide a frase, sem
 * classificar por substring. A mensagem só refina casos HTTP com
 * código numérico; texto antigo sem código cai no humanizador
 * completo (última defesa).
 */
fun humanizeCodedError(
    code: String?,
    raw: String?,
    action: UserAction = UserAction.GENERIC
): String = when (code) {
    "not_found" -> "Este download não existe mais. A lista foi atualizada."
    // Conflito com mensagem específica conhecida (já concluído,
    // pause antes, destino aguardando) usa a mensagem refinada;
    // a frase genérica só vale pro conflito sem detalhe útil.
    "conflict" -> if (raw.isNullOrBlank() ||
        raw.contains("sendo excluído") || raw.contains("encerrado")
    ) {
        "Este download está ocupado ou sendo excluído. Aguarde um instante e tente de novo."
    } else {
        humanizeEngineText(raw, action)
    }
    "invalid" -> humanizeEngineText(raw, action)
    "database" ->
        "Não foi possível acessar os dados do app agora. Feche e abra o FluxDL; se repetir, reinicie o aparelho."
    "http" -> humanizeEngineText(raw, action)
    "io" -> humanizeEngineText(raw, action)
    "failed" -> humanizeEngineText(raw, action)
    else -> humanizeEngineText(raw, action)
}

fun humanizeEngineText(raw: String?, action: UserAction = UserAction.GENERIC): String =
    humanizeEngineText(raw, action, depth = 0)

private fun humanizeEngineText(
    raw: String?,
    action: UserAction,
    depth: Int
): String {
    var text = raw?.trim().orEmpty()
    if (text.isEmpty()) return fallback(action)
    // Prefixo do UniFFI e wrappers comuns.
    text = text.removePrefix("msg=").trim()
    if (text.isEmpty()) return fallback(action)
    val lower = text.lowercase()

    // --- Casos conhecidos, com próximo passo ---
    if ("download não encontrado" in lower || "não existe mais" in lower) {
        return "Este download não existe mais. A lista foi atualizada."
    }
    if ("sendo excluído" in lower || "exclusão já em andamento" in lower) {
        return "Este download está sendo excluído. Aguarde um instante."
    }
    if ("ainda parando" in lower) {
        return "O download ainda está parando. Tente excluir de novo em instantes."
    }
    if ("url contém valor mascarado" in lower || "valor mascarado" in lower) {
        return "Esse link está mascarado (***). Cole o link completo."
    }
    if ("url longa demais" in lower) {
        return "Esse link é longo demais. Confira se colou o endereço certo."
    }
    if ("url inválida" in lower || "url invalida" in lower ||
        "invalid url" in lower
    ) {
        return "Link inválido. Use um endereço começando com http:// ou https://."
    }
    if ("sha-256 não confere" in lower || "sha256" in lower ||
        "checksum" in lower
    ) {
        return "O arquivo baixado não passou na conferência de integridade " +
            "(SHA-256). Tente baixar de novo."
    }
    if ("etag divergente" in lower || "versão" in lower && "mudou" in lower) {
        return "O arquivo mudou no servidor durante o download. " +
            "Tente de novo para baixar a versão atual."
    }
    // Espera de retry do snapshot: mantém o tempo, humaniza o motivo.
    // O motivo só é recursado se vier separado por ";" ANTES da espera;
    // sem ";" (ex.: só "aguardando 5s para tentar de novo") recursar o
    // texto inteiro casaria a espera de novo para sempre. Sem motivo
    // separado, o sufixo de espera é removido e só o tempo é exibido.
    // A guarda de profundidade é a segunda trava da recursão.
    val waitMatch = WAIT_REGEX.find(lower)
    if (waitMatch != null) {
        val secs = waitMatch.groupValues[1]
        val semi = text.lastIndexOf(';', waitMatch.range.first)
        if (semi > 0 && depth < 2) {
            val reason = humanizeEngineText(
                text.substring(0, semi).trim(), action, depth + 1
            )
            return "$reason Tentando de novo em ${secs}s."
        }
        return "Tentando de novo em ${secs}s."
    }
    val httpCode = HTTP_CODE_REGEX.find(lower)
        ?.groupValues?.get(1)?.toIntOrNull()
        ?: STATUS_CODE_REGEX.find(lower)?.groupValues?.get(1)?.toIntOrNull()
    if (httpCode != null) {
        return when (httpCode) {
            401, 403 ->
                "O servidor recusou o acesso ($httpCode). O link pode ter " +
                    "expirado ou exigir login; abra a página e pegue um link novo."
            404, 410 ->
                "O servidor respondeu que o arquivo não existe mais " +
                    "($httpCode). Confira se o link ainda vale."
            408 ->
                "O servidor demorou demais para responder (408). " +
                    "Tente de novo em instantes."
            416 ->
                "O servidor não aceitou retomar deste ponto (416). " +
                    "Tente de novo; se repetir, baixe do zero."
            429 ->
                "O servidor pediu para esperar (429). " +
                    "O FluxDL tenta de novo sozinho; aguarde um pouco."
            in 500..599 ->
                "O servidor falhou ($httpCode). " +
                    "Tente de novo em alguns minutos."
            else ->
                "O servidor respondeu com erro ($httpCode). " +
                    "Confira o link e tente de novo."
        }
    }
    if ("timed out" in lower || "timeout" in lower ||
        "tempo esgotado" in lower || "deadline" in lower
    ) {
        return if ("lista" in lower) {
            "Tempo esgotado ao baixar a lista; a salva foi mantida. " +
                "Tente atualizar de novo."
        } else {
            "O servidor demorou demais para responder. " +
                "Confira sua conexão e tente de novo."
        }
    }
    if ("certificate" in lower || "certificado" in lower ||
        "ssl" in lower || "tls" in lower
    ) {
        return "A conexão segura com o servidor falhou. " +
            "Confira a data/hora do aparelho e tente de novo."
    }
    if ("unknownhost" in lower || "no address associated" in lower ||
        "unable to resolve host" in lower || "name or service not known" in lower
    ) {
        return "Não foi possível encontrar o servidor. " +
            "Confira sua internet e o endereço do link."
    }
    if ("rede:" in lower || "error sending request" in lower ||
        "failed to connect" in lower || "connection refused" in lower ||
        "connection reset" in lower || "network is unreachable" in lower ||
        "broken pipe" in lower || "não foi possível conectar" in lower ||
        "falha de rede" in lower
    ) {
        return "Sem conexão com o servidor. " +
            "Confira sua internet e tente de novo."
    }
    if ("sqlite" in lower || "banco de dados" in lower ||
        "database" in lower
    ) {
        return "Não foi possível acessar os dados do app. " +
            "Feche e abra o FluxDL; se continuar, reinicie o aparelho."
    }
    if ("no space" in lower || "espaço insuficiente" in lower ||
        "espaço livre insuficiente" in lower ||
        "sem espaço" in lower || "storage full" in lower ||
        "disco cheio" in lower
    ) {
        return "Sem espaço livre no aparelho. Libere espaço e tente de novo."
    }
    // Pausa HLS por proxy ligado: mensagem própria exata passa antes
    // do caso genérico de proxy abaixo.
    if (text in OWN_HLS_EXACT) return text
    if (OWN_HLS_TEMPLATES.any { it.matches(text) }) return text
    if ("proxy" in lower) {
        return "Falha no proxy configurado. " +
            "Confira Configurações → Rede ou desligue o proxy."
    }
    if ("permiss" in lower || "permission denied" in lower ||
        "destino indisponível" in lower || "destino indisponivel" in lower ||
        "não foi possível gravar" in lower || "saf" in lower
    ) {
        return "Não consegui gravar na pasta escolhida. " +
            "Confira a pasta em Configurações → Armazenamento."
    }
    if ("sha-256 inválido" in lower || "sha256 inválido" in lower) {
        return "O SHA-256 informado é inválido. " +
            "Confira os 64 caracteres hexadecimais ou deixe o campo vazio."
    }
    if ("cabeçalho inválido" in lower || "headers demais" in lower ||
        "valor longo demais" in lower || "valor inválido em" in lower
    ) {
        return "Um cabeçalho personalizado é inválido. " +
            "Confira o formato Nome: valor, um por linha."
    }
    if ("muitos redirecionamentos" in lower ||
        "redirect inválido" in lower
    ) {
        return "O servidor redirecionou demais ou para um endereço inválido. " +
            "Pegue um link novo na página e tente de novo."
    }
    if ("progresso mínimo" in lower || "segmentos incompletos" in lower ||
        "segmento interrompido" in lower
    ) {
        return "O servidor entregou o arquivo em pedaços pequenos demais " +
            "e o download foi interrompido. Tente de novo em instantes."
    }
    if ("arquivo mudou no servidor" in lower ||
        "remoto mudou" in lower
    ) {
        return "O arquivo mudou no servidor. " +
            "Tente de novo para baixar a versão atual."
    }
    if ("motor rust indisponível" in lower || "motor indisponível" in lower) {
        return "O motor de downloads não iniciou neste aparelho. " +
            "Feche e abra o FluxDL."
    }

    // --- Texto já humano e seguro passa (ex.: mensagens PT-BR do store) ---
    val cleaned = sanitize(text)
    if (cleaned != null) return cleaned
    return fallback(action)
}

/**
 * Devolve o texto só se ele já for frase humana segura; senão null.
 * Barra: URL, caminho, token/chave, nome de classe, código técnico.
 */
private fun sanitize(text: String): String? {
    // Mensagem própria conhecida passa pelo template exato (mesmo
    // longa); o resto enfrenta todas as barreiras abaixo.
    if (text in OWN_HLS_EXACT) return text
    if (text.length > 180) return null
    if (text in OWN_STORE_EXACT) return text
    if (OWN_STORE_TEMPLATES.any { it.matches(text) }) return text
    if (OWN_HLS_TEMPLATES.any { it.matches(text) }) return text
    val lower = text.lowercase()
    // Dado pessoal/segredo em PT-BR também vaza: "senha do usuário é…",
    // "código de verificação 123456", e-mail, CPF, telefone, PIN,
    // segredo/chave/cartão/cookie/autorização/sessão/login/bearer e
    // "nome/endereço/conta do usuário é…".
    if ('@' in text) return null
    if (SENSITIVE_WORD_REGEX.containsMatchIn(lower)) return null
    if (SENSITIVE_OWNER_REGEX.containsMatchIn(lower)) return null
    // Sequência de 4+ dígitos é código/PIN/telefone/documento, não frase
    // (contagens próprias passam só pelos templates acima).
    if (LONG_DIGITS_REGEX.containsMatchIn(text)) return null
    // IP, host e nome de arquivo (palavra.ext) são dado, não frase.
    if (IPV4_REGEX.containsMatchIn(text)) return null
    if (HOST_OR_FILE_REGEX.containsMatchIn(lower)) return null
    val forbidden = listOf(
        "http://", "https://", "content://", "file://", "/storage/",
        "/data/", "/sdcard/", "token", "cookie:", "authorization",
        "exception", "error:", "msg=", "java.", "kotlin.", "android.",
        "com.deividpapps", "errno", "os error", "panic", "unwrap",
        "nullpointer", "illegalstate", "illegalargument"
    )
    if (forbidden.any { it in lower }) return null
    // Caminho absoluto ou nome de classe solto.
    if (text.startsWith("/")) return null
    if (DOTTED_NAME_REGEX.containsMatchIn(lower)) return null
    // Frase humana tem espaço e não é código (snake_case/CamelCase puro).
    if (!text.contains(' ')) return null
    if (SNAKE_CASE_REGEX.containsMatchIn(text)) return null
    // Inglês técnico comum que escapou dos padrões acima.
    val englishTech = listOf(
        "failed", "failure", "unable", "invalid argument", "not found",
        "permission", "connection", "request", "response", "stream"
    )
    if (englishTech.any { it in lower }) return null
    // Desconhecido só passa se for claramente PT-BR e sem cara de dado:
    // "=" (sig=..., chave=valor), "/" (caminho relativo tipo
    // Download/arquivo) e sequência alfanumérica longa (hex/assinatura/
    // token) barram sempre — "invalid signature <hex>" e "error
    // following redirect" caem no fallback da ação.
    if ('=' in text || '/' in text) return null
    // Sequência longa só é dado se tiver dígito ou mistura de caixas
    // (hex/base64/token); palavra PT-BR longa pura ("Redirecionamentos",
    // 17 letras, mensagem própria do store) é frase, não segredo.
    val longToken = LONG_ALNUM_REGEX.findAll(text).any { m ->
        m.value.any { it.isDigit() } ||
            // Maiúscula só na 1ª letra é início de frase, não token.
            (m.value.drop(1).any { it.isUpperCase() } &&
                m.value.any { it.isLowerCase() })
    }
    if (longToken) return null
    val hasAccent = text.any { it in "áàâãéêíóôõúçÁÀÂÃÉÊÍÓÔÕÚÇ" }
    val ptStopwords = setOf(
        "não", "nao", "foi", "possível", "possivel", "de", "da", "do",
        "das", "dos", "para", "com", "sem", "uma", "um", "que", "ao",
        "em", "no", "na", "nos", "nas", "por", "pelo", "pela", "tente",
        "agora", "lista", "arquivo", "servidor", "download", "excluir",
        "pausar", "retomar", "cancelar", "adicionar", "salvar", "abrir",
        "remova", "liberar", "espaço", "espaco", "limite", "atingido"
    )
    val words = WORD_REGEX.findAll(lower)
        .map { it.value }.toSet()
    if (!hasAccent && words.none { it in ptStopwords }) return null
    return text
}

/** Resumo honesto de ação em lote: sucesso, falha e primeiro motivo. */
fun batchSummary(
    verbPast: String,
    success: Int,
    failures: List<String>
): String? {
    if (success == 0 && failures.isEmpty()) return null
    if (failures.isEmpty()) {
        return if (success == 1) "1 download $verbPast."
        else "$success downloads ${verbPast}s."
    }
    val first = failures.first()
    return if (success == 0) {
        if (failures.size == 1) first
        else "Nenhum download foi $verbPast (${failures.size} falhas). $first"
    } else {
        "$success de ${success + failures.size} downloads ${verbPast}s. " +
            "${failures.size} ${if (failures.size == 1) "falhou" else "falharam"}: $first"
    }
}
