package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.BROWSER_HIT_IMAGE
import com.deividpapps.fluxdl.data.BROWSER_HIT_SRC_ANCHOR
import com.deividpapps.fluxdl.data.BROWSER_HIT_SRC_IMAGE_ANCHOR
import com.deividpapps.fluxdl.data.BROWSER_PERMISSION_RESOURCE_AUDIO_CAPTURE
import com.deividpapps.fluxdl.data.BROWSER_PERMISSION_RESOURCE_PROTECTED_MEDIA_ID
import com.deividpapps.fluxdl.data.BROWSER_PERMISSION_RESOURCE_VIDEO_CAPTURE
import com.deividpapps.fluxdl.data.BrowserBlockedBody
import com.deividpapps.fluxdl.data.BrowserContextTargetKind
import com.deividpapps.fluxdl.data.BrowserPermissionDeniedVariant
import com.deividpapps.fluxdl.data.BrowserPermissionKind
import com.deividpapps.fluxdl.data.BrowserPreviewBlockReason
import com.deividpapps.fluxdl.data.BrowserThrottleAction
import com.deividpapps.fluxdl.data.BrowserUpdateThrottle
import com.deividpapps.fluxdl.data.CleartextDecision
import com.deividpapps.fluxdl.data.PREVIEW_PLAYLIST_SCAN_MAX_BYTES
import com.deividpapps.fluxdl.data.PlaylistPrefixVerdict
import com.deividpapps.fluxdl.data.PreviewBlockReasonState
import com.deividpapps.fluxdl.data.browserBlockedResponseFor
import com.deividpapps.fluxdl.data.browserContextActionBlocked
import com.deividpapps.fluxdl.data.browserContextTarget
import com.deividpapps.fluxdl.data.browserPermissionDeniedVariant
import com.deividpapps.fluxdl.data.browserPermissionKinds
import com.deividpapps.fluxdl.data.browserPreviewRetryable
import com.deividpapps.fluxdl.data.browserPreviewBlockReason
import com.deividpapps.fluxdl.data.cleartextFetchAllowed
import com.deividpapps.fluxdl.data.cleartextFetchDecision
import com.deividpapps.fluxdl.data.hasTrailingIncompleteUtf8
import com.deividpapps.fluxdl.data.httpAuthCrossHost
import com.deividpapps.fluxdl.data.httpAuthInsecure
import com.deividpapps.fluxdl.data.isPlaylistContentType
import com.deividpapps.fluxdl.data.isValidPreviewHeaderName
import com.deividpapps.fluxdl.data.playlistPrefixVerdict
import com.deividpapps.fluxdl.data.previewContentEncodingAcceptable
import com.deividpapps.fluxdl.data.previewPlaylistScanRequired
import com.deividpapps.fluxdl.data.previewProxyHeaderReadTimeoutMs
import com.deividpapps.fluxdl.data.previewHopAllowed
import com.deividpapps.fluxdl.data.previewProxyPathAuthorized
import com.deividpapps.fluxdl.data.previewRangeStartsAtZero
import com.deividpapps.fluxdl.data.previewUpstreamHeaders
import com.deividpapps.fluxdl.data.sanitizePreviewRangeHeader
import com.deividpapps.fluxdl.data.sanitizePreviewResponseHeader
import com.deividpapps.fluxdl.data.sanitizeHttpAuthRealm
import com.deividpapps.fluxdl.ui.PLAYLIST_SCAN_EVAL_BLOCK_BYTES
import com.deividpapps.fluxdl.ui.readPlaylistScanPrefix
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserCycle7PolicyTest {

    @Test
    fun respostaBloqueioPorTipo() {
        // Script/estilo/fonte/iframe/fetch: 204 honesto, mime esperado,
        // corpo vazio (nada de 200 text/plain fingindo sucesso).
        val script = browserBlockedResponseFor("https://ads.example.com/a.js")
        assertEquals(204, script.statusCode)
        assertEquals("application/javascript", script.mimeType)
        assertEquals(BrowserBlockedBody.EMPTY, script.body)
        assertEquals(
            "text/css",
            browserBlockedResponseFor("https://ads.example.com/a.css?x=1")
                .mimeType
        )
        assertEquals(
            204,
            browserBlockedResponseFor("https://ads.example.com/frame.html")
                .statusCode
        )
        assertEquals(
            "application/json",
            browserBlockedResponseFor(
                "https://tracker.example.com/collect",
                "application/json"
            ).mimeType
        )
        // Imagem: único 200, pixel transparente declarado (onerror/
        // ícone quebrado de 204 quebra fallback de imagem da página).
        val image = browserBlockedResponseFor("https://ads.example.com/b.png")
        assertEquals(200, image.statusCode)
        assertEquals("image/gif", image.mimeType)
        assertEquals(BrowserBlockedBody.TRANSPARENT_PIXEL, image.body)
        assertEquals(
            BrowserBlockedBody.TRANSPARENT_PIXEL,
            browserBlockedResponseFor(
                "https://ads.example.com/banner", "image/webp,*/*"
            ).body
        )
        // Desconhecido sem Accept: 204 text/plain, nunca 403 (onerror
        // em massa/retry/anti-adblock) nem 200 vazio.
        val other = browserBlockedResponseFor("https://ads.example.com/x")
        assertEquals(204, other.statusCode)
        assertEquals("text/plain", other.mimeType)
    }

    @Test
    fun cleartextSoNoContextoConfirmado() {
        assertEquals(
            CleartextDecision.ALLOWED_HTTPS,
            cleartextFetchDecision("https://cdn.example.com/v.mp4")
        )
        // Página HTTP aberta pelo usuário: poster/prévia HTTP herdam.
        assertEquals(
            CleartextDecision.ALLOWED_HTTP_PAGE_CONTEXT,
            cleartextFetchDecision(
                "http://cdn.example.com/v.mp4", "http://site.example.com/"
            )
        )
        // Página HTTPS buscando HTTP: downgrade barrado.
        assertEquals(
            CleartextDecision.BLOCKED_DOWNGRADE,
            cleartextFetchDecision(
                "http://cdn.example.com/v.mp4", "https://site.example.com/"
            )
        )
        // HTTP sem página e sem confirmação: barrado; com confirmação
        // explícita (lista de filtros): permitido.
        assertEquals(
            CleartextDecision.BLOCKED_UNCONFIRMED_HTTP,
            cleartextFetchDecision("http://example.com/lista.txt")
        )
        assertEquals(
            CleartextDecision.ALLOWED_CONFIRMED_HTTP,
            cleartextFetchDecision(
                "http://example.com/lista.txt", userConfirmedHttp = true
            )
        )
        assertFalse(cleartextFetchAllowed("file:///etc/passwd"))
        assertFalse(
            cleartextFetchAllowed(
                "http://cdn.example.com/p.jpg", "https://site.example.com/"
            )
        )
        assertTrue(
            cleartextFetchAllowed(
                "http://cdn.example.com/p.jpg", "http://site.example.com/"
            )
        )
    }

    @Test
    fun motivoPreviaBarrada() {
        assertEquals(
            BrowserPreviewBlockReason.CLEARTEXT_DOWNGRADE,
            browserPreviewBlockReason(
                "http://cdn.example.com/v.mp4", "https://site.example.com/"
            )
        )
        assertEquals(
            BrowserPreviewBlockReason.LOCAL_FROM_PUBLIC,
            browserPreviewBlockReason(
                "https://192.168.0.10/v.mp4", "https://site.example.com/"
            )
        )
        assertEquals(
            BrowserPreviewBlockReason.NONE,
            browserPreviewBlockReason(
                "http://192.168.0.10/v.mp4", "http://192.168.0.10/"
            )
        )
        assertEquals(
            BrowserPreviewBlockReason.NOT_ALLOWED,
            browserPreviewBlockReason("blob:https://site.example.com/1", "")
        )
    }

    @Test
    fun permissoesClassificadasSemDuplicar() {
        assertEquals(
            listOf(
                BrowserPermissionKind.CAMERA,
                BrowserPermissionKind.MICROPHONE
            ),
            browserPermissionKinds(
                listOf(
                    BROWSER_PERMISSION_RESOURCE_VIDEO_CAPTURE,
                    BROWSER_PERMISSION_RESOURCE_AUDIO_CAPTURE,
                    BROWSER_PERMISSION_RESOURCE_VIDEO_CAPTURE
                )
            )
        )
        assertEquals(
            listOf(BrowserPermissionKind.PROTECTED_MEDIA),
            browserPermissionKinds(
                listOf(BROWSER_PERMISSION_RESOURCE_PROTECTED_MEDIA_ID)
            )
        )
        assertEquals(
            listOf(BrowserPermissionKind.OTHER),
            browserPermissionKinds(listOf("android.webkit.resource.X"))
        )
        assertTrue(browserPermissionKinds(emptyList()).isEmpty())
    }

    @Test
    fun menuContextoSoHttp() {
        assertEquals(
            BrowserContextTargetKind.LINK,
            browserContextTarget(
                BROWSER_HIT_SRC_ANCHOR, "https://example.com/file.zip"
            )?.kind
        )
        assertEquals(
            BrowserContextTargetKind.IMAGE,
            browserContextTarget(
                BROWSER_HIT_IMAGE, "http://img.example.com/p.jpg"
            )?.kind
        )
        assertEquals(
            BrowserContextTargetKind.IMAGE_LINK,
            browserContextTarget(
                BROWSER_HIT_SRC_IMAGE_ANCHOR, "https://img.example.com/p.jpg"
            )?.kind
        )
        // Esquema perigoso/texto/campo: sem menu nosso.
        assertNull(
            browserContextTarget(BROWSER_HIT_SRC_ANCHOR, "javascript:alert(1)")
        )
        assertNull(browserContextTarget(7, "https://example.com/"))
        assertNull(browserContextTarget(BROWSER_HIT_IMAGE, null))
        assertNull(browserContextTarget(BROWSER_HIT_IMAGE, "  "))
        // Popunder barra baixar/abrir mesmo com ação explícita.
        assertTrue(browserContextActionBlocked("https://popads.net/x.zip"))
        assertFalse(browserContextActionBlocked("https://example.com/x.zip"))
    }

    @Test
    fun throttleTituloNaoPerdeValorFinal() {
        val throttle = BrowserUpdateThrottle(minIntervalMs = 300)
        assertEquals(
            BrowserThrottleAction.ApplyNow, throttle.offer(nowMs = 1_000)
        )
        // Spam dentro da janela: agenda um flush só.
        val scheduled = throttle.offer(nowMs = 1_050)
        assertTrue(scheduled is BrowserThrottleAction.ScheduleFlush)
        assertEquals(
            250L, (scheduled as BrowserThrottleAction.ScheduleFlush).delayMs
        )
        assertEquals(
            BrowserThrottleAction.AlreadyScheduled,
            throttle.offer(nowMs = 1_100)
        )
        assertEquals(
            BrowserThrottleAction.AlreadyScheduled,
            throttle.offer(nowMs = 1_200)
        )
        // Flush aplica o pendente e reabre a janela a partir dele.
        assertTrue(throttle.flush(nowMs = 1_300, token = scheduled.token))
        assertFalse(throttle.flush(nowMs = 1_300, token = scheduled.token))
        assertTrue(
            throttle.offer(nowMs = 1_350)
                is BrowserThrottleAction.ScheduleFlush
        )
        // Janela vencida sem flush: aplica já.
        val other = BrowserUpdateThrottle(minIntervalMs = 300)
        other.offer(nowMs = 0)
        assertEquals(
            BrowserThrottleAction.ApplyNow, other.offer(nowMs = 300)
        )
        // Reset (pageFinished) cancela pendente e marca a janela.
        val reset = BrowserUpdateThrottle(minIntervalMs = 300)
        reset.offer(nowMs = 0)
        reset.offer(nowMs = 10)
        reset.reset(nowMs = 20)
        assertFalse(reset.hasScheduledFlush)
        assertTrue(
            reset.offer(nowMs = 100) is BrowserThrottleAction.ScheduleFlush
        )
    }

    @Test
    fun authHttpRealmECrossHost() {
        assertEquals(
            "Área restrita", sanitizeHttpAuthRealm("  Área restrita\n")
        )
        assertEquals("", sanitizeHttpAuthRealm(null))
        assertEquals(
            80, sanitizeHttpAuthRealm("x".repeat(200)).length
        )
        assertFalse(httpAuthCrossHost("example.com", "example.com"))
        assertFalse(httpAuthCrossHost("EXAMPLE.com.", "example.com"))
        assertTrue(httpAuthCrossHost("login.evil.com", "example.com"))
        assertTrue(httpAuthCrossHost("example.com", null))
        assertTrue(httpAuthCrossHost(null, "example.com"))
    }

    @Test
    fun throttleGeracaoMortaNaoDeixaOrfaoNemPerdeFinal() {
        // Regressão rodada 1: flush com geração morta curto-circuitava
        // sem chamar flush(), flushScheduled ficava órfão e o valor
        // final nunca aplicava. Agora o runnable chama flush(token)
        // sempre; valor da geração nova (AlreadyScheduled) sobrevive.
        val throttle = BrowserUpdateThrottle(minIntervalMs = 300)
        assertEquals(
            BrowserThrottleAction.ApplyNow, throttle.offer(nowMs = 0)
        )
        val first = throttle.offer(nowMs = 50)
            as BrowserThrottleAction.ScheduleFlush
        // Geração nova oferece dentro da janela: mesmo agendamento.
        assertEquals(
            BrowserThrottleAction.AlreadyScheduled,
            throttle.offer(nowMs = 100)
        )
        // Flush do token mesmo com a geração que agendou morta: limpa.
        assertTrue(throttle.flush(nowMs = 300, token = first.token))
        assertFalse(throttle.hasScheduledFlush)
        // Oferta seguinte agenda de novo (não fica AlreadyScheduled
        // órfão) e o flush dela aplica o valor final.
        val second = throttle.offer(nowMs = 350)
            as BrowserThrottleAction.ScheduleFlush
        assertTrue(second.token != first.token)
        assertTrue(throttle.flush(nowMs = 600, token = second.token))
        // Token velho atrasado não limpa agendamento novo.
        val third = throttle.offer(nowMs = 650)
            as BrowserThrottleAction.ScheduleFlush
        assertFalse(throttle.flush(nowMs = 700, token = second.token))
        assertTrue(throttle.hasScheduledFlush)
        assertTrue(throttle.flush(nowMs = 900, token = third.token))
    }

    @Test
    fun throttleDisposeAplicaPendenteFinal() {
        // Sair <300ms após pushState: flushPendingNow limpa e sinaliza
        // pendente pra aplicar/persistir já.
        val throttle = BrowserUpdateThrottle(minIntervalMs = 300)
        throttle.offer(nowMs = 0)
        throttle.offer(nowMs = 50)
        assertTrue(throttle.hasScheduledFlush)
        assertTrue(throttle.flushPendingNow(nowMs = 80))
        assertFalse(throttle.hasScheduledFlush)
        assertFalse(throttle.flushPendingNow(nowMs = 90))
        // Depois do dispose, oferta nova não herda órfão.
        assertTrue(
            throttle.offer(nowMs = 100)
                is BrowserThrottleAction.ScheduleFlush
        )
    }

    @Test
    fun proxyPreviaSaltoBarradoTokenERange() {
        val page = "https://site.example.com/video"
        // Redirect só-para-o-player: downgrade e LAN barrados no salto.
        assertFalse(
            previewHopAllowed(
                "https://cdn.example.com/v.mp4",
                "http://cdn.example.com/v.mp4", page
            )
        )
        assertFalse(
            previewHopAllowed(
                "https://cdn.example.com/v.mp4",
                "https://192.168.0.10/v.mp4", page
            )
        )
        assertFalse(
            previewHopAllowed(
                "https://cdn.example.com/v.mp4",
                "http://192.168.0.10/v.mp4", page
            )
        )
        // Salto legítimo https->https público passa; página local
        // continua podendo prévia local (dev server).
        assertTrue(
            previewHopAllowed(
                "https://cdn.example.com/v.mp4",
                "https://media.example.net/v.mp4?token=1", page
            )
        )
        assertTrue(
            previewHopAllowed(
                "http://192.168.0.10/v.mp4",
                "http://192.168.0.10/v2.mp4", "http://192.168.0.10/"
            )
        )
        // Token de sessão: caminho exato, outro app sem token não usa.
        assertTrue(
            previewProxyPathAuthorized("/abc123/preview", "abc123")
        )
        assertFalse(
            previewProxyPathAuthorized("/abc124/preview", "abc123")
        )
        assertFalse(previewProxyPathAuthorized("/preview", "abc123"))
        assertFalse(previewProxyPathAuthorized(null, "abc123"))
        assertFalse(
            previewProxyPathAuthorized("/abc123/preview/extra", "abc123")
        )
        // Range do player saneado; plantado vira busca cheia (null).
        assertEquals(
            "bytes=1024-2047", sanitizePreviewRangeHeader("bytes=1024-2047")
        )
        assertEquals(
            "bytes=1024-", sanitizePreviewRangeHeader("bytes=1024-")
        )
        assertEquals(
            "bytes=-500", sanitizePreviewRangeHeader("bytes=-500")
        )
        assertNull(sanitizePreviewRangeHeader("bytes=0-1,5-9"))
        assertNull(sanitizePreviewRangeHeader("bytes=9-1"))
        assertNull(sanitizePreviewRangeHeader("bytes=0-1\r\nX: y"))
        assertNull(sanitizePreviewRangeHeader("items=0-1"))
        assertNull(sanitizePreviewRangeHeader(null))
        assertTrue(previewRangeStartsAtZero(null))
        assertTrue(previewRangeStartsAtZero("bytes=0-4095"))
        assertFalse(previewRangeStartsAtZero("bytes=4096-"))
        assertFalse(previewRangeStartsAtZero("bytes=-500"))
    }

    @Test
    fun proxyPreviaHeadersSemCookieRefererPorSalto() {
        val base = mapOf(
            "User-Agent" to "FluxDL",
            "Cookie" to "session=segredo",
            "Referer" to "https://site.example.com/pagina?token=1",
            "Host" to "plantado.example.com"
        )
        // Salto cross-host: sem Cookie/Host plantado, Referer só origem.
        val cross = previewUpstreamHeaders(
            base, "https://cdn.example.net/v.mp4", "bytes=0-99"
        )
        assertFalse(cross.containsKey("Cookie"))
        assertFalse(cross.containsKey("Host"))
        assertEquals("https://site.example.com/", cross["Referer"])
        assertEquals("bytes=0-99", cross["Range"])
        assertEquals("FluxDL", cross["User-Agent"])
        // Downgrade nem Referer leva.
        val down = previewUpstreamHeaders(
            base, "http://cdn.example.net/v.mp4", null
        )
        assertFalse(down.containsKey("Referer"))
        assertFalse(down.containsKey("Range"))
        // Playlist por Content-Type e header de resposta saneado.
        assertTrue(
            isPlaylistContentType("application/vnd.apple.mpegurl")
        )
        assertTrue(isPlaylistContentType("application/dash+xml; x=1"))
        assertFalse(isPlaylistContentType("video/mp4"))
        assertNull(sanitizePreviewResponseHeader("a\r\nB: c"))
        assertEquals(
            "bytes 0-9/100",
            sanitizePreviewResponseHeader(" bytes 0-9/100 ")
        )
    }

    @Test
    fun previaRetrySoPraFalhaQueMuda() {
        assertFalse(
            browserPreviewRetryable(
                BrowserPreviewBlockReason.PLAYLIST_DISGUISED, false
            )
        )
        assertFalse(
            browserPreviewRetryable(
                BrowserPreviewBlockReason.CLEARTEXT_DOWNGRADE, true
            )
        )
        assertFalse(
            browserPreviewRetryable(
                BrowserPreviewBlockReason.LOCAL_FROM_PUBLIC, true
            )
        )
        assertTrue(
            browserPreviewRetryable(BrowserPreviewBlockReason.NONE, true)
        )
        assertTrue(browserPreviewRetryable(null, true))
    }

    @Test
    fun permissaoMensagemPorTipoEAuthInseguro() {
        assertEquals(
            BrowserPermissionDeniedVariant.CAMERA_MICROPHONE,
            browserPermissionDeniedVariant(
                listOf(BrowserPermissionKind.CAMERA)
            )
        )
        assertEquals(
            BrowserPermissionDeniedVariant.OTHER_RESOURCE,
            browserPermissionDeniedVariant(
                listOf(BrowserPermissionKind.PROTECTED_MEDIA)
            )
        )
        assertEquals(
            BrowserPermissionDeniedVariant.OTHER_RESOURCE,
            browserPermissionDeniedVariant(
                listOf(BrowserPermissionKind.MIDI)
            )
        )
        assertEquals(
            BrowserPermissionDeniedVariant.MIXED,
            browserPermissionDeniedVariant(
                listOf(
                    BrowserPermissionKind.MICROPHONE,
                    BrowserPermissionKind.PROTECTED_MEDIA
                )
            )
        )
        // Auth HTTP só afirmado com evidência: página http mesmo host.
        assertTrue(
            httpAuthInsecure("http://example.com/login", "example.com")
        )
        assertFalse(
            httpAuthInsecure("https://example.com/login", "example.com")
        )
        assertFalse(
            httpAuthInsecure("http://example.com/", "login.example.com")
        )
        assertFalse(httpAuthInsecure(null, "example.com"))
        assertFalse(httpAuthInsecure("", "example.com"))
    }

    @Test
    fun playlistComPaddingEComentarioNaoEscapa() {
        // Sonda rodada 2: padding além do prefixo fixo antigo (4096)
        // e comentário XML antes do <MPD> passavam.
        assertEquals(
            PlaylistPrefixVerdict.PLAYLIST,
            playlistPrefixVerdict(
                " ".repeat(5000) + "#EXTM3U\n#EXT-X-VERSION:3",
                endOfBody = false
            )
        )
        assertEquals(
            PlaylistPrefixVerdict.PLAYLIST,
            playlistPrefixVerdict(
                "<!-- comentario --><MPD xmlns=\"urn:mpeg:dash\"></MPD>",
                endOfBody = false
            )
        )
        assertEquals(
            PlaylistPrefixVerdict.PLAYLIST,
            playlistPrefixVerdict(
                "<?xml version=\"1.0\"?>\n<!-- c -->  <MPD></MPD>",
                endOfBody = false
            )
        )
        // Só padding/magic parcial: ler mais, nunca aprovar.
        assertEquals(
            PlaylistPrefixVerdict.NEED_MORE,
            playlistPrefixVerdict(" ".repeat(5000), endOfBody = false)
        )
        assertEquals(
            PlaylistPrefixVerdict.NEED_MORE,
            playlistPrefixVerdict("#EXT", endOfBody = false)
        )
        assertEquals(
            PlaylistPrefixVerdict.NEED_MORE,
            playlistPrefixVerdict("<!-- sem fechar", endOfBody = false)
        )
        // No teto de varredura ainda indeciso: fail-closed.
        assertEquals(
            PlaylistPrefixVerdict.PLAYLIST,
            playlistPrefixVerdict(
                " ".repeat(PREVIEW_PLAYLIST_SCAN_MAX_BYTES),
                endOfBody = false, atScanCap = true
            )
        )
        // Arquivo direto decide já; tag parecida não é MPD.
        assertEquals(
            PlaylistPrefixVerdict.NOT_PLAYLIST,
            playlistPrefixVerdict(
                "\u0000\u0000\u0000\u0018ftypmp42", endOfBody = false
            )
        )
        assertEquals(
            PlaylistPrefixVerdict.NOT_PLAYLIST,
            playlistPrefixVerdict("<MPDX></MPDX>", endOfBody = false)
        )
        // Corpo curto só padding: não é playlist, player erra honesto.
        assertEquals(
            PlaylistPrefixVerdict.NOT_PLAYLIST,
            playlistPrefixVerdict("   ", endOfBody = true)
        )
    }

    @Test
    fun scanPlaylistIgnoraContentRangeDeclarado() {
        // Range pedido começa em 0: varre SEMPRE, mesmo se o upstream
        // declarar Content-Range com início != 0 (a decisão nem recebe
        // o header declarado). Seek pro meio/sufixo não varre.
        assertTrue(previewPlaylistScanRequired("bytes=0-"))
        assertTrue(previewPlaylistScanRequired("bytes=0-4095"))
        assertTrue(previewPlaylistScanRequired(null))
        assertFalse(previewPlaylistScanRequired("bytes=5000-"))
        assertFalse(previewPlaylistScanRequired("bytes=-500"))
    }

    /** Stream que entrega 1 byte por read, como trickle upstream. */
    private class TrickleInputStream(
        private val body: ByteArray
    ) : InputStream() {
        private var pos = 0
        override fun read(): Int =
            if (pos >= body.size) -1 else body[pos++].toInt() and 0xFF
        override fun read(
            b: ByteArray, off: Int, len: Int
        ): Int {
            if (pos >= body.size) return -1
            if (len == 0) return 0
            b[off] = body[pos++]
            return 1
        }
    }

    /** Stream que entrega chunks dos tamanhos dados (último repete). */
    private class ChunkedInputStream(
        private val body: ByteArray,
        private val chunkSizes: IntArray
    ) : InputStream() {
        private var pos = 0
        private var chunk = 0
        override fun read(): Int =
            if (pos >= body.size) -1 else body[pos++].toInt() and 0xFF
        override fun read(
            b: ByteArray, off: Int, len: Int
        ): Int {
            if (pos >= body.size) return -1
            if (len == 0) return 0
            val size = chunkSizes[minOf(chunk, chunkSizes.size - 1)]
            chunk++
            val n = minOf(len, size, body.size - pos)
            System.arraycopy(body, pos, b, off, n)
            pos += n
            return n
        }
    }

    @Test
    fun scanPlaylistTrickleNaoReavaliaPorByte() {
        // Rodada 4: 64 KiB de espaços a 1 byte/read reavaliavam o
        // prefixo inteiro a cada byte (quadrático, segundos de CPU).
        // Contagem determinística de avaliações em vez de timing:
        // primeira leitura + 1 por bloco de 4096 até o teto.
        var evaluations = 0
        val counting: (
            String, Boolean, Boolean, Boolean
        ) -> PlaylistPrefixVerdict =
            { prefix, endOfBody, atCap, incompleteUtf8 ->
                evaluations++
                playlistPrefixVerdict(
                    prefix, endOfBody = endOfBody, atScanCap = atCap,
                    trailingIncompleteUtf8 = incompleteUtf8
                )
            }
        val spaces = ByteArray(PREVIEW_PLAYLIST_SCAN_MAX_BYTES) {
            ' '.code.toByte()
        }
        val capped = readPlaylistScanPrefix(
            TrickleInputStream(spaces), counting
        )
        // Fail-closed no teto mantido, prefixo inteiro até o teto.
        assertEquals(
            PlaylistPrefixVerdict.PLAYLIST, capped.verdict
        )
        assertEquals(
            PREVIEW_PLAYLIST_SCAN_MAX_BYTES, capped.bytes.size
        )
        assertEquals(
            1 + PREVIEW_PLAYLIST_SCAN_MAX_BYTES /
                PLAYLIST_SCAN_EVAL_BLOCK_BYTES,
            evaluations
        )

        // Padding + magic em trickle: detecta ao cruzar o bloco
        // seguinte, atraso de no máximo um bloco além do magic.
        evaluations = 0
        val padded = (" ".repeat(5000) + "#EXTM3U\n" +
            "x".repeat(10_000)).toByteArray(Charsets.UTF_8)
        val detected = readPlaylistScanPrefix(
            TrickleInputStream(padded), counting
        )
        assertEquals(
            PlaylistPrefixVerdict.PLAYLIST, detected.verdict
        )
        assertTrue(
            detected.bytes.size <=
                5007 + PLAYLIST_SCAN_EVAL_BLOCK_BYTES
        )
        assertTrue(evaluations <= 3)

        // Arquivo direto em trickle decide na primeira leitura,
        // sem esperar o bloco encher (prefixo servido igual).
        evaluations = 0
        val direct = readPlaylistScanPrefix(
            TrickleInputStream(
                "\u0000\u0000\u0000\u0018ftypmp42"
                    .toByteArray(Charsets.UTF_8)
            ),
            counting
        )
        assertEquals(
            PlaylistPrefixVerdict.NOT_PLAYLIST, direct.verdict
        )
        assertEquals(1, direct.bytes.size)
        assertEquals(1, evaluations)

        // Comentário + MPD curto em trickle: EOF fecha a decisão.
        evaluations = 0
        val commented = readPlaylistScanPrefix(
            TrickleInputStream(
                "<!-- c --><MPD></MPD>"
                    .toByteArray(Charsets.UTF_8)
            ),
            counting
        )
        assertEquals(
            PlaylistPrefixVerdict.PLAYLIST, commented.verdict
        )

        // Corpo curto só padding em trickle: EOF, não é playlist.
        evaluations = 0
        val shortPadding = readPlaylistScanPrefix(
            TrickleInputStream(
                "   ".toByteArray(Charsets.UTF_8)
            ),
            counting
        )
        assertEquals(
            PlaylistPrefixVerdict.NOT_PLAYLIST,
            shortPadding.verdict
        )
        assertEquals(3, shortPadding.bytes.size)
    }

    @Test
    fun scanPlaylistBomPartidoEntreLeituras() {
        // Rodada 5: BOM partido entre leituras (EF | BB BF ou
        // EF BB | BF) decodificava parcial como U+FFFD e o veredito
        // fechava NOT_PLAYLIST definitivo, servindo a playlist.
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        fun body(vararg parts: ByteArray): ByteArray =
            parts.fold(ByteArray(0)) { acc, part -> acc + part }
        fun utf8(text: String): ByteArray =
            text.toByteArray(Charsets.UTF_8)

        // BOM + #EXTM3U a 1 byte/read (chunk1 = EF, chunk2 = BB...)
        // e a 2 bytes/read (chunk1 = EF BB): PLAYLIST, nunca serve.
        assertEquals(
            PlaylistPrefixVerdict.PLAYLIST,
            readPlaylistScanPrefix(
                TrickleInputStream(body(bom, utf8("#EXTM3U\n#EXT-X:1")))
            ).verdict
        )
        assertEquals(
            PlaylistPrefixVerdict.PLAYLIST,
            readPlaylistScanPrefix(
                ChunkedInputStream(
                    body(bom, utf8("#EXTM3U\n")), intArrayOf(2)
                )
            ).verdict
        )
        // BOM + XML/MPD em trickle e BOM após comentário XML.
        assertEquals(
            PlaylistPrefixVerdict.PLAYLIST,
            readPlaylistScanPrefix(
                TrickleInputStream(
                    body(
                        bom,
                        utf8("<?xml version=\"1.0\"?><MPD></MPD>")
                    )
                )
            ).verdict
        )
        assertEquals(
            PlaylistPrefixVerdict.PLAYLIST,
            readPlaylistScanPrefix(
                TrickleInputStream(
                    body(utf8("<!-- c -->"), bom, utf8("<MPD></MPD>"))
                )
            ).verdict
        )
        // " " no chunk1, BOM partido nos seguintes.
        assertEquals(
            PlaylistPrefixVerdict.PLAYLIST,
            readPlaylistScanPrefix(
                ChunkedInputStream(
                    body(utf8(" "), bom, utf8("#EXTM3U\n")),
                    intArrayOf(1, 1, 2, 64)
                )
            ).verdict
        )
        // Fronteira de bloco: avaliação de 4096 cai em
        // padding(4094) + EF BB (e variante 4095 + EF); o BF da
        // leitura seguinte completa o BOM e o magic é detectado.
        for (padding in intArrayOf(4094, 4095)) {
            val scan = readPlaylistScanPrefix(
                ChunkedInputStream(
                    body(
                        utf8(" ".repeat(padding)), bom,
                        utf8("#EXTM3U\n")
                    ),
                    intArrayOf(4096, 1, 64)
                )
            )
            assertEquals(
                PlaylistPrefixVerdict.PLAYLIST, scan.verdict
            )
        }

        // EF não-BOM de arquivo direto decide em até 3 bytes, sem
        // esperar o bloco encher nem falso positivo de playlist.
        val directEf = readPlaylistScanPrefix(
            TrickleInputStream(
                body(
                    byteArrayOf(0xEF.toByte(), 0, 0, 0x18),
                    utf8("ftypmp42")
                )
            )
        )
        assertEquals(
            PlaylistPrefixVerdict.NOT_PLAYLIST, directEf.verdict
        )
        assertEquals(2, directEf.bytes.size)
        val directEfBb = readPlaylistScanPrefix(
            TrickleInputStream(
                body(
                    byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0, 0x18),
                    utf8("ftypmp42")
                )
            )
        )
        assertEquals(
            PlaylistPrefixVerdict.NOT_PLAYLIST, directEfBb.verdict
        )
        assertEquals(3, directEfBb.bytes.size)
        // EF BB BE (U+FEFE, não é BOM) e FF (inválido definitivo)
        // decidem já; multibyte não-BOM partido (C2 | A0 = NBSP,
        // que não é padding) decide ao completar.
        assertEquals(
            PlaylistPrefixVerdict.NOT_PLAYLIST,
            readPlaylistScanPrefix(
                TrickleInputStream(
                    body(
                        byteArrayOf(
                            0xEF.toByte(), 0xBB.toByte(), 0xBE.toByte()
                        ),
                        utf8("#EXTM3U")
                    )
                )
            ).verdict
        )
        val directFf = readPlaylistScanPrefix(
            TrickleInputStream(
                body(byteArrayOf(0xFF.toByte()), utf8("ftyp"))
            )
        )
        assertEquals(
            PlaylistPrefixVerdict.NOT_PLAYLIST, directFf.verdict
        )
        assertEquals(1, directFf.bytes.size)
        val nbsp = readPlaylistScanPrefix(
            TrickleInputStream(
                body(
                    byteArrayOf(0xC2.toByte(), 0xA0.toByte()),
                    utf8("#EXTM3U")
                )
            )
        )
        assertEquals(
            PlaylistPrefixVerdict.NOT_PLAYLIST, nbsp.verdict
        )
        assertEquals(2, nbsp.bytes.size)

        // EOF com BOM parcial decide pelo que há, sem travar.
        val eofPartial = readPlaylistScanPrefix(
            TrickleInputStream(byteArrayOf(0xEF.toByte()))
        )
        assertEquals(
            PlaylistPrefixVerdict.NOT_PLAYLIST, eofPartial.verdict
        )
        assertEquals(1, eofPartial.bytes.size)
        assertEquals(
            PlaylistPrefixVerdict.NOT_PLAYLIST,
            readPlaylistScanPrefix(
                TrickleInputStream(
                    body(
                        utf8(" "),
                        byteArrayOf(0xEF.toByte(), 0xBB.toByte())
                    )
                )
            ).verdict
        )
        assertEquals(
            PlaylistPrefixVerdict.NOT_PLAYLIST,
            readPlaylistScanPrefix(
                TrickleInputStream(
                    body(utf8("<!-- c -->"), byteArrayOf(0xEF.toByte()))
                )
            ).verdict
        )

        // Veredito puro: U+FFFD final só espera com a flag de byte;
        // sem ela (genuíno/completo) decide, e EOF/teto fecham.
        assertEquals(
            PlaylistPrefixVerdict.NEED_MORE,
            playlistPrefixVerdict(
                "\uFFFD", endOfBody = false,
                trailingIncompleteUtf8 = true
            )
        )
        assertEquals(
            PlaylistPrefixVerdict.NEED_MORE,
            playlistPrefixVerdict(
                " \uFFFD", endOfBody = false,
                trailingIncompleteUtf8 = true
            )
        )
        assertEquals(
            PlaylistPrefixVerdict.NOT_PLAYLIST,
            playlistPrefixVerdict("\uFFFD", endOfBody = false)
        )
        assertEquals(
            PlaylistPrefixVerdict.NOT_PLAYLIST,
            playlistPrefixVerdict(
                "\uFFFD", endOfBody = true,
                trailingIncompleteUtf8 = true
            )
        )
        assertEquals(
            PlaylistPrefixVerdict.PLAYLIST,
            playlistPrefixVerdict(
                " ".repeat(100) + "\uFFFD", endOfBody = false,
                atScanCap = true, trailingIncompleteUtf8 = true
            )
        )
        // Helper de byte: só prefixo válido incompleto conta.
        assertTrue(hasTrailingIncompleteUtf8(byteArrayOf(0xEF.toByte())))
        assertTrue(
            hasTrailingIncompleteUtf8(
                byteArrayOf(0xEF.toByte(), 0xBB.toByte())
            )
        )
        assertTrue(
            hasTrailingIncompleteUtf8(
                byteArrayOf(0xF0.toByte(), 0x9F.toByte(), 0x98.toByte())
            )
        )
        assertFalse(hasTrailingIncompleteUtf8(bom))
        assertFalse(hasTrailingIncompleteUtf8(ByteArray(0)))
        assertFalse(hasTrailingIncompleteUtf8(utf8("abc")))
        assertFalse(
            hasTrailingIncompleteUtf8(byteArrayOf(0xFF.toByte()))
        )
        assertFalse(
            hasTrailingIncompleteUtf8(byteArrayOf(0xC0.toByte()))
        )
        assertFalse(
            hasTrailingIncompleteUtf8(
                byteArrayOf(0xED.toByte(), 0xA0.toByte())
            )
        )
        assertFalse(
            hasTrailingIncompleteUtf8(
                byteArrayOf(0xF4.toByte(), 0x90.toByte())
            )
        )
        assertFalse(
            hasTrailingIncompleteUtf8(
                byteArrayOf(0xE0.toByte(), 0x80.toByte())
            )
        )
        assertFalse(
            hasTrailingIncompleteUtf8(byteArrayOf(0x80.toByte()))
        )

        // Chunk repetido terminando em EF (BB BF EF) não reabre a
        // reavaliação por leitura: orçamento pendente por bloco.
        var evaluations = 0
        val counting: (
            String, Boolean, Boolean, Boolean
        ) -> PlaylistPrefixVerdict =
            { prefix, endOfBody, atCap, incompleteUtf8 ->
                evaluations++
                playlistPrefixVerdict(
                    prefix, endOfBody = endOfBody, atScanCap = atCap,
                    trailingIncompleteUtf8 = incompleteUtf8
                )
            }
        val repeated = body(
            byteArrayOf(0xEF.toByte()),
            ByteArray(3 * 3000) { idx ->
                byteArrayOf(
                    0xBB.toByte(), 0xBF.toByte(), 0xEF.toByte()
                )[idx % 3]
            },
            byteArrayOf(0xBB.toByte(), 0xBF.toByte()),
            utf8("#EXTM3U\n")
        )
        val repeatedScan = readPlaylistScanPrefix(
            ChunkedInputStream(repeated, intArrayOf(1, 3)),
            counting
        )
        assertEquals(
            PlaylistPrefixVerdict.PLAYLIST, repeatedScan.verdict
        )
        // 1 inicial + até 3 pendentes por segmento de bloco
        // (~9 KiB = 3 segmentos) + avaliação final do EOF.
        assertTrue(evaluations <= 1 + 3 * 4 + 1)
    }

    @Test
    fun headersUpstreamAllowlistEstritaEIdentity() {
        val base = mapOf(
            "User-Agent" to "FluxDL",
            "Referer" to "https://site.example.com/pagina",
            "Cookie" to "session=segredo",
            "Authorization" to "Bearer segredo",
            "X-Api-Key" to "segredo",
            "Accept" to "video/*",
            "X-Plantado\r\nInjected" to "x"
        )
        val out = previewUpstreamHeaders(
            base, "https://cdn.example.net/v.mp4", "bytes=0-99"
        )
        // Só UA + Referer recalculado + Range + identity atravessam.
        assertEquals(
            setOf("User-Agent", "Referer", "Range", "Accept-Encoding"),
            out.keys
        )
        assertEquals("identity", out["Accept-Encoding"])
        // UA com CRLF no valor cai inteiro; nome com CRLF é inválido.
        val evil = previewUpstreamHeaders(
            mapOf("User-Agent" to "x\r\nAuthorization: y"),
            "https://cdn.example.net/v.mp4", null
        )
        assertFalse(evil.containsKey("User-Agent"))
        assertEquals("identity", evil["Accept-Encoding"])
        assertTrue(isValidPreviewHeaderName("User-Agent"))
        assertFalse(isValidPreviewHeaderName("X\r\nInjected"))
        assertFalse(isValidPreviewHeaderName("X: Y"))
        assertFalse(isValidPreviewHeaderName(""))
        assertFalse(isValidPreviewHeaderName(null))
        // Gzip apesar do identity pedido não é servível como cru.
        assertTrue(previewContentEncodingAcceptable(null))
        assertTrue(previewContentEncodingAcceptable("identity"))
        assertFalse(previewContentEncodingAcceptable("gzip"))
        assertFalse(previewContentEncodingAcceptable("br"))
    }

    @Test
    fun motivoDnsECleartextNaoConfirmadoSemRetry() {
        // Nome público resolvendo pra IP privado: LOCAL_FROM_PUBLIC,
        // não o NONE do host textual.
        assertEquals(
            BrowserPreviewBlockReason.LOCAL_FROM_PUBLIC,
            browserPreviewBlockReason(
                "https://cdn.example.com/v.mp4",
                "https://site.example.com/",
                dnsResolvesToPrivate = true
            )
        )
        assertFalse(
            browserPreviewRetryable(
                BrowserPreviewBlockReason.LOCAL_FROM_PUBLIC, true
            )
        )
        // HTTP sem página HTTP de origem: cleartext não confirmado.
        assertEquals(
            BrowserPreviewBlockReason.NOT_ALLOWED,
            browserPreviewBlockReason(
                "http://cdn.example.com/v.mp4", ""
            )
        )
        assertFalse(
            browserPreviewRetryable(
                BrowserPreviewBlockReason.NOT_ALLOWED, true
            )
        )
        // HTTPS público sem DNS privado continua NONE (retryável).
        assertEquals(
            BrowserPreviewBlockReason.NONE,
            browserPreviewBlockReason(
                "https://cdn.example.com/v.mp4",
                "https://site.example.com/"
            )
        )
    }

    @Test
    fun motivoBloqueioNaoSomeComSucessoConcorrente() {
        val state = PreviewBlockReasonState()
        assertEquals(
            BrowserPreviewBlockReason.NONE, state.current
        )
        state.record(BrowserPreviewBlockReason.LOCAL_FROM_PUBLIC)
        // Pedido concorrente servido (registrar NONE) não apaga.
        state.record(BrowserPreviewBlockReason.NONE)
        assertEquals(
            BrowserPreviewBlockReason.LOCAL_FROM_PUBLIC, state.current
        )
        // Só nova tentativa explícita limpa.
        state.clearForNewAttempt()
        assertEquals(
            BrowserPreviewBlockReason.NONE, state.current
        )
    }

    @Test
    fun deadlineCabecalhoProxyAbsoluto() {
        // Deadline absoluto em 15_000: trickle não ganha janela nova,
        // o soTimeout de cada leitura é só o que resta.
        assertEquals(
            15_000,
            previewProxyHeaderReadTimeoutMs(
                deadlineMs = 15_000, nowMs = 0, perReadCapMs = 15_000
            )
        )
        assertEquals(
            1_000,
            previewProxyHeaderReadTimeoutMs(
                deadlineMs = 15_000, nowMs = 14_000,
                perReadCapMs = 15_000
            )
        )
        // Teto por leitura continua valendo dentro do deadline.
        assertEquals(
            5_000,
            previewProxyHeaderReadTimeoutMs(
                deadlineMs = 15_000, nowMs = 0, perReadCapMs = 5_000
            )
        )
        // Vencido (fila ou trickle): fechar, sem nova leitura.
        assertNull(
            previewProxyHeaderReadTimeoutMs(
                deadlineMs = 15_000, nowMs = 15_000,
                perReadCapMs = 15_000
            )
        )
        assertNull(
            previewProxyHeaderReadTimeoutMs(
                deadlineMs = 15_000, nowMs = 64_000_000,
                perReadCapMs = 15_000
            )
        )
    }
}
