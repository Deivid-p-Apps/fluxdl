package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.BrowserCaptureKind
import com.deividpapps.fluxdl.data.BrowserPageErrorKind
import com.deividpapps.fluxdl.data.addBoundedSeen
import com.deividpapps.fluxdl.data.browserErrorDismissible
import com.deividpapps.fluxdl.data.browserEvictionCandidates
import com.deividpapps.fluxdl.data.classifyDomVideo
import com.deividpapps.fluxdl.data.DetectedMediaKind
import com.deividpapps.fluxdl.data.extractDomVideos
import com.deividpapps.fluxdl.data.browserSaveMimeType
import com.deividpapps.fluxdl.data.isBrowserRouteFragmentChange
import com.deividpapps.fluxdl.data.isSameBrowserDocument
import com.deividpapps.fluxdl.data.parseBrowserFileChooserSpec
import com.deividpapps.fluxdl.data.sanitizeChooserFilenameHint
import com.deividpapps.fluxdl.data.shouldShowBrowserHttpError
import com.deividpapps.fluxdl.data.shouldShowBrowserLoadError
import com.deividpapps.fluxdl.data.shouldShowBrowserSslError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserCycle6PolicyTest {

    @Test
    fun chooserAcceptExtensionMimeAndJunk() {
        val spec = parseBrowserFileChooserSpec(
            listOf(".jpg", "image/png", "lixo", ".desconhecido", "IMAGE/GIF"),
            mode = 1, captureEnabled = false
        )
        assertEquals(
            listOf("image/jpeg", "image/png", "image/gif"), spec.mimeTypes
        )
        assertTrue(spec.multiple)
        assertFalse(spec.save)
        assertEquals(BrowserCaptureKind.NONE, spec.captureKind)
        // Sem accept válido = qualquer arquivo.
        assertEquals(
            listOf("*/*"),
            parseBrowserFileChooserSpec(null, 0, false).mimeTypes
        )
        assertEquals(
            listOf("*/*"),
            parseBrowserFileChooserSpec(listOf(""), 0, false).mimeTypes
        )
    }

    @Test
    fun chooserSaveAndCaptureKinds() {
        val save = parseBrowserFileChooserSpec(
            listOf("application/pdf"), mode = 2, captureEnabled = false
        )
        assertTrue(save.save)
        assertFalse(save.multiple)
        assertEquals(
            BrowserCaptureKind.IMAGE,
            parseBrowserFileChooserSpec(listOf("image/*"), 0, true).captureKind
        )
        assertEquals(
            BrowserCaptureKind.VIDEO,
            parseBrowserFileChooserSpec(listOf(".mp4"), 0, true).captureKind
        )
        assertEquals(
            BrowserCaptureKind.AUDIO,
            parseBrowserFileChooserSpec(listOf("audio/*"), 0, true).captureKind
        )
        // Accept misto não força câmera; sem capture, nunca captura.
        assertEquals(
            BrowserCaptureKind.NONE,
            parseBrowserFileChooserSpec(
                listOf("image/*", "application/pdf"), 0, true
            ).captureKind
        )
        assertEquals(
            BrowserCaptureKind.NONE,
            parseBrowserFileChooserSpec(listOf("image/*"), 0, false).captureKind
        )
        // Save nunca oferece câmera; subtipo incompatível também não.
        assertEquals(
            BrowserCaptureKind.NONE,
            parseBrowserFileChooserSpec(listOf("image/*"), 2, true).captureKind
        )
        assertEquals(
            BrowserCaptureKind.NONE,
            parseBrowserFileChooserSpec(listOf("image/png"), 0, true).captureKind
        )
        assertEquals(
            BrowserCaptureKind.IMAGE,
            parseBrowserFileChooserSpec(listOf("image/jpeg"), 0, true).captureKind
        )
        // */* é accept válido e não restringe; image/jpg normaliza.
        assertEquals(
            listOf("*/*", "image/png"),
            parseBrowserFileChooserSpec(
                listOf("*/*", "image/png"), 0, false
            ).mimeTypes
        )
        assertEquals(
            listOf("image/jpeg"),
            parseBrowserFileChooserSpec(listOf("image/jpg"), 0, false).mimeTypes
        )
        // Save com curinga deriva tipo concreto do nome sugerido.
        assertEquals(
            "image/png",
            browserSaveMimeType(listOf("image/*"), "foto.png")
        )
        assertEquals(
            "application/pdf",
            browserSaveMimeType(listOf("application/pdf"), "x.bin")
        )
    }

    @Test
    fun chooserFilenameHintSanitized() {
        assertEquals("relatorio.pdf", sanitizeChooserFilenameHint("relatorio.pdf"))
        assertEquals("passwd", sanitizeChooserFilenameHint("../../etc/passwd"))
        assertEquals("arquivo", sanitizeChooserFilenameHint(null))
        assertEquals("arquivo", sanitizeChooserFilenameHint("  "))
        assertEquals("a b.txt", sanitizeChooserFilenameHint("a\u0000 b.txt"))
        assertTrue(sanitizeChooserFilenameHint("x".repeat(300)).length <= 120)
        assertTrue(
            sanitizeChooserFilenameHint("x".repeat(300) + ".pdf")
                .endsWith(".pdf")
        )
    }

    @Test
    fun evictionOldestFirstActiveNever() {
        val live = mapOf(
            "active" to 0L, "old" to 10L, "mid" to 20L, "new" to 30L,
            "newer" to 40L
        )
        assertEquals(
            listOf("old"), browserEvictionCandidates(live, "active", 4)
        )
        assertEquals(
            listOf("old", "mid"), browserEvictionCandidates(live, "active", 3)
        )
        assertEquals(
            emptyList<String>(), browserEvictionCandidates(live, "active", 5)
        )
        // Ativa ainda sem WebView conta no teto: 4 inativas + ativa
        // nascendo evicta a mais antiga (não nasce a 5ª viva).
        assertEquals(
            listOf("old"),
            browserEvictionCandidates(
                mapOf("old" to 1L, "a" to 2L, "b" to 3L, "c" to 4L),
                "active", 4
            )
        )
        // Ativa na home (não vai criar WebView) não evicta ninguém.
        assertEquals(
            emptyList<String>(),
            browserEvictionCandidates(
                mapOf("old" to 1L, "a" to 2L, "b" to 3L, "c" to 4L),
                "active", 4, activeWillCreateWebView = false
            )
        )
        // Empate determinístico por id.
        assertEquals(
            listOf("a"),
            browserEvictionCandidates(
                mapOf("active" to 9L, "b" to 1L, "a" to 1L, "c" to 2L),
                "active", 3
            )
        )
    }

    @Test
    fun loadErrorOnlyCurrentMainFrame() {
        val page = "https://site.example/watch?v=1"
        assertTrue(shouldShowBrowserLoadError(true, page, listOf(page), -2))
        assertTrue(
            shouldShowBrowserLoadError(true, "$page#t=10", listOf(page), -2)
        )
        // Sub-recurso, obsoleto e abortado nunca viram overlay.
        assertFalse(shouldShowBrowserLoadError(false, page, listOf(page), -2))
        assertFalse(
            shouldShowBrowserLoadError(
                true, "https://site.example/outra", listOf(page), -2
            )
        )
        assertFalse(shouldShowBrowserLoadError(true, page, listOf(page), -3))
        assertFalse(
            shouldShowBrowserLoadError(true, "about:blank", listOf(page), -2)
        )
        // Cadeia vazia (antes do onPageStarted) nunca aceita sub-recurso.
        assertFalse(
            shouldShowBrowserLoadError(true, page, emptyList(), -2)
        )
        assertFalse(shouldShowBrowserSslError(page, emptyList()))
        // Erro após redirect casa com a URL final da cadeia.
        val chain = listOf("https://site.example/inicial", page)
        assertTrue(shouldShowBrowserLoadError(true, page, chain, -2))
        assertTrue(shouldShowBrowserSslError(page, chain))
    }

    @Test
    fun httpAndSslErrorDecisions() {
        val page = "https://site.example/watch"
        assertTrue(shouldShowBrowserHttpError(true, page, listOf(page), 404))
        assertTrue(shouldShowBrowserHttpError(true, page, listOf(page), 500))
        assertFalse(shouldShowBrowserHttpError(true, page, listOf(page), 200))
        assertFalse(shouldShowBrowserHttpError(false, page, listOf(page), 404))
        assertFalse(
            shouldShowBrowserHttpError(
                true, "https://cdn.example/x", listOf(page), 404
            )
        )
        assertTrue(shouldShowBrowserSslError(page, listOf(page)))
        // Sub-recurso com certificado inválido: cancela em silêncio.
        assertFalse(
            shouldShowBrowserSslError(
                "https://cdn.example/img.png", listOf(page)
            )
        )
        // Só HTTP é dispensável; SSL/carga nunca têm "ver mesmo assim".
        assertTrue(browserErrorDismissible(BrowserPageErrorKind.HTTP))
        assertFalse(browserErrorDismissible(BrowserPageErrorKind.SSL))
        assertFalse(browserErrorDismissible(BrowserPageErrorKind.LOAD))
    }

    @Test
    fun sameDocumentIgnoresFragmentOnly() {
        assertTrue(
            isSameBrowserDocument(
                "https://a.example/x#1", "https://a.example/x#2"
            )
        )
        assertFalse(
            isSameBrowserDocument(
                "https://a.example/x", "https://a.example/y"
            )
        )
        assertFalse(isSameBrowserDocument("", "https://a.example/x"))
    }

    @Test
    fun routeFragmentChangeResetsAnchorDoesNot() {
        assertTrue(
            isBrowserRouteFragmentChange(
                "https://a.example/app#/watch/1",
                "https://a.example/app#/watch/2"
            )
        )
        assertFalse(
            isBrowserRouteFragmentChange(
                "https://a.example/pagina#secao1",
                "https://a.example/pagina#secao2"
            )
        )
        assertFalse(
            isBrowserRouteFragmentChange(
                "https://a.example/x#/rota", "https://a.example/y#/rota"
            )
        )
    }

    @Test
    fun boundedSeenCapsFlood() {
        val seen = HashSet<String>()
        assertTrue(addBoundedSeen(seen, "a", cap = 2))
        assertFalse(addBoundedSeen(seen, "a", cap = 2))
        assertTrue(addBoundedSeen(seen, "b", cap = 2))
        assertFalse(addBoundedSeen(seen, "c", cap = 2))
        assertEquals(2, seen.size)
        assertFalse(addBoundedSeen(seen, "", cap = 2))
    }

    @Test
    fun domVideoWithoutExtensionCounts() {
        // videoplayback e CDN assinada sem extensão: vídeo principal.
        assertEquals(
            DetectedMediaKind.VIDEO,
            classifyDomVideo("https://rr.example/videoplayback?id=9")
        )
        assertEquals(
            DetectedMediaKind.HLS,
            classifyDomVideo(
                "https://cdn.example/playlist", "application/x-mpegurl"
            )
        )
        // Segmento solto, áudio puro e extensão não-vídeo continuam fora.
        assertNull(classifyDomVideo("https://cdn.example/seg1.ts"))
        assertNull(classifyDomVideo("https://cdn.example/capa.jpg"))
        assertNull(classifyDomVideo("https://cdn.example/musica.mp3"))
        assertNull(classifyDomVideo("https://cdn.example/arquivo.zip"))
        assertNull(
            classifyDomVideo("https://cdn.example/a", "audio/mpeg")
        )
        val json = "[" +
            "\"V|https://rr.example/videoplayback?id=9|https://ex.example/p.jpg|Filme|90|\"," +
            "\"V|https://rr.example/videoplayback?id=9||||\"," +
            "\"M|https://cdn.example/stream|video/webm\"," +
            "\"M|https://cdn.example/song|audio/mpeg\"" +
            "]"
        val videos = extractDomVideos(json, "https://ex.example/watch")
        assertEquals(2, videos.size)
        assertEquals("Filme", videos[0].title)
        assertEquals(90.0, videos[0].durationSeconds!!, 0.001)
        assertEquals("https://cdn.example/stream", videos[1].url)
    }
}
