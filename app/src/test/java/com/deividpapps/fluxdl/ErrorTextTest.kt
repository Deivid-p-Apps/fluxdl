package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.UserAction
import com.deividpapps.fluxdl.data.batchSummary
import com.deividpapps.fluxdl.data.humanizeEngineText
import com.deividpapps.fluxdl.data.errorCodeOf
import com.deividpapps.fluxdl.data.humanizeCodedError
import com.deividpapps.fluxdl.data.humanizeError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ErrorTextTest {

    /** Simula a exceção UniFFI: Throwable.message = "msg=<texto>". */
    private class FakeEngineError(val msg: String) :
        Exception("msg=$msg")

    /** Simula a exceção UniFFI tipada: `code` + `msg`. */
    private class FakeCodedError(val code: String, val msg: String) :
        Exception("msg=$msg")

    private fun assertClean(text: String) {
        assertFalse(text, text.contains("msg="))
        assertFalse(text, text.contains("/storage/"))
        assertFalse(text, text.contains("token"))
        assertFalse(text, text.contains("Exception"))
        assertFalse(text, text.contains("http://"))
        assertFalse(text, text.contains("https://"))
    }

    @Test
    fun codedErrorClassifiesByCodeNotSubstring() {
        // Mensagem que por substring pareceria outra coisa: o código manda.
        val e = FakeCodedError("not_found", "sqlite http rede url inválida")
        assertEquals("not_found", errorCodeOf(e))
        assertEquals(
            "Este download não existe mais. A lista foi atualizada.",
            humanizeError(e, UserAction.RESUME)
        )
        assertEquals(
            "Não foi possível acessar os dados do app agora. Feche e abra o FluxDL; se repetir, reinicie o aparelho.",
            humanizeCodedError("database", "qualquer texto cru")
        )
        // Sem código (snapshot antigo): humanizador completo continua.
        assertEquals(
            "Este download não existe mais. A lista foi atualizada.",
            humanizeCodedError(null, "download não encontrado")
        )
    }

    @Test
    fun conflictWithSpecificMessageKeepsSpecificGuidance() {
        // Auditoria: frase genérica de conflict mentia pra concluído.
        val text = humanizeCodedError(
            "conflict",
            "download já concluído: o link não pode ser atualizado"
        )
        assertFalse(text.contains("ocupado ou sendo excluído"))
        assertClean(text)
        // Sem detalhe útil, a genérica continua valendo.
        assertTrue(
            humanizeCodedError("conflict", "download sendo excluído")
                .contains("ocupado ou sendo excluído")
        )
    }

    @Test
    fun msgPrefixNeverLeaks() {
        val text = humanizeError(
            FakeEngineError("download não encontrado"), UserAction.RESUME
        )
        assertEquals(
            "Este download não existe mais. A lista foi atualizada.", text
        )
        assertClean(text)
        assertClean(
            humanizeEngineText("msg=download não encontrado")
        )
    }

    @Test
    fun httpCodesBecomeHuman() {
        assertTrue(humanizeEngineText("HTTP 404").contains("não existe mais"))
        assertTrue(humanizeEngineText("HTTP 403").contains("recusou o acesso"))
        assertTrue(humanizeEngineText("HTTP 429").contains("pediu para esperar"))
        assertTrue(humanizeEngineText("HTTP 503").contains("servidor falhou"))
        assertClean(humanizeEngineText("HTTP 404"))
    }

    @Test
    fun nonHttpStatusCodeIsNotServerError() {
        // "código 123" não é HTTP: não pode virar erro de servidor.
        for (raw in listOf(
            "código 123 desconhecido",
            "codigo 200 recebido",
            "status 302 temporário",
            "status: 99 interno"
        )) {
            val text = humanizeEngineText(raw, UserAction.GENERIC)
            assertFalse("$raw -> $text", text.contains("servidor respondeu"))
            assertFalse("$raw -> $text", text.contains("(123)"))
            assertFalse("$raw -> $text", text.contains("(200)"))
            assertFalse("$raw -> $text", text.contains("(302)"))
            assertClean(text)
        }
        // Erro HTTP de verdade continua humanizado.
        assertTrue(
            humanizeEngineText("status 404").contains("não existe mais")
        )
        assertTrue(
            humanizeEngineText("código 503").contains("servidor falhou")
        )
        assertTrue(
            humanizeEngineText("status: 429").contains("pediu para esperar")
        )
    }

    @Test
    fun addressAloneStillPasses() {
        // "endereço" sem dono é mensagem própria, não dado pessoal.
        val own = "Redirecionamento para endereço não permitido foi barrado."
        assertEquals(own, humanizeEngineText(own, UserAction.FILTER))
        val ownLocal =
            "Redirecionamento para endereço da rede local foi barrado."
        assertEquals(
            ownLocal, humanizeEngineText(ownLocal, UserAction.FILTER)
        )
    }

    @Test
    fun networkTimeoutAndDatabase() {
        assertTrue(
            humanizeEngineText(
                "rede: error sending request for url " +
                    "(https://example.com/f?token=segredo)"
            ).contains("Sem conexão")
        )
        assertTrue(
            humanizeEngineText("operation timed out")
                .contains("demorou demais")
        )
        assertTrue(
            humanizeEngineText("sqlite: database is locked")
                .contains("dados do app")
        )
        assertTrue(
            humanizeEngineText("UnknownHostException: example.com")
                .contains("encontrar o servidor")
        )
    }

    @Test
    fun pathsAndClassesNeverLeak() {
        val fromPath = humanizeEngineText(
            "java.io.FileNotFoundException: /storage/emulated/0/Download/x"
        )
        assertClean(fromPath)
        val fromClass = humanizeError(
            IllegalStateException("com.deividpapps.fluxdl.FooException")
        )
        assertClean(fromClass)
        assertClean(humanizeEngineText(null, UserAction.DELETE))
        assertClean(humanizeEngineText("", UserAction.OPEN_FILE))
    }

    @Test
    fun retryWaitKeepsSeconds() {
        val text = humanizeEngineText(
            "HTTP 429; aguardando 12s para tentar de novo"
        )
        assertTrue(text, text.contains("12s"))
        assertTrue(text, text.contains("429"))
        assertClean(text)
    }

    @Test
    fun alreadyHumanPortuguesePasses() {
        val own = "Limite de armazenamento das listas atingido. " +
            "Remova uma lista para liberar espaço."
        assertEquals(
            own, humanizeEngineText(own, UserAction.FILTER)
        )
    }

    @Test
    fun adversarialUnknownNeverLeaks() {
        // Assinatura hex longa: não é frase humana, é dado.
        val sig = humanizeEngineText(
            "invalid signature " +
                "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08",
            UserAction.PROBE
        )
        assertFalse(sig, sig.contains("9f86d081"))
        assertFalse(sig, sig.contains("signature"))
        // Chave=valor nunca passa, mesmo com cara de frase.
        val kv = humanizeEngineText(
            "sig=abc123def456 link expirado", UserAction.PROBE
        )
        assertFalse(kv, kv.contains("sig="))
        assertFalse(kv, kv.contains("abc123"))
        // Caminho relativo também é caminho.
        val rel = humanizeEngineText(
            "Download/arquivo-secreto.mp4 não abriu", UserAction.OPEN_FILE
        )
        assertFalse(rel, rel.contains("Download/"))
        assertFalse(rel, rel.contains("arquivo-secreto"))
        // Inglês técnico sem marcador PT-BR cai no fallback da ação.
        val en = humanizeEngineText(
            "error following redirect", UserAction.PROBE
        )
        assertFalse(en, en.contains("redirect"))
        assertTrue(en, en.contains("servidor"))
    }

    @Test
    fun retryWaitWithoutReasonDoesNotRecurse() {
        // Sem ";" antes da espera não há motivo separado: nada de
        // recursar o texto inteiro (casaria a espera para sempre).
        assertEquals(
            "Tentando de novo em 5s.",
            humanizeEngineText("aguardando 5s para tentar de novo")
        )
        assertEquals(
            "Tentando de novo em 30s.",
            humanizeEngineText("Aguardando 30s para tentar de novo")
        )
        // Motivo desconhecido com ";": fallback da ação + tempo, sem
        // vazar o motivo cru e sem recursão infinita.
        val unknown = humanizeEngineText(
            "weird upstream glitch; aguardando 7s para tentar de novo",
            UserAction.RETRY
        )
        assertFalse(unknown, unknown.contains("glitch"))
        assertTrue(unknown, unknown.contains("7s"))
        assertClean(unknown)
    }

    @Test
    fun portugueseSecretsNeverLeak() {
        val cases = listOf(
            "senha do usuário é abcdef" to "abcdef",
            "password do usuário é abcdef" to "abcdef",
            "email do usuário é alguem@exemplo.com" to "alguem@",
            "contato alguem@exemplo.com não respondeu" to "alguem@",
            "código de verificação 123456 expirado" to "123456",
            "codigo de verificacao recebido" to "verificacao",
            "pin 1234 bloqueado" to "1234",
            "cpf 123.456.789-00 inválido" to "123.456",
            "telefone 11987654321 não atende" to "11987654321",
            "servidor 192.168.0.1 não respondeu" to "192.168.0.1",
            "host exemplo.com não respondeu" to "exemplo.com",
            "arquivo relatorio.pdf não abriu" to "relatorio.pdf",
            "lista filtros.txt não carregou" to "filtros.txt",
            // Sondas do Crítico: segredo nomeado em PT-BR/inglês.
            "segredo do usuário é abcdef" to "abcdef",
            "chave de acesso abcdef recusada" to "abcdef",
            "cartão do usuário terminando em abcd" to "abcd",
            "cartao recusado pelo banco emissor" to "emissor",
            "cookie de sessão abcdef expirado" to "abcdef",
            "cookies salvos abcdef inválidos" to "abcdef",
            "autorização abcdef negada pelo servidor" to "abcdef",
            "autorizacao abcdef negada pelo servidor" to "abcdef",
            "sessão abcdef expirada, entre de novo" to "abcdef",
            "sessao abcdef expirada, entre de novo" to "abcdef",
            "login do usuário é maria.silva" to "maria",
            "bearer abcdef recusado pelo servidor" to "abcdef",
            // Dado pessoal com dono nomeado.
            "nome do usuário é Maria Silva" to "Maria",
            "nome da usuária é Maria Silva" to "Maria",
            "endereço do usuário é Rua das Flores" to "Flores",
            "endereco do usuario e Rua das Flores" to "Flores",
            "conta do usuário é corrente especial" to "corrente"
        )
        for ((raw, secret) in cases) {
            val text = humanizeEngineText(raw, UserAction.GENERIC)
            assertFalse("$raw -> $text", text.contains(secret))
            assertClean(text)
        }
    }

    @Test
    fun ownStoreMessagesStillPass() {
        val own = listOf(
            "Arquivo da lista não encontrado no armazenamento local. " +
                "Atualize para baixar de novo.",
            "Arquivo da lista acima do limite de tamanho e foi ignorado.",
            "A lista salva não tem regras suportadas e foi ignorada.",
            "Não foi possível ler as listas salvas. Toque em tentar " +
                "de novo; se continuar, reinstale as listas.",
            "App não iniciado.",
            "Limite de 20 listas instaladas. Remova uma para instalar outra.",
            "Já há um download em andamento.",
            "Lista não encontrada.",
            "Aguarde a operação em andamento nesta lista.",
            "Nenhuma regra suportada encontrada. Confira se o link " +
                "é de uma lista de filtros (EasyList/hosts).",
            "Limite de armazenamento das listas atingido. " +
                "Remova uma lista para liberar espaço.",
            "Não foi possível salvar a lista no aparelho.",
            "Redirecionamentos demais ao baixar a lista.",
            "Redirecionamento inválido do servidor.",
            "Redirecionamento para endereço não permitido foi barrado.",
            "Redirecionamento para endereço da rede local foi barrado.",
            "Lista maior que o limite de 10 MB.",
            "A lista baixada está vazia.",
            "Informe o link da lista.",
            "O link não pode ter espaços.",
            "Link inválido.",
            "Link HTTP precisa de confirmação.",
            "Use um link HTTPS de lista de filtros.",
            "Link com usuário/senha não é aceito.",
            "Link sem host válido. Confira o endereço " +
                "(domínio com ponto, localhost ou IP).",
            "O conteúdo baixado não é uma lista de texto.",
            "O conteúdo baixado não parece texto UTF-8 válido.",
            "O link retornou uma página web, não uma lista de filtros.",
            "O servidor enviou a lista compactada (gzip), formato " +
                "não suportado; a lista salva foi mantida. " +
                "Use o link da lista em texto puro.",
            // Templates com contagens de 4+ dígitos passam só exatos.
            "A lista nova tem muito menos regras que a salva " +
                "(450 contra 12000); a salva foi mantida. Se a redução " +
                "for intencional, remova a lista e instale de novo.",
            "O conteúdo baixado quase não tem regras suportadas " +
                "(12 em 3400 linhas); não parece uma lista de " +
                "filtros de bloqueio.",
            "Download incompleto da lista (123456 de 789012 bytes); " +
                "a lista salva foi mantida."
        )
        for (message in own) {
            assertEquals(
                message,
                message,
                humanizeEngineText(message, UserAction.FILTER)
            )
        }
    }

    @Test
    fun batchSummaryHonest() {
        assertNull(batchSummary("excluído", 0, emptyList()))
        assertEquals(
            "1 download excluído.",
            batchSummary("excluído", 1, emptyList())
        )
        assertEquals(
            "3 downloads pausados.",
            batchSummary("pausado", 3, emptyList())
        )
        val partial = batchSummary(
            "excluído", 2, listOf("O download ainda está parando.")
        )!!
        assertTrue(partial, partial.contains("2 de 3"))
        assertTrue(partial, partial.contains("1 falhou"))
        val none = batchSummary(
            "retomado", 0,
            listOf("Este download não existe mais.", "Sem conexão.")
        )!!
        assertTrue(none, none.contains("Nenhum download foi retomado"))
        assertTrue(none, none.contains("2 falhas"))
    }

    @Test
    fun ownHlsMessagesStillPass() {
        val progress =
            "Vídeo HLS em partes: segmento 1234 de 5678 • 1280×720 • " +
                "2,8 Mb/s • H.264 + AAC"
        assertEquals(progress, humanizeEngineText(progress))
        val invalid = "Esta playlist HLS está num formato que o FluxDL " +
            "não consegue baixar (endereço fora de http/https na " +
            "playlist). Tente outro link ou outra qualidade."
        assertEquals(invalid, humanizeEngineText(invalid))
        val refused = "O servidor recusou um pedaço do vídeo (403). " +
            "O link pode ter expirado ou exigir login; exclua este " +
            "item e baixe de novo pela página."
        assertEquals(refused, humanizeEngineText(refused))
        val proxyPaused = "Pausado porque o proxy foi ligado nas " +
            "Configurações e o vídeo HLS ainda não baixa pelo proxy, " +
            "para não vazar fora dele. Desligue o proxy e retome."
        assertEquals(proxyPaused, humanizeEngineText(proxyPaused))
        // Mensagens com "chave" passam exatas, sem cair no fallback.
        val chavePerdida = "A chave deste vídeo HLS se perdeu. Toque " +
            "em tentar de novo para buscar os pedaços que faltam."
        assertEquals(chavePerdida, humanizeEngineText(chavePerdida))
        val chaveTamanho = "A chave deste vídeo HLS veio num tamanho " +
            "que o FluxDL não reconhece. Tente outra qualidade."
        assertEquals(chaveTamanho, humanizeEngineText(chaveTamanho))
        val naoAbriu = "Um pedaço deste vídeo não abriu com a chave " +
            "da playlist. Toque em tentar de novo; se repetir, pegue " +
            "um link novo na página."
        assertEquals(naoAbriu, humanizeEngineText(naoAbriu))
        // Template não é passe livre: dado a mais cai no fallback.
        val poisoned = "$progress token=segredo123456"
        assertFalse(humanizeEngineText(poisoned).contains("segredo"))
    }
}
