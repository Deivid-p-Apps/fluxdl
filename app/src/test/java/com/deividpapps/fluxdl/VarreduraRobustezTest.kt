package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.AppSettings
import com.deividpapps.fluxdl.data.containsRedactedMarker
import com.deividpapps.fluxdl.data.extractHttpUrl
import com.deividpapps.fluxdl.data.folderDisplayName
import com.deividpapps.fluxdl.data.formatLogText
import com.deividpapps.fluxdl.data.humanizeError
import com.deividpapps.fluxdl.data.isValidProxy
import com.deividpapps.fluxdl.data.isValidSha256
import com.deividpapps.fluxdl.data.outputUriUnderTree
import com.deividpapps.fluxdl.data.sanitizeFileName
import com.deividpapps.fluxdl.data.sanitizeSettings
import com.deividpapps.fluxdl.data.stripSensitiveHeadersForHostChange
import com.deividpapps.fluxdl.data.wifiResumeRetryDelayMs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Varredura de robustez ponta a ponta (2026-12-23): helpers puros novos. */
class VarreduraRobustezTest {

    @Test
    fun sanitizeCapsBytesAndControlChars() {
        val long = "a".repeat(300) + ".zip"
        val out = sanitizeFileName(long)
        assertTrue(out.toByteArray(Charsets.UTF_8).size <= 180)
        assertTrue(out.endsWith(".zip"))
        assertEquals("a_b_c.txt", sanitizeFileName("a/b\u0001c.txt"))
        assertEquals("download", sanitizeFileName("..."))
        // UTF-8 multibyte não estoura o teto em bytes.
        val accents = sanitizeFileName("á".repeat(200) + ".mp4")
        assertTrue(accents.toByteArray(Charsets.UTF_8).size <= 180)
        assertTrue(accents.endsWith(".mp4"))
    }

    @Test
    fun sha256Validation() {
        assertTrue(isValidSha256(""))
        assertTrue(isValidSha256("a".repeat(64)))
        assertTrue(isValidSha256("AB12".repeat(16)))
        assertFalse(isValidSha256("a".repeat(63)))
        assertFalse(isValidSha256("g".repeat(64)))
        assertFalse(isValidSha256("abc"))
    }

    @Test
    fun proxyValidation() {
        assertTrue(isValidProxy(""))
        assertTrue(isValidProxy("http://127.0.0.1:8080"))
        assertTrue(isValidProxy("socks5://proxy.exemplo:1080"))
        assertTrue(isValidProxy("http://user:pass@host:3128"))
        assertFalse(isValidProxy("host:8080"))
        assertFalse(isValidProxy("ftp://host:21"))
        assertFalse(isValidProxy("http://host:99999"))
        assertFalse(isValidProxy("http://host:8080/caminho"))
        assertFalse(isValidProxy("http://ho st:8080"))
        assertFalse(isValidProxy("http://"))
    }

    @Test
    fun redactedMarkerCoversLastPathSegment() {
        assertTrue(containsRedactedMarker("https://x.com/pasta/***"))
        assertTrue(containsRedactedMarker("https://x.com/***?a=1"))
        assertTrue(containsRedactedMarker("https://x.com/a?token=***"))
        assertTrue(containsRedactedMarker("https://user:***@x.com/a"))
        assertFalse(containsRedactedMarker("https://x.com/a?nome=***x"))
        assertFalse(containsRedactedMarker("https://x.com/a***b/c.zip"))
        assertFalse(containsRedactedMarker("https://x.com/arquivo.zip"))
    }

    @Test
    fun extractUrlFromSharedText() {
        assertEquals(
            "https://x.com/a.zip",
            extractHttpUrl("baixa isso: https://x.com/a.zip é bom")
        )
        assertEquals(
            "https://x.com/a.zip",
            extractHttpUrl("(veja https://x.com/a.zip).")
        )
        assertEquals(
            "HTTPS://x.com/a.zip",
            extractHttpUrl("HTTPS://x.com/a.zip")
        )
        // Parêntese que faz parte da URL fica.
        assertEquals(
            "https://x.com/a(1).zip",
            extractHttpUrl("https://x.com/a(1).zip")
        )
        assertNull(extractHttpUrl("sem link aqui"))
        assertNull(extractHttpUrl(null))
        assertNull(extractHttpUrl(""))
    }

