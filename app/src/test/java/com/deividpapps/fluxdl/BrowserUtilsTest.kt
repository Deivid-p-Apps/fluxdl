package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.BROWSER_MAX_HISTORY
import com.deividpapps.fluxdl.data.DOM_MAX_CANDIDATES
import com.deividpapps.fluxdl.data.DOM_MAX_JSON_CHARS
import com.deividpapps.fluxdl.data.DOM_SNIFF_SCRIPT
import com.deividpapps.fluxdl.data.BROWSER_MAX_SNIFFED
import com.deividpapps.fluxdl.data.BROWSER_SEARCH_URL_PREFIX
import com.deividpapps.fluxdl.data.BrowserHistoryEntry
import com.deividpapps.fluxdl.data.FALLBACK_DESKTOP_USER_AGENT
import com.deividpapps.fluxdl.data.SniffedLink
import com.deividpapps.fluxdl.data.BrowserSchemeKind
import com.deividpapps.fluxdl.data.addBrowserHistoryEntry
import com.deividpapps.fluxdl.data.addSniffCandidate
import com.deividpapps.fluxdl.data.addSniffCandidates
import com.deividpapps.fluxdl.data.buildBrowserHeaders
import com.deividpapps.fluxdl.data.buildRetryAfterProbeRedirect
import com.deividpapps.fluxdl.data.cookiePathApplies
import com.deividpapps.fluxdl.data.decodeBrowserHistory
import com.deividpapps.fluxdl.data.deriveDownloadFileName
import com.deividpapps.fluxdl.data.desktopUserAgentFrom
import com.deividpapps.fluxdl.data.encodeBrowserHistory
import com.deividpapps.fluxdl.data.extensionFromUrl
import com.deividpapps.fluxdl.data.fileNameFromContentDisposition
import com.deividpapps.fluxdl.data.fileNameFromUrl
import com.deividpapps.fluxdl.data.headersToText
import com.deividpapps.fluxdl.data.headersAfterUrlChange
import com.deividpapps.fluxdl.data.hostFromUrl
import com.deividpapps.fluxdl.data.maskProxyForDisplay
import com.deividpapps.fluxdl.data.invalidHeaderLine
import com.deividpapps.fluxdl.data.isAttachmentDisposition
import com.deividpapps.fluxdl.data.isDownloadableContentType
import com.deividpapps.fluxdl.data.isDownloadableUrl
import com.deividpapps.fluxdl.data.isHttpUrl
import com.deividpapps.fluxdl.data.isLikelyDownload
import com.deividpapps.fluxdl.data.isValidHeaderName
import com.deividpapps.fluxdl.data.extractDomCandidates
import com.deividpapps.fluxdl.data.isSameHostNoDowngrade
import com.deividpapps.fluxdl.data.maskSensitiveHeaders
import com.deividpapps.fluxdl.data.mergeProbeCookiesIntoEditedHeaders
import com.deividpapps.fluxdl.data.mergeProbeJarCookies
import com.deividpapps.fluxdl.data.mobileUserAgentFrom
import com.deividpapps.fluxdl.data.normalizeBrowserInput
import com.deividpapps.fluxdl.data.parseHeadersText
import com.deividpapps.fluxdl.data.parseProbeCookiesForUrl
import com.deividpapps.fluxdl.data.pathFromUrl
import com.deividpapps.fluxdl.data.probeInfoText
import com.deividpapps.fluxdl.data.resolveProbeOutcome
import com.deividpapps.fluxdl.data.shouldApplyProbeResult
import com.deividpapps.fluxdl.data.stripSensitiveHeadersForHostChange
import com.deividpapps.fluxdl.data.classifyBrowserScheme
import com.deividpapps.fluxdl.data.formatAddressForDisplay
import com.deividpapps.fluxdl.data.historySuggestions
import com.deividpapps.fluxdl.data.hostMatchesDomain
import com.deividpapps.fluxdl.data.isAdOrTrackerHost
import com.deividpapps.fluxdl.data.isNeverBlockedHost
import com.deividpapps.fluxdl.data.isProbablyCompleteHttpUrl
import com.deividpapps.fluxdl.data.rawSchemeFromUrl
import com.deividpapps.fluxdl.data.shouldBlockBrowserRequest
import com.deividpapps.fluxdl.data.shouldBlockBrowserSubRequest
import com.deividpapps.fluxdl.data.BrowserNavigationDecision
import com.deividpapps.fluxdl.data.browserSubframeHardBlock
import com.deividpapps.fluxdl.data.decideBrowserNavigation
import com.deividpapps.fluxdl.data.isSameSiteHost
import com.deividpapps.fluxdl.data.readableFolderName
import com.deividpapps.fluxdl.data.sanitizeBrowserHistoryUrl
import com.deividpapps.fluxdl.data.sanitizeBrowserTitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserUtilsTest {

    @Test
    fun normalizeBrowserInput_cases() {
        assertEquals(
            "https://example.com/video.mp4?id=1",
            normalizeBrowserInput("https://example.com/video.mp4?id=1")
        )
        assertEquals("https://example.com", normalizeBrowserInput("example.com"))
        assertEquals(
            "https://example.com/abc?x=1",
            normalizeBrowserInput("example.com/abc?x=1")
        )
        assertEquals("http://localhost:8080", normalizeBrowserInput("localhost:8080"))
        assertEquals("http://localhost", normalizeBrowserInput("localhost"))
        assertEquals("https://example.com/path", normalizeBrowserInput("exa\tmple.com\n/path"))
        assertEquals(
            "https://example.com/ab",
            normalizeBrowserInput("https://example.com/a\tb")
        )
        assertEquals(
            "https://www.google.com/search?q=como+baixar+videos",
            normalizeBrowserInput("como baixar videos")
        )
        assertNull(normalizeBrowserInput(""))
        assertNull(normalizeBrowserInput("   "))
        assertNull(normalizeBrowserInput("http://"))
        assertEquals(
            "http://Example.com/Arquivo%20Grande.mp4",
            normalizeBrowserInput("HTTP://Example.com/Arquivo Grande.mp4")
        )
        assertEquals(
            "https://example.com/a%20b",
            normalizeBrowserInput("https://example.com/a b")
        )
        assertEquals(
            BROWSER_SEARCH_URL_PREFIX + "not%C3%ADcias",
            normalizeBrowserInput("notícias")
        )
        assertEquals(
            "https://Example.com/Path",
            normalizeBrowserInput("HTTPS://Example.com/Path")
        )
        assertTrue(isHttpUrl("HTTPS://Example.com/a"))
        assertTrue(isHttpUrl("http://example.com"))
        // Caixa é ASCII explícita (sem IGNORE_CASE): ſ dobra
        // para s no ICU, mas não é esquema aqui nem no teste.
        assertTrue(
            normalizeBrowserInput("httpſ://example.com")
                ?.startsWith(BROWSER_SEARCH_URL_PREFIX) == true
        )
        assertFalse(isHttpUrl("blob:https://example.com/abc"))
        assertFalse(isHttpUrl("data:video/mp4;base64,AAAA"))
        assertFalse(isHttpUrl("ftp://example.com/a"))
    }

    @Test
    fun extensionFromUrl_cases() {
        assertEquals(
            "mp4",
            extensionFromUrl("https://example.com/files/video.MP4?token=1")
        )
        assertEquals("gz", extensionFromUrl("https://example.com/file.tar.gz"))
        assertEquals("html", extensionFromUrl("https://example.com/page.html"))
        assertNull(extensionFromUrl("https://example.com/"))
        assertNull(extensionFromUrl("https://example.com"))
        assertNull(extensionFromUrl("https://example.com/a/.hidden"))
        assertNull(extensionFromUrl("https://example.com/file."))
        assertEquals("mp4", extensionFromUrl("https://example.com/video.mp4#t=10"))
        assertNull(extensionFromUrl("https://example.com/path#frag.mp4"))
    }

    @Test
    fun isDownloadableUrl_cases() {
        assertTrue(isDownloadableUrl("https://example.com/video.mp4"))
        assertTrue(isDownloadableUrl("HTTPS://EXAMPLE.COM/VIDEO.MP4"))
        assertTrue(isDownloadableUrl("https://example.com/a.m3u8?x=1"))
        assertTrue(isDownloadableUrl("https://example.com/stream.mpd"))
        assertTrue(isDownloadableUrl("https://example.com/seg.m4s"))
        assertTrue(isDownloadableUrl("https://example.com/video.flv"))
        assertTrue(isDownloadableUrl("https://example.com/video.m4v"))
        assertTrue(isDownloadableUrl("https://example.com/video.wmv"))
        assertTrue(isDownloadableUrl("https://example.com/backup.tgz"))
        assertTrue(isDownloadableUrl("https://example.com/data.zst"))
        assertTrue(isDownloadableUrl("http://example.com/app.apk"))
        assertFalse(isDownloadableUrl("https://example.com/api/data.json"))
        assertFalse(isDownloadableUrl("https://example.com/stream.ts"))
        assertFalse(isDownloadableUrl("https://example.com/page.html"))
        assertFalse(isDownloadableUrl("https://example.com/"))
        assertFalse(isDownloadableUrl("ftp://example.com/a.mp4"))
        assertFalse(isDownloadableUrl("magnet:?xt=urn:btih:abc"))
    }

    @Test
    fun contentTypeAndDispositionHelpers() {
        assertTrue(isDownloadableContentType("video/mp4; charset=binary"))
        assertTrue(isDownloadableContentType("AUDIO/mpeg"))
        assertTrue(isDownloadableContentType("application/pdf"))
        assertTrue(isDownloadableContentType("application/zip"))
        assertTrue(isDownloadableContentType("application/octet-stream"))
        assertTrue(isDownloadableContentType("application/vnd.android.package-archive"))
        assertTrue(isDownloadableContentType("application/x-mpegURL"))
        assertTrue(isDownloadableContentType("application/vnd.apple.mpegurl"))
        assertTrue(isDownloadableContentType("application/dash+xml"))
        assertTrue(isDownloadableContentType("application/x-matroska"))
        assertTrue(isDownloadableContentType("application/x-iso9660-image"))
        assertFalse(isDownloadableContentType("text/html; charset=utf-8"))
        assertFalse(isDownloadableContentType("application/json"))
        assertFalse(isDownloadableContentType(null))
        assertFalse(isDownloadableContentType(""))

        assertTrue(isAttachmentDisposition("attachment"))
        assertTrue(isAttachmentDisposition("  ATTACHMENT; filename=\"a.bin\""))
        assertFalse(isAttachmentDisposition("inline; filename=\"a.bin\""))
        assertFalse(isAttachmentDisposition(null))
        assertFalse(isAttachmentDisposition(""))
    }

    @Test
    fun fileNameFromUrl_keepsPlusAndDecodesPercent() {
        assertEquals("a+b.mp4", fileNameFromUrl("https://example.com/a+b.mp4?x=1"))
        assertEquals(
            "relatório final.pdf",
            fileNameFromUrl("https://example.com/relat%C3%B3rio%20final.pdf#pag=2")
        )
        assertEquals("download", fileNameFromUrl("https://example.com/"))
    }

    @Test
    fun isLikelyDownload_cases() {
        assertTrue(isLikelyDownload("https://example.com/video.mp4"))
        assertTrue(
            isLikelyDownload(
                "https://example.com/baixar?id=1",
                contentDisposition = "attachment; filename=\"arquivo.bin\""
            )
        )
        assertTrue(
            isLikelyDownload(
                "https://example.com/baixar?id=1",
                contentDisposition = "ATTACHMENT"
            )
        )
        assertTrue(
            isLikelyDownload(
                "https://example.com/watch?id=1",
                contentType = "video/mp4; charset=binary"
            )
        )
        assertTrue(
            isLikelyDownload(
                "https://example.com/stream",
                contentType = "audio/mpeg"
            )
        )
        assertTrue(
            isLikelyDownload(
                "https://example.com/doc",
                contentType = "application/pdf"
            )
        )
        assertFalse(
            isLikelyDownload(
                "https://example.com/watch?id=1",
                contentType = "text/html; charset=utf-8"
            )
        )
        assertFalse(isLikelyDownload("https://example.com/watch?id=1"))
        assertFalse(isLikelyDownload("https://example.com/watch?id=1", "inline", "text/html"))
        assertFalse(isLikelyDownload("ftp://example.com/video.mp4", "attachment", "video/mp4"))
    }

    @Test
    fun fileNameFromContentDisposition_cases() {
        assertEquals(
            "café férias.mp4",
            fileNameFromContentDisposition("attachment; filename*=UTF-8''caf%C3%A9%20f%C3%A9rias.mp4")
        )
        assertEquals(
            "real name.mp4",
            fileNameFromContentDisposition(
                "attachment; filename=\"fallback.mp4\"; filename*=UTF-8''real%20name.mp4"
            )
        )
        assertEquals(
            "a+b.mp4",
            fileNameFromContentDisposition("attachment; filename*=UTF-8''a+b.mp4")
        )
        assertEquals(
            "evil name.mp4",
            fileNameFromContentDisposition(
                "attachment; filename*=UTF-8''%2Ftmp%2Fevil%20name.mp4"
            )
        )
        assertEquals(
            "video (1).mp4",
            fileNameFromContentDisposition("attachment; filename=\"video (1).mp4\"")
        )
        assertEquals(
            "meu \"arquivo\".mp4",
            fileNameFromContentDisposition("attachment; filename=\"meu \\\"arquivo\\\".mp4\"")
        )
        assertEquals(
            "semi;colon.txt",
            fileNameFromContentDisposition("attachment; filename=\"semi;colon.txt\"")
        )
        assertEquals(
            "simple.mkv",
            fileNameFromContentDisposition("attachment; filename=simple.mkv; size=42")
        )
        assertEquals(
            "Upper.MP4",
            fileNameFromContentDisposition("ATTACHMENT; FILENAME=\"Upper.MP4\"")
        )
        assertEquals(
            "passwd",
            fileNameFromContentDisposition("attachment; filename=\"../../etc/passwd\"")
        )
        assertNull(fileNameFromContentDisposition(null))
        assertNull(fileNameFromContentDisposition(""))
        assertNull(fileNameFromContentDisposition("inline"))
        assertNull(fileNameFromContentDisposition("attachment; filename=\"\""))
    }

    @Test
    fun deriveDownloadFileName_priority() {
        assertEquals(
            "Nome Final.mp4",
            deriveDownloadFileName(
                "https://example.com/files/video.mp4?token=1",
                "attachment; filename=\"Nome Final.mp4\""
            )
        )
        assertEquals(
            "relatório final.pdf",
            deriveDownloadFileName(
                "https://example.com/files/relat%C3%B3rio%20final.pdf?dl=1",
                null
            )
        )
        assertEquals(
            "video.mp4",
            deriveDownloadFileName("https://example.com/files/video.mp4", "inline")
        )
        assertEquals("download", deriveDownloadFileName("https://example.com/", null))
        assertEquals("download", deriveDownloadFileName("https://example.com", null))
    }

    @Test
    fun buildBrowserHeaders_onlyPresentAndOrdered() {
        val headers = buildBrowserHeaders(
            userAgent = "Mozilla/5.0 (Linux; Android 14; wv) AppleWebKit/537.36",
            cookie = "sid=abc; tema=escuro",
            referer = "https://example.com/pagina?x=1"
        )
        assertEquals(
            listOf("User-Agent", "Cookie", "Referer"),
            headers.keys.toList()
        )
        assertEquals(
            "Mozilla/5.0 (Linux; Android 14; wv) AppleWebKit/537.36",
            headers["User-Agent"]
        )
        assertEquals("sid=abc; tema=escuro", headers["Cookie"])
        assertEquals("https://example.com/pagina?x=1", headers["Referer"])

        val partial = buildBrowserHeaders("  UA  ", null, "  ")
        assertEquals(listOf("User-Agent"), partial.keys.toList())
        assertEquals("UA", partial["User-Agent"])

        assertTrue(buildBrowserHeaders(null, "", "   ").isEmpty())
        assertEquals(
            "UA",
            buildBrowserHeaders("UA\r\n", null, null)["User-Agent"]
        )
    }

    @Test
    fun headersToText_roundTrip() {
        val headers = linkedMapOf(
            "User-Agent" to "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36",
            "Cookie" to "sid=abc; tema=escuro",
            "Referer" to "https://example.com/pagina?x=1"
        )
        val text = headersToText(headers)
        assertEquals(
            "User-Agent: Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36\n" +
                "Cookie: sid=abc; tema=escuro\n" +
                "Referer: https://example.com/pagina?x=1",
            text
        )
        assertEquals("", headersToText(emptyMap()))
    }

    @Test
    fun parseHeadersText_roundTripAndValidation() {
        val headers = linkedMapOf(
            "User-Agent" to "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36",
            "Cookie" to "sid=abc; tema=escuro",
            "Referer" to "https://example.com/pagina?x=1"
        )
        assertEquals(headers, parseHeadersText(headersToText(headers)))

        val parsed = parseHeadersText(
            "Authorization: Bearer a:b:c\r\n" +
                "X-Test: valor\r\n" +
                "\r\n" +
                "linha sem dois pontos\r\n" +
                "Bad Name: x\r\n" +
                ": valor sem nome\r\n" +
                "  X-Espacos :  ok  "
        )
        assertEquals(
            mapOf(
                "Authorization" to "Bearer a:b:c",
                "X-Test" to "valor",
                "X-Espacos" to "ok"
            ),
            parsed
        )

        assertTrue(isValidHeaderName("User-Agent"))
        assertTrue(isValidHeaderName("X_Custom.1"))
        assertTrue(isValidHeaderName("x-ok!#\$%&'*+.^_`|~"))
        assertFalse(isValidHeaderName(""))
        assertFalse(isValidHeaderName("Bad Name"))
        assertFalse(isValidHeaderName("Bad:Name"))
        assertTrue(isValidHeaderName("Linha"))

        assertNull(invalidHeaderLine("User-Agent: ok\nX-Test: a:b"))
        assertEquals("Bad Name", invalidHeaderLine("Bad Name: x"))
        assertEquals("linha solta", invalidHeaderLine("User-Agent: ok\nlinha solta"))
        assertEquals("X-Nul", invalidHeaderLine("X-Nul: a\u0000b"))
        assertTrue(parseHeadersText("").isEmpty())
    }

    @Test
    fun hostCookieAndMaskHelpers() {
        assertEquals("example.com", hostFromUrl("https://Example.com:8443/a/b?x=1"))
        assertEquals("localhost", hostFromUrl("http://localhost:8080/x"))
        assertEquals("example.com", hostFromUrl("https://example.com/a b"))
        assertEquals("exemplo.com", hostFromUrl("https://exemplo.com/café"))
        assertNull(hostFromUrl("not a url"))

        val masked = maskSensitiveHeaders(
            linkedMapOf(
                "Cookie" to "sid=abc; x=1",
                "authorization" to "Bearer secret",
                "Proxy-Authorization" to "Basic xyz",
                "User-Agent" to "UA",
                "X-Vazio" to ""
            )
        )
        assertEquals("••••", masked["Cookie"])
        assertEquals("••••", masked["authorization"])
        assertEquals("••••", masked["Proxy-Authorization"])
        assertEquals("UA", masked["User-Agent"])
        assertEquals("", masked["X-Vazio"])
        assertEquals("••••", maskSensitiveHeaders(mapOf("COOKIE" to "a")).get("COOKIE"))

        // Distingue a allowlist: X-Api-Key (e qualquer customizado) some
        // cross-host e o Referer com caminho/query vira só a origem.
        val crossHost = stripSensitiveHeadersForHostChange(
            "User-Agent: UA\nCookie: sid=old\nAuthorization: Bearer x\n" +
                "Proxy-Authorization: Basic y\nX-Api-Key: chave\n" +
                "X-Custom-Header: valor\nReferer: https://a.example/pagina?token=segredo",
            "sid=new",
            "https"
        )
        assertEquals(
            "User-Agent: UA\nReferer: https://a.example/\nCookie: sid=new",
            crossHost
        )
        assertFalse(crossHost.contains("X-Api-Key"))
        assertFalse(crossHost.contains("segredo"))
        // Downgrade https->http suprime o Referer https.
        assertEquals(
            "User-Agent: UA",
            stripSensitiveHeadersForHostChange(
                "User-Agent: UA\nReferer: https://a.example/pagina",
                null,
                "http"
            )
        )
    }

    @Test
    fun userAgentHelpers() {
        val mobile =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8 Build/AP1A.240305.019.A1; wv) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 " +
                "Chrome/120.0.6099.230 Mobile Safari/537.36"
        val withoutWv =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8 Build/AP1A.240305.019.A1) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 " +
                "Chrome/120.0.6099.230 Mobile Safari/537.36"
        assertEquals(withoutWv, mobileUserAgentFrom(mobile))
        assertEquals(
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36",
            mobileUserAgentFrom("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
        )
        assertEquals(
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Version/4.0 Chrome/120.0.6099.230 Safari/537.36",
            desktopUserAgentFrom(withoutWv)
        )
        assertEquals(FALLBACK_DESKTOP_USER_AGENT, desktopUserAgentFrom("   "))
        assertEquals(FALLBACK_DESKTOP_USER_AGENT, desktopUserAgentFrom("curl/8.5.0"))
    }

    @Test
    fun historyEncodeDecode_roundTrip() {
        val entries = listOf(
            BrowserHistoryEntry(
                url = "https://example.com/busca?q=not%C3%ADcias&pag=2",
                title = "Notícias & Vídeos — Ação",
                visitedAtMs = 1_700_000_000_000L
            ),
            BrowserHistoryEntry(
                url = "https://example.com/",
                title = "",
                visitedAtMs = 1_700_000_001_000L
            )
        )
        val encoded = encodeBrowserHistory(entries)
        assertEquals(entries, decodeBrowserHistory(encoded))
        assertEquals(emptyList<BrowserHistoryEntry>(), decodeBrowserHistory(""))
        assertEquals(emptyList<BrowserHistoryEntry>(), decodeBrowserHistory("   "))
        assertEquals(
            listOf(BrowserHistoryEntry("https://a.com/", "T", 0L)),
            decodeBrowserHistory("lixo\nhttps%3A%2F%2Fa.com%2F\tT\tnotnum")
        )
    }

    @Test
    fun addBrowserHistoryEntry_dedupAndCap() {
        val a = BrowserHistoryEntry("https://a.com/", "A", 1L)
        val b = BrowserHistoryEntry("https://b.com/", "B", 2L)
        val c = BrowserHistoryEntry("https://c.com/", "C", 3L)
        val moved = addBrowserHistoryEntry(listOf(a, b, c), b.copy(title = "B2", visitedAtMs = 99L))
        assertEquals(
            listOf("https://b.com/", "https://a.com/", "https://c.com/"),
            moved.map { it.url }
        )
        assertEquals("B2", moved.first().title)
        assertEquals(99L, moved.first().visitedAtMs)

        val reAdded = addBrowserHistoryEntry(listOf(a, b), a.copy(visitedAtMs = 5L))
        assertEquals(listOf("https://a.com/", "https://b.com/"), reAdded.map { it.url })
        assertEquals(5L, reAdded.first().visitedAtMs)

        val same = listOf(a)
        assertEquals(same, addBrowserHistoryEntry(same, BrowserHistoryEntry("   ", "X", 1L)))

        val fifty = (1..BROWSER_MAX_HISTORY).map {
            BrowserHistoryEntry("https://e.com/$it", "T$it", it.toLong())
        }
        val capped = addBrowserHistoryEntry(fifty, BrowserHistoryEntry("https://e.com/51", "T51", 51L))
        assertEquals(BROWSER_MAX_HISTORY, capped.size)
        assertEquals("https://e.com/51", capped.first().url)
        assertEquals("https://e.com/49", capped.last().url)
        assertFalse(capped.any { it.url == "https://e.com/50" })
    }

    @Test
    fun historyUrl_neverPersistsSecrets() {
        // Token/sessão/assinatura/userinfo/fragmento fora; parâmetro
        // comum (busca, vídeo) fica pra sugestão continuar útil.
        assertEquals(
            "https://example.com/watch?v=abc&page=2",
            sanitizeBrowserHistoryUrl(
                "https://user:senha@example.com/watch?v=abc" +
                    "&access_token=SEGREDO&page=2&sig=xyz#frag"
            )
        )
        assertEquals(
            "https://example.com/callback?state=9",
            sanitizeBrowserHistoryUrl(
                "https://example.com/callback?code=oauth123&state=9"
            )
        )
        // camelCase, nome codificado, ';' e apelidos também caem.
        listOf(
            "accessToken", "authToken", "refreshToken", "idToken",
            "sessionId", "clientSecret", "%74oken", "access%5Ftoken",
            "_csrf", "pwd", "sid", "bearer"
        ).forEach { name ->
            assertEquals(
                name,
                "https://a.com/?q=oi",
                sanitizeBrowserHistoryUrl("https://a.com/?$name=SEGREDO&q=oi")
            )
        }
        assertEquals(
            "https://a.com/?q=oi",
            sanitizeBrowserHistoryUrl("https://a.com/?token=SEGREDO;q=oi")
        )
        // Maiúsculas/sigla, concatenados e matrix param no path.
        listOf(
            "TOKEN", "APIKEY", "CSRF", "SID", "JWT", "AuthTOKEN",
            "accesstoken", "sessionid", "jsessionid", "PHPSESSID",
            "passphrase", "privatekey", "access+token"
        ).forEach { name ->
            assertEquals(
                name,
                "https://a.com/?q=oi",
                sanitizeBrowserHistoryUrl("https://a.com/?$name=SEGREDO&q=oi")
            )
        }
        assertEquals(
            "https://a.com/app/home?q=oi",
            sanitizeBrowserHistoryUrl(
                "https://a.com/app;jsessionid=SEGREDO/home?q=oi"
            )
        )
        // Título com URL embutida sanitiza no lugar.
        assertEquals(
            "https://a.com/?q=oi - Site",
            sanitizeBrowserTitle("https://a.com/?token=SEGREDO&q=oi - Site")
        )
        // Esquema em maiúsculas ASCII também sanitiza; ſ não
        // vira s (IGNORE_CASE do ICU dobraria, a classe não).
        assertEquals(
            "HTTPS://a.com/?q=oi - Site",
            sanitizeBrowserTitle("HTTPS://a.com/?token=SEGREDO&q=oi - Site")
        )
        assertEquals(
            "httpſ://a.com/?q=oi - Site",
            sanitizeBrowserTitle("httpſ://a.com/?q=oi - Site")
        )
        // Histórico legado (string montada à mão, formato antigo com
        // token em claro) é purgado na leitura.
        val legacy =
            "https%3A%2F%2Fa.com%2F%3Ftoken%3DSEGREDO%26q%3Doi\tA\t1"
        assertEquals(
            "https://a.com/?q=oi",
            decodeBrowserHistory(legacy).single().url
        )
        assertFalse(
            encodeBrowserHistory(decodeBrowserHistory(legacy))
                .contains("SEGREDO")
        )
        // Inserção deduplica já sanitizada.
        val added = addBrowserHistoryEntry(
            listOf(BrowserHistoryEntry("https://a.com/?q=oi", "velho", 1L)),
            BrowserHistoryEntry("https://a.com/?q=oi&token=x", "novo", 2L)
        )
        assertEquals(1, added.size)
        assertEquals("novo", added.single().title)
    }

    @Test
    fun addSniffCandidate_dedupAndCap() {
        val empty = emptyList<SniffedLink>()
        assertEquals(empty, addSniffCandidate(empty, "   "))
        assertEquals(empty, addSniffCandidate(empty, "ftp://example.com/a.mp4"))
        assertEquals(empty, addSniffCandidate(empty, "javascript:alert(1)"))

        val added = addSniffCandidate(
            empty,
            "  https://cdn.example.com/video.mp4?token=1  ",
            "  https://site.example/watch/1  "
        )
        assertEquals(
            listOf(
                SniffedLink(
                    "https://cdn.example.com/video.mp4?token=1",
                    "video.mp4",
                    "https://site.example/watch/1"
                )
            ),
            added
        )
        assertEquals(
            added,
            addSniffCandidate(
                added,
                "https://cdn.example.com/video.mp4?token=1",
                "https://site.example/outra"
            )
        )
        assertEquals(
            added,
            addSniffCandidate(
                added,
                "  https://cdn.example.com/video.mp4?token=1  ",
                "https://site.example/watch/1"
            )
        )

        val two = addSniffCandidate(
            added,
            "https://cdn.example.com/musica.mp3",
            "https://site.example/watch/1"
        )
        assertEquals(
            listOf("https://cdn.example.com/video.mp4?token=1", "https://cdn.example.com/musica.mp3"),
            two.map { it.url }
        )
        assertEquals("musica.mp3", two[1].fileName)
        assertEquals("https://site.example/watch/1", two[1].pageUrl)

        val full = (1..BROWSER_MAX_SNIFFED).map {
            SniffedLink("https://e.com/$it.mp4", "$it.mp4", "https://site.example/")
        }
        val capped = addSniffCandidate(full, "https://e.com/101.mp4", "https://site.example/")
        assertEquals(BROWSER_MAX_SNIFFED, capped.size)
        assertEquals("https://e.com/2.mp4", capped.first().url)
        assertEquals("https://e.com/101.mp4", capped.last().url)
        assertEquals("https://site.example/", capped.last().pageUrl)
        assertFalse(capped.any { it.url == "https://e.com/1.mp4" })
    }

    @Test
    fun probeResolutionHostPolicyAndNames() {
        val headers = "User-Agent: UA\nCookie: sid=a\nAuthorization: Bearer x\n" +
            "Proxy-Authorization: Basic y\nX-Api-Key: chave\n" +
            "Referer: https://a.example/page?token=segredo"

        // Host diferente: remove sensíveis e injeta Cookie do host final.
        val cross = resolveProbeOutcome(
            initialUrl = "https://a.example/start",
            currentFileName = "download",
            userEditedName = false,
            currentHeadersText = headers,
            finalUrl = "https://cdn.example/file",
            contentDisposition = "attachment; filename=\"Final Video.mp4\"",
            cookieForFinalHost = "sid=cdn"
        )
        assertEquals("https://cdn.example/file", cross.url)
        assertEquals("Final Video.mp4", cross.fileName)
        assertEquals(
            "User-Agent: UA\nReferer: https://a.example/\nCookie: sid=cdn",
            cross.headersText
        )

        // Mesmo host, sem Content-Disposition e nome genérico: nome acompanha finalUrl.
        val sameHost = resolveProbeOutcome(
            initialUrl = "https://a.example/get?id=1",
            currentFileName = "download",
            userEditedName = false,
            currentHeadersText = headers,
            finalUrl = "https://a.example/files/video%20final.mp4?x=1",
            contentDisposition = null,
            cookieForFinalHost = "sid=novo"
        )
        assertEquals("https://a.example/files/video%20final.mp4?x=1", sameHost.url)
        assertEquals("video final.mp4", sameHost.fileName)
        // Mesmo host mantém Authorization/Proxy-Authorization; CookieManager
        // mescla/sobrescreve o Cookie existente sem duplicar.
        assertTrue(sameHost.headersText.contains("Authorization: Bearer x"))
        assertTrue(sameHost.headersText.contains("Proxy-Authorization: Basic y"))
        assertTrue(sameHost.headersText.contains("X-Api-Key: chave"))
        assertTrue(sameHost.headersText.contains("Cookie: sid=novo"))
        assertFalse(sameHost.headersText.contains("Cookie: sid=a"))
        assertEquals(1, sameHost.headersText.lines().count { it.startsWith("Cookie:") })

        // Usuário editou o nome: nunca sobrescreve.
        val edited = resolveProbeOutcome(
            initialUrl = "https://a.example/get",
            currentFileName = "meu nome.mp4",
            userEditedName = true,
            currentHeadersText = headers,
            finalUrl = "https://cdn.example/file",
            contentDisposition = "attachment; filename=\"outro.mp4\"",
            cookieForFinalHost = null
        )
        assertEquals("meu nome.mp4", edited.fileName)
        assertEquals("User-Agent: UA\nReferer: https://a.example/", edited.headersText)

        // Downgrade https->http e subdomínio removem credenciais.
        val downgrade = resolveProbeOutcome(
            initialUrl = "https://a.example/get",
            currentFileName = "download",
            userEditedName = false,
            currentHeadersText = headers,
            finalUrl = "http://a.example/file.mp4",
            contentDisposition = null,
            cookieForFinalHost = null
        )
        assertEquals("file.mp4", downgrade.fileName)
        assertFalse(downgrade.headersText.contains("Authorization"))
        assertFalse(downgrade.headersText.contains("Cookie"))
        // Downgrade https->http suprime o Referer inteiro (ciclo 5).
        assertFalse(downgrade.headersText.contains("Referer:"))

        val sub = resolveProbeOutcome(
            initialUrl = "https://a.example/get",
            currentFileName = "download",
            userEditedName = false,
            currentHeadersText = headers,
            finalUrl = "https://cdn.a.example/file.mp4",
            contentDisposition = null,
            cookieForFinalHost = "sid=sub"
        )
        assertFalse(sub.headersText.contains("Authorization"))
        assertTrue(sub.headersText.contains("Cookie: sid=sub"))

        assertTrue(isSameHostNoDowngrade("https://a.example/x", "https://a.example/y"))
        assertTrue(isSameHostNoDowngrade("http://a.example/x", "https://a.example/y"))
        assertFalse(isSameHostNoDowngrade("https://a.example/x", "http://a.example/y"))
        assertFalse(isSameHostNoDowngrade("https://a.example/x", "https://cdn.a.example/y"))
        assertFalse(isSameHostNoDowngrade("https://a.example/x", "https://b.example/y"))
        // Porta efetiva: trocar de porta é trocar de origem.
        assertFalse(isSameHostNoDowngrade("https://a.example/x", "https://a.example:8443/y"))
        assertFalse(isSameHostNoDowngrade("http://a.example:8080/x", "http://a.example/y"))
        assertFalse(isSameHostNoDowngrade("http://a.example:8080/x", "https://a.example/y"))
        assertTrue(isSameHostNoDowngrade("https://a.example:443/x", "https://a.example/y"))
        assertTrue(isSameHostNoDowngrade("http://a.example:8080/x", "https://a.example:8080/y"))
    }

    @Test
    fun extractDomCandidates_filtersAndPrefersAbsolute() {
        val json = "[" +
            "\"M|https://cdn.example/video?id=123\"," +
            "\"M|https://cdn.example/audio.mp3\"," +
            "\"D|https://files.example/get?id=1\"," +
            "\"A|https://site.example/page.html\"," +
            "\"A|https://site.example/movie.mp4\"," +
            "\"A|/rel/path.mkv\"," +
            "\"M|javascript:alert(1)\"," +
            "\"M|blob:https://site.example/abc\"" +
            "]"
        assertEquals(
            listOf(
                "https://cdn.example/video?id=123",
                "https://cdn.example/audio.mp3",
                "https://files.example/get?id=1",
                "https://site.example/movie.mp4",
                "https://site.example/rel/path.mkv"
            ),
            extractDomCandidates(json, "https://site.example/watch")
        )
        assertEquals(emptyList<String>(), extractDomCandidates("[]", "https://site.example/"))
        assertEquals(emptyList<String>(), extractDomCandidates("lixo", "https://site.example/"))
        assertEquals(
            listOf("https://cdn.example/a\"b.mp4"),
            extractDomCandidates(
                "[\"M|https://cdn.example/a\\\"b.mp4\"]",
                "https://site.example/"
            )
        )
    }
    @Test
    fun probeResolutionCookiesJarPrecedenceAndNameSource() {
        val headers = "User-Agent: UA\nCookie: hop=old; a=1; sid=a\n" +
            "Authorization: Bearer x\nReferer: https://a.example/page"

        // Mesmo host: jar (hop=1) > CookieManager (a=2; sid=m) > existente (a=1; b=old).
        val same = resolveProbeOutcome(
            initialUrl = "https://a.example/start",
            currentFileName = "download",
            userEditedName = false,
            currentHeadersText = headers,
            finalUrl = "https://a.example/file",
            contentDisposition = null,
            cookieForFinalHost = "a=2; sid=m",
            probeCookies = mapOf("hop" to "1", "a" to "3"),
            nameFromDisposition = false
        )
        assertTrue(same.headersText.contains("Authorization: Bearer x"))
        assertTrue(same.headersText.contains("Cookie: a=3; hop=1; sid=m"))
        assertEquals(1, same.headersText.lines().count { it.startsWith("Cookie:") })

        // Cross-host: não vaza o Cookie/Authorization original; injeta jar + manager do host final.
        val cross = resolveProbeOutcome(
            initialUrl = "https://a.example/start",
            currentFileName = "download",
            userEditedName = false,
            currentHeadersText = headers,
            finalUrl = "https://cdn.example/file",
            contentDisposition = null,
            cookieForFinalHost = "sid=cdn",
            probeCookies = mapOf("hop" to "1", "sid" to "jar"),
            nameFromDisposition = false
        )
        assertFalse(cross.headersText.contains("Authorization"))
        assertFalse(cross.headersText.contains("sid=a"))
        assertTrue(cross.headersText.contains("Cookie: hop=1; sid=jar"))

        // Nome vindo de Content-Disposition do listener é preservado quando o
        // probe não traz Content-Disposition, mesmo mudando a URL.
        val cdPreserved = resolveProbeOutcome(
            initialUrl = "https://a.example/start",
            currentFileName = "Nome Final.mp4",
            userEditedName = false,
            currentHeadersText = headers,
            finalUrl = "https://cdn.example/file",
            contentDisposition = null,
            cookieForFinalHost = null,
            probeCookies = emptyMap(),
            nameFromDisposition = true
        )
        assertEquals("Nome Final.mp4", cdPreserved.fileName)

        // Content-Disposition do probe vence o nome do listener.
        val cdProbe = resolveProbeOutcome(
            initialUrl = "https://a.example/start",
            currentFileName = "Nome Final.mp4",
            userEditedName = false,
            currentHeadersText = headers,
            finalUrl = "https://cdn.example/file",
            contentDisposition = "attachment; filename=\"Probe Name.mp4\"",
            cookieForFinalHost = null,
            probeCookies = emptyMap(),
            nameFromDisposition = true
        )
        assertEquals("Probe Name.mp4", cdProbe.fileName)

        // Nome genérico (= fileNameFromUrl da URL inicial) acompanha finalUrl.
        val generic = resolveProbeOutcome(
            initialUrl = "https://a.example/get?id=1",
            currentFileName = "get",
            userEditedName = false,
            currentHeadersText = "User-Agent: UA",
            finalUrl = "https://a.example/files/real%20name.mkv",
            contentDisposition = null,
            cookieForFinalHost = null,
            probeCookies = emptyMap(),
            nameFromDisposition = false
        )
        assertEquals("real name.mkv", generic.fileName)
        assertTrue(shouldApplyProbeResult(" https://a.example/get ", "https://a.example/get"))
        assertFalse(shouldApplyProbeResult("https://a.example/other", "https://a.example/get"))
    }

    @Test
    fun addSniffCandidates_batchDedupAndDomLimits() {
        val current = listOf(SniffedLink("https://a.example/one.mp4", "one.mp4", "https://p/"))
        val added = addSniffCandidates(
            current,
            listOf(
                "https://a.example/one.mp4",
                "https://a.example/two.mp4",
                " https://a.example/two.mp4 ",
                "ftp://a.example/ignored.mp4",
                "https://a.example/three.mp3"
            ),
            "https://p/2"
        )
        assertEquals(
            listOf(
                "https://a.example/one.mp4",
                "https://a.example/two.mp4",
                "https://a.example/three.mp3"
            ),
            added.map { it.url }
        )
        assertEquals("https://p/2", added[2].pageUrl)
        assertEquals(current, addSniffCandidates(current, emptyList(), "https://p/"))

        // JSON grande demais é ignorado antes do parse.
        val huge = "[" + "\"M|https://cdn.example/" + "a".repeat(DOM_MAX_JSON_CHARS) + "\"]"
        assertEquals(emptyList<String>(), extractDomCandidates(huge, "https://site.example/"))

        // Limite de candidatos no parser.
        val many = (1..(DOM_MAX_CANDIDATES + 10)).joinToString(",", "[", "]") {
            "\"M|https://cdn.example/v$it.mp4\""
        }
        assertEquals(DOM_MAX_CANDIDATES, extractDomCandidates(many, "https://site.example/").size)

        // Script não varre <picture><source> (apenas video/audio source) e limita a 200.
        assertTrue(DOM_SNIFF_SCRIPT.contains("audio[src],audio source[src],video source[src]"))
        // Shadow DOM aberto + iframe same-origin entram na varredura.
        assertTrue(DOM_SNIFF_SCRIPT.contains("shadowRoot"))
        assertTrue(DOM_SNIFF_SCRIPT.contains("contentDocument"))
        assertFalse(DOM_SNIFF_SCRIPT.contains("picture"))
        assertTrue(DOM_SNIFF_SCRIPT.contains("MAX=200"))
        assertTrue(DOM_SNIFF_SCRIPT.contains("a[href][download]"))
    }

    @Test
    fun cookiePathAndPathFromUrlRules() {
        assertFalse(cookiePathApplies("/administrator", "/admin"))
        assertTrue(cookiePathApplies("/admin", "/admin"))
        assertTrue(cookiePathApplies("/admin/x", "/admin"))
        assertTrue(cookiePathApplies("/anything", "/"))
        assertTrue(cookiePathApplies("/", ""))
        assertTrue(cookiePathApplies("", "/"))
        assertFalse(cookiePathApplies("/x", "/admin"))

        assertEquals("/a/b", pathFromUrl("https://x.example/a/b?q=1"))
        assertEquals("/", pathFromUrl("https://x.example"))
        assertEquals("/", pathFromUrl("https://x.example?q=1"))
        assertEquals("/admin", pathFromUrl("https://x.example/admin"))
    }

    @Test
    fun parseProbeCookiesForUrl_filtersAndParses() {
        val json = "{" +
            "\"cdn.example\":{" +
            "\"hop\":{\"value\":\"1\",\"secure\":false,\"path\":\"/\",\"expires_at\":null}," +
            "\"sec\":{\"value\":\"s\",\"secure\":true,\"path\":\"/\",\"expires_at\":0}," +
            "\"adm\":{\"value\":\"a\",\"secure\":false,\"path\":\"/admin\",\"expires_at\":null}," +
            "\"exp\":{\"value\":\"e\",\"secure\":false,\"path\":\"/\",\"expires_at\":1000}," +
            "\"zero\":{\"value\":\"z\",\"secure\":false,\"path\":\"/\",\"expires_at\":0}" +
            "}" +
            "}"
        val https = parseProbeCookiesForUrl(json, "https://cdn.example/file", 500)
        assertEquals(
            linkedMapOf("hop" to "1", "sec" to "s", "exp" to "e", "zero" to "z"),
            https
        )
        val http = parseProbeCookiesForUrl(json, "http://cdn.example/file", 500)
        assertEquals(linkedMapOf("hop" to "1", "exp" to "e", "zero" to "z"), http)
        // Expirado (now >= expires_at).
        assertFalse(parseProbeCookiesForUrl(json, "https://cdn.example/file", 1000).containsKey("exp"))
        // Path /admin não casa /administrator, casa /admin e /admin/x.
        assertFalse(
            parseProbeCookiesForUrl(json, "https://cdn.example/administrator", 500).containsKey("adm")
        )
        val admin = parseProbeCookiesForUrl(json, "https://cdn.example/admin/x", 500)
        assertEquals("a", admin["adm"])
        // Host errado, JSON inválido/vazio e formato legado retornam vazio.
        assertEquals(emptyMap<String, String>(), parseProbeCookiesForUrl(json, "https://other.example/file", 500))
        assertEquals(emptyMap<String, String>(), parseProbeCookiesForUrl("", "https://cdn.example/file", 500))
        assertEquals(emptyMap<String, String>(), parseProbeCookiesForUrl("{", "https://cdn.example/file", 500))
        assertEquals(
            emptyMap<String, String>(),
            parseProbeCookiesForUrl("{\"cdn.example\":{\"hop\":\"1\"}}", "https://cdn.example/file", 500)
        )
        // URL sem path vira "/" e inclui cookies de path "/".
        val noPath = parseProbeCookiesForUrl(json, "https://cdn.example", 500)
        assertTrue(noPath.containsKey("hop"))
        assertFalse(noPath.containsKey("adm"))

        // Nome duplicado: último vence, ordem estável (posição do primeiro).
        val dup = "{\"h.example\":{" +
            "\"b\":{\"value\":\"1\",\"secure\":false,\"path\":\"/\",\"expires_at\":null}," +
            "\"a\":{\"value\":\"2\",\"secure\":false,\"path\":\"/\",\"expires_at\":null}," +
            "\"b\":{\"value\":\"3\",\"secure\":false,\"path\":\"/\",\"expires_at\":null}" +
            "}}"
        val parsedDup = parseProbeCookiesForUrl(dup, "https://h.example/", 500)
        assertEquals(listOf("b", "a"), parsedDup.keys.toList())
        assertEquals("3", parsedDup["b"])
    }

    @Test
    fun buildRetryAfterProbeRedirect_secondPhase() {
        val headers = "User-Agent: UA\nCookie: site=1\nAuthorization: Bearer x\n" +
            "Proxy-Authorization: Basic y\nReferer: https://a.example/page"
        val cross = buildRetryAfterProbeRedirect(
            currentUrl = "https://a.example/start",
            currentHeadersText = headers,
            finalUrl = "https://cdn.example/file",
            cookieForFinalHost = "cdn=1",
            probeCookies = mapOf("hop" to "1")
        )
        assertEquals("https://cdn.example/file", cross.url)
        assertEquals("UA", cross.headers["User-Agent"])
        assertFalse(cross.headers.containsKey("Authorization"))
        assertFalse(cross.headers.containsKey("Proxy-Authorization"))
        assertEquals("cdn=1; hop=1", cross.headers["Cookie"])
        assertFalse(cross.headers["Cookie"].orEmpty().contains("site=1"))

        val same = buildRetryAfterProbeRedirect(
            currentUrl = "https://a.example/start",
            currentHeadersText = headers,
            finalUrl = "https://a.example/file",
            cookieForFinalHost = "sid=new",
            probeCookies = mapOf("hop" to "1")
        )
        assertTrue(same.headers.containsKey("Authorization"))
        assertEquals("hop=1; sid=new; site=1", same.headers["Cookie"])
    }

    @Test
    fun mergeProbeJarCookies_carriesFirstPhaseAndSecondOverrides() {
        val target = "https://cdn.example/file"
        val now = 500L
        val first = "{\"cdn.example\":{" +
            "\"challenge\":{\"value\":\"1\",\"secure\":false,\"path\":\"/\",\"expires_at\":null}," +
            "\"hop\":{\"value\":\"h\",\"secure\":false,\"path\":\"/\",\"expires_at\":0}," +
            "\"sec\":{\"value\":\"s\",\"secure\":true,\"path\":\"/\",\"expires_at\":null}," +
            "\"adm\":{\"value\":\"a\",\"secure\":false,\"path\":\"/admin\",\"expires_at\":null}," +
            "\"exp\":{\"value\":\"e\",\"secure\":false,\"path\":\"/\",\"expires_at\":100}," +
            "\"dup\":{\"value\":\"1\",\"secure\":false,\"path\":\"/\",\"expires_at\":null}" +
            "}," +
            "\"other.example\":{" +
            "\"evil\":{\"value\":\"x\",\"secure\":false,\"path\":\"/\",\"expires_at\":null}" +
            "}}"
        // 2ª fase sem cookies: o jar da 1ª fase sobrevive (filtrado por URL final).
        val carried = mergeProbeJarCookies(first, "{}", target, now)
        assertEquals("1", carried["challenge"])
        assertEquals("h", carried["hop"])
        assertEquals("s", carried["sec"])
        assertEquals("1", carried["dup"])
        assertFalse(carried.containsKey("adm"))
        assertFalse(carried.containsKey("exp"))
        assertFalse(carried.containsKey("evil"))

        // Conflito: 2º probe sobrescreve o 1º.
        val second = "{\"cdn.example\":{" +
            "\"dup\":{\"value\":\"2\",\"secure\":false,\"path\":\"/\",\"expires_at\":null}," +
            "\"novo\":{\"value\":\"n\",\"secure\":false,\"path\":\"/\",\"expires_at\":null}" +
            "}}"
        val merged = mergeProbeJarCookies(first, second, target, now)
        assertEquals("2", merged["dup"])
        assertEquals("n", merged["novo"])
        assertEquals("1", merged["challenge"])

        // HttpClient http: cookie Secure do carry não entra.
        val httpTarget = "http://cdn.example/file"
        val carriedHttp = mergeProbeJarCookies(first, "{}", httpTarget, now)
        assertFalse(carriedHttp.containsKey("sec"))
        assertTrue(carriedHttp.containsKey("challenge"))

        // Resolução final: Cookie final contém o carry + Manager + existente,
        // sem Authorization/Cookie original em cross-host.
        val headers = "User-Agent: UA\nCookie: site=1\nAuthorization: Bearer x\n" +
            "Referer: https://site.example/start"
        val resolution = resolveProbeOutcome(
            initialUrl = "https://site.example/start",
            currentFileName = "download",
            userEditedName = false,
            currentHeadersText = headers,
            finalUrl = target,
            contentDisposition = null,
            cookieForFinalHost = "mgr=1; challenge=mgr",
            probeCookies = carried,
            nameFromDisposition = false
        )
        assertFalse(resolution.headersText.contains("Authorization"))
        assertFalse(resolution.headersText.contains("site=1"))
        val cookieLine = resolution.headersText.lines().first { it.startsWith("Cookie:") }
        assertTrue("Cookie final: $cookieLine", cookieLine.contains("challenge=1"))
        assertTrue("Cookie final: $cookieLine", cookieLine.contains("hop=h"))
        assertTrue("Cookie final: $cookieLine", cookieLine.contains("mgr=1"))
        assertEquals(1, resolution.headersText.lines().count { it.startsWith("Cookie:") })

        // Headers editados pelo usuário: preserva X-Custom e Authorization em
        // mesmo host, mesclando só os cookies.
        val edited = mergeProbeCookiesIntoEditedHeaders(
            currentHeadersText = "X-Custom: editado\nCookie: old=1\nAuthorization: Bearer x",
            initialUrl = "https://cdn.example/start",
            finalUrl = "https://cdn.example/file",
            cookieForFinalHost = "mgr=1",
            probeCookies = mapOf("challenge" to "1")
        )
        assertTrue(edited.contains("X-Custom: editado"))
        assertTrue(edited.contains("Authorization: Bearer x"))
        assertTrue(edited.contains("Cookie: challenge=1; mgr=1; old=1"))
        // Cross-host em headers editados: allowlist do ciclo 5 — só headers
        // seguros viajam; X-Custom e credenciais originais ficam.
        val editedCross = mergeProbeCookiesIntoEditedHeaders(
            currentHeadersText = "X-Custom: editado\nCookie: old=1\nAuthorization: Bearer x",
            initialUrl = "https://site.example/start",
            finalUrl = "https://cdn.example/file",
            cookieForFinalHost = "mgr=1",
            probeCookies = mapOf("challenge" to "1")
        )
        assertFalse(editedCross.contains("X-Custom"))
        assertFalse(editedCross.contains("Authorization"))
        assertFalse(editedCross.contains("old=1"))
        assertTrue(editedCross.contains("Cookie: challenge=1; mgr=1"))
    }


    @Test
    fun adTrackerHost_matchSubdomainAndNoFalsePositives() {
        assertTrue(isAdOrTrackerHost("https://pagead2.googlesyndication.com/pagead/js/ads.js"))
        assertTrue(isAdOrTrackerHost("https://www.google-analytics.com/analytics.js"))
        assertTrue(isAdOrTrackerHost("https://adservice.google.com/ads"))
        assertTrue(isAdOrTrackerHost("https://x.popads.net/pop.js"))
        assertTrue(isAdOrTrackerHost("https://connect.facebook.net/en_US/fbevents.js"))
        // Sem falso positivo por substring.
        assertFalse(isAdOrTrackerHost("https://notdoubleclick.net.evil.example/"))
        assertFalse(isAdOrTrackerHost("https://example.com/doubleclick.net"))
        assertFalse(isAdOrTrackerHost("https://mygooglesyndication.com/"))
        // Hosts legítimos de download/CDN/desafio nunca bloqueiam.
        assertFalse(isAdOrTrackerHost("https://vikingfile.com/f/abc"))
        assertFalse(isAdOrTrackerHost("https://cdn.vikingfile.com/file.zip"))
        assertFalse(isAdOrTrackerHost("https://challenges.cloudflare.com/turnstile"))
        assertFalse(isAdOrTrackerHost("https://storage.ovh.net/file"))
        assertFalse(isAdOrTrackerHost("https://rr1---sn.googlevideo.com/videoplayback"))
        assertFalse(isAdOrTrackerHost("https://www.google.com/search?q=x"))
        assertFalse(isAdOrTrackerHost("https://www.youtube.com/watch?v=x"))
        assertTrue(isNeverBlockedHost("challenges.cloudflare.com"))
        assertTrue(isNeverBlockedHost("www.google.com"))
        assertFalse(isNeverBlockedHost("adservice.google.com"))
        assertTrue(hostMatchesDomain("a.b.doubleclick.net", "doubleclick.net"))
        assertFalse(hostMatchesDomain("doubleclick.net.evil.example", "doubleclick.net"))
        assertFalse(hostMatchesDomain(null, "doubleclick.net"))
    }

    @Test
    fun shouldBlockBrowserRequest_neverPageHostOrMainLegit() {
        val page = "https://vikingfile.com/f/abc"
        assertTrue(shouldBlockBrowserRequest("https://popads.net/x.js", page))
        assertFalse(shouldBlockBrowserRequest("https://vikingfile.com/app.js", page))
        assertFalse(shouldBlockBrowserRequest("https://cdn.vikingfile.com/file.zip", page))
        assertFalse(shouldBlockBrowserRequest("https://challenges.cloudflare.com/x", page))
        // Mesmo host da página nunca bloqueia, mesmo se estiver na lista.
        assertFalse(
            shouldBlockBrowserRequest(
                "https://www.google-analytics.com/ga.js",
                "https://www.google-analytics.com/"
            )
        )
        assertFalse(shouldBlockBrowserRequest("blob:https://vikingfile.com/1", page))
    }

    @Test
    fun classifyBrowserScheme_internalExternalBlocked() {
        assertEquals(BrowserSchemeKind.INTERNAL, classifyBrowserScheme("https://example.com/"))
        assertEquals(BrowserSchemeKind.INTERNAL, classifyBrowserScheme("http://example.com/"))
        assertEquals(BrowserSchemeKind.INTERNAL, classifyBrowserScheme("about:blank"))
        assertEquals(BrowserSchemeKind.INTERNAL, classifyBrowserScheme("blob:https://x/1"))
        assertEquals(BrowserSchemeKind.EXTERNAL, classifyBrowserScheme("intent://scan#Intent;scheme=zxing;end"))
        assertEquals(BrowserSchemeKind.EXTERNAL, classifyBrowserScheme("market://details?id=x"))
        assertEquals(BrowserSchemeKind.EXTERNAL, classifyBrowserScheme("aliexpress://product/1"))
        assertEquals(BrowserSchemeKind.EXTERNAL, classifyBrowserScheme("tel:+5511999999999"))
        assertEquals(BrowserSchemeKind.EXTERNAL, classifyBrowserScheme("mailto:a@b.com"))
        assertEquals(BrowserSchemeKind.BLOCKED, classifyBrowserScheme("javascript:alert(1)"))
        assertEquals(BrowserSchemeKind.BLOCKED, classifyBrowserScheme("file:///etc/passwd"))
        assertEquals(BrowserSchemeKind.BLOCKED, classifyBrowserScheme("content://media/1"))
        assertEquals("intent", rawSchemeFromUrl("Intent://x"))
        assertNull(rawSchemeFromUrl("/caminho/relativo"))
    }

    @Test
    fun formatAddressForDisplay_shortHostPathNoQuery() {
        assertEquals("vikingfile.com", formatAddressForDisplay("https://vikingfile.com/"))
        assertEquals(
            "vikingfile.com/f/eUKk81er8b",
            formatAddressForDisplay("https://www.vikingfile.com/f/eUKk81er8b?token=abc#x")
        )
        assertEquals(
            "example.com/arquivo.zip",
            formatAddressForDisplay("https://cdn.example.com/arquivo.zip?assinatura=longa")
                .replace("cdn.", "")
        )
        val long = formatAddressForDisplay(
            "https://example.com/" + "a".repeat(60) + "?x=1"
        )
        assertTrue(long.endsWith("…"))
        assertFalse(long.contains("?"))
        assertEquals("", formatAddressForDisplay("  "))
    }

    @Test
    fun historySuggestions_filterRankAndLimit() {
        val entries = listOf(
            BrowserHistoryEntry("https://vikingfile.com/f/1", "VikingFile", 3L),
            BrowserHistoryEntry("https://youtube.com/watch?v=1", "Vídeo legal", 2L),
            BrowserHistoryEntry("https://example.com/viking", "Outro", 1L),
            BrowserHistoryEntry("https://vikingfile.com/f/1", "Duplicado", 0L)
        )
        assertEquals(3, historySuggestions(entries, "").size)
        val viking = historySuggestions(entries, "viking")
        assertEquals("https://vikingfile.com/f/1", viking.first().url)
        assertEquals(2, viking.size)
        assertEquals(
            listOf("https://youtube.com/watch?v=1"),
            historySuggestions(entries, "vídeo").map { it.url }
        )
        assertTrue(historySuggestions(entries, "nada-aqui").isEmpty())
        assertEquals(1, historySuggestions(entries, "", limit = 1).size)
        assertTrue(historySuggestions(entries, "viking", limit = 0).isEmpty())
    }

    @Test
    fun probeName_slugReplacedByFinalUrlAndManualPreserved() {
        val headers = "User-Agent: UA"
        // Slug inicial (VikingFile) trocado pelo nome real da URL final.
        val slug = resolveProbeOutcome(
            initialUrl = "https://vikingfile.com/f/eUKk81er8b",
            currentFileName = "eUKk81er8b",
            userEditedName = false,
            currentHeadersText = headers,
            finalUrl = "https://cdn.vikingfile.com/files/Meu%20Arquivo.zip?token=1",
            contentDisposition = null,
            cookieForFinalHost = null
        )
        assertEquals("Meu Arquivo.zip", slug.fileName)

        // Content-Disposition vence a URL final.
        val disposition = resolveProbeOutcome(
            initialUrl = "https://vikingfile.com/f/eUKk81er8b",
            currentFileName = "eUKk81er8b",
            userEditedName = false,
            currentHeadersText = headers,
            finalUrl = "https://cdn.vikingfile.com/files/outro.zip",
            contentDisposition = "attachment; filename=\"Nome Real.mkv\"",
            cookieForFinalHost = null
        )
        assertEquals("Nome Real.mkv", disposition.fileName)

        // Nome manual nunca é sobrescrito.
        val manual = resolveProbeOutcome(
            initialUrl = "https://vikingfile.com/f/eUKk81er8b",
            currentFileName = "meu nome.mp4",
            userEditedName = true,
            currentHeadersText = headers,
            finalUrl = "https://cdn.vikingfile.com/files/real.mp4",
            contentDisposition = "attachment; filename=\"disposition.mp4\"",
            cookieForFinalHost = null
        )
        assertEquals("meu nome.mp4", manual.fileName)

        // Nome de disposition do listener preservado sem disposition do probe.
        val listener = resolveProbeOutcome(
            initialUrl = "https://example.com/get?id=1",
            currentFileName = "Do Listener.pdf",
            userEditedName = false,
            currentHeadersText = headers,
            finalUrl = "https://cdn.example.com/arquivo.pdf",
            contentDisposition = null,
            cookieForFinalHost = null,
            nameFromDisposition = true
        )
        assertEquals("Do Listener.pdf", listener.fileName)

        // URL mudou durante o probe: resultado não se aplica.
        assertFalse(shouldApplyProbeResult("https://a.example/novo", "https://a.example/velho"))
        assertTrue(shouldApplyProbeResult("https://a.example/x", " https://a.example/x "))
    }

    @Test
    fun decideBrowserNavigation_gestureRedirectPopupIframe() {
        val viking = "https://vikingfile.com/f/eUKk81er8b"
        fun decide(
            target: String,
            main: Boolean = true,
            gesture: Boolean = false,
            redirect: Boolean = false,
            popup: Boolean = false,
            chain: Boolean = false,
            current: String = viking
        ) = decideBrowserNavigation(current, target, main, gesture, redirect, popup, chain)

        // Redirect tardio sem gesto sequestrando a página: confirma.
        assertEquals(
            BrowserNavigationDecision.CONFIRM_CROSS_HOST,
            decide("https://www.aliexpress.com/item/1.html", redirect = true)
        )
        assertEquals(
            BrowserNavigationDecision.CONFIRM_CROSS_HOST,
            decide("https://loja-desconhecida.example/oferta")
        )
        // Clique do usuário em link/resultado de busca/login: navega.
        assertEquals(
            BrowserNavigationDecision.ALLOW,
            decide("https://www.aliexpress.com/item/1.html", gesture = true)
        )
        assertEquals(
            BrowserNavigationDecision.ALLOW,
            decide(
                "https://accounts.google.com/login",
                gesture = true,
                current = "https://www.google.com/search?q=x"
            )
        )
        // Redirect dentro da cadeia iniciada pelo usuário (file host -> CDN).
        assertEquals(
            BrowserNavigationDecision.ALLOW,
            decide("https://storage.ovh.net/arquivo.zip", redirect = true, chain = true)
        )
        // Mesmo site sempre passa, mesmo sem gesto (Cloudflare, subdomínio).
        assertEquals(
            BrowserNavigationDecision.ALLOW,
            decide("https://cdn.vikingfile.com/files/a.zip", redirect = true)
        )
        assertEquals(
            BrowserNavigationDecision.ALLOW,
            decide("https://vikingfile.com/f/outro", redirect = true)
        )
        // Popup: cross-host confirma mesmo com gesto; sem gesto barra;
        // same-host com gesto navega.
        assertEquals(
            BrowserNavigationDecision.CONFIRM_CROSS_HOST,
            decide("https://ads-desconhecido.example/pop", gesture = true, popup = true)
        )
        assertEquals(
            BrowserNavigationDecision.BLOCK,
            decide("https://vikingfile.com/f/outro", popup = true)
        )
        assertEquals(
            BrowserNavigationDecision.ALLOW,
            decide("https://vikingfile.com/f/outro", gesture = true, popup = true)
        )
        // Host de anúncio conhecido barra até com gesto.
        assertEquals(
            BrowserNavigationDecision.BLOCK,
            decide("https://x.popads.net/pop", gesture = true)
        )
        // App externo no frame principal confirma; em iframe ignora calado.
        assertEquals(
            BrowserNavigationDecision.CONFIRM_EXTERNAL,
            decide("aliexpress://product/1", gesture = true)
        )
        assertEquals(
            BrowserNavigationDecision.IGNORE,
            decide("aliexpress://product/1", main = false, gesture = true)
        )
        assertEquals(
            BrowserNavigationDecision.IGNORE,
            decide("javascript:alert(1)", main = false)
        )
        assertEquals(
            BrowserNavigationDecision.BLOCK,
            decide("javascript:alert(1)", gesture = true)
        )
        // Iframe http comum carrega; iframe de anúncio barra.
        assertEquals(
            BrowserNavigationDecision.ALLOW,
            decide("https://challenges.cloudflare.com/turnstile", main = false)
        )
        assertEquals(
            BrowserNavigationDecision.BLOCK,
            decide("https://pagead2.googlesyndication.com/ads", main = false)
        )
        // Primeira carga / endereço digitado (sem página atual) carrega.
        assertEquals(
            BrowserNavigationDecision.ALLOW,
            decide("https://example.com/", current = "")
        )
        // Downgrade mesmo site confirma mesmo com gesto.
        assertEquals(
            BrowserNavigationDecision.CONFIRM_CROSS_HOST,
            decide("http://vikingfile.com/f/outro", gesture = true)
        )
        // Público -> rede local confirma mesmo com gesto (inclusive
        // forma alternativa de IP).
        assertEquals(
            BrowserNavigationDecision.CONFIRM_CROSS_HOST,
            decide("http://192.168.0.1/admin", gesture = true)
        )
        assertEquals(
            BrowserNavigationDecision.CONFIRM_CROSS_HOST,
            decide("http://2130706433/admin", gesture = true)
        )
        // data:/blob: no frame principal barra (phishing sem host);
        // em iframe carrega. about:blank não joga página http fora.
        assertEquals(
            BrowserNavigationDecision.BLOCK,
            decide("data:text/html,<h1>login</h1>", gesture = true)
        )
        assertEquals(
            BrowserNavigationDecision.ALLOW,
            decide("data:text/html,oi", main = false)
        )
        assertEquals(
            BrowserNavigationDecision.BLOCK,
            decide("blob:https://vikingfile.com/1", gesture = true)
        )
        assertEquals(
            BrowserNavigationDecision.BLOCK,
            decide("about:blank", redirect = true)
        )
        assertEquals(
            BrowserNavigationDecision.ALLOW,
            decide("about:blank", current = "")
        )
        // POST cross-host confirma mesmo com gesto de submit; POST
        // mesmo site passa; POST público->local confirma.
        assertEquals(
            BrowserNavigationDecision.CONFIRM_CROSS_HOST,
            decideBrowserNavigation(
                viking, "https://outro.example/form", true,
                hasGesture = true, isRedirect = false, isPost = true
            )
        )
        assertEquals(
            BrowserNavigationDecision.ALLOW,
            decideBrowserNavigation(
                viking, "https://vikingfile.com/form", true,
                hasGesture = true, isRedirect = false, isPost = true
            )
        )
        assertEquals(
            BrowserNavigationDecision.CONFIRM_CROSS_HOST,
            decideBrowserNavigation(
                viking, "http://192.168.0.1/form", true,
                hasGesture = true, isRedirect = false, isPost = true
            )
        )
        // Subframe POST pra LAN/downgrade barra (form target=iframe);
        // POST cross-host https em iframe (pagamento) segue livre.
        assertEquals(
            BrowserNavigationDecision.BLOCK,
            decideBrowserNavigation(
                viking, "http://192.168.0.1/form", false,
                hasGesture = true, isRedirect = false, isPost = true
            )
        )
        assertEquals(
            BrowserNavigationDecision.BLOCK,
            decideBrowserNavigation(
                viking, "http://vikingfile.com/form", false,
                hasGesture = true, isRedirect = false, isPost = true
            )
        )
        assertEquals(
            BrowserNavigationDecision.ALLOW,
            decideBrowserNavigation(
                viking, "https://pagamento.example/form", false,
                hasGesture = true, isRedirect = false, isPost = true
            )
        )
        // GET subframe pra LAN barra; página local com iframe público
        // não vira ponte pra outro host local; mesmo host local passa.
        assertEquals(
            BrowserNavigationDecision.BLOCK,
            decide(
                "http://192.168.0.1/x", main = false, gesture = true
            )
        )
        assertEquals(
            BrowserNavigationDecision.BLOCK,
            decideBrowserNavigation(
                "http://localhost:8080/pagina",
                "http://192.168.0.1/form", false,
                hasGesture = true, isRedirect = false, isPost = true
            )
        )
        assertEquals(
            BrowserNavigationDecision.ALLOW,
            decideBrowserNavigation(
                "http://localhost:8080/pagina",
                "http://localhost:8080/form", false,
                hasGesture = true, isRedirect = false, isPost = true
            )
        )
        // Regra dura de sub-recurso: LAN/downgrade barra, público e
        // mesmo host passam (adblock same-host é isenção separada).
        assertTrue(
            browserSubframeHardBlock(
                viking, "vikingfile.com", "http://192.168.0.1/x.png"
            )
        )
        assertTrue(
            browserSubframeHardBlock(
                viking, "vikingfile.com",
                "http://vikingfile.com/ads/x.js"
            )
        )
        assertFalse(
            browserSubframeHardBlock(
                viking, "vikingfile.com",
                "https://vikingfile.com/ads/x.js"
            )
        )
        assertFalse(
            browserSubframeHardBlock(
                viking, "vikingfile.com",
                "https://cdn.outro.example/x.js"
            )
        )
    }

    @Test
    fun isSameSiteHost_cases() {
        assertTrue(isSameSiteHost("www.google.com", "accounts.google.com"))
        assertTrue(isSameSiteHost("cdn.vikingfile.com", "vikingfile.com"))
        assertTrue(isSameSiteHost("a.loja.com.br", "loja.com.br"))
        assertFalse(isSameSiteHost("vikingfile.com", "aliexpress.com"))
        assertFalse(isSameSiteHost("a.exemplo.co.uk", "b.outro.co.uk"))
        assertFalse(isSameSiteHost("example.com.evil.example", "example.com"))
        assertFalse(isSameSiteHost(null, "example.com"))
    }

    @Test
    fun readableFolderName_cases() {
        val fallback = "Downloads/FluxDL"
        assertEquals(fallback, readableFolderName("", fallback))
        assertEquals(
            "Download/FluxDL",
            readableFolderName(
                "content://com.android.externalstorage.documents/tree/" +
                    "primary%3ADownload%2FFluxDL",
                fallback
            )
        )
        assertEquals(
            "Download",
            readableFolderName(
                "content://com.android.externalstorage.documents/tree/primary%3ADownload",
                fallback
            )
        )
        assertEquals(fallback, readableFolderName("content://x/tree/primary%3A", fallback))
        assertEquals(fallback, readableFolderName("lixo", fallback))
    }

    @Test
    fun isProbablyCompleteHttpUrl_cases() {
        assertTrue(isProbablyCompleteHttpUrl("https://vikingfile.com/f/abc"))
        assertTrue(isProbablyCompleteHttpUrl("http://localhost:8080/file.zip"))
        assertFalse(isProbablyCompleteHttpUrl("https://viking"))
        assertFalse(isProbablyCompleteHttpUrl("vikingfile.com/f/abc"))
        assertFalse(isProbablyCompleteHttpUrl("https://exa mple.com/file"))
        assertFalse(isProbablyCompleteHttpUrl(""))
        assertFalse(isProbablyCompleteHttpUrl("ftp://example.com/file"))
    }

    @Test
    fun maskProxyForDisplay_masksUserinfo() {
        assertEquals("", maskProxyForDisplay(""))
        assertEquals("http://proxy.exemplo.com:8080",
            maskProxyForDisplay("http://proxy.exemplo.com:8080"))
        assertEquals("http://•••@proxy.exemplo.com:8080",
            maskProxyForDisplay("http://usuario:senha@proxy.exemplo.com:8080"))
        assertEquals("socks5://•••@10.0.0.1:1080",
            maskProxyForDisplay("socks5://usuario@10.0.0.1:1080"))
        // @ no caminho não é userinfo.
        assertEquals("http://proxy.exemplo.com:8080/caminho@x",
            maskProxyForDisplay("http://proxy.exemplo.com:8080/caminho@x"))
    }

    @Test
    fun headersAfterUrlChange_clearsInheritedOnHostChange() {
        val inherited = "Cookie: sessao=abc\nReferer: https://site-a.com/"
        // Mesmo host: mantém.
        assertEquals(inherited, headersAfterUrlChange(
            inherited, false, "site-a.com",
            "https://site-a.com/f/1", inherited, "https://site-a.com/f/2"
        ).headersText)
        // Outro host: limpa cookie/referer do site anterior.
        val cleared = headersAfterUrlChange(
            inherited, false, "site-a.com",
            "https://site-a.com/f/1", inherited, "https://site-b.com/f/9"
        )
        assertEquals("", cleared.headersText)
        assertNull(cleared.originHost)
        // Editado manualmente: nunca apaga.
        assertEquals("X-Custom: 1", headersAfterUrlChange(
            "X-Custom: 1", true, "site-a.com",
            "https://site-a.com/f/1", inherited, "https://site-b.com/f/9"
        ).headersText)
        // URL incompleta digitando: não destrói.
        assertEquals(inherited, headersAfterUrlChange(
            inherited, false, "site-a.com",
            "https://site-a.com/f/1", inherited, "https://"
        ).headersText)
        // Voltou pro host inicial com campo vazio: restaura herdados.
        assertEquals(inherited, headersAfterUrlChange(
            "", false, null,
            "https://site-a.com/f/1", inherited, "https://site-a.com/f/3"
        ).headersText)
        // Cookies mesclados pelo probe (origem = host final) também limpam.
        assertEquals("", headersAfterUrlChange(
            "Cookie: cdn=1", false, "cdn.site-a.com",
            "https://site-a.com/f/1", inherited, "https://site-b.com/f/9"
        ).headersText)
    }

    @Test
    fun shouldBlockBrowserSubRequest_cachedPageHost() {
        assertTrue(shouldBlockBrowserSubRequest(
            "https://ads.doubleclick.net/x.js", "vikingfile.com"))
        // Recurso do próprio host da página nunca bloqueia.
        assertFalse(shouldBlockBrowserSubRequest(
            "https://vikingfile.com/app.js", "vikingfile.com"))
        assertFalse(shouldBlockBrowserSubRequest(
            "https://cdn.vikingfile.com/file.zip", "vikingfile.com"))
        assertFalse(shouldBlockBrowserSubRequest(
            "https://example.com/app.js", null))
    }

    @Test
    fun probeInfoText_unconfirmedNeverShowsHintAsFact() {
        fun text(total: Long, confirmed: Boolean, reason: String?, mime: String?) =
            probeInfoText(
                totalBytes = total,
                supportsRanges = false,
                contentType = mime,
                confirmed = confirmed,
                unconfirmedReason = reason,
                rangesYes = "aceita retomada (Range)",
                rangesNo = "sem retomada (1 conexão)",
                sizeDetectedFmt = "Servidor: %1\$s • %2\$s",
                probeDetailsFmt = "Servidor: %1\$s • %2\$s • %3\$s",
                unconfirmedSizeFmt = "Tamanho não confirmado: ~%1\$s • %2\$s",
                unconfirmedSizeMimeFmt = "Tamanho não confirmado: ~%1\$s • %2\$s • %3\$s",
                unconfirmedUnknownFmt = "Tamanho não confirmado • %1\$s",
                unconfirmedUnknownMimeFmt = "Tamanho não confirmado • %1\$s • %2\$s"
            )
        // Confirmado: fato, sem motivo.
        assertEquals(
            "Servidor: 512 B • sem retomada (1 conexão) • video/mp4",
            text(512, true, null, "video/mp4; codecs=x")
        )
        // Fallback com dica: tamanho como estimativa + motivo do motor.
        assertEquals(
            "Tamanho não confirmado: ~512 B • sem retomada (1 conexão) " +
                "(GET Range recusado com HTTP 403)",
            text(512, false, "GET Range recusado com HTTP 403", null)
        )
        // Fallback sem dica: nenhum número inventado.
        assertEquals(
            "Tamanho não confirmado • sem retomada (1 conexão) • video/mp4 " +
                "(206 com Content-Range inválido)",
            text(-1, false, "206 com Content-Range inválido", "video/mp4")
        )
    }
}
