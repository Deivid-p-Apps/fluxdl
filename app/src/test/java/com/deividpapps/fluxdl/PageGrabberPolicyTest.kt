package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.GrabberCandidate
import com.deividpapps.fluxdl.data.GrabberKind
import com.deividpapps.fluxdl.data.buildGrabberItems
import com.deividpapps.fluxdl.data.classifyGrabberCandidate
import com.deividpapps.fluxdl.data.GRABBER_SCAN_BUDGET_CHARS
import com.deividpapps.fluxdl.data.GRABBER_SCAN_SCRIPT
import com.deividpapps.fluxdl.data.MAX_GRABBER_JSON_CHARS
import com.deividpapps.fluxdl.data.extractGrabberCandidates
import com.deividpapps.fluxdl.data.extractGrabberDom
import com.deividpapps.fluxdl.data.extractHtmlGrabberCandidates
import com.deividpapps.fluxdl.data.filterGrabberItems
import com.deividpapps.fluxdl.data.grabberSelectAll
import com.deividpapps.fluxdl.data.extractHtmlGrabberPage
import com.deividpapps.fluxdl.data.grabberToggleKind
import com.deividpapps.fluxdl.data.stripUrlUserInfo
import com.deividpapps.fluxdl.data.linkDedupeKey
import com.deividpapps.fluxdl.data.CapturedLinkKind
import com.deividpapps.fluxdl.data.resolveGrabberUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageGrabberPolicyTest {

    private val page = "https://exemplo.com/pasta/pagina.html"

    @Test
    fun relativeResolvesToAbsolute() {
        assertEquals(
            "https://exemplo.com/pasta/foto.jpg",
            resolveGrabberUrl("foto.jpg", page)
        )
        assertEquals(
            "https://exemplo.com/raiz.zip",
            resolveGrabberUrl("/raiz.zip", page)
        )
        assertEquals(
            "https://cdn.exemplo.com/v.mp4",
            resolveGrabberUrl("//cdn.exemplo.com/v.mp4", page)
        )
        assertEquals(
            "https://exemplo.com/outra/doc.pdf",
            resolveGrabberUrl("../outra/doc.pdf", page)
        )
    }

    @Test
    fun nonHttpSchemesAreOut() {
        assertNull(resolveGrabberUrl("javascript:alert(1)", page))
        assertNull(resolveGrabberUrl("data:image/png;base64,AAAA", page))
        assertNull(resolveGrabberUrl("blob:https://exemplo.com/x", page))
        assertNull(resolveGrabberUrl("mailto:a@exemplo.com", page))
        assertNull(resolveGrabberUrl("#ancora", page))
        assertNull(resolveGrabberUrl("", page))
    }

    @Test
    fun classificationByExtensionAndMime() {
        assertEquals(
            GrabberKind.IMAGE,
            classifyGrabberCandidate("https://e.com/a.JPG?x=1")
        )
        assertEquals(
            GrabberKind.VIDEO,
            classifyGrabberCandidate("https://e.com/a.m3u8")
        )
        assertEquals(
            GrabberKind.AUDIO,
            classifyGrabberCandidate("https://e.com/a.flac")
        )
        assertEquals(
            GrabberKind.DOCUMENT,
            classifyGrabberCandidate("https://e.com/a.pdf")
        )
        assertEquals(
            GrabberKind.ARCHIVE,
            classifyGrabberCandidate("https://e.com/a.tar.gz")
        )
        assertEquals(
            GrabberKind.OTHER,
            classifyGrabberCandidate("https://e.com/app.apk")
        )
        // Mime manda sobre extensão ausente; segmento nunca entra.
        assertEquals(
            GrabberKind.VIDEO,
            classifyGrabberCandidate("https://e.com/stream", "video/mp4")
        )
        assertNull(classifyGrabberCandidate("https://e.com/seg.ts"))
        assertNull(classifyGrabberCandidate("https://e.com/seg.m4s"))
        // Link comum pra outra página não é arquivo.
        assertNull(classifyGrabberCandidate("https://e.com/outra-pagina"))
        assertNull(classifyGrabberCandidate("https://e.com/pagina.html"))
        // Tag de mídia sem extensão entra pelo sinal da tag.
        assertEquals(
            GrabberKind.IMAGE,
            classifyGrabberCandidate(
                "https://cdn.e.com/abc123", null, GrabberKind.IMAGE
            )
        )
        // a[download] declarado entra como OUTROS.
        assertEquals(
            GrabberKind.OTHER,
            classifyGrabberCandidate(
                "https://e.com/baixar?id=3", null, null, true
            )
        )
    }

    @Test
    fun dedupeUsesCanonicalKeyAndMergesSize() {
        val result = buildGrabberItems(
            candidates = listOf(
                GrabberCandidate("https://EXEMPLO.com:443/a.zip#topo"),
                GrabberCandidate(
                    "https://exemplo.com/a.zip", sizeBytes = 1234L
                ),
                // Query diferente pode ser outro arquivo: fica.
                GrabberCandidate("https://exemplo.com/a.zip?token=abc")
            ),
            pageUrl = page
        )
        assertEquals(2, result.items.size)
        assertEquals(1, result.duplicatesRemoved)
        assertEquals(1234L, result.items[0].sizeBytes)
    }

    @Test
    fun tokenNeverInDisplayName() {
        val result = buildGrabberItems(
            candidates = listOf(
                GrabberCandidate(
                    "https://user:senha@exemplo.com/relatorio.pdf" +
                        "?token=SEGREDO123&assinatura=xyz"
                )
            ),
            pageUrl = page
        )
        val item = result.items.single()
        assertEquals("relatorio.pdf", item.displayName)
        assertEquals("exemplo.com", item.host)
        assertFalse(item.displayName.contains("SEGREDO"))
        assertFalse(item.host.contains("senha"))
        // Userinfo fora da URL que baixa e da chave de dedupe:
        // segredo não vai pro lote nem pro banco.
        assertFalse(item.url.contains("senha"))
        assertFalse(item.url.contains("user"))
        assertFalse(item.dedupeKey.contains("senha"))
    }

    @Test
    fun adCandidateExcludedByInjectedDecision() {
        val result = buildGrabberItems(
            candidates = listOf(
                GrabberCandidate("https://anuncio.e.com/banner.jpg"),
                GrabberCandidate("https://exemplo.com/foto.jpg")
            ),
            pageUrl = page,
            isExcluded = { it.contains("anuncio") }
        )
        assertEquals(1, result.items.size)
        assertEquals(1, result.excludedCount)
    }

    @Test
    fun capsTruncateAndDeclare() {
        val many = (1..10).map {
            GrabberCandidate("https://exemplo.com/f$it.zip")
        }
        val capped = buildGrabberItems(
            many, page, maxItems = 3, maxScan = 100
        )
        assertEquals(3, capped.items.size)
        assertTrue(capped.truncated)
        val scanCapped = buildGrabberItems(
            many, page, maxItems = 100, maxScan = 4
        )
        assertEquals(4, scanCapped.scannedCount)
        assertTrue(scanCapped.truncated)
        val whole = buildGrabberItems(many, page)
        assertFalse(whole.truncated)
    }

    @Test
    fun alreadyExistsSignaledByDedupeKey() {
        val url = "https://exemplo.com/a.zip"
        val result = buildGrabberItems(
            listOf(GrabberCandidate(url)),
            page,
            existingDedupeKeys = setOf(
                linkDedupeKey(CapturedLinkKind.HTTP, url)
            )
        )
        assertTrue(result.items.single().alreadyExists)
        // Já-existente fora da seleção em lote.
        assertTrue(grabberSelectAll(result.items).isEmpty())
    }

    @Test
    fun filterAndBatchSelection() {
        val result = buildGrabberItems(
            listOf(
                GrabberCandidate("https://exemplo.com/foto-praia.jpg"),
                GrabberCandidate("https://exemplo.com/video.mp4"),
                GrabberCandidate("https://outro.com/foto-cidade.png")
            ),
            page
        )
        val images = filterGrabberItems(result.items, GrabberKind.IMAGE, "")
        assertEquals(2, images.size)
        val search = filterGrabberItems(result.items, null, "praia")
        assertEquals(1, search.size)
        val selected = grabberToggleKind(
            emptySet(), result.items, GrabberKind.VIDEO
        )
        assertEquals(1, selected.size)
        // Toggle de verdade: tocar de novo desmarca o tipo.
        assertTrue(
            grabberToggleKind(selected, result.items, GrabberKind.VIDEO)
                .isEmpty()
        )
        assertEquals(3, grabberSelectAll(result.items).size)
    }

    @Test
    fun domScanJsonParsed() {
        // Protocolo percent-encoded: '|' na URL e no rótulo não
        // quebra campo; flag D prova a[download] mesmo sem nome.
        val json = "[" +
            "\"G|https%3A%2F%2Fe.com%2Fa%7Cb.jpg|IMAGE||" +
            "Foto%20%7C%20praia||\"," +
            "\"G|https%3A%2F%2Fe.com%2Fb|A||Baixar|arquivo.bin|D\"," +
            "\"G|https%3A%2F%2Fe.com%2Fc|A||Sem%20nome||D\"," +
            "\"X|lixo\"]"
        val candidates = extractGrabberCandidates(json)
        assertEquals(3, candidates.size)
        assertEquals("https://e.com/a|b.jpg", candidates[0].rawUrl)
        assertEquals("Foto | praia", candidates[0].label)
        assertEquals(GrabberKind.IMAGE, candidates[0].kindHint)
        assertEquals("arquivo.bin", candidates[1].downloadName)
        assertTrue(candidates[1].declaredDownload)
        // a[download] sem nome: declarado igual ao HTML.
        assertNull(candidates[2].downloadName)
        assertTrue(candidates[2].declaredDownload)
        val built = buildGrabberItems(candidates, page)
        assertTrue(built.items.any { it.url.endsWith("/c") })
    }

    /** encodeURIComponent dos caracteres que a URL de teste usa. */
    private fun encUrl(url: String): String = url
        .replace("%", "%25").replace(":", "%3A").replace("/", "%2F")
        .replace("?", "%3F").replace("=", "%3D").replace("&", "%26")

    @Test
    fun longSignedUrlIntactThroughDomProtocol() {
        // URL assinada de CDN bem acima de 300 chars: o corte de
        // 300 é só de rótulo/nome/mime; a URL atravessa íntegra.
        val url = "https://cdn.exemplo.com/filme.mp4?sig=" +
            "a".repeat(2_000) + "&exp=1899999999"
        assertTrue(url.length > 300)
        val json = "[\"G|${encUrl(url)}|VIDEO|video%2Fmp4|||\"]"
        val dom = extractGrabberDom(json)
        assertFalse(dom.truncated)
        assertEquals(url, dom.candidates.single().rawUrl)
        val built = buildGrabberItems(dom.candidates, page)
        assertEquals(url, built.items.single().url)
        // E o script em si não corta a URL (só enc() de rótulo).
        assertTrue(GRABBER_SCAN_SCRIPT.contains("encUrl(h)"))
        assertFalse(GRABBER_SCAN_SCRIPT.contains("enc(h)"))
        assertTrue(GRABBER_SCAN_SCRIPT.contains("'T|1'"))
        // Orçamento do script abaixo do teto do parser: payload
        // do desenho nunca bate no teto.
        assertTrue(GRABBER_SCAN_BUDGET_CHARS < MAX_GRABBER_JSON_CHARS)
    }

    @Test
    fun hugeDomPayloadTruncatesDeclaredNeverSilentEmpty() {
        // Payload acima do teto do parser: lê o prefixo íntegro e
        // declara truncado — nunca folha vazia silenciosa nem URL
        // cortada no meio.
        val entries = (1..600).map { n ->
            val url = "https://cdn.exemplo.com/f$n.mp4?sig=" +
                "b".repeat(2_000) + "&exp=1"
            "\"G|${encUrl(url)}|VIDEO||||\""
        }
        val json = entries.joinToString(",", "[", "]")
        assertTrue(json.length > MAX_GRABBER_JSON_CHARS)
        val dom = extractGrabberDom(json)
        assertTrue(dom.truncated)
        assertTrue(dom.candidates.isNotEmpty())
        assertTrue(dom.candidates.size < 600)
        assertTrue(
            dom.candidates.all { it.rawUrl.endsWith("&exp=1") }
        )
        // Sentinela do script (balde/payload cortou) declara.
        val sentinel = extractGrabberDom("[\"T|1\"]")
        assertTrue(sentinel.truncated)
        assertTrue(sentinel.candidates.isEmpty())
        // Nem a primeira entrada cabe: vazio COM truncado.
        val giant = "[\"G|" + "c".repeat(MAX_GRABBER_JSON_CHARS) +
            "|VIDEO||||\"]"
        val noFit = extractGrabberDom(giant)
        assertTrue(noFit.truncated)
        assertTrue(noFit.candidates.isEmpty())
    }

    @Test
    fun htmlBucketFullDeclaresTruncatedBeforeDedupe() {
        // Balde encheu antes do dedupe: mesmo que os repetidos
        // coubessem depois, o corte é declarado.
        val html = buildString {
            repeat(3) { append("<a href=\"/mesmo.zip\">x</a>") }
        }
        val extracted = extractHtmlGrabberPage(html, maxCandidates = 2)
        assertEquals(2, extracted.candidates.size)
        assertTrue(extracted.truncated)
        val whole = extractHtmlGrabberPage(html, maxCandidates = 10)
        assertFalse(whole.truncated)
    }

    @Test
    fun htmlCandidatesExtracted() {
        val html = """
            <html><body>
            <a href="/files/manual.pdf">Manual</a>
            <a href="https://e.com/pagina">Outra página</a>
            <img src="foto.jpg" alt="Foto">
            <img srcset="grande.jpg 1024w, pequena.jpg 320w">
            <video src="filme.mp4" poster="capa.jpg"></video>
            <a href="pacote.zip?x=1&amp;y=2" download>Pacote</a>
            <script src="app.js"></script>
            </body></html>
        """.trimIndent()
        val result = buildGrabberItems(
            extractHtmlGrabberCandidates(html), page
        )
        val names = result.items.map { it.displayName }
        assertTrue(names.contains("manual.pdf"))
        assertTrue(names.contains("foto.jpg"))
        assertTrue(names.contains("grande.jpg"))
        assertTrue(names.contains("filme.mp4"))
        assertTrue(names.contains("capa.jpg"))
        assertTrue(names.contains("pacote.zip"))
        assertFalse(names.any { it.contains("app.js") })
        // &amp; desfeito na URL real.
        assertTrue(
            result.items.any { it.url.contains("x=1&y=2") }
        )
    }

    @Test
    fun detectedVideoSurvivesThousandLinks() {
        // Sonda do crítico: 1.000 links comuns + 1 vídeo detectado
        // no fim — o vídeo não some atrás do teto de scan.
        val links = (1..1000).map {
            GrabberCandidate("https://exemplo.com/pagina$it")
        }
        val video = GrabberCandidate(
            "https://cdn.exemplo.com/filme.mp4",
            kindHint = GrabberKind.VIDEO, detected = true
        )
        val result = buildGrabberItems(links + video, page)
        assertTrue(result.items.any { it.url.endsWith("filme.mp4") })
        assertTrue(result.truncated)
        // E atrás do teto de itens: 250 arquivos + vídeo detectado.
        val files = (1..250).map {
            GrabberCandidate("https://exemplo.com/f$it.zip")
        }
        val capped = buildGrabberItems(files + video, page)
        assertEquals(200, capped.items.size)
        assertTrue(capped.items.any { it.url.endsWith("filme.mp4") })
        // HTML: mil links antes do <video> também não escondem.
        val html = buildString {
            repeat(1000) { append("<a href=\"/p$it\">x</a>") }
            append("<video src=\"filme.mp4\"></video>")
        }
        val fromHtml = buildGrabberItems(
            extractHtmlGrabberCandidates(html), page
        )
        assertTrue(fromHtml.items.any { it.url.endsWith("filme.mp4") })
    }

    @Test
    fun userInfoStrippedEverywhere() {
        assertEquals(
            "https://exemplo.com/a.zip",
            resolveGrabberUrl("https://user:senha@exemplo.com/a.zip", page)
        )
        // Herdado da página/base também sai.
        assertEquals(
            "https://exemplo.com/pasta/foto.jpg",
            resolveGrabberUrl(
                "foto.jpg",
                "https://user:senha@exemplo.com/pasta/pagina.html"
            )
        )
        assertEquals(
            "https://exemplo.com:8443/a.zip?x=1",
            stripUrlUserInfo(
                "https://user:senha@exemplo.com:8443/a.zip?x=1"
            )
        )
        // '@' no caminho não é userinfo.
        assertEquals(
            "https://exemplo.com/@usuario/foto.jpg",
            stripUrlUserInfo("https://exemplo.com/@usuario/foto.jpg")
        )
    }

    @Test
    fun htmlParserProbes() {
        // Script/comentário/style: conteúdo fora.
        val scriptHtml = "<script>var x = " +
            "'<a href=\"/escondido.zip\">x</a>';</script>" +
            "<!-- <a href=\"/comentario.zip\">x</a> -->" +
            "<style>.a{background:url(/fundo.png)}</style>" +
            "<a href=\"/visivel.zip\">ok</a>"
        val scriptResult = buildGrabberItems(
            extractHtmlGrabberCandidates(scriptHtml), page
        )
        assertEquals(
            listOf("visivel.zip"),
            scriptResult.items.map { it.displayName }
        )
        // '>' dentro de atributo não perde o href/src.
        val gtHtml = "<a title=\"a > b\" href=\"/depois.zip\">x</a>" +
            "<img alt='1 > 0' src='foto.jpg'>"
        val gtResult = buildGrabberItems(
            extractHtmlGrabberCandidates(gtHtml), page
        )
        assertTrue(gtResult.items.any { it.url.endsWith("depois.zip") })
        assertTrue(gtResult.items.any { it.url.endsWith("foto.jpg") })
        // <base href> respeitado na resolução.
        val baseHtml =
            "<base href=\"https://cdn.exemplo.com/arquivos/\">" +
                "<a href=\"manual.pdf\">m</a><img src=\"foto.jpg\">"
        val extracted = extractHtmlGrabberPage(baseHtml)
        assertEquals(
            "https://cdn.exemplo.com/arquivos/", extracted.baseHref
        )
        val baseResult = buildGrabberItems(
            extracted.candidates,
            resolveGrabberUrl(extracted.baseHref!!, page)!!
        )
        assertTrue(
            baseResult.items.any {
                it.url == "https://cdn.exemplo.com/arquivos/manual.pdf"
            }
        )
        // type=image/* em <a> pra página não classifica como imagem;
        // mime de <source> de vídeo continua valendo.
        val typeHtml =
            "<a type=\"image/png\" href=\"/pagina.html\">p</a>" +
                "<a type=\"image/png\" href=\"/sem-extensao\">s</a>" +
                "<video><source src=\"/stream\" " +
                "type=\"video/mp4\"></video>"
        val typeResult = buildGrabberItems(
            extractHtmlGrabberCandidates(typeHtml), page
        )
        assertEquals(1, typeResult.items.size)
        assertEquals(GrabberKind.VIDEO, typeResult.items.single().kind)
        assertNull(
            classifyGrabberCandidate(
                "https://e.com/pagina.html", "image/png"
            )
        )
        // a[download] sem nome no HTML: declarado, entra como arquivo.
        val dlHtml = "<a href=\"/baixar?id=3\" download>x</a>"
        val dlResult = buildGrabberItems(
            extractHtmlGrabberCandidates(dlHtml), page
        )
        assertEquals(1, dlResult.items.size)
        assertEquals(GrabberKind.OTHER, dlResult.items.single().kind)
    }
}