    @Test
    fun folderDisplayNeverRawUri() {
        assertEquals(
            "Download/FluxDL",
            folderDisplayName(
                "content://media/external/downloads/123",
                null
            )
        )
        assertEquals(
            "Download/FluxDL",
            folderDisplayName(
                "content://com.android.externalstorage.documents/" +
                    "tree/primary%3ADownload%2FFluxDL/document/" +
                    "primary%3ADownload%2FFluxDL%2Fa.zip",
                null
            )
        )
        assertEquals(
            "FluxDL",
            folderDisplayName(null, "/data/user/0/app/files/FluxDL/a.zip")
        )
        assertEquals("—", folderDisplayName(null, null))
        // Pasta SAF de verdade (igualdade exata): a cadeia antiga de
        // substringAfter zerava e caía no genérico "Pasta escolhida".
        assertEquals(
            "Filmes",
            folderDisplayName(
                "content://com.android.externalstorage.documents/tree/" +
                    "primary%3AFilmes/document/primary%3AFilmes%2Fa.mkv",
                null
            )
        )
        assertEquals(
            "Filmes/2024",
            folderDisplayName(
                "content://com.android.externalstorage.documents/tree/" +
                    "primary%3AFilmes/document/" +
                    "primary%3AFilmes%2F2024%2Fa.mkv",
                null
            )
        )
        // Só /document/ (sem /tree/) e só /tree/ também resolvem.
        assertEquals(
            "Filmes",
            folderDisplayName(
                "content://com.android.externalstorage.documents/" +
                    "document/primary%3AFilmes%2Fa.mkv",
                null
            )
        )
        assertEquals(
            "Filmes",
            folderDisplayName(
                "content://com.android.externalstorage.documents/tree/" +
                    "primary%3AFilmes",
                null
            )
        )
        // Documento na raiz do volume: sem pai legível, genérico.
        assertEquals(
            "Pasta escolhida",
            folderDisplayName(
                "content://com.android.externalstorage.documents/tree/" +
                    "primary%3A/document/primary%3Aa.mkv",
                null
            )
        )
    }

    @Test
    fun sanitizeCutNeverSplitsSurrogatePair() {
        // 44 emoji (4 bytes cada) + ".zip" = 180 bytes exatos; corte
        // por char partiria o par surrogate e viraria '?'.
        val out = sanitizeFileName("\uD83D\uDE00".repeat(100) + ".zip")
        assertEquals("\uD83D\uDE00".repeat(44) + ".zip", out)
        assertEquals(180, out.toByteArray(Charsets.UTF_8).size)
        assertFalse(out.contains('?'))
        assertFalse(out.contains('\uFFFD'))
    }

    @Test
    fun extractUrlShortHostAndInvalidCandidateFirst() {
        assertEquals("http://a", extractHttpUrl("http://a"))
        assertEquals("http://a/b", extractHttpUrl("veja http://a/b ok"))
        // Candidata inválida antes não esconde o link válido depois.
        assertEquals(
            "https://x.com/a.zip",
            extractHttpUrl("http:// quebrado, usa https://x.com/a.zip")
        )
        assertEquals(
            "https://x.com/a.zip",
            extractHttpUrl("http:///sem-host https://x.com/a.zip")
        )
        assertNull(extractHttpUrl("http://"))
        assertNull(extractHttpUrl("http:///caminho"))
    }

    @Test
    fun outputUriUnderTreeMatchesSafChildren() {
        val tree = "content://com.android.externalstorage.documents/" +
            "tree/primary%3AFilmes"
        assertTrue(
            outputUriUnderTree(
                "content://com.android.externalstorage.documents/tree/" +
                    "primary%3AFilmes/document/primary%3AFilmes%2Fa.mkv",
                tree
            )
        )
        // Filho só como /document/, encoding em caixa diferente.
        assertTrue(
            outputUriUnderTree(
                "content://com.android.externalstorage.documents/" +
                    "document/primary%3aFilmes%2f2024%2fa.mkv",
                tree
            )
        )
        assertTrue(outputUriUnderTree(tree, tree))
        // Pasta vizinha com prefixo parecido NÃO é filha.
        assertFalse(
            outputUriUnderTree(
                "content://com.android.externalstorage.documents/tree/" +
                    "primary%3AFilmes2/document/" +
                    "primary%3AFilmes2%2Fa.mkv",
                tree
            )
        )
        // Outra autoridade / MediaStore não é filha da árvore SAF.
        assertFalse(
            outputUriUnderTree("content://media/external/downloads/1", tree)
        )
        assertFalse(outputUriUnderTree(null, tree))
        assertFalse(outputUriUnderTree(tree, null))
    }

