package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.AD_FILTER_MAX_TOTAL_RULES
import com.deividpapps.fluxdl.data.AdBlockSnapshot
import com.deividpapps.fluxdl.data.BUILTIN_FILTER_DOMAINS
import com.deividpapps.fluxdl.data.BrowserNavigationDecision
import com.deividpapps.fluxdl.data.FilterListInfo
import com.deividpapps.fluxdl.data.addSniffCandidate
import com.deividpapps.fluxdl.data.buildAdBlockSnapshot
import com.deividpapps.fluxdl.data.decodeFilterListText
import com.deividpapps.fluxdl.data.decideBrowserNavigation
import com.deividpapps.fluxdl.data.enabledAfterFilterListDownload
import com.deividpapps.fluxdl.data.fallbackFilterListName
import com.deividpapps.fluxdl.data.filterContentEncodingError
import com.deividpapps.fluxdl.data.filterDownloadIntegrityError
import com.deividpapps.fluxdl.data.filterListSanityError
import com.deividpapps.fluxdl.data.filterCapOtherRules
import com.deividpapps.fluxdl.data.filterTotalRulesError
import com.deividpapps.fluxdl.data.filterRedirectToLocalAllowed
import com.deividpapps.fluxdl.data.isFilterListStale
import com.deividpapps.fluxdl.data.isKnownPopunderUrl
import com.deividpapps.fluxdl.data.isLocalOrPrivateFilterHost
import com.deividpapps.fluxdl.data.normalizeFilterDomain
import com.deividpapps.fluxdl.data.parseFilterList
import com.deividpapps.fluxdl.data.shouldBlockBrowserSubRequest
import com.deividpapps.fluxdl.data.shouldExcludeSniffCandidate
import com.deividpapps.fluxdl.data.validateFilterListUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdBlockFiltersTest {

    private fun snapshotOf(text: String): AdBlockSnapshot =
        buildAdBlockSnapshot(
            enabled = true,
            builtinEnabled = false,
            activeLists = listOf(parseFilterList(text))
        )

    @Test
    fun parserLeTituloDominiosExcecoesEHosts() {
        val parsed = parseFilterList(
            """
            [Adblock Plus 2.0]
            ! Title: Minha Lista
            ! comentário qualquer
            ||ads.example.com^
            ||tracker.example.net/banner/*
            @@||ads.example.com^
            plain.example.org
            *.wild.example.org
            0.0.0.0 hosts.example.com extra.example.com # comentário
            127.0.0.1 local.example.com
            """.trimIndent()
        )
        assertEquals("Minha Lista", parsed.title)
        // ads + tracker(path) + plain + wild + hosts + extra + local
        assertEquals(7, parsed.blockRuleCount)
        assertEquals(1, parsed.exceptionRuleCount)
        assertEquals(0, parsed.ignoredRuleCount)
    }

    @Test
    fun parserContaCosmeticasENaoSuportadasSemFingir() {
        val parsed = parseFilterList(
            """
            example.com##.ad-banner
            example.com#@#.ad-banner
            /regex.*anuncio/
            |https://ads.example.com/banner
            ||ads.example.com^${'$'}domain=site.com
            ||ads.example.com^${'$'}important
            ||ok.example.com^${'$'}third-party
            linha invalida com espacos
            """.trimIndent()
        )
        assertEquals(2, parsed.cosmeticRuleCount)
        assertEquals(5, parsed.unsupportedRuleCount)
        assertEquals(1, parsed.blockRuleCount)
        assertEquals(7, parsed.ignoredRuleCount)
    }

    @Test
    fun matchDominioSubdominioEExcecao() {
        val snapshot = snapshotOf(
            """
            ||ads.example.com^
            @@||safe.ads.example.com^
            """.trimIndent()
        )
        assertTrue(snapshot.shouldBlock("ads.example.com", "/", "site.com"))
        assertTrue(snapshot.shouldBlock("cdn.ads.example.com", "/", "site.com"))
        assertFalse(snapshot.shouldBlock("safe.ads.example.com", "/", "site.com"))
        assertFalse(snapshot.shouldBlock("example.com", "/", "site.com"))
        // Nunca casa por substring.
        assertFalse(snapshot.shouldBlock("notads.example.com", "/", "site.com"))
        assertFalse(snapshot.shouldBlock("ads.example.com.evil.com", "/", "site.com"))
    }

    @Test
    fun matchCaminhoEExcecaoDeCaminho() {
        val snapshot = snapshotOf(
            """
            ||example.com/ads/*
            @@||example.com/ads/house
            """.trimIndent()
        )
        assertTrue(snapshot.shouldBlock("example.com", "/ads/banner.js", "site.com"))
        assertTrue(snapshot.shouldBlock("www.example.com", "/ads/x", "site.com"))
        assertFalse(snapshot.shouldBlock("example.com", "/ads/house", "site.com"))
        assertFalse(snapshot.shouldBlock("example.com", "/conteudo", "site.com"))
    }

    @Test
    fun escopoThirdPartyEFirstParty() {
        val snapshot = snapshotOf(
            """
            ||third.example.com^${'$'}third-party
            ||first.example.com^${'$'}first-party
            """.trimIndent()
        )
        // Vindo de outro site: third-party bloqueia, first-party não.
        assertTrue(snapshot.shouldBlock("third.example.com", "/", "site.com"))
        assertFalse(snapshot.shouldBlock("first.example.com", "/", "site.com"))
        // Mesmo site (subdomínio da página): inverte.
        assertFalse(
            snapshot.shouldBlock("third.example.com", "/", "www.example.com")
        )
        assertTrue(
            snapshot.shouldBlock("first.example.com", "/", "www.example.com")
        )
        // Sem página (primeira navegação): nenhum dos dois.
        assertFalse(snapshot.shouldBlock("third.example.com", "/", null))
    }

    @Test
    fun geralDesligadoNaoBloqueiaEBuiltinDesativavel() {
        val off = buildAdBlockSnapshot(
            enabled = false, builtinEnabled = true, activeLists = emptyList()
        )
        assertFalse(off.shouldBlock("doubleclick.net", "/", "site.com"))

        val semBuiltin = buildAdBlockSnapshot(
            enabled = true, builtinEnabled = false, activeLists = emptyList()
        )
        assertFalse(semBuiltin.shouldBlock("doubleclick.net", "/", "site.com"))

        val comBuiltin = AdBlockSnapshot.builtinOnly()
        assertTrue(comBuiltin.shouldBlock("doubleclick.net", "/", "site.com"))
        assertEquals(BUILTIN_FILTER_DOMAINS.size, comBuiltin.activeBlockRuleCount)
    }

    @Test
    fun hostEssencialNuncaBloqueiaMesmoEmListaDoUsuario() {
        val snapshot = snapshotOf("||github.com^\n||youtube.com^")
        assertFalse(snapshot.shouldBlock("github.com", "/", "site.com"))
        assertFalse(snapshot.shouldBlock("www.youtube.com", "/", "site.com"))
    }

    @Test
    fun essencialNaoAnulaRegraExplicitaEmSubdominio() {
        // Regra ampla no domínio essencial: CDN/desafio protegido.
        val ampla = snapshotOf("||cloudflare.com^\n||googlevideo.com^")
        assertFalse(
            ampla.shouldBlock("challenges.cloudflare.com", "/", "site.com")
        )
        assertFalse(
            ampla.shouldBlock("rr1.googlevideo.com", "/", "site.com")
        )
        // Regra explícita mais específica que o essencial: bloqueia
        // esse subdomínio (antes o pai essencial anulava a regra).
        val explicita = snapshotOf(
            "||ads.cloudflare.com^\n||tracker.youtube.com^"
        )
        assertTrue(
            explicita.shouldBlock("ads.cloudflare.com", "/", "site.com")
        )
        assertTrue(
            explicita.shouldBlock("x.ads.cloudflare.com", "/", "site.com")
        )
        assertTrue(
            explicita.shouldBlock("tracker.youtube.com", "/", "site.com")
        )
        // Subdomínio essencial sem regra explícita continua livre.
        assertFalse(
            explicita.shouldBlock("challenges.cloudflare.com", "/", "site.com")
        )
        // Exceção no nível essencial vence o bloqueio específico.
        val comExcecao = snapshotOf(
            "||ads.cloudflare.com^\n@@||cloudflare.com^"
        )
        assertFalse(
            comExcecao.shouldBlock("ads.cloudflare.com", "/", "site.com")
        )
        // Host exato essencial (login) intocável mesmo com regra nele.
        val login = snapshotOf("||accounts.google.com^")
        assertFalse(
            login.shouldBlock("accounts.google.com", "/", "site.com")
        )
    }

    @Test
    fun sniffUsaMesmaDecisaoDoSubRecurso() {
        val snapshot = snapshotOf(
            "||ads.example.com^\n" +
                "||third.example.com^\$third-party\n" +
                "||first.example.com^\$first-party"
        )
        val page = "https://site.com/watch"
        // Anúncio detectado não entra na lista.
        assertTrue(
            shouldExcludeSniffCandidate(
                "https://ads.example.com/v.mp4", page, snapshot
            )
        )
        // $third-party vale igual no sniff (antes sem pageHost não valia).
        assertTrue(
            shouldExcludeSniffCandidate(
                "https://third.example.com/v.mp4", page, snapshot
            )
        )
        assertFalse(
            shouldExcludeSniffCandidate(
                "https://first.example.com/v.mp4", page, snapshot
            )
        )
        // Mesmo site: $first-party exclui, $third-party não.
        val ownPage = "https://www.example.com/watch"
        assertTrue(
            shouldExcludeSniffCandidate(
                "https://first.example.com/v.mp4", ownPage, snapshot
            )
        )
        assertFalse(
            shouldExcludeSniffCandidate(
                "https://third.example.com/v.mp4", ownPage, snapshot
            )
        )
        // Host exato da página isento igual ao sub-recurso; popunder
        // fora mesmo com snapshot vazio/desligado.
        assertFalse(
            shouldExcludeSniffCandidate(
                "https://ads.example.com/v.mp4",
                "https://ads.example.com/",
                snapshot
            )
        )
        assertTrue(
            shouldExcludeSniffCandidate(
                "https://popads.net/v.mp4", page,
                AdBlockSnapshot.disabled()
            )
        )
        // Consistência direta com a decisão de sub-recurso.
        assertEquals(
            shouldBlockBrowserSubRequest(
                "https://third.example.com/v.mp4", "site.com", snapshot
            ),
            shouldExcludeSniffCandidate(
                "https://third.example.com/v.mp4", page, snapshot
            )
        )
    }

    @Test
    fun tetoAgregadoDeRegras() {
        // Instalação: soma das outras + nova acima do teto recusa.
        assertNull(
            filterTotalRulesError(AD_FILTER_MAX_TOTAL_RULES - 10, 10)
        )
        assertTrue(
            filterTotalRulesError(AD_FILTER_MAX_TOTAL_RULES - 10, 11) != null
        )
        // Snapshot: trunca contando, duplicada não consome orçamento.
        val big = parseFilterList(
            (1..50).joinToString("\n") { "||ads$it.example.com^" }
        )
        val snapshot = buildAdBlockSnapshot(
            enabled = true,
            builtinEnabled = false,
            activeLists = listOf(big, big)
        )
        assertEquals(50, snapshot.activeBlockRuleCount)
        assertEquals(0, snapshot.truncatedRuleCount)
        // Acima do teto: entra até o teto e conta o excedente.
        val capped = buildAdBlockSnapshot(
            enabled = true,
            builtinEnabled = false,
            activeLists = listOf(big),
            maxTotalRules = 30
        )
        assertEquals(30, capped.activeBlockRuleCount)
        assertEquals(20, capped.truncatedRuleCount)
    }

    @Test
    fun subRequisicaoUsaSnapshotInstalado() {
        val snapshot = snapshotOf("||ads.example.com^")
        assertTrue(
            shouldBlockBrowserSubRequest(
                "https://ads.example.com/banner.js", "site.com", snapshot
            )
        )
        // Host da própria página nunca é barrado como sub-requisição.
        assertFalse(
            shouldBlockBrowserSubRequest(
                "https://ads.example.com/banner.js", "ads.example.com", snapshot
            )
        )
    }

    @Test
    fun duplicadasContadasSemInflarRegras() {
        val parsed = parseFilterList(
            "||ads.example.com^\n||ads.example.com^\nads.example.com"
        )
        assertEquals(1, parsed.blockRuleCount)
        assertEquals(2, parsed.duplicateRuleCount)
    }

    @Test
    fun dominioInvalidoRejeitado() {
        assertEquals("ads.example.com", normalizeFilterDomain("*.Ads.Example.COM."))
        assertEquals(null, normalizeFilterDomain("sem-ponto"))
        assertEquals(null, normalizeFilterDomain("192.168.0.1"))
        assertEquals(null, normalizeFilterDomain("-bad.example.com"))
        assertEquals(null, normalizeFilterDomain("bad_domain!.com"))
        assertEquals("localhost", normalizeFilterDomain("localhost"))
    }

    @Test
    fun urlDaListaValidada() {
        assertTrue(
            validateFilterListUrl(
                "https://easylist.to/easylist/easylist.txt", false
            ).isSuccess
        )
        // HTTP só com confirmação explícita.
        assertTrue(
            validateFilterListUrl("http://example.com/lista.txt", false)
                .isFailure
        )
        assertTrue(
            validateFilterListUrl("http://example.com/lista.txt", true)
                .isSuccess
        )
        // Esquemas perigosos e credencial embutida nunca passam.
        assertTrue(validateFilterListUrl("file:///etc/passwd", true).isFailure)
        assertTrue(
            validateFilterListUrl("content://com.exemplo/lista", true).isFailure
        )
        assertTrue(
            validateFilterListUrl("javascript:alert(1)", true).isFailure
        )
        assertTrue(
            validateFilterListUrl("https://user:pass@example.com/l.txt", false)
                .isFailure
        )
        assertTrue(validateFilterListUrl("https://", false).isFailure)
        assertTrue(validateFilterListUrl("", false).isFailure)
        // Fragmento é removido na normalização.
        assertEquals(
            "https://example.com/lista.txt",
            validateFilterListUrl(
                "https://example.com/lista.txt#secao", false
            ).getOrThrow()
        )
    }

    @Test
    fun nomeFallbackEVencimento() {
        assertEquals(
            "Easylist",
            fallbackFilterListName("https://easylist.to/easylist/easylist.txt")
        )
        val info = FilterListInfo(
            id = "x", name = "X", url = "https://example.com/x.txt",
            enabled = true, updatedAtMs = 1_000L
        )
        assertFalse(isFilterListStale(info, 1_000L + 6L * 24 * 3600 * 1000))
        assertTrue(isFilterListStale(info, 1_000L + 8L * 24 * 3600 * 1000))
        assertFalse(
            isFilterListStale(
                info.copy(enabled = false),
                1_000L + 30L * 24 * 3600 * 1000
            )
        )
    }

    @Test
    fun atualizarListaDesativadaNaoReativa() {
        // Atualização preserva a escolha do usuário nos dois sentidos.
        assertFalse(
            enabledAfterFilterListDownload(
                existingEnabled = false, explicitInstall = false
            )
        )
        assertTrue(
            enabledAfterFilterListDownload(
                existingEnabled = true, explicitInstall = false
            )
        )
        // Só reinstalação explícita na tela reativa; lista nova nasce ativa.
        assertTrue(
            enabledAfterFilterListDownload(
                existingEnabled = false, explicitInstall = true
            )
        )
        assertTrue(
            enabledAfterFilterListDownload(
                existingEnabled = null, explicitInstall = false
            )
        )
    }

    @Test
    fun urlPercentEncodedPreservada() {
        assertEquals(
            "https://example.com/my%20list%2Bfinal.txt?token=a%2Fb%3D",
            validateFilterListUrl(
                "https://example.com/my%20list%2Bfinal.txt" +
                    "?token=a%2Fb%3D#secao",
                false
            ).getOrThrow()
        )
        // IP literal é host válido de lista (público ou rede local).
        assertTrue(
            validateFilterListUrl("https://8.8.8.8/lista.txt", false).isSuccess
        )
        assertTrue(
            validateFilterListUrl("http://192.168.0.10/lista.txt", true)
                .isSuccess
        )
        assertTrue(
            validateFilterListUrl("https://999.1.1.1/lista.txt", false)
                .isFailure
        )
    }

    @Test
    fun downloadParcialOuTruncadoRejeitado() {
        // 206 nunca substitui cache bom, mesmo com corpo "completo".
        assertTrue(filterDownloadIntegrityError(206, 100, 100) != null)
        assertTrue(filterDownloadIntegrityError(204, 0, 0) != null)
        assertTrue(filterDownloadIntegrityError(404, -1, null) != null)
        // Truncado e excesso contra o Content-Length declarado.
        assertTrue(filterDownloadIntegrityError(200, 100, 40) != null)
        assertTrue(filterDownloadIntegrityError(200, 100, 140) != null)
        // 200 exato e 200 chunked (sem declarado) são íntegros.
        assertEquals(null, filterDownloadIntegrityError(200, 100, 100))
        assertEquals(null, filterDownloadIntegrityError(200, -1, 100))
        assertEquals(null, filterDownloadIntegrityError(200, 100, null))
    }

    @Test
    fun popunderBloqueadoMesmoComBloqueadorDesligado() {
        val desligado = buildAdBlockSnapshot(
            enabled = false, builtinEnabled = true, activeLists = emptyList()
        )
        // Frame principal: BLOCK independente do toggle.
        assertEquals(
            BrowserNavigationDecision.BLOCK,
            decideBrowserNavigation(
                currentPageUrl = "https://site.example/",
                targetUrl = "https://x.popads.net/pop",
                isForMainFrame = true,
                hasGesture = true,
                isRedirect = false,
                snapshot = desligado
            )
        )
        // Embutida desativada também não afrouxa o popunder.
        val semBuiltin = buildAdBlockSnapshot(
            enabled = true, builtinEnabled = false, activeLists = emptyList()
        )
        assertEquals(
            BrowserNavigationDecision.BLOCK,
            decideBrowserNavigation(
                currentPageUrl = "https://site.example/",
                targetUrl = "https://popads.net/pop",
                isForMainFrame = true,
                hasGesture = true,
                isRedirect = false,
                snapshot = semBuiltin
            )
        )
        // Sub-requisição e iframe seguem o toggle: desligado não bloqueia.
        assertFalse(
            shouldBlockBrowserSubRequest(
                "https://x.popads.net/pop.js", "site.example", desligado
            )
        )
        assertEquals(
            BrowserNavigationDecision.ALLOW,
            decideBrowserNavigation(
                currentPageUrl = "https://site.example/",
                targetUrl = "https://x.popads.net/pop",
                isForMainFrame = false,
                hasGesture = false,
                isRedirect = false,
                snapshot = desligado
            )
        )
        // Fora do sniff de downloads em qualquer porta.
        assertTrue(isKnownPopunderUrl("https://x.popads.net/arquivo.zip"))
        assertTrue(
            addSniffCandidate(
                emptyList(), "https://x.popads.net/arquivo.zip"
            ).isEmpty()
        )
        assertFalse(isKnownPopunderUrl("https://example.com/arquivo.zip"))
    }

    @Test
    fun sufixoPublicoNaoViraRegra() {
        assertEquals(null, normalizeFilterDomain("co.uk"))
        assertEquals(null, normalizeFilterDomain("github.io"))
        assertEquals(null, normalizeFilterDomain("com.br"))
        assertEquals("example.co.uk", normalizeFilterDomain("example.co.uk"))
        assertEquals("user.github.io", normalizeFilterDomain("user.github.io"))
        assertEquals("example.com", normalizeFilterDomain("example.com"))
        // Na lista, a regra do sufixo conta como não suportada.
        val parsed = parseFilterList("||co.uk^\n||example.co.uk^")
        assertEquals(1, parsed.blockRuleCount)
        assertEquals(1, parsed.unsupportedRuleCount)
    }

    @Test
    fun bomTratadoEHtmlRejeitado() {
        val parsed = parseFilterList(
            "\uFEFF! Title: Com BOM\n||ads.example.com^"
        )
        assertEquals("Com BOM", parsed.title)
        assertEquals(1, parsed.blockRuleCount)

        val comBom = decodeFilterListText(
            "\uFEFF||ads.example.com^".toByteArray(Charsets.UTF_8)
        ).getOrThrow()
        assertFalse(comBom.startsWith("\uFEFF"))

        // HTML disfarçado com comentário antes também é rejeitado.
        assertTrue(
            decodeFilterListText(
                "<!-- erro --><html><head><title>Login</title>"
                    .toByteArray(Charsets.UTF_8)
            ).isFailure
        )
    }

    @Test
    fun hostLocalOuPrivadoReconhecido() {
        assertTrue(isLocalOrPrivateFilterHost("localhost"))
        assertTrue(isLocalOrPrivateFilterHost("foo.localhost"))
        assertTrue(isLocalOrPrivateFilterHost("nas.local"))
        assertTrue(isLocalOrPrivateFilterHost("127.0.0.1"))
        assertTrue(isLocalOrPrivateFilterHost("192.168.1.10"))
        assertTrue(isLocalOrPrivateFilterHost("10.0.0.5"))
        assertTrue(isLocalOrPrivateFilterHost("172.16.0.1"))
        assertTrue(isLocalOrPrivateFilterHost("169.254.1.1"))
        assertTrue(isLocalOrPrivateFilterHost("::1"))
        assertTrue(isLocalOrPrivateFilterHost("0:0:0:0:0:0:0:1"))
        assertTrue(isLocalOrPrivateFilterHost("::ffff:192.168.0.1"))
        assertTrue(isLocalOrPrivateFilterHost("fe80::1"))
        assertTrue(
            validateFilterListUrl("https://[::1]/lista.txt", false).isSuccess
        )
        assertFalse(isLocalOrPrivateFilterHost("example.com"))
        assertFalse(isLocalOrPrivateFilterHost("8.8.8.8"))
        assertFalse(isLocalOrPrivateFilterHost("172.32.0.1"))
        assertFalse(isLocalOrPrivateFilterHost(null))
    }

    @Test
    fun redirectLocalJulgadoPorSalto() {
        // Público nunca manda pra rede local do usuário.
        assertFalse(
            filterRedirectToLocalAllowed(
                "https://example.com/lista.txt",
                "https://192.168.1.10/lista.txt"
            )
        )
        // Local -> público -> local: o segundo salto parte de host
        // público, então é barrado mesmo com a lista começando local.
        assertTrue(
            filterRedirectToLocalAllowed(
                "http://192.168.1.10/lista.txt",
                "https://example.com/lista.txt"
            )
        )
        assertFalse(
            filterRedirectToLocalAllowed(
                "https://example.com/lista.txt",
                "http://localhost:8080/lista.txt"
            )
        )
        // Dentro da própria rede e público -> público passam.
        assertTrue(
            filterRedirectToLocalAllowed(
                "http://nas.local/lista.txt",
                "http://192.168.1.10/lista.txt"
            )
        )
        assertTrue(
            filterRedirectToLocalAllowed(
                "https://example.com/lista.txt",
                "https://cdn.example.net/lista.txt"
            )
        )
    }

    @Test
    fun corpoCompactadoTemErroClaro() {
        assertEquals(null, filterContentEncodingError(null))
        assertEquals(null, filterContentEncodingError("identity"))
        assertEquals(null, filterContentEncodingError(" Identity "))
        assertTrue(filterContentEncodingError("gzip")!!.contains("gzip"))
        assertTrue(filterContentEncodingError("br") != null)
    }

    @Test
    fun pisoDeSanidadeDaLista() {
        // Queda drástica em atualização mantém o cache (erro).
        assertTrue(
            filterListSanityError(
                existingSupportedRules = 10_000,
                newSupportedRules = 100,
                meaningfulLines = 120
            ) != null
        )
        // Redução normal e lista pequena nova passam.
        assertEquals(
            null,
            filterListSanityError(10_000, 9_000, 12_000)
        )
        assertEquals(null, filterListSanityError(0, 3, 3))
        // Muitas linhas, quase nenhuma regra: não é lista de bloqueio.
        assertTrue(
            filterListSanityError(
                existingSupportedRules = 0,
                newSupportedRules = 2,
                meaningfulLines = 500
            ) != null
        )
    }

    @Test
    fun estatisticasDoSnapshotPublicado() {
        val desligado = buildAdBlockSnapshot(
            enabled = false, builtinEnabled = true,
            activeLists = listOf(parseFilterList("||ads.example.com^"))
        )
        assertEquals(0, desligado.activeListCount)
        assertEquals(0, desligado.activeBlockRuleCount)

        // Duplicada entre embutida e lista conta uma vez no snapshot.
        val ligado = buildAdBlockSnapshot(
            enabled = true, builtinEnabled = true,
            activeLists = listOf(
                parseFilterList("||doubleclick.net^\n||ads.example.com^")
            )
        )
        assertEquals(2, ligado.activeListCount)
        assertEquals(
            BUILTIN_FILTER_DOMAINS.size + 1, ligado.activeBlockRuleCount
        )
    }

    @Test
    fun linhaGiganteIgnoradaSemTravar() {
        val parsed = parseFilterList(
            "||" + "a".repeat(10_000) + ".example.com^\n||ok.example.com^"
        )
        assertEquals(1, parsed.blockRuleCount)
        assertEquals(1, parsed.unsupportedRuleCount)
    }

    @Test
    fun tetoContaMetadadoDuranteCargaInicial() {
        // Instalar durante a carga inicial: parse ainda vazio não pode
        // ler zero — metadado salvo conta. Depois da carga, parse real
        // maior vence metadado velho. Desativada conta igual (ids vêm
        // de todas as instaladas, quem chama não filtra por enabled).
        assertEquals(
            300_000,
            filterCapOtherRules(
                otherListIds = listOf("a", "b"),
                parsedRuleCounts = emptyMap(),
                metadataRuleCounts = mapOf("a" to 200_000, "b" to 100_000)
            )
        )
        assertEquals(
            320_000,
            filterCapOtherRules(
                otherListIds = listOf("a", "b"),
                parsedRuleCounts = mapOf("a" to 220_000, "b" to 90_000),
                metadataRuleCounts = mapOf("a" to 200_000, "b" to 100_000)
            )
        )
        assertEquals(
            0,
            filterCapOtherRules(emptyList(), emptyMap(), emptyMap())
        )
        // Mensagem do teto não sugere desativar (não libera teto).
        val msg = filterTotalRulesError(AD_FILTER_MAX_TOTAL_RULES, 1)
        assertTrue(msg != null && "Remova" in msg)
        assertTrue(msg != null && "desativ" !in msg.lowercase())
    }
}
