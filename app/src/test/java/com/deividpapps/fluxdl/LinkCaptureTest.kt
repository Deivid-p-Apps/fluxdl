package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.CapturedLinkKind
import com.deividpapps.fluxdl.data.addIgnoredClipboardHash
import com.deividpapps.fluxdl.data.isWholesaleReplacement
import com.deividpapps.fluxdl.data.mergePendingFailed
import com.deividpapps.fluxdl.data.clipboardOffer
import com.deividpapps.fluxdl.data.exportLinksText
import com.deividpapps.fluxdl.data.extractAllLinks
import com.deividpapps.fluxdl.data.linkDedupeKey
import com.deividpapps.fluxdl.data.magnetInfoHashHex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkCaptureTest {

    private val magnet = "magnet:?xt=urn:btih:" + "a".repeat(40) + "&dn=ubuntu.iso"

    @Test
    fun extractsAllInOrderWithDedupe() {
        val text = """
            baixa https://Exemplo.com:443/arquivo.zip?token=abc#parte e
            de novo https://exemplo.com/arquivo.zip?token=abc
            magnet aqui: $magnet valeu
            outro http://site.com/outro.mp4.
            magnet repetido magnet:?xt=urn:btih:${"A".repeat(40)}&dn=outro-nome
        """.trimIndent()
        val result = extractAllLinks(text)
        assertEquals(3, result.links.size)
        assertEquals(CapturedLinkKind.HTTP, result.links[0].kind)
        assertEquals(CapturedLinkKind.MAGNET, result.links[1].kind)
        assertEquals(CapturedLinkKind.HTTP, result.links[2].kind)
        assertEquals(2, result.duplicatesRemoved)
        assertFalse(result.truncated)
    }

    @Test
    fun invalidCandidatesDoNotStopSearch() {
        val result = extractAllLinks(
            "http:// solto, magnet:?dn=sem-hash e https://ok.com/a.zip"
        )
        assertEquals(1, result.links.size)
        assertEquals("https://ok.com/a.zip", result.links[0].value)
        assertTrue(extractAllLinks(null).links.isEmpty())
        assertTrue(extractAllLinks("sem link nenhum").links.isEmpty())
    }

    @Test
    fun labelNeverLeaksSecret() {
        val link = extractAllLinks(
            "https://user:senha@exemplo.com:8443/pasta/arquivo%20final.zip?token=SEGREDO"
        ).links.single()
        assertEquals("exemplo.com:8443/arquivo final.zip", link.label)
        assertFalse(link.label.contains("SEGREDO"))
        assertFalse(link.label.contains("senha"))
        // Hash persistido não contém o link nem o token.
        assertEquals(64, link.hash.length)
        assertFalse(link.hash.contains("SEGREDO"))
    }

    @Test
    fun magnetLabelAndBase32Hash() {
        val link = extractAllLinks(magnet).links.single()
        assertEquals("ubuntu.iso", link.label)
        // Base32 do mesmo infohash zero... usa vetor conhecido:
        // 32x 'a' em base32 = 20 bytes zero? 'a' vale 0 no alfabeto.
        assertEquals(
            "0".repeat(40),
            magnetInfoHashHex("magnet:?xt=urn:btih:" + "a".repeat(32))
        )
        assertNull(magnetInfoHashHex("magnet:?dn=x"))
        assertNull(magnetInfoHashHex("magnet:?xt=urn:btih:xyz"))
    }

    @Test
    fun dedupeKeyNormalization() {
        assertEquals(
            linkDedupeKey(CapturedLinkKind.HTTP, "HTTPS://EXEMPLO.com:443/a.zip#x"),
            linkDedupeKey(CapturedLinkKind.HTTP, "https://exemplo.com/a.zip")
        )
        // Query diferente = link diferente (pode ser outro arquivo).
        assertTrue(
            linkDedupeKey(CapturedLinkKind.HTTP, "https://e.com/a.zip?t=1") !=
                linkDedupeKey(CapturedLinkKind.HTTP, "https://e.com/a.zip?t=2")
        )
        // Porta fora do padrão diferencia.
        assertTrue(
            linkDedupeKey(CapturedLinkKind.HTTP, "https://e.com:8443/a.zip") !=
                linkDedupeKey(CapturedLinkKind.HTTP, "https://e.com/a.zip")
        )
    }

    @Test
    fun clipboardDecision() {
        val clip = "olha https://exemplo.com/arquivo.zip"
        val offer = clipboardOffer(clip, true, emptySet(), emptySet(), emptySet())
        assertEquals("https://exemplo.com/arquivo.zip", offer?.value)
        // Desligado nas configurações: nunca oferece.
        assertNull(clipboardOffer(clip, false, emptySet(), emptySet(), emptySet()))
        // Ignorado antes: nunca volta.
        assertNull(
            clipboardOffer(clip, true, setOf(offer!!.hash), emptySet(), emptySet())
        )
        // Já oferecido nesta sessão: não repete.
        assertNull(
            clipboardOffer(clip, true, emptySet(), setOf(offer.hash), emptySet())
        )
        // Já é um download existente: não oferece.
        assertNull(
            clipboardOffer(
                clip, true, emptySet(), emptySet(), setOf(offer.dedupeKey)
            )
        )
        // HLS já em download: dedupe só pelo hash da fonte (sem URL
        // com token guardada) também não reoferece.
        assertNull(
            clipboardOffer(
                clip, true, emptySet(), emptySet(),
                setOf("sha256:" + offer.hash)
            )
        )
        // Magnet também é oferecido.
        assertEquals(
            CapturedLinkKind.MAGNET,
            clipboardOffer(magnet, true, emptySet(), emptySet(), emptySet())?.kind
        )
        assertNull(clipboardOffer("texto sem link", true, emptySet(), emptySet(), emptySet()))
    }

    @Test
    fun exportDedupesAndSkipsNonHttp() {
        val text = exportLinksText(
            listOf(
                "https://exemplo.com/a.zip",
                "HTTPS://EXEMPLO.com:443/a.zip#frag",
                magnet,
                "https://exemplo.com/b.zip",
                ""
            )
        )
        assertEquals(
            "https://exemplo.com/a.zip\nhttps://exemplo.com/b.zip",
            text
        )
        // Exportar -> importar não duplica.
        assertEquals(2, extractAllLinks(text).links.size)
    }

    @Test
    fun invalidHttpDoesNotSkipMagnet() {
        val result = extractAllLinks(
            "http:// solto $magnet https://ok.com/a.zip"
        )
        assertEquals(2, result.links.size)
        assertEquals(CapturedLinkKind.MAGNET, result.links[0].kind)
        assertEquals("https://ok.com/a.zip", result.links[1].value)
    }

    @Test
    fun invalidMagnetTrackerIsNotDownload() {
        val result = extractAllLinks(
            "magnet:?dn=x&tr=https://tracker.exemplo.com/announce"
        )
        assertTrue(result.links.isEmpty())
    }

    @Test
    fun ipv6DedupeKey() {
        assertEquals(
            linkDedupeKey(CapturedLinkKind.HTTP, "https://[::1]/a.zip"),
            linkDedupeKey(CapturedLinkKind.HTTP, "https://[::1]:443/a.zip")
        )
        assertTrue(
            linkDedupeKey(CapturedLinkKind.HTTP, "https://[::1]:8443/a.zip") !=
                linkDedupeKey(CapturedLinkKind.HTTP, "https://[::1]/a.zip")
        )
    }

    @Test
    fun labelStripsBidiAndControl() {
        val link = extractAllLinks(
            "https://exemplo.com/arquivo%E2%80%AEgpj.exe%0A.zip"
        ).links.single()
        assertFalse(link.label.contains('\u202E'))
        assertFalse(link.label.contains('\n'))
    }

    @Test
    fun base32AndHexSameTorrent() {
        val hex = "0123456789abcdeffedcba9876543210deadbeef"
        val base32 = "aerukz4jvpg677w4xkmhmvbscdpk3pxp"
        assertEquals(hex, magnetInfoHashHex("magnet:?xt=urn:btih:$base32"))
        val result = extractAllLinks(
            "magnet:?xt=urn:btih:$hex magnet:?xt=urn:btih:$base32"
        )
        assertEquals(1, result.links.size)
        assertEquals(1, result.duplicatesRemoved)
    }

    @Test
    fun ignoredLruEvictsOldestNotNewest() {
        var list = (1..200).map { "%064d".format(it) }
        val newest = "f".repeat(64)
        list = addIgnoredClipboardHash(list, newest)
        assertEquals(200, list.size)
        assertTrue(newest in list)
        assertFalse("%064d".format(1) in list)
    }

    @Test
    fun exportSkipsWhitespaceInsideUrl() {
        assertEquals(
            "https://exemplo.com/a.zip",
            exportLinksText(
                listOf(
                    "https://exemplo.com/a.zip",
                    "https://exemplo.com/b.zip\nhttps://evil.com/x"
                )
            )
        )
    }

    @Test
    fun multiXtMagnetUsesValidHash() {
        val result = extractAllLinks(
            "magnet:?xt=urn:btih:xyz&xt=urn:btih:" + "b".repeat(40)
        )
        assertEquals(1, result.links.size)
    }

    @Test
    fun unicodeBeforeLinkDoesNotShiftToken() {
        // 'İ' (U+0130) em minúsculas vira 2 chars: índice desalinhava.
        val result = extractAllLinks("İİİ https://exemplo.com/a.zip")
        assertEquals("https://exemplo.com/a.zip", result.links.single().value)
    }

    @Test
    fun angleBracketAndCommaCsv() {
        val result = extractAllLinks(
            "<https://exemplo.com/a.zip> https://e.com/b.zip,https://e.com/c.zip"
        )
        assertEquals(
            listOf(
                "https://exemplo.com/a.zip",
                "https://e.com/b.zip",
                "https://e.com/c.zip"
            ),
            result.links.map { it.value }
        )
    }

    @Test
    fun uiTruncationDiscardsCutCandidate() {
        // Caminho da UI: texto já cortado no teto + flag de corte.
        val cut = "https://exemplo.com/completo.zip " +
            "https://exemplo.com/cortado.zip?token=abc"
        val result = extractAllLinks(cut, inputTruncated = true)
        assertEquals(1, result.links.size)
        assertTrue(result.truncated)
    }

    @Test
    fun wholesaleReplacementDetection() {
        val old = "https://exemplo.com/" + "a".repeat(500) + ".zip"
        // Colar um link único por cima: substituição.
        assertTrue(isWholesaleReplacement(old, "https://e.com/b.zip"))
        // Edição pequena no fim: não é substituição.
        assertFalse(isWholesaleReplacement(old, old + " "))
        assertFalse(isWholesaleReplacement(old, old.dropLast(1)))
        assertTrue(isWholesaleReplacement(old, ""))
        assertFalse(isWholesaleReplacement(old, old))
    }

    @Test
    fun pendingMergeNeverCutsFailedLink() {
        val failed = listOf("https://e.com/falhou.zip")
        val current = "x".repeat(100)
        val merge = mergePendingFailed(current, failed, capChars = 200)
        // Falho entra primeiro e íntegro; texto atual nunca é cortado.
        assertTrue(merge.text.startsWith("https://e.com/falhou.zip\n"))
        assertTrue(merge.remainingPending.isEmpty())
        assertFalse(merge.truncated)
        // Sem espaço sem cortar o atual: falho fica na fila.
        val mergeNoRoom = mergePendingFailed(current, failed, capChars = 110)
        assertEquals(failed, mergeNoRoom.remainingPending)
        assertEquals(current, mergeNoRoom.text)
        // Pendente que não cabe inteiro continua na fila.
        val big = listOf("https://e.com/" + "a".repeat(100) + ".zip")
        val merge2 = mergePendingFailed("", big, capChars = 60)
        assertEquals(big, merge2.remainingPending)
        assertEquals("", merge2.text)
    }

    @Test
    fun pendingMergeRespectsLinkCapAndRefusion() {
        val failed = (1..250).map { "https://e.com/$it.zip" }
        val merge = mergePendingFailed("", failed)
        assertEquals(200, extractAllLinks(merge.text).links.size)
        assertEquals(50, merge.remainingPending.size)
        // Re-fusão: fechar sem importar e reabrir não expulsa os já
        // fundidos; texto+fila preservam todos os 250.
        val merge2 = mergePendingFailed(merge.text, merge.remainingPending)
        assertEquals(merge.text, merge2.text)
        assertEquals(50, merge2.remainingPending.size)
        // Texto atual com links ocupa vaga do teto.
        val current = (1..190).joinToString("\n") { "https://c.com/$it.zip" }
        val merge3 = mergePendingFailed(current, failed.take(30))
        assertEquals(20, merge3.remainingPending.size)
        assertEquals(200, extractAllLinks(merge3.text).links.size)
    }

    @Test
    fun importCapTruncatesHonestly() {
        val many = (1..250).joinToString("\n") { "https://e.com/$it.zip" }
        val result = extractAllLinks(many)
        assertEquals(200, result.links.size)
        assertTrue(result.truncated)
    }
}