    @Test
    fun outputUriUnderTreeRootOpaqueAndTrailingSlash() {
        val auth = "content://com.android.externalstorage.documents"
        // (a) Árvore = raiz do volume: filho direto é filho (a
        // comparação antiga exigia "primary:/" e liberava o grant).
        assertTrue(
            outputUriUnderTree(
                "$auth/tree/primary%3A/document/primary%3Aa.mkv",
                "$auth/tree/primary%3A"
            )
        )
        assertTrue(
            outputUriUnderTree(
                "$auth/document/primary%3Aa.mkv",
                "$auth/tree/primary%3A"
            )
        )
        // (b) Provedor opaco: docId não prova nada, o trecho /tree/
        // do filho prova.
        assertTrue(
            outputUriUnderTree(
                "content://provedor.opaco/tree/ROOT123/document/DOC999",
                "content://provedor.opaco/tree/ROOT123"
            )
        )
        // Filho ancorado em outra árvore opaca: não é filho.
        assertFalse(
            outputUriUnderTree(
                "content://provedor.opaco/tree/OUTRA/document/DOC999",
                "content://provedor.opaco/tree/ROOT123"
            )
        )
        // (c) Barra final codificada na árvore não muda a pasta.
        assertTrue(
            outputUriUnderTree(
                "$auth/tree/primary%3AFilmes%2F/document/" +
                    "primary%3AFilmes%2Fa.mkv",
                "$auth/tree/primary%3AFilmes%2F"
            )
        )
        // Vizinho continua fora mesmo com barra final na árvore.
        assertFalse(
            outputUriUnderTree(
                "$auth/tree/primary%3AFilmes2/document/" +
                    "primary%3AFilmes2%2Fa.mkv",
                "$auth/tree/primary%3AFilmes%2F"
            )
        )
        // Dúvida na mesma autoridade (docId opaco sem /tree/): não
        // liberar o grant.
        assertTrue(
            outputUriUnderTree(
                "content://provedor.opaco/document/DOC999",
                "content://provedor.opaco/tree/ROOT123"
            )
        )
    }

    @Test
    fun extractUrlRejectsNestedSchemeAndBadPort() {
        // Segundo esquema aninhado é bogus, não link resgatável.
        assertNull(extractHttpUrl("http://https://ok.com/a"))
        assertNull(extractHttpUrl("baixa http://https://ok.com/a vai"))
        // Porta não-numérica/vazia rejeita; numérica e IPv6 valem.
        assertNull(extractHttpUrl("http://ok.com:abc/a"))
        assertNull(extractHttpUrl("http://ok.com:/a"))
        assertEquals(
            "http://ok.com:8080/a",
            extractHttpUrl("http://ok.com:8080/a")
        )
        assertEquals(
            "http://[::1]:8080/a",
            extractHttpUrl("http://[::1]:8080/a")
        )
        assertEquals(
            "https://user:pass@ok.com/a",
            extractHttpUrl("https://user:pass@ok.com/a")
        )
    }

    @Test
    fun folderDisplayNestedUnderDownloadFluxdl() {
        // Subpasta aninhada mostra a pasta real, não o atalho fixo.
        assertEquals(
            "Download/FluxDL/2024",
            folderDisplayName(
                "content://com.android.externalstorage.documents/tree/" +
                    "primary%3ADownload%2FFluxDL/document/" +
                    "primary%3ADownload%2FFluxDL%2F2024%2Fa.zip",
                null
            )
        )
    }

    @Test
    fun logTextFormatsEpoch() {
        val out = formatLogText("[1734000000000] iniciou\nsem carimbo")
        assertFalse(out.contains("1734000000000"))
        assertTrue(out.contains("iniciou"))
        assertTrue(out.contains("sem carimbo"))
    }

    @Test
    fun settingsClamp() {
        val clean = sanitizeSettings(
            AppSettings(
                themeMode = "AZUL",
                accent = "ROSA",
                maxConcurrent = 999,
                defaultConnections = 0,
                globalSpeedBps = -5
            )
        )
        assertEquals("SYSTEM", clean.themeMode)
        assertEquals("VERDE", clean.accent)
        assertEquals(8, clean.maxConcurrent)
        assertEquals(1, clean.defaultConnections)
        assertEquals(0L, clean.globalSpeedBps)
    }

    @Test
    fun refererIpv6HasBrackets() {
        val out = stripSensitiveHeadersForHostChange(
            "Referer: http://[::1]:8080/pagina?token=segredo",
            newCookie = null
        )
        assertEquals("Referer: http://[::1]:8080/", out)
    }

    @Test
    fun engineErrorsAreHumanized() {
        val cases = listOf(
            "espaço livre insuficiente para continuar" to "espaço",
            "SHA-256 inválido: esperado 64 hex" to "SHA-256",
            "cabeçalho inválido: X" to "cabeçalho",
            "muitos redirecionamentos" to "redirecionou",
            "progresso mínimo repetido" to "pedaços",
            "arquivo mudou no servidor" to "mudou"
        )
        for ((raw, expected) in cases) {
            val human = humanizeError(RuntimeException(raw))
            assertTrue(
                "esperava '$expected' em '$human' (cru: $raw)",
                human.contains(expected, ignoreCase = true)
            )
            assertFalse(human == raw)
        }
    }

