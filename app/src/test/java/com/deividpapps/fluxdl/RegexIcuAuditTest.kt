package com.deividpapps.fluxdl

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Trava do crash de 23/12 (Edge 30 Fusion, SDK 34): o regex
 * `\{\$([A-Za-z0-9_-]+)}` é válido na JVM (testes verdes) e
 * inválido no ICU do Android (`}` solto), e por ser `val` de topo
 * envenenou o `<clinit>` de HlsPlaylistKt — pause e detalhe de
 * download HTTP comum morriam com ExceptionInInitializerError.
 *
 * Este teste varre o fonte de `app/src/main` e reprova:
 * 1. construtos válidos na JVM e inválidos/diferentes no ICU
 *    (`}`/`]` literais sem escape, possessivos inclusive
 *    `{n,m}+`, lookbehind variável, grupo nomeado/atômico,
 *    `\Q..\E`, `\p{...}`, `\h/\v/\R`, interseção `&&`, classe
 *    aninhada/POSIX, flag inline qualquer (`(?i)`, `(?U)`,
 *    `(?iU)`, `(?i-U)`) e as classes com
 *    semântica Unicode divergente `\d \D \w \W \s \S \b \B` —
 *    ICU é Unicode, JVM é ASCII; use classe explícita, ex.
 *    `[0-9]`, `[ \t\n\f\r]` ou lookaround ASCII
 *    `(?<![A-Za-z0-9_])`, único lookbehind permitido por ser
 *    fixo de 1 classe e igual nos dois motores);
 * 2. padrão não-literal (`Regex(variável)`, `"x" + variável`,
 *    template `${}` e `$identificador` em string normal ou
 *    raw — o runtime interpola e o padrão real escaparia da
 *    trava) e evasões de nome (import-as de
 *    Regex/Pattern/toRegex, import de `Pattern.compile`,
 *    backtick, typealias, `::Regex`): não auditável, proibido
 *    — o padrão mora literal (concatenação de literais pode)
 *    no ponto de uso, via `Regex(...)`, `"...".toRegex()` ou
 *    `Pattern.compile(...)` com esses nomes exatos.
 *    Comentário entre nome/ponto/parênteses é espaço (Kotlin
 *    válido): a extração apaga comentários antes de procurar,
 *    então `Regex /*c*/ ("\\d")` não fica invisível.
 *    Opção/flag como 2º argumento também é proibida, qualquer
 *    uma: `RegexOption.IGNORE_CASE` dobra Unicode no ICU
 *    (ſ casa com s) e ASCII na JVM, `Pattern.
 *    UNICODE_CHARACTER_CLASS` só existe na JVM, CANON_EQ e
 *    COMMENTS divergem — caixa se escreve com classe ASCII
 *    explícita (`[Hh][Tt]...`), nunca com opção;
 * 3. Regex eager em propriedade (topo, `internal`/`private`,
 *    indentado em object/companion/class/enum, inicializador
 *    multilinha), em argumento de entrada de enum, em default
 *    de construtor e em bloco `init`: regex de propriedade é
 *    sempre `by lazy`, para nunca envenenar
 *    `<clinit>`/construtor. Local em função, getter e
 *    propriedade-lambda não são eager;
 * 4. `isSegmentDownloadId`/`isHlsDownloadId`/`isDashDownloadId`
 *    fora de UnifiedDownloads.kt (pause/detalhe de qualquer
 *    download não podem inicializar parser HLS/DASH).
 */
class RegexIcuAuditTest {

