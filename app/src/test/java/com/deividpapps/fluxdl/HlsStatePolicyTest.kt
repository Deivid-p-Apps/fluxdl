package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.HLS_COOKIE_CACHE_TTL_MS
import com.deividpapps.fluxdl.data.HLS_COOKIE_NULL_CACHE_TTL_MS
import com.deividpapps.fluxdl.data.HLS_DNS_CACHE_TTL_MS
import com.deividpapps.fluxdl.data.HlsCookieCacheEntry
import com.deividpapps.fluxdl.data.HlsDnsCacheEntry
import com.deividpapps.fluxdl.data.hlsCookieCacheFresh
import com.deividpapps.fluxdl.data.hlsDnsCacheFresh
import com.deividpapps.fluxdl.data.hlsDoneBytesAfterDiscardingPiece
import com.deividpapps.fluxdl.data.hlsNextPersistGeneration
import com.deividpapps.fluxdl.data.hlsProgressOverlaysState
import com.deividpapps.fluxdl.data.hlsShouldRefreshKey
import com.deividpapps.fluxdl.data.hlsShouldRetryAfterAuthInvalidation
import com.deividpapps.fluxdl.data.HLS_ORPHAN_STATE_MIN_AGE_MS
import com.deividpapps.fluxdl.data.HlsRunOutcome
import com.deividpapps.fluxdl.data.hlsHeadersForAdd
import com.deividpapps.fluxdl.data.hlsHeadersWithoutCookie
import com.deividpapps.fluxdl.data.hlsHttpErrorMessage
import com.deividpapps.fluxdl.data.hlsInspectDroppedCookie
import com.deividpapps.fluxdl.data.hlsRunFailureOutcome
import com.deividpapps.fluxdl.data.hlsShouldCleanOrphanHlsState
import com.deividpapps.fluxdl.data.hlsShouldDiscardCapturedCookie
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsStatePolicyTest {

    @Test
    fun geracaoMonotonicaMesmoComRelogioParaTras() {
        assertEquals(1_000L, hlsNextPersistGeneration(0L, 1_000L))
        // Mesmo milissegundo: sobe um.
        assertEquals(1_001L, hlsNextPersistGeneration(1_000L, 1_000L))
        // Relógio andou para trás: continua acima da anterior.
        assertEquals(1_001L, hlsNextPersistGeneration(1_000L, 500L))
        assertEquals(2_000L, hlsNextPersistGeneration(1_000L, 2_000L))
    }

    @Test
    fun progressoVelhoNaoRessuscitaStatusDoEstadoNovo() {
        // Crash entre gravar PAUSED/FAILED no state (geração 200) e
        // apagar o progress DOWNLOADING (geração 100): não sobrepõe.
        assertFalse(hlsProgressOverlaysState(200L, 100L))
        // Delete do progress falhando deixa o mesmo par: idem.
        assertFalse(hlsProgressOverlaysState(200L, 199L))
        // Geração igual não é "mais novo".
        assertFalse(hlsProgressOverlaysState(200L, 200L))
        // Progresso de verdade mais novo sobrepõe.
        assertTrue(hlsProgressOverlaysState(200L, 201L))
        // Estado carimbado + progresso legado sem geração: resíduo.
        assertFalse(hlsProgressOverlaysState(200L, null))
        // Ambos legados (pré-campo): comportamento antigo uma vez.
        assertTrue(hlsProgressOverlaysState(null, null))
        assertTrue(hlsProgressOverlaysState(null, 123L))
        assertFalse(hlsProgressOverlaysState(null, 0L))
    }

    @Test
    fun cacheCookieComTtlENuloCurto() {
        val comCookie = HlsCookieCacheEntry("sessao=x", fetchedAtMs = 0L)
        assertTrue(hlsCookieCacheFresh(comCookie, HLS_COOKIE_CACHE_TTL_MS - 1))
        assertFalse(hlsCookieCacheFresh(comCookie, HLS_COOKIE_CACHE_TTL_MS))
        // "Sem cookie" não é eterno: expira bem antes.
        val semCookie = HlsCookieCacheEntry(null, fetchedAtMs = 0L)
        assertTrue(
            hlsCookieCacheFresh(semCookie, HLS_COOKIE_NULL_CACHE_TTL_MS - 1)
        )
        assertFalse(
            hlsCookieCacheFresh(semCookie, HLS_COOKIE_NULL_CACHE_TTL_MS)
        )
        assertTrue(HLS_COOKIE_NULL_CACHE_TTL_MS < HLS_COOKIE_CACHE_TTL_MS)
    }

    @Test
    fun cacheDnsComTtl() {
        val entry = HlsDnsCacheEntry(
            resolvesToPrivate = false,
            resolvedAtMs = 1_000L
        )
        assertTrue(hlsDnsCacheFresh(entry, 1_000L + HLS_DNS_CACHE_TTL_MS - 1))
        assertFalse(hlsDnsCacheFresh(entry, 1_000L + HLS_DNS_CACHE_TTL_MS))
    }

    @Test
    fun retryAuthSoUmaVezComCookieInvalidado() {
        // Cookie rotacionado: 401/403 invalidando a origem retenta 1x.
        assertTrue(hlsShouldRetryAfterAuthInvalidation(403, true, false))
        assertTrue(hlsShouldRetryAfterAuthInvalidation(401, true, false))
        // Já retentou: segunda recusa falha na hora.
        assertFalse(hlsShouldRetryAfterAuthInvalidation(403, true, true))
        // Sem cookie envolvido: repetir não conserta link expirado.
        assertFalse(hlsShouldRetryAfterAuthInvalidation(403, false, false))
        assertFalse(hlsShouldRetryAfterAuthInvalidation(404, true, false))
        assertFalse(hlsShouldRetryAfterAuthInvalidation(500, true, false))
    }

    @Test
    fun cookieCapturadoRecusadoSameHostEhDescartado() {
        // Caminho principal: vídeo do navegador, segmento same-host
        // com Cookie capturado e provider nem consultado. 401/403
        // descarta o capturado (headers do job + estado persistido)
        // e a retentativa única relê do CookieManager.
        assertTrue(
            hlsShouldDiscardCapturedCookie(
                httpCode = 403,
                capturedCookieSent = true,
                sameHostNoDowngrade = true,
                providerCookieConsulted = false
            )
        )
        assertTrue(
            hlsShouldDiscardCapturedCookie(
                httpCode = 401,
                capturedCookieSent = true,
                sameHostNoDowngrade = true,
                providerCookieConsulted = false
            )
        )
        // Cross-host/downgrade: o capturado nem viajou; quem foi
        // recusado é o cookie do provider (invalida o cache), e o
        // capturado pode continuar válido p/ o host da playlist.
        assertFalse(
            hlsShouldDiscardCapturedCookie(
                httpCode = 403,
                capturedCookieSent = false,
                sameHostNoDowngrade = false,
                providerCookieConsulted = true
            )
        )
        assertFalse(
            hlsShouldDiscardCapturedCookie(
                httpCode = 403,
                capturedCookieSent = true,
                sameHostNoDowngrade = false,
                providerCookieConsulted = false
            )
        )
        // Provider foi a fonte: não é o capturado o recusado.
        assertFalse(
            hlsShouldDiscardCapturedCookie(
                httpCode = 403,
                capturedCookieSent = true,
                sameHostNoDowngrade = true,
                providerCookieConsulted = true
            )
        )
        // Outro status não descarta cookie nenhum.
        assertFalse(
            hlsShouldDiscardCapturedCookie(
                httpCode = 404,
                capturedCookieSent = true,
                sameHostNoDowngrade = true,
                providerCookieConsulted = false
            )
        )
        assertFalse(
            hlsShouldDiscardCapturedCookie(
                httpCode = 500,
                capturedCookieSent = true,
                sameHostNoDowngrade = true,
                providerCookieConsulted = false
            )
        )
    }

    @Test
    fun headersSemCookiePreservaOsDemais() {
        val headers = linkedMapOf(
            "User-Agent" to "UA",
            "Cookie" to "sessao=velha",
            "cookie" to "outra=velha",
            "Accept" to "*/*"
        )
        assertEquals(
            linkedMapOf("User-Agent" to "UA", "Accept" to "*/*"),
            hlsHeadersWithoutCookie(headers)
        )
        // Sem cookie: igual (retentativa do provider reusa os headers).
        val semCookie = mapOf("User-Agent" to "UA")
        assertEquals(semCookie, hlsHeadersWithoutCookie(semCookie))
    }

    @Test
    fun pausaECancelarNuncaViramFailed() {
        fun outcome(
            deleted: Boolean = false,
            pause: Boolean = false,
            cancel: Boolean = false,
            status: String = "DOWNLOADING",
            stopped: Boolean = false,
            proxy: Boolean = false
        ) = hlsRunFailureOutcome(
            deleted, pause, cancel, status, stopped, proxy
        )
        // Pausa pedida durante a falha: PAUSED.
        assertEquals(HlsRunOutcome.PAUSED, outcome(pause = true))
        // Cancelar vence pausa pedida junto.
        assertEquals(
            HlsRunOutcome.CANCELLED,
            outcome(pause = true, cancel = true)
        )
        // checkStop já consumiu a pausa e a rebusca de chave falhou
        // depois: mantém PAUSED, nunca FAILED regravando segredo.
        assertEquals(
            HlsRunOutcome.KEEP_CURRENT,
            outcome(status = "PAUSED", stopped = true)
        )
        assertEquals(
            HlsRunOutcome.KEEP_CURRENT,
            outcome(status = "CANCELLED", pause = true)
        )
        // Cancelar pedido com pausa já aplicada ainda cancela.
        assertEquals(
            HlsRunOutcome.CANCELLED,
            outcome(status = "PAUSED", cancel = true)
        )
        // Proxy na rebusca de chave (inclusive na montagem): PAUSED
        // de verdade; cancelar continua vencendo o proxy.
        assertEquals(
            HlsRunOutcome.PAUSED,
            outcome(status = "VERIFYING", proxy = true)
        )
        assertEquals(
            HlsRunOutcome.CANCELLED,
            outcome(cancel = true, proxy = true)
        )
        // Parada com item já retomado: mantém a retomada.
        assertEquals(
            HlsRunOutcome.KEEP_CURRENT,
            outcome(status = "QUEUED", stopped = true)
        )
        // Excluído manda em tudo; falha comum é FAILED.
        assertEquals(
            HlsRunOutcome.DELETED,
            outcome(deleted = true, cancel = true)
        )
        assertEquals(HlsRunOutcome.FAILED, outcome())
        assertEquals(
            HlsRunOutcome.FAILED,
            outcome(status = "VERIFYING")
        )
    }

    @Test
    fun estadoOrfaoSoLimpaComGuardas() {
        val velho = HLS_ORPHAN_STATE_MIN_AGE_MS
        assertTrue(
            hlsShouldCleanOrphanHlsState(
                dirNameIsUuid = true,
                jobAlreadyLoaded = false,
                definitivelyInvalid = true,
                dirAgeMs = velho
            )
        )
        // Recém-criada pode ser adição em andamento: espera.
        assertFalse(
            hlsShouldCleanOrphanHlsState(true, false, true, velho - 1)
        )
        assertFalse(
            hlsShouldCleanOrphanHlsState(true, false, true, -1)
        )
        // Job carregado dela, pasta alheia ou leitura transitória:
        // nunca apaga.
        assertFalse(
            hlsShouldCleanOrphanHlsState(true, true, true, velho)
        )
        assertFalse(
            hlsShouldCleanOrphanHlsState(false, false, true, velho)
        )
        assertFalse(
            hlsShouldCleanOrphanHlsState(true, false, false, velho)
        )
    }

    @Test
    fun headersDoAddNaoReintroduzemCookieRecusadoNaInspecao() {
        // Inspeção tomou 403 com o cookie capturado e funcionou sem
        // ele: os efetivos não têm Cookie, os originais/frescos têm.
        val originais = linkedMapOf(
            "User-Agent" to "UA",
            "Cookie" to "sessao=recusada",
            "Referer" to "https://site.exemplo.com/video"
        )
        val efetivos = hlsHeadersWithoutCookie(originais)
        assertTrue(hlsInspectDroppedCookie(originais, efetivos))
        assertFalse(hlsInspectDroppedCookie(originais, originais))
        assertFalse(hlsInspectDroppedCookie(efetivos, efetivos))
        // Playlist direta: o add persiste esta base, sem o cookie
        // recusado recapturado no toque (qualquer caixa).
        val frescos = linkedMapOf(
            "User-Agent" to "UA-novo",
            "cookie" to "sessao=recusada"
        )
        val base = hlsHeadersForAdd(
            inspectEffectiveHeaders = efetivos,
            freshHeaders = frescos,
            cookieDroppedInInspect = true
        )
        assertFalse(
            base.keys.any { it.equals("Cookie", ignoreCase = true) }
        )
        // Fresco não-cookie vence; o que só a inspeção tinha fica.
        assertEquals("UA-novo", base["User-Agent"])
        assertEquals(
            "https://site.exemplo.com/video", base["Referer"]
        )
        // Variante cross-host usa a mesma base: mesmo sem a busca da
        // variante enviar/descartar o capturado, ele não volta.
        val baseVariante = hlsHeadersForAdd(efetivos, originais, true)
        assertFalse(
            baseVariante.keys.any {
                it.equals("Cookie", ignoreCase = true)
            }
        )
        assertEquals(
            "https://site.exemplo.com/video",
            baseVariante["Referer"]
        )
        // Sem descarte na inspeção, cookie fresco rotacionado vence
        // o da inspeção normalmente.
        val rotacionado = hlsHeadersForAdd(
            inspectEffectiveHeaders = originais,
            freshHeaders = mapOf("Cookie" to "sessao=nova"),
            cookieDroppedInInspect = false
        )
        assertEquals("sessao=nova", rotacionado["Cookie"])
        assertEquals("UA", rotacionado["User-Agent"])
        // Fresco em branco não apaga header provado na inspeção.
        assertEquals(
            "UA",
            hlsHeadersForAdd(
                originais, mapOf("User-Agent" to "  "), false
            )["User-Agent"]
        )
    }

    @Test
    fun mensagemHttpSemItemNaoMandaExcluir() {
        // Inspeção/adição: ainda não há item na lista.
        val semItem = hlsHttpErrorMessage(403, itemExists = false)
        assertTrue(semItem.contains("403"))
        assertFalse(semItem.contains("exclua", ignoreCase = true))
        assertFalse(
            hlsHttpErrorMessage(404, itemExists = false)
                .contains("exclua", ignoreCase = true)
        )
        // Job já na lista: excluir e baixar de novo é o próximo passo.
        assertTrue(
            hlsHttpErrorMessage(403, itemExists = true)
                .contains("exclua este item")
        )
        assertTrue(
            hlsHttpErrorMessage(404, itemExists = true)
                .contains("Exclua este item")
        )
    }

    @Test
    fun rebuscaChaveUmaVezAntesDeCondenarSegmento() {
        // Cifrado inválido, ainda não rebuscou: rebusca e revalida.
        assertTrue(
            hlsShouldRefreshKey(
                segmentEncrypted = true,
                validationPassed = false,
                refreshAlreadyAttemptedForKey = false
            )
        )
        // Já rebuscou nesta execução: condena o segmento, sem loop.
        assertFalse(
            hlsShouldRefreshKey(
                segmentEncrypted = true,
                validationPassed = false,
                refreshAlreadyAttemptedForKey = true
            )
        )
        // Sem criptografia, chave não é a suspeita.
        assertFalse(
            hlsShouldRefreshKey(
                segmentEncrypted = false,
                validationPassed = false,
                refreshAlreadyAttemptedForKey = false
            )
        )
        // Válido não rebusca nada.
        assertFalse(
            hlsShouldRefreshKey(
                segmentEncrypted = true,
                validationPassed = true,
                refreshAlreadyAttemptedForKey = false
            )
        )
    }

    @Test
    fun descartarPedacoDescontaDoDoneBytesAntesDeRebaixar() {
        // Init inválido de 300 já contava nos 1000: sai da conta
        // antes do rebaixamento somar o novo (não conta 2×).
        assertEquals(
            700L,
            hlsDoneBytesAfterDiscardingPiece(1_000L, 300L)
        )
        // Rebaixado do mesmo tamanho volta aos 1000, não 1300.
        assertEquals(
            1_000L,
            hlsDoneBytesAfterDiscardingPiece(1_000L, 300L) + 300L
        )
        // Nunca negativo, mesmo com conta já zerada.
        assertEquals(
            0L,
            hlsDoneBytesAfterDiscardingPiece(200L, 300L)
        )
        assertEquals(
            500L,
            hlsDoneBytesAfterDiscardingPiece(500L, -1L)
        )
    }
}
