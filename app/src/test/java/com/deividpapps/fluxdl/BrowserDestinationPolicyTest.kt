package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.BrowserDestinationWarning
import com.deividpapps.fluxdl.data.browserDestinationSummary
import com.deividpapps.fluxdl.data.browserPreviewAllowed
import com.deividpapps.fluxdl.data.isPlaylistBodyPrefix
import com.deividpapps.fluxdl.data.parseBrowserIntentUrl
import com.deividpapps.fluxdl.data.previewHeaders
import com.deividpapps.fluxdl.data.refererForDestination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserDestinationPolicyTest {

    @Test
    fun summary_noSecretLeaksAndWarnings() {
        val s = browserDestinationSummary(
            "http://user:senha@192.168.0.1:8080/admin?token=abc#x",
            "https://example.com/pagina"
        )
        assertEquals("http://192.168.0.1:8080/admin", s.destination)
        assertFalse(s.destination.contains("senha"))
        assertFalse(s.destination.contains("token"))
        assertTrue(BrowserDestinationWarning.DOWNGRADE in s.warnings)
        assertTrue(BrowserDestinationWarning.LOCAL_NETWORK in s.warnings)
        assertTrue(BrowserDestinationWarning.NON_STANDARD_PORT in s.warnings)
        assertTrue(
            BrowserDestinationWarning.EMBEDDED_CREDENTIALS in s.warnings
        )
    }

    @Test
    fun summary_externalShowsDestinationWithoutQuery() {
        val s = browserDestinationSummary(
            "whatsapp://send?phone=5511999999999&text=segredo",
            "https://example.com/"
        )
        assertEquals("whatsapp://send (5511999999999)", s.destination)
        assertFalse(s.destination.contains("segredo"))
        // Host de esquema externo não é rede local.
        assertFalse(BrowserDestinationWarning.LOCAL_NETWORK in s.warnings)
        val market = browserDestinationSummary(
            "market://details?id=com.example.app&token=x",
            "https://example.com/"
        )
        assertEquals(
            "market://details (com.example.app)", market.destination
        )
        assertFalse(
            BrowserDestinationWarning.LOCAL_NETWORK in market.warnings
        )
        val tel = browserDestinationSummary("tel:+5511999999999")
        assertEquals("tel:+5511999999999", tel.destination)
        // "+" literal na query aparece; duplicado divergente não mostra.
        val plus = browserDestinationSummary(
            "whatsapp://send?phone=+5511999999999"
        )
        assertTrue(plus.destination.contains("+5511999999999"))
        val dup = browserDestinationSummary(
            "whatsapp://send?phone=5511111111111&phone=5522222222222"
        )
        assertFalse(dup.destination.contains("5511111111111"))
        assertFalse(dup.destination.contains("5522222222222"))
    }

    @Test
    fun summary_lookalikeAndInsecure() {
        val puny = browserDestinationSummary(
            "https://xn--exmple-cua.com/login", "https://example.com/"
        )
        assertTrue(BrowserDestinationWarning.LOOKALIKE_HOST in puny.warnings)
        val http = browserDestinationSummary(
            "http://example.com/a", "http://example.com/"
        )
        assertTrue(BrowserDestinationWarning.INSECURE_HTTP in http.warnings)
        assertFalse(BrowserDestinationWarning.DOWNGRADE in http.warnings)
        val clean = browserDestinationSummary(
            "https://example.com/a", "https://example.com/"
        )
        assertTrue(clean.warnings.isEmpty())
    }

    @Test
    fun intent_parseFallbackPackageComponent() {
        val parsed = parseBrowserIntentUrl(
            "intent://scan#Intent;scheme=zxing;" +
                "package=com.google.zxing.client.android;" +
                "component=com.evil/.Interna;" +
                "S.browser_fallback_url=https%3A%2F%2Fexample.com%2Fapp;end"
        )
        assertEquals("com.google.zxing.client.android", parsed?.packageName)
        assertEquals("zxing", parsed?.innerScheme)
        assertEquals("https://example.com/app", parsed?.fallbackUrl)
        assertEquals(true, parsed?.hasExplicitComponent)
        // Fallback não-http nunca é aceito.
        val bad = parseBrowserIntentUrl(
            "intent://x#Intent;S.browser_fallback_url=javascript%3Aalert(1);end"
        )
        assertNull(bad?.fallbackUrl)
        assertNull(parseBrowserIntentUrl("https://example.com/"))
        val summary = browserDestinationSummary(
            "intent://scan#Intent;package=com.example.app;" +
                "S.browser_fallback_url=https%3A%2F%2Fexample.com%2F;end"
        )
        assertTrue(summary.destination.contains("com.example.app"))
        assertTrue(summary.destination.contains("example.com"))
        // Fallback LAN/http carrega avisos no resumo do intent.
        val evil = browserDestinationSummary(
            "intent://example.com#Intent;" +
                "S.browser_fallback_url=http%3A%2F%2F192.168.0.1%2F;end",
            "https://example.com/"
        )
        assertTrue(BrowserDestinationWarning.LOCAL_NETWORK in evil.warnings)
        assertTrue(BrowserDestinationWarning.DOWNGRADE in evil.warnings)
        // Ação/esquema interno aparecem no resumo do intent.
        val action = browserDestinationSummary(
            "intent://x#Intent;scheme=bank;package=com.banco.app;" +
                "action=com.banco.TRANSFER;end"
        )
        assertTrue(action.destination.contains("com.banco.TRANSFER"))
        assertTrue(action.destination.contains("bank"))
        // Destino interno LAN/http avisa mesmo sem fallback.
        val inner = browserDestinationSummary(
            "intent://192.168.0.1/admin#Intent;scheme=http;end",
            "https://example.com/"
        )
        assertTrue(
            BrowserDestinationWarning.LOCAL_NETWORK in inner.warnings
        )
        assertTrue(BrowserDestinationWarning.DOWNGRADE in inner.warnings)
        val innerPort = browserDestinationSummary(
            "intent://192.168.0.1:8080/admin#Intent;scheme=http;end",
            "https://example.com/"
        )
        assertTrue(
            BrowserDestinationWarning.NON_STANDARD_PORT in
                innerPort.warnings
        )
        val blocked = browserDestinationSummary(
            "intent://x#Intent;scheme=file;package=com.example.app;end",
            "https://example.com/"
        )
        assertTrue(
            BrowserDestinationWarning.BLOCKED_INNER_SCHEME in
                blocked.warnings
        )
        val withQuery = browserDestinationSummary(
            "intent://pay?to=alguem#Intent;package=com.banco.app;end"
        )
        assertTrue(withQuery.destination.contains("com parâmetros"))
        assertFalse(withQuery.destination.contains("alguem"))
        val innerV6 = browserDestinationSummary(
            "intent://[::1]:8080/admin#Intent;scheme=http;end",
            "https://example.com/"
        )
        assertTrue(
            BrowserDestinationWarning.LOCAL_NETWORK in innerV6.warnings
        )
        assertTrue(
            BrowserDestinationWarning.NON_STANDARD_PORT in
                innerV6.warnings
        )
        val innerCase = browserDestinationSummary(
            "intent://EXAMPLE.COM:8080/x#Intent;scheme=https;end",
            "https://example.com/"
        )
        assertTrue(
            BrowserDestinationWarning.NON_STANDARD_PORT in
                innerCase.warnings
        )
    }

    @Test
    fun referer_crossHostOriginDowngradeSuppressed() {
        assertEquals(
            "https://example.com/",
            refererForDestination(
                "https://example.com/conta?token=abc",
                "https://cdn.outro.example/arquivo.zip"
            )
        )
        assertNull(
            refererForDestination(
                "https://example.com/conta",
                "http://example.com/arquivo.zip"
            )
        )
        assertEquals(
            "https://example.com/pagina?x=1",
            refererForDestination(
                "https://user:senha@example.com/pagina?x=1#frag",
                "https://example.com/arquivo.zip"
            )
        )
        assertNull(refererForDestination(null, "https://example.com/"))
        assertNull(
            refererForDestination("lixo", "https://example.com/")
        )
    }

    @Test
    fun preview_publicToLocalBlockedAndNoCookie() {
        assertFalse(
            browserPreviewAllowed(
                "http://192.168.0.10/video.mp4", "https://example.com/"
            )
        )
        assertFalse(
            browserPreviewAllowed(
                "http://127.1/video.mp4", "https://example.com/"
            )
        )
        assertTrue(
            browserPreviewAllowed(
                "http://192.168.0.10/video.mp4",
                "http://192.168.0.10/pagina"
            )
        )
        assertTrue(
            browserPreviewAllowed(
                "https://cdn.example.com/v.mp4", "https://example.com/"
            )
        )
        // Downgrade inicial da prévia barra igual ao de redirect.
        assertFalse(
            browserPreviewAllowed(
                "http://cdn.example.com/v.mp4", "https://example.com/"
            )
        )
        assertTrue(isPlaylistBodyPrefix("#EXTM3U\n#EXT-X-VERSION:3"))
        assertTrue(isPlaylistBodyPrefix("\uFEFF  #EXTM3U"))
        assertTrue(
            isPlaylistBodyPrefix("<?xml version=\"1.0\"?><MPD></MPD>")
        )
        assertFalse(isPlaylistBodyPrefix("\u0000\u0000\u0000\u0018ftypmp42"))
        val headers = previewHeaders(
            mapOf("Cookie" to "s=1", "cookie" to "s=2", "User-Agent" to "UA")
        )
        assertEquals(mapOf("User-Agent" to "UA"), headers)
    }
}