    @Test
    fun extractUrlRejectsBadPortIpv6AndEmptyUserinfo() {
        // Porta fora de 1..65535 não é link; candidata quebrada não
        // esconde link válido depois.
        assertNull(extractHttpUrl("http://ok.com:99999/a"))
        assertNull(extractHttpUrl("http://ok.com:65536/a"))
        assertNull(extractHttpUrl("http://ok.com:0/a"))
        assertEquals(
            "http://ok.com:65535/a",
            extractHttpUrl("http://ok.com:65535/a")
        )
        assertEquals(
            "https://x.com/a.zip",
            extractHttpUrl("http://ok.com:99999/a usa https://x.com/a.zip")
        )
        // [1] não é IPv6; IPv6 de verdade (comprimido, completo,
        // cauda IPv4) vale, com porta validada também.
        assertNull(extractHttpUrl("http://[1]/a"))
        assertNull(extractHttpUrl("http://[gggg::1]/a"))
        assertNull(extractHttpUrl("http://[1::2::3]/a"))
        assertNull(extractHttpUrl("http://[::1]:99999/a"))
        assertEquals("http://[::1]/a", extractHttpUrl("http://[::1]/a"))
        assertEquals(
            "http://[2001:db8::1]:8080/a",
            extractHttpUrl("http://[2001:db8::1]:8080/a")
        )
        assertEquals(
            "http://[::ffff:192.168.0.1]/a",
            extractHttpUrl("http://[::ffff:192.168.0.1]/a")
        )
        // IPv4 antes do `::` não é cauda: `[1.2.3.4::]` inválido e
        // não esconde link válido depois.
        assertNull(extractHttpUrl("http://[1.2.3.4::]/a"))
        assertEquals(
            "https://x.com/a.zip",
            extractHttpUrl("http://[1.2.3.4::]/a usa https://x.com/a.zip")
        )
        // Porta com zeros à esquerda é válida (`:000080` = 80);
        // zeros sozinhos continuam porta 0 inválida.
        assertEquals(
            "http://ok.com:000080/a",
            extractHttpUrl("http://ok.com:000080/a")
        )
        assertNull(extractHttpUrl("http://ok.com:000000/a"))
        // Userinfo vazio/sem usuário não vale; com usuário vale.
        assertNull(extractHttpUrl("http://@ok.com/a"))
        assertNull(extractHttpUrl("http://:pass@ok.com/a"))
        assertEquals(
            "http://user@ok.com/a",
            extractHttpUrl("http://user@ok.com/a")
        )
    }

    @Test
    fun outputUriUnderTreeCaseDoubtKeepsGrant() {
        val auth = "content://com.android.externalstorage.documents"
        val tree = "$auth/tree/primary%3AFilmes"
        // FAT/exFAT: caixa diferente é o mesmo arquivo — dúvida
        // resolve "é filho" (não libera o grant).
        assertTrue(
            outputUriUnderTree(
                "$auth/document/primary%3afilmes%2fa.mkv",
                tree
            )
        )
        assertTrue(
            outputUriUnderTree(
                "$auth/tree/primary%3AFILMES/document/" +
                    "primary%3AFILMES%2Fa.mkv",
                tree
            )
        )
        assertTrue(
            outputUriUnderTree(
                "$auth/document/Primary%3AFilmes%2Fa.mkv",
                tree
            )
        )
        // Vizinho continua provado fora, em qualquer caixa.
        assertFalse(
            outputUriUnderTree(
                "$auth/document/primary%3AFilmes2%2Fa.mkv",
                tree
            )
        )
        assertFalse(
            outputUriUnderTree(
                "$auth/document/primary%3afilmes2%2fa.mkv",
                tree
            )
        )
        assertFalse(
            outputUriUnderTree(
                "$auth/document/primary%3AOutros%2Fa.mkv",
                tree
            )
        )
    }

    @Test
    fun wifiResumeBackoffCapsAndGivesUp() {
        assertEquals(10_000L, wifiResumeRetryDelayMs(1))
        assertEquals(20_000L, wifiResumeRetryDelayMs(2))
        assertEquals(40_000L, wifiResumeRetryDelayMs(3))
        assertEquals(80_000L, wifiResumeRetryDelayMs(4))
        assertEquals(160_000L, wifiResumeRetryDelayMs(5))
        // Teto de 5 min da 6ª em diante; desiste na 20ª.
        assertEquals(300_000L, wifiResumeRetryDelayMs(6))
        assertEquals(300_000L, wifiResumeRetryDelayMs(19))
        assertNull(wifiResumeRetryDelayMs(20))
        assertNull(wifiResumeRetryDelayMs(100))
    }
}