    private fun mainSourceRoot(): File {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            val app = File(dir, "app/src/main/java")
            if (app.isDirectory) return app
            val module = File(dir, "src/main/java")
            if (module.isDirectory) return module
            dir = dir.parentFile
        }
        fail("app/src/main/java não encontrado a partir de user.dir")
        error("inalcançável")
    }

    private fun kotlinFiles(): List<File> =
        mainSourceRoot().walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .toList()

    /**
     * Máscara de strings/comentários: true onde o caractere é
     * código de verdade. Sem isso, JS embutido e comentários
     * geram falso positivo de `val`/`Regex(`.
     */
    private fun codeMask(source: String): BooleanArray {
        val mask = BooleanArray(source.length) { true }
        var i = 0
        fun blank(from: Int, to: Int) {
            for (j in from until minOf(to, source.length)) {
                if (source[j] != '\n') mask[j] = false
            }
        }
        while (i < source.length) {
            when {
                source.startsWith("//", i) -> {
                    val end = source.indexOf('\n', i)
                        .let { if (it < 0) source.length else it }
                    blank(i, end); i = end
                }
                source.startsWith("/*", i) -> {
                    var depth = 1
                    var j = i + 2
                    while (j < source.length && depth > 0) {
                        when {
                            source.startsWith("/*", j) -> { depth++; j += 2 }
                            source.startsWith("*/", j) -> { depth--; j += 2 }
                            else -> j++
                        }
                    }
                    blank(i, j); i = j
                }
                source.startsWith("\"\"\"", i) -> {
                    val end = source.indexOf("\"\"\"", i + 3)
                        .let { if (it < 0) source.length else it + 3 }
                    blank(i, end); i = end
                }
                source[i] == '"' -> {
                    var j = i + 1
                    while (j < source.length && source[j] != '"') {
                        if (source[j] == '\\') j++
                        j++
                    }
                    blank(i, minOf(j + 1, source.length)); i = j + 1
                }
                source[i] == '\'' -> {
                    var j = i + 1
                    while (j < source.length && source[j] != '\''
                        && source[j] != '\n'
                    ) {
                        if (source[j] == '\\') j++
                        j++
                    }
                    if (j < source.length && source[j] == '\'') {
                        blank(i, j + 1); i = j + 1
                    } else {
                        i++
                    }
                }
                else -> i++
            }
        }
        return mask
    }

    /**
     * Fonte com comentários apagados (viram espaço, mesmo
     * comprimento, quebras preservadas) e strings intactas.
     * Comentário é espaço em Kotlin: `Regex /*c*/ ("\\d")`,
     * `Pattern /*c*/ . compile(...)` e `"x" /*c*/ .toRegex()`
     * são chamadas reais e não podem escapar da extração só
     * porque há comentário onde a trava esperava espaço.
     * `//` dentro de string (URL) não é comentário.
     */
    private fun blankComments(source: String): String {
        val out = source.toCharArray()
        fun blank(from: Int, to: Int) {
            for (j in from until minOf(to, source.length)) {
                if (source[j] != '\n') out[j] = ' '
            }
        }
        var i = 0
        while (i < source.length) {
            when {
                source.startsWith("//", i) -> {
                    val end = source.indexOf('\n', i)
                        .let { if (it < 0) source.length else it }
                    blank(i, end); i = end
                }
                source.startsWith("/*", i) -> {
                    var depth = 1
                    var j = i + 2
                    while (j < source.length && depth > 0) {
                        when {
                            source.startsWith("/*", j) -> { depth++; j += 2 }
                            source.startsWith("*/", j) -> { depth--; j += 2 }
                            else -> j++
                        }
                    }
                    blank(i, j); i = j
                }
                source.startsWith("\"\"\"", i) -> {
                    val end = source.indexOf("\"\"\"", i + 3)
                        .let { if (it < 0) source.length else it + 3 }
                    i = end
                }
                source[i] == '"' -> {
                    var j = i + 1
                    while (j < source.length && source[j] != '"') {
                        if (source[j] == '\\') j++
                        j++
                    }
                    i = minOf(j + 1, source.length)
                }
                source[i] == '\'' -> {
                    var j = i + 1
                    while (j < source.length && source[j] != '\''
                        && source[j] != '\n'
                    ) {
                        if (source[j] == '\\') j++
                        j++
                    }
                    i = if (j < source.length && source[j] == '\'') {
                        j + 1
                    } else {
                        i + 1
                    }
                }
                else -> i++
            }
        }
        return String(out)
    }

    /** Início de identificador Kotlin após `$` (template simples). */
    private fun isIdentifierStart(c: Char): Boolean =
        c == '_' || c.isLetter()

    /** Corpo de string com template `${...}` ou `$identificador`. */
    private fun hasTemplate(body: String): Boolean {
        var i = 0
        while (i < body.length) {
            if (body[i] == '$' && i + 1 < body.length &&
                (body[i + 1] == '{' || isIdentifierStart(body[i + 1]))
            ) {
                return true
            }
            i++
        }
        return false
    }

    /** Literal de string em [pos]: (padrão decodificado, fim) ou null. */
    private fun parseLiteral(
        source: String, pos: Int
    ): Pair<String, Int>? {
        if (source.startsWith("\"\"\"", pos)) {
            val end = source.indexOf("\"\"\"", pos + 3)
            if (end < 0) return null
            val body = source.substring(pos + 3, end)
            // Template em raw também interpola: ${...} e
            // $identificador fazem o padrão real ser outro.
            // $ seguido de outro caractere (âncora, \$() é
            // literal nos dois motores e continua válido.
            if (hasTemplate(body)) return null
            return body to end + 3
        }
        if (pos < source.length && source[pos] == '"') {
            val sb = StringBuilder()
            var i = pos + 1
            while (i < source.length && source[i] != '"') {
                when {
                    // ${...} ou $identificador: template, o
                    // padrão em runtime não é este literal.
                    source[i] == '$' && i + 1 < source.length &&
                        (source[i + 1] == '{' ||
                            isIdentifierStart(source[i + 1])) ->
                        return null
                    source[i] == '\\' && i + 1 < source.length -> {
                        val next = source[i + 1]
                        if (next == 'u' && i + 5 < source.length) {
                            val hex = source.substring(i + 2, i + 6)
                            val code = hex.toIntOrNull(16)
                            if (code != null) {
                                sb.append(code.toChar()); i += 6
                            } else {
                                sb.append(next); i += 2
                            }
                        } else {
                            sb.append(
                                when (next) {
                                    'n' -> '\n'
                                    't' -> '\t'
                                    'r' -> '\r'
                                    'b' -> '\b'
                                    else -> next
                                }
                            )
                            i += 2
                        }
                    }
                    else -> { sb.append(source[i]); i++ }
                }
            }
            if (i >= source.length) return null
            return sb.toString() to i + 1
        }
        return null
    }

    /**
     * Argumento-padrão a partir de [pos] (logo após o `(`):
     * concatenação de literais vira o padrão; qualquer outra
     * coisa (variável, template, chamada) é problema não-literal.
     * Segundo argumento (opção/flag) também é problema: opção
     * diverge ICU x JVM (IGNORE_CASE dobra Unicode no ICU e
     * ASCII na JVM; UNICODE_CHARACTER_CLASS só existe na JVM).
     * Retorna (padrão, problema, fim do argumento).
     */
    private fun parsePatternArg(
        source: String, pos: Int
    ): Triple<String?, String?, Int> {
        var i = pos
        fun skipWs() {
            while (i < source.length && source[i].isWhitespace()) i++
        }
        skipWs()
        // Argumento nomeado: Regex(pattern = "...")
        if (source.startsWith("pattern", i)) {
            var j = i + "pattern".length
            while (j < source.length && source[j].isWhitespace()) j++
            if (j < source.length && source[j] == '='
                && source.getOrNull(j + 1) != '='
            ) {
                i = j + 1
                skipWs()
            }
        }
        val parts = mutableListOf<String>()
        while (true) {
            skipWs()
            val literal = parseLiteral(source, i)
                ?: return Triple(
                    null, "padrão não-literal (não auditável)", i
                )
            parts += literal.first
            i = literal.second
            skipWs()
            if (i < source.length && source[i] == '+') {
                i++
            } else {
                break
            }
        }
        // Vírgula final sozinha é Kotlin válido, não é opção.
        var afterComma = i + 1
        while (afterComma < source.length &&
            source[afterComma].isWhitespace()
        ) {
            afterComma++
        }
        if (i < source.length && source[i] == ',' &&
            source.getOrNull(afterComma) != ')'
        ) {
            return Triple(
                null,
                "opção/flag de Regex proibida (diverge ICU x JVM; " +
                    "use classe ASCII explícita)",
                i
            )
        }
        return Triple(parts.joinToString(""), null, i)
    }

    /**
     * Evasões que tiram o Regex do alcance da extração literal:
     * import-as (`Pattern as P`, `Regex as R`, `toRegex as rx`),
     * import direto de `Pattern.compile` (chamada nua
     * `compile(...)`), identificador com backtick
     * (`` `Regex`(...) ``, ``Pattern.`compile`(...)``),
     * typealias para Regex/Pattern e referência chamável
     * (`::Regex`, `Pattern::compile`). Todas reprovadas: o
     * padrão mora literal em `Regex(...)`, `"...".toRegex()`
     * ou `Pattern.compile(...)` com esses nomes exatos.
     */
    private fun evasionProblems(source: String): List<String> {
        val mask = codeMask(source)
        val code = buildString(source.length) {
            for (index in source.indices) {
                append(if (mask[index]) source[index] else ' ')
            }
        }
        val problems = mutableListOf<String>()
        val importRe = Regex(
            """(?m)^[ \t]*import[ \t]+""" +
                """([A-Za-z_][A-Za-z0-9_.]*(?:\.\*)?)""" +
                """(?:[ \t]+as[ \t]+(`[^`]+`|[A-Za-z_]\w*))?"""
        )
        for (match in importRe.findAll(code)) {
            val path = match.groupValues[1]
            val alias = match.groupValues[2]
            val last = path.substringAfterLast('.')
            when {
                last == "compile" -> problems +=
                    "import de Pattern.compile (compile nu não " +
                        "é auditável; use Pattern.compile)"
                alias.isNotEmpty() &&
                    last in setOf("Regex", "Pattern", "toRegex") ->
                    problems += "import-as de $last proibido " +
                        "(alias esconde o Regex da trava)"
            }
        }
        for (match in Regex("""`([^`]+)`""").findAll(code)) {
            val name = match.groupValues[1]
            if (name in setOf("Regex", "Pattern", "compile", "toRegex")) {
                problems += "identificador com backtick `$name` " +
                    "proibido (esconde o Regex da trava)"
            }
        }
        val typealiasRe = Regex(
            """\btypealias\s+`?[A-Za-z_]\w*`?\s*=\s*""" +
                """([A-Za-z_][A-Za-z0-9_.]*)"""
        )
        for (match in typealiasRe.findAll(code)) {
            val last = match.groupValues[1].substringAfterLast('.')
            if (last in setOf("Regex", "Pattern")) {
                problems += "typealias para $last proibido " +
                    "(alias esconde o Regex da trava)"
            }
        }
        if (Regex(
                """::\s*(Regex|compile|toRegex)\b|""" +
                    """(?<![A-Za-z0-9_])Pattern\s*::\s*compile\b"""
            ).containsMatchIn(code)
        ) {
            problems += "referência chamável ::Regex/" +
                "Pattern::compile proibida (não auditável)"
        }
        // Referência nua ao construtor/função guardada em
        // variável (`val R = Regex`, `val c = Pattern.compile`)
        // também esconde a chamada da extração literal.
        if (Regex(
                """=\s*(?:[A-Za-z_][\w.]*\.)?Regex\s*(?=[\n;,)\]])""" +
                    """|(?<![A-Za-z0-9_])Pattern\s*\.\s*compile""" +
                    """(?!\s*\()"""
            ).containsMatchIn(code)
        ) {
            problems += "referência nua a Regex/Pattern.compile " +
                "proibida (não auditável)"
        }
        return problems
    }

    /** (padrões literais, problemas de extração) do fonte. */
    private fun extract(rawSource: String): Pair<List<String>, List<String>> {
        // Comentário é espaço: apagar antes de extrair para
        // Regex /*c*/ ("...") não ficar invisível (strings
        // intactas, posições preservadas).
        val source = blankComments(rawSource)
        val mask = codeMask(source)
        val patterns = mutableListOf<String>()
        val problems = evasionProblems(source).toMutableList()
        fun isCode(index: Int) = index in mask.indices && mask[index]
        fun wordBefore(index: Int): String {
            var j = index - 1
            while (j >= 0 && (source[j].isLetterOrDigit()
                    || source[j] == '_' || source[j] == '.')
            ) {
                j--
            }
            return source.substring(j + 1, index)
        }
        // Espaços ao redor do ponto são Kotlin válido e não
        // podem esconder a chamada: Pattern . compile(...),
        // "x" . toRegex().
        val patternCompileRe = Regex(
            """\GPattern\s*\.\s*compile(?![A-Za-z0-9_])"""
        )
        val toRegexRe = Regex("""\G\.\s*toRegex(?![A-Za-z0-9_])""")
        var i = 0
        while (i < source.length) {
            if (!isCode(i)) { i++; continue }
            val rest = source.substring(i)
            val spacedPattern = if (source[i] == 'P') {
                patternCompileRe.find(source, i)
                    ?.takeIf { it.range.first == i }?.value
            } else {
                null
            }
            val spacedToRegex = if (source[i] == '.') {
                toRegexRe.find(source, i)
                    ?.takeIf { it.range.first == i }?.value
            } else {
                null
            }
            val call = when {
                rest.startsWith("Regex") &&
                    source.getOrNull(i + 5)
                        ?.let { !it.isLetterOrDigit() && it != '_' }
                        ?: true &&
                    wordBefore(i).let { it.isEmpty() || it.endsWith(".") } ->
                    "Regex"
                spacedPattern != null &&
                    wordBefore(i).let { it.isEmpty() || it.endsWith(".") } ->
                    spacedPattern
                spacedToRegex != null -> spacedToRegex
                else -> null
            }
            if (call == null) { i++; continue }
            var pos = i + call.length
            while (pos < source.length && source[pos].isWhitespace()) pos++
            if (pos >= source.length || source[pos] != '(') {
                i += call.length
                continue
            }
            if (call.contains("toRegex")) {
                // Receptor precisa ser literal imediatamente antes.
                var end = i
                while (end > 0 && source[end - 1].isWhitespace()) end--
                val literal = when {
                    end >= 3 && source.substring(end - 3, end) == "\"\"\"" -> {
                        val start = source.lastIndexOf("\"\"\"", end - 4)
                        if (start >= 0) parseLiteral(source, start) else null
                    }
                    end > 0 && source[end - 1] == '"' -> {
                        var start = end - 2
                        while (start >= 0 && source[start] != '"') {
                            if (source[start] == '\\') start--
                            start--
                        }
                        if (start >= 0) parseLiteral(source, start) else null
                    }
                    else -> null
                }
                // Opção dentro do toRegex(...) também diverge
                // ICU x JVM: só o parêntese vazio passa.
                var argPos = pos + 1
                while (argPos < source.length &&
                    source[argPos].isWhitespace()
                ) {
                    argPos++
                }
                val hasOption = argPos < source.length &&
                    source[argPos] != ')'
                if (hasOption) {
                    problems += ".toRegex(opção) proibido " +
                        "(diverge ICU x JVM; use classe ASCII explícita)"
                } else if (literal != null && literal.second == end) {
                    patterns += literal.first
                } else {
                    problems += ".toRegex() em receptor não-literal"
                }
            } else {
                val (pattern, problem) = parsePatternArg(source, pos + 1)
                if (pattern != null) patterns += pattern
                if (problem != null) problems += "$call: $problem"
            }
            i = pos + 1
        }
        // Regex dentro de template ${} fica mascarado como
        // string: proibido em vez de invisível para a trava.
        if (Regex("""\$\{[^}]*\b(Regex\(|Pattern\.compile\()""")
                .containsMatchIn(source) ||
            Regex("""\$\{[^}]*\.toRegex\(""").containsMatchIn(source)
        ) {
            problems += "Regex dentro de template (extraia para val by lazy)"
        }
        return patterns to problems
    }

    private fun icuProblems(pattern: String): List<String> {
        val problems = mutableListOf<String>()
        var inClass = false
        var classStart = -1
        var i = 0
        while (i < pattern.length) {
            val c = pattern[i]
            when {
                c == '\\' && i + 1 < pattern.length -> {
                    val next = pattern[i + 1]
                    when {
                        next in "dDwWsSbB" -> problems +=
                            "\\$next diverge ICU(Unicode) x JVM(ASCII); " +
                                "use classe/lookaround explícito"
                        next in "QEpPhHvVRG" -> problems +=
                            "\\$next não é igual ICU x JVM"
                        next in "xcku" -> problems +=
                            "\\$next tem sintaxe divergente ICU x JVM"
                        next == '0' -> problems +=
                            "\\0 diverge (octal JVM x NUL ICU)"
                    }
                    i += 2
                }
                c == '[' && !inClass -> {
                    inClass = true; classStart = i; i++
                }
                c == '[' && inClass -> {
                    problems += if (pattern.startsWith("[:", i)) {
                        "classe POSIX [:...:] (só ICU)"
                    } else {
                        "classe aninhada (ICU x JVM divergem)"
                    }
                    i++
                }
                c == ']' && inClass -> {
                    // `[]a]` / `[^]a]`: `]` logo após `[`/`[^`
                    // é membro literal da classe nos dois
                    // motores, não o fechamento.
                    val firstMember = i == classStart + 1 ||
                        (i == classStart + 2 &&
                            pattern[classStart + 1] == '^')
                    if (!firstMember) inClass = false
                    i++
                }
                c == ']' && !inClass -> {
                    problems += "] literal sem escape"; i++
                }
                c == '}' && !inClass -> {
                    problems += "} literal sem escape (crash ICU 23/12)"; i++
                }
                c == '{' && !inClass -> {
                    // Quantificador válido {n} {n,} {n,m} passa;
                    // qualquer outro { é literal e exige escape.
                    val close = pattern.indexOf('}', i)
                    val body = if (close > i) {
                        pattern.substring(i + 1, close)
                    } else {
                        ""
                    }
                    if (body.matches(Regex("[0-9]+(,[0-9]*)?"))) {
                        if (pattern.getOrNull(close + 1) == '+') {
                            problems +=
                                "quantificador possessivo {n,m}+ (só JVM)"
                        }
                        i = close + 1
                    } else {
                        problems += "{ literal sem escape"; i++
                    }
                }
                c == '&' && inClass && pattern.getOrNull(i + 1) == '&' -> {
                    problems += "interseção && (só JVM)"; i += 2
                }
                c in "+*?" && pattern.getOrNull(i + 1) == '+' && !inClass -> {
                    problems += "quantificador possessivo (só JVM)"; i += 2
                }
                c == '(' && !inClass -> {
                    // Grupos/flags só fora de classe: dentro de
                    // [...] são caracteres literais.
                    val tail = pattern.substring(i)
                    when {
                        tail.startsWith("(?>") ->
                            problems += "grupo atômico (só JVM)"
                        tail.startsWith("(?P<") ->
                            problems += "grupo nomeado (?P< (só JVM/Python)"
                        tail.startsWith("(?(") ->
                            problems += "condicional (?( (só JVM)"
                        tail.startsWith("(?|") ->
                            problems += "branch reset (?| (só ICU)"
                        // Qualquer flag inline, incl. U
                        // (UNICODE_CHARACTER_CLASS, só JVM):
                        // (?U) (?iU) (?i-U) (?-i) (?imsuxU:...)
                        Regex(
                            """^\(\?(?:[A-Za-z]+(?:-[A-Za-z]+)?""" +
                                """|-[A-Za-z]+)[:)]"""
                        ).containsMatchIn(tail) ->
                            problems += "flag inline (use RegexOption)"
                    }
                    i++
                }
                else -> i++
            }
        }
        // Lookbehind só o fixo de 1 classe explícita (fronteira
        // ASCII); qualquer outro tem limites divergentes.
        var searchFrom = 0
        while (true) {
            val at = pattern.indexOf("(?<", searchFrom)
            if (at < 0) break
            val tail = pattern.substring(at)
            val fixed = Regex("""^\(\?<[=!]\[[^\[\]]+\]\)""")
                .containsMatchIn(tail)
            if (!fixed) {
                problems += "lookbehind/grupo nomeado (limites " +
                    "divergem ICU x JVM; só (?<![classe]) fixo passa)"
            }
            searchFrom = at + 3
        }
        return problems
    }

    /**
     * Regex eager: propriedade (topo/object/companion/class/
     * enum, qualquer visibilidade, inicializador multilinha),
     * argumento de entrada de enum, default de parâmetro de
     * construtor (primário/secundário, incl. enum) e bloco
     * `init` (object/companion/class — roda na inicialização).
     * Local em função, getter, `by lazy` e propriedade-lambda
     * (`val f = { Regex(...) }`, `val f = lazy { ... }`,
     * `val f = fun() { ... }`) NÃO são eager: o corpo só roda
     * quando invocado. Lambda imediatamente invocada
     * (`{ Regex(...) }()`) e trailing lambda desconhecida
     * (`foo { Regex(...) }`) continuam eager.
     */
    private fun eagerProblems(source: String): List<String> {
        val mask = codeMask(source)
        val code = buildString(source.length) {
            for (index in source.indices) {
                append(if (mask[index]) source[index] else ' ')
            }
        }
        fun classifyBrace(pos: Int, parent: String?): String {
            var start = pos - 1
            while (start >= 0 && code[start] !in ";}{") start--
            val header = code.substring(start + 1, pos)
            val trimmed = header.trim()
            return when {
                trimmed.endsWith("=") || trimmed.endsWith("(") ||
                    trimmed.endsWith(",") || trimmed.endsWith("->") ->
                    "LAMBDA"
                Regex("""\blazy$""").containsMatchIn(trimmed) -> "LAZY"
                Regex("""\benum\s+class\b""").containsMatchIn(header) ->
                    "ENUM"
                Regex("""\bobject\b""").containsMatchIn(header) -> "OBJECT"
                Regex("""\b(class|interface)\b""").containsMatchIn(header) ->
                    "TYPE"
                Regex("""\bfun\b""").containsMatchIn(header) -> "FUN"
                trimmed == "init" ||
                    Regex("""\binit$""").containsMatchIn(trimmed) -> "INIT"
                // Entrada de enum com corpo: subclasse anônima.
                parent == "ENUM" && Regex(
                    """^[A-Za-z_]\w*(\(.*\))?$""",
                    RegexOption.DOT_MATCHES_ALL
                ).matches(trimmed) -> "TYPE"
                else -> "OTHER"
            }
        }
        // Contexto por posição: bloco envolvente e ancestrais
        // que mudam o veredito (deferred/enum/init/fun).
        val kindAt = arrayOfNulls<String>(source.length)
        val deferredAt = BooleanArray(source.length)
        val enumAt = BooleanArray(source.length)
        val initAt = BooleanArray(source.length)
        val parenAt = IntArray(source.length)
        val stack = mutableListOf<String>()
        var parenDepth = 0
        var i = 0
        while (i < code.length) {
            kindAt[i] = stack.lastOrNull()
            deferredAt[i] = stack.any {
                it == "LAZY" || it == "LAMBDA" || it == "FUN"
            }
            enumAt[i] = stack.any { it == "ENUM" }
            initAt[i] = stack.any { it == "INIT" }
            parenAt[i] = parenDepth
            when (code[i]) {
                '(' -> parenDepth++
                ')' -> parenDepth = maxOf(0, parenDepth - 1)
                '{' -> stack += classifyBrace(i, stack.lastOrNull())
                '}' -> if (stack.isNotEmpty()) {
                    stack.removeAt(stack.lastIndex)
                }
            }
            i++
        }
        val occurrenceRe = Regex(
            """(?<![A-Za-z0-9_])(?:Regex|Pattern\s*\.\s*compile)""" +
                """\s*\(|\.\s*toRegex\s*\("""
        )
        val byLine = mutableMapOf<Int, String>()
        fun addProblem(at: Int, what: String) {
            val line = source.substring(0, at).count { it == '\n' } + 1
            byLine.putIfAbsent(line, "linha $line: $what")
        }
        // 1) Propriedades.
        val declRegex = Regex("""\b(val|var)\b""")
        for (match in declRegex.findAll(code)) {
            val at = match.range.first
            val enclosing = kindAt[at]
            if (enclosing != null && enclosing !in
                setOf("TYPE", "ENUM", "OBJECT", "INIT")
            ) {
                continue
            }
            if (parenAt[at] > 0) continue // parâmetro: ver (2)
            var depth = 0
            var end = at
            var stopped = false
            while (end < code.length && !stopped) {
                when (code[end]) {
                    '(', '[', '{' -> depth++
                    ')', ']' -> depth--
                    '}' -> {
                        if (depth == 0) stopped = true else depth--
                    }
                    '\n' -> if (depth == 0) {
                        val before = code.substring(at, end).trimEnd()
                        val after = code.substring(end + 1)
                            .lineSequence().firstOrNull()?.trim().orEmpty()
                        val continues = before.lastOrNull() in
                            listOf('=', '+', ',', '.', ':', '?', '&', '|') ||
                            after.startsWith(".") ||
                            before.endsWith("by")
                        if (!continues) stopped = true
                    }
                }
                if (!stopped) end++
            }
            val decl = code.substring(at, end)
            val eq = decl.indexOf('=')
            val getter = decl.indexOf("get(")
            if (getter >= 0 && (eq < 0 || getter < eq)) continue
            val eagerOccurrence = occurrenceRe.findAll(decl).any { occ ->
                val abs = at + occ.range.first
                if (!deferredAt[abs]) {
                    true
                } else {
                    // Lambda imediatamente invocada executa já.
                    Regex("""\}\s*(\(|\.invoke\s*\()""")
                        .containsMatchIn(decl.substring(occ.range.first))
                }
            }
            if (eagerOccurrence) {
                addProblem(at, decl.lineSequence().first().trim())
            }
        }
        // 2) Default de construtor (primário e secundário).
        val ctorHeads = mutableSetOf<Int>()
        val classRe = Regex(
            """\b(?:enum\s+class|data\s+class|sealed\s+class|""" +
                """value\s+class|annotation\s+class|class|interface)""" +
                """\s+`?[A-Za-z_]\w*`?"""
        )
        for (match in classRe.findAll(code)) {
            var pos = match.range.last + 1
            fun skipWs() {
                while (pos < code.length && code[pos].isWhitespace()) pos++
            }
            skipWs()
            if (pos < code.length && code[pos] == '<') {
                var angle = 0
                while (pos < code.length) {
                    when (code[pos]) {
                        '<' -> angle++
                        '>' -> {
                            angle--
                            if (angle == 0) { pos++; break }
                        }
                    }
                    pos++
                }
                skipWs()
            }
            if (code.startsWith("constructor", pos) &&
                code.getOrNull(pos + 11)
                    ?.let { !it.isLetterOrDigit() && it != '_' } != false
            ) {
                pos += 11
                skipWs()
            }
            if (pos < code.length && code[pos] == '(') ctorHeads += pos
        }
        for (match in Regex("""\bconstructor\s*\(""").findAll(code)) {
            ctorHeads += match.range.last
        }
        for (head in ctorHeads) {
            var depth = 0
            var close = head
            while (close < code.length) {
                when (code[close]) {
                    '(' -> depth++
                    ')' -> {
                        depth--
                        if (depth == 0) break
                    }
                }
                close++
            }
            val params = code.substring(head, minOf(close + 1, code.length))
            for (occ in occurrenceRe.findAll(params)) {
                val abs = head + occ.range.first
                if (!deferredAt[abs]) {
                    addProblem(
                        abs,
                        "Regex eager em default de construtor " +
                            "(compila na construção; use by lazy)"
                    )
                }
            }
        }
        // 3) Entrada de enum e bloco init (bare/atribuição;
        // propriedade nesses contextos já entrou em (1)).
        for (occ in occurrenceRe.findAll(code)) {
            val at = occ.range.first
            if (deferredAt[at]) continue
            if (initAt[at] || enumAt[at]) {
                addProblem(
                    at,
                    "Regex eager em init/enum " +
                        "(compila na inicialização; use by lazy)"
                )
            }
        }
        return byLine.entries.sortedBy { it.key }.map { it.value }
    }

    @Test
    fun allRegexPatternsAreIcuSafe() {
        val failures = mutableListOf<String>()
        var count = 0
        for (file in kotlinFiles()) {
            val (patterns, extractProblems) = extract(file.readText())
            for (problem in extractProblems) {
                failures += "${file.name}: $problem"
            }
            for (pattern in patterns) {
                count++
                // Compila na JVM (sintaxe) e passa no crivo ICU.
                runCatching { Regex(pattern) }.onFailure {
                    failures += "${file.name}: não compila: $pattern"
                }
                for (problem in icuProblems(pattern)) {
                    failures += "${file.name}: $problem em: $pattern"
                }
            }
        }
        assertTrue("nenhum Regex encontrado (varredura quebrada?)", count > 0)
        assertTrue(
            "Regex hostil ao ICU:\n" + failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    @Test
    fun noEagerTopLevelRegex() {
        val failures = mutableListOf<String>()
        for (file in kotlinFiles()) {
            for (problem in eagerProblems(file.readText())) {
                failures += "${file.name}: $problem"
            }
        }
        assertTrue(
            "Regex eager em propriedade envenena <clinit> " +
                "(use by lazy):\n" + failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    @Test
    fun extractorCoversAllCallForms() {
        fun patternsOf(src: String) = extract(src)
        assertEqualsPatterns(
            listOf("[0-9]+"),
            patternsOf("""val a by lazy { Regex("[0-9]+") }""").first
        )
        assertEqualsPatterns(
            listOf("[0-9]+"),
            patternsOf("""val a by lazy { "[0-9]+".toRegex() }""").first
        )
        assertEqualsPatterns(
            listOf("[0-9]+"),
            patternsOf(
                "val a by lazy { java.util.regex.Pattern.compile(\"[0-9]+\") }"
            ).first
        )
        assertEqualsPatterns(
            listOf("ab"),
            patternsOf("""val a by lazy { Regex("a" + "b") }""").first
        )
        assertEqualsPatterns(
            listOf("ab"),
            patternsOf(
                "val a by lazy {\n Regex(\n  \"a\" +\n  \"b\"\n )\n}"
            ).first
        )
        assertEqualsPatterns(
            listOf("[0-9]+"),
            patternsOf(
                """val a by lazy { Regex(pattern = "[0-9]+") }"""
            ).first
        )
        // Espaços ao redor do ponto não escondem a chamada.
        assertEqualsPatterns(
            listOf("[0-9]+"),
            patternsOf(
                "val a by lazy { Pattern . compile(\"[0-9]+\") }"
            ).first
        )
        assertEqualsPatterns(
            listOf("[0-9]+"),
            patternsOf(
                "val a by lazy { \"[0-9]+\" . toRegex() }"
            ).first
        )
        // Evasões de nome: reprovadas, nunca invisíveis.
        for (src in listOf(
            "import java.util.regex.Pattern as P\n" +
                "val a by lazy { P.compile(\"[0-9]+\") }",
            "import kotlin.text.Regex as R\n" +
                "val a by lazy { R(\"[0-9]+\") }",
            "import kotlin.text.toRegex as rx\n" +
                "val a by lazy { \"[0-9]+\".rx() }",
            "import java.util.regex.Pattern.compile\n" +
                "val a by lazy { compile(\"[0-9]+\") }",
            "import java.util.regex.Pattern.compile as c\n" +
                "val a by lazy { c(\"[0-9]+\") }",
            "val a by lazy { `Regex`(\"[0-9]+\") }",
            "val a by lazy { Pattern.`compile`(\"[0-9]+\") }",
            "val a by lazy { `Pattern`.compile(\"[0-9]+\") }",
            "typealias R = Regex\nval a by lazy { R(\"[0-9]+\") }",
            "typealias P = java.util.regex.Pattern\n" +
                "val a by lazy { P.compile(\"[0-9]+\") }",
            "val f = ::Regex",
            "val f = Pattern::compile",
            "val R = Regex\nval a by lazy { R(\"[0-9]+\") }",
            "val c = Pattern.compile\n" +
                "val a by lazy { c(\"[0-9]+\") }"
        )) {
            assertTrue(
                "evasão deveria ser problema: $src",
                patternsOf(src).second.isNotEmpty()
            )
        }
        // Não-literal é problema, nunca passa em silêncio.
        for (src in listOf(
            "val a by lazy { Regex(padrao) }",
            "val a by lazy { Regex(\"a\" + padrao) }",
            "val a by lazy { padrao.toRegex() }",
            "val a by lazy { Pattern.compile(padrao) }",
            "val a by lazy { Regex(\"a\${x}\") }"
        )) {
            val (patterns, problems) = patternsOf(src)
            assertTrue("$src deveria ser problema", problems.isNotEmpty())
            assertTrue("$src não deveria extrair padrão", patterns.isEmpty())
        }
        assertTrue(
            extract("val s = \"\${Regex(padrao)}\"").second.isNotEmpty()
        )
        // Template simples $identificador (normal e raw): o
        // runtime interpola, o padrão real escaparia da trava.
        for (src in listOf(
            "val a by lazy { Regex(\"\$padrao\") }",
            "val a by lazy { Regex(\"a\$padrao b\") }",
            "val a by lazy { Regex(\"\"\"\$padrao\"\"\") }",
            "val a by lazy { Regex(\"\"\"a\$padrao\"\"\") }",
            "val a by lazy { Regex(\"a\" + \"\$padrao\") }",
            "val a by lazy { \"\$padrao\".toRegex() }",
            "val a by lazy { Pattern.compile(\"\$padrao\") }"
        )) {
            val (patterns, problems) = patternsOf(src)
            assertTrue("$src deveria ser problema", problems.isNotEmpty())
            assertTrue("$src não deveria extrair padrão", patterns.isEmpty())
        }
        // $ literal continua válido: âncora e \$ escapado.
        assertEqualsPatterns(
            listOf("a$"),
            patternsOf("val a by lazy { Regex(\"a\$\") }").first
        )
        assertEqualsPatterns(
            listOf("a$"),
            patternsOf("val a by lazy { Regex(\"\"\"a\$\"\"\") }").first
        )
        assertEqualsPatterns(
            listOf("\\{\\$([0-9]+)\\}"),
            patternsOf(
                "val a by lazy { Regex(\"\"\"\\{\\\$([0-9]+)\\}\"\"\") }"
            ).first
        )
        // Comentário é espaço: não esconde a chamada da extração.
        for (src in listOf(
            "val a by lazy { Regex /*c*/ (\"[0-9]+\") }",
            "val a by lazy { Regex//c\n(\"[0-9]+\") }",
            "val a by lazy { Regex(/*c*/\"[0-9]+\") }",
            "val a by lazy { Pattern /*c*/ . /*c*/ compile" +
                " /*c*/ (\"[0-9]+\") }",
            "val a by lazy { \"[0-9]+\" /*c*/ . /*c*/ toRegex" +
                " /*c*/ () }",
            "val a by lazy { Regex(pattern /*c*/ = /*c*/ \"[0-9]+\") }"
        )) {
            assertEqualsPatterns(listOf("[0-9]+"), patternsOf(src).first)
        }
        assertEqualsPatterns(
            listOf("ab"),
            patternsOf(
                "val a by lazy { Regex(\"a\" /*c*/ + /* /* */ */ \"b\") }"
            ).first
        )
        assertEqualsPatterns(
            listOf("[0-9]+"),
            patternsOf("val a by lazy { Regex(\"[0-9]+\",) }").first
        )
        assertEqualsPatterns(
            listOf("a/*x*/b"),
            patternsOf("val a by lazy { Regex(\"a/*x*/b\") }").first
        )
        // // dentro de string não é comentário; comentário com
        // Regex dentro não é código.
        assertEqualsPatterns(
            listOf("https://[0-9]+"),
            patternsOf(
                "val a by lazy { Regex(\"https://[0-9]+\") }"
            ).first
        )
        val (commentPatterns, commentProblems) = patternsOf(
            "/* Regex(padrao) */ val s = \"x\""
        )
        assertTrue(commentPatterns.isEmpty() && commentProblems.isEmpty())
        // Opção/flag como 2º argumento: proibida qualquer uma
        // (IGNORE_CASE dobra Unicode no ICU e ASCII na JVM;
        // UNICODE_CHARACTER_CLASS só existe na JVM).
        for (src in listOf(
            "val a by lazy { Regex(\"[a-z]\", RegexOption.IGNORE_CASE) }",
            "val a by lazy { Regex(\"[a-z]\", setOf(RegexOption.MULTILINE)) }",
            "val a by lazy { Regex(pattern = \"[a-z]\", options = setOf()) }",
            "val a by lazy { Regex(\"[a-z]\" /*c*/, RegexOption.IGNORE_CASE) }",
            "val a by lazy { \"[a-z]\".toRegex(RegexOption.IGNORE_CASE) }",
            "val a by lazy { Pattern.compile(\"[a-z]\", " +
                "Pattern.UNICODE_CHARACTER_CLASS) }",
            "val a by lazy { Pattern.compile(\"[a-z]\", 256) }"
        )) {
            val (patterns, problems) = patternsOf(src)
            assertTrue("$src deveria ser problema", problems.isNotEmpty())
            assertTrue("$src não deveria extrair padrão", patterns.isEmpty())
        }
        // Regex dentro de string/comentário não é código.
        val (patterns, problems) = patternsOf(
            "// Regex(padrao)\nval s = \"Regex(x)\""
        )
        assertTrue(patterns.isEmpty() && problems.isEmpty())
    }

    private fun assertEqualsPatterns(
        expected: List<String>, actual: List<String>
    ) {
        assertTrue("esperado $expected, veio $actual", expected == actual)
    }

    @Test
    fun icuProblemsCoverDivergentConstructs() {
        for (pattern in listOf(
            "\\s+", "\\S+", "\\bfoo\\b", "\\Bfoo", "\\d+", "\\w+",
            "[0-9]{2,3}+", "a++", "\\Qa\\E", "\\p{L}+", "\\pL",
            "a{2,3}+", "(?<=foo)bar", "(?<nome>a)", "[[:alpha:]]",
            "a\\h", "a\\R", "(?>a)", "(?i)a", "a}", "[a&&b]",
            "(?U)a", "(?iU)a", "(?i-U)a", "(?-i)a", "(?U:a)",
            "(?imsuxU)a"
        )) {
            assertTrue(
                "$pattern deveria ser sinalizado",
                icuProblems(pattern).isNotEmpty()
            )
        }
        for (pattern in listOf(
            "[0-9]+", "[ \\t\\n\\f\\r]+",
            "(?<![A-Za-z0-9_])http[/ ]?([0-9]{3})(?![A-Za-z0-9_])",
            "\\{\\$([A-Za-z0-9_-]+)\\}", "^[A-Za-z]+(_[A-Za-z]+)+",
            // `]` primeiro membro é literal nos dois motores.
            "[]a]+", "[^]a]+", "[a]+", "[\\]]+", "[(?U)]+"
        )) {
            assertTrue(
                "$pattern deveria passar: ${icuProblems(pattern)}",
                icuProblems(pattern).isEmpty()
            )
        }
    }

    @Test
    fun eagerDetectorCoversPropertyForms() {
        for (src in listOf(
            "private val A = Regex(\"[0-9]\")",
            "internal val A = Regex(\"[0-9]\")",
            "val A: Regex = Regex(\"[0-9]\")",
            "private val A =\n    Regex(\"[0-9]\")",
            "private val A = listOf(\n    Regex(\"[0-9]\")\n)",
            "object O {\n    val A = Regex(\"[0-9]\")\n}",
            "class C {\n    companion object {\n" +
                "        private val A = \"[0-9]\".toRegex()\n    }\n}",
            "class C {\n    val A = Pattern.compile(\"[0-9]\")\n}",
            "private var A = Regex(\"[0-9]\")",
            // Entrada de enum compila no <clinit> do enum.
            "enum class E(val r: Regex) { A(Regex(\"[0-9]\")) }",
            "enum class E { A { val r = Regex(\"[0-9]\") } }",
            "enum class E {\n    A, B;\n" +
                "    val r = Regex(\"[0-9]\")\n}",
            // Default de construtor (primário/secundário/enum).
            "class C(val r: Regex = Regex(\"[0-9]\"))",
            "data class C(val r: Regex = \"[0-9]\".toRegex())",
            "enum class E(val r: Regex = Regex(\"[0-9]\")) { A }",
            "class C { constructor(r: Regex = Regex(\"[0-9]\")) }",
            "class C<T>(val r: Regex = Pattern.compile(\"[0-9]\"))",
            // Bloco init de object/companion/class.
            "object O {\n    init { val a = Regex(\"[0-9]\") }\n}",
            "object O {\n    init { Regex(\"[0-9]\") }\n}",
            "class C {\n    companion object {\n" +
                "        init { Regex(\"[0-9]\") }\n    }\n}",
            "class C {\n    var a: Regex? = null\n" +
                "    init { a = Regex(\"[0-9]\") }\n}",
            // Lambda imediatamente invocada / run executam já.
            "private val A = { Regex(\"[0-9]\") }()",
            "private val A = run { Regex(\"[0-9]\") }",
            // Comentário entre nome e parêntese não esconde.
            "private val A = Regex /*c*/ (\"[0-9]\")",
            "private val A = Pattern /*c*/ . compile(\"[0-9]\")",
            "private val A = \"[0-9]\" /*c*/ . toRegex()"
        )) {
            assertTrue(
                "eager não detectado: $src",
                eagerProblems(src).isNotEmpty()
            )
        }
        for (src in listOf(
            "private val A by lazy { Regex(\"[0-9]\") }",
            "object O {\n    val A by lazy { Regex(\"[0-9]\") }\n}",
            "fun f(): Regex {\n    val a = Regex(\"[0-9]\")\n    return a\n}",
            "val A: Regex get() = Regex(\"[0-9]\")",
            "class C(private val a: Regex)",
            "private val A = listOf(\"[0-9]\")",
            // Propriedade-lambda: corpo só roda ao invocar.
            "private val A = { Regex(\"[0-9]\") }",
            "private val A: () -> Regex = { Regex(\"[0-9]\") }",
            "object O {\n    val A = { Regex(\"[0-9]\") }\n}",
            "private val A = lazy { Regex(\"[0-9]\") }",
            "private val A = fun(): Regex { return Regex(\"[0-9]\") }",
            "private val A = listOf({ Regex(\"[0-9]\") })",
            // Default-lambda de construtor e arg-lambda de enum.
            "class C(val f: () -> Regex = { Regex(\"[0-9]\") })",
            "enum class E(val f: () -> Regex) { A({ Regex(\"[0-9]\") }) }",
            "object O {\n    init { val f = { Regex(\"[0-9]\") } }\n}",
            "fun f(r: Regex = Regex(\"[0-9]\")): Regex = r",
            "// val A = Regex(\"[0-9]\")",
            "val s = \"val A = Regex(x)\"",
            "private val A by lazy { Regex /*c*/ (\"[0-9]\") }"
        )) {
            assertTrue(
                "falso positivo eager: $src -> ${eagerProblems(src)}",
                eagerProblems(src).isEmpty()
            )
        }
    }

    @Test
    fun segmentIdChecksStayOutOfParsers() {
        val root = mainSourceRoot()
        fun read(name: String): String =
            root.walkTopDown().first { it.name == name }.readText()
        assertTrue(
            "isSegmentDownloadId deve morar em UnifiedDownloads.kt",
            read("UnifiedDownloads.kt")
                .contains("fun isSegmentDownloadId")
        )
        for (parser in listOf("HlsPlaylist.kt", "DashManifest.kt")) {
            val text = read(parser)
            assertTrue(
                "$parser não pode definir isHls/isDashDownloadId " +
                    "(pause comum inicializaria o parser)",
                !text.contains("fun isHlsDownloadId") &&
                    !text.contains("fun isDashDownloadId")
            )
        }
    }
}
