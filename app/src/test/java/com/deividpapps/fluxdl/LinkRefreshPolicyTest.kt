package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.LinkRefreshDecision
import com.deividpapps.fluxdl.data.LinkRefreshReason
import com.deividpapps.fluxdl.data.decideLinkRefresh
import com.deividpapps.fluxdl.data.etagOpaqueTag
import com.deividpapps.fluxdl.data.isExpiredLinkError
import com.deividpapps.fluxdl.data.strongEtagTag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkRefreshPolicyTest {

    private fun decide(
        downloaded: Long = 500,
        oldTotal: Long = 1000,
        oldEtag: String? = "\"v1\"",
        oldModified: String? = "Wed, 21 Oct 2015 07:28:00 GMT",
        probeOk: Boolean = true,
        probeTotal: Long = 1000,
        ranges: Boolean = true,
        probeEtag: String? = "\"v1\"",
        probeModified: String? = "Wed, 21 Oct 2015 07:28:00 GMT"
    ) = decideLinkRefresh(
        downloaded, oldTotal, oldEtag, oldModified,
        probeOk, probeTotal, ranges, probeEtag, probeModified
    )

    @Test
    fun safeWhenSameSizeAndEtag() {
        val verdict = decide()
        assertEquals(LinkRefreshDecision.SAFE_KEEP, verdict.decision)
        assertEquals(
            LinkRefreshReason.SAME_SIZE_AND_VALIDATOR, verdict.reason
        )
        // ETag fraco com a mesma tag opaca NÃO prova byte a byte:
        // aqui quem prova é o Last-Modified igual (padrão do decide).
        assertEquals(
            LinkRefreshDecision.SAFE_KEEP,
            decide(probeEtag = "W/\"v1\"").decision
        )
    }

    @Test
    fun weakEtagAloneNeverProvesSameFile() {
        // Fraco dos dois lados, mesma tag, sem Last-Modified: risco.
        val weakBoth = decide(
            oldEtag = "W/\"v1\"", probeEtag = "W/\"v1\"",
            oldModified = null, probeModified = null
        )
        assertEquals(LinkRefreshDecision.RISK_RESTART, weakBoth.decision)
        assertEquals(LinkRefreshReason.NO_VALIDATOR, weakBoth.reason)
        // Forte × fraco mesma tag sem Last-Modified: também não prova.
        assertEquals(
            LinkRefreshReason.NO_VALIDATOR,
            decide(
                probeEtag = "W/\"v1\"",
                oldModified = null, probeModified = null
            ).reason
        )
        assertEquals(
            LinkRefreshReason.NO_VALIDATOR,
            decide(
                oldEtag = "W/\"v1\"",
                oldModified = null, probeModified = null
            ).reason
        )
        // Fraco igual + Last-Modified igual: prova pelo LM.
        assertEquals(
            LinkRefreshDecision.SAFE_KEEP,
            decide(oldEtag = "W/\"v1\"", probeEtag = "W/\"v1\"").decision
        )
        // Fraco com tag diferente prova outra versão.
        assertEquals(
            LinkRefreshReason.VALIDATOR_CHANGED,
            decide(oldEtag = "W/\"v1\"", probeEtag = "W/\"v2\"").reason
        )
    }

    @Test
    fun safeWhenSameSizeAndLastModifiedWithoutEtag() {
        val verdict = decide(oldEtag = null, probeEtag = null)
        assertEquals(LinkRefreshDecision.SAFE_KEEP, verdict.decision)
    }

    @Test
    fun noProgressIsSafeEvenWithoutValidator() {
        val verdict = decide(
            downloaded = 0, oldEtag = null, probeEtag = null,
            oldModified = null, probeModified = null,
            probeTotal = -1, ranges = false
        )
        assertEquals(LinkRefreshDecision.SAFE_KEEP, verdict.decision)
        assertEquals(LinkRefreshReason.NO_PROGRESS, verdict.reason)
    }

    @Test
    fun riskWhenSizeOrValidatorChanges() {
        assertEquals(
            LinkRefreshReason.SIZE_CHANGED,
            decide(probeTotal = 2000).reason
        )
        assertEquals(
            LinkRefreshDecision.RISK_RESTART,
            decide(probeTotal = 2000).decision
        )
        assertEquals(
            LinkRefreshReason.VALIDATOR_CHANGED,
            decide(probeEtag = "\"v2\"").reason
        )
        assertEquals(
            LinkRefreshReason.VALIDATOR_CHANGED,
            decide(
                oldEtag = null, probeEtag = null,
                probeModified = "Thu, 22 Oct 2015 07:28:00 GMT"
            ).reason
        )
    }

    @Test
    fun riskWhenNoProof() {
        // Mesmo tamanho sem validador não prova mesmo arquivo.
        assertEquals(
            LinkRefreshReason.NO_VALIDATOR,
            decide(
                oldEtag = null, probeEtag = null,
                oldModified = null, probeModified = null
            ).reason
        )
        // Validador só de um lado também não prova.
        assertEquals(
            LinkRefreshReason.NO_VALIDATOR,
            decide(
                probeEtag = null,
                oldModified = null, probeModified = null
            ).reason
        )
        assertEquals(
            LinkRefreshReason.SIZE_UNKNOWN,
            decide(probeTotal = -1).reason
        )
        assertEquals(
            LinkRefreshReason.SIZE_UNKNOWN,
            decide(oldTotal = -1).reason
        )
        assertEquals(
            LinkRefreshReason.NO_RANGES,
            decide(ranges = false).reason
        )
    }

    @Test
    fun refuseWhenProbeFails() {
        val verdict = decide(probeOk = false)
        assertEquals(LinkRefreshDecision.REFUSE, verdict.decision)
        assertEquals(LinkRefreshReason.PROBE_FAILED, verdict.reason)
    }

    @Test
    fun etagOpaqueParsing() {
        assertEquals("v1", etagOpaqueTag("\"v1\""))
        assertEquals("v1", etagOpaqueTag("W/\"v1\""))
        assertEquals("v1", etagOpaqueTag("  \"v1\"  "))
        assertNull(etagOpaqueTag("v1"))
        assertNull(etagOpaqueTag("\"\""))
        assertNull(etagOpaqueTag(null))
        assertNull(etagOpaqueTag(""))
        // Prova de igualdade só com ETag forte.
        assertEquals("v1", strongEtagTag("\"v1\""))
        assertNull(strongEtagTag("W/\"v1\""))
        assertNull(strongEtagTag("v1"))
        assertNull(strongEtagTag(null))
    }

    @Test
    fun expiredLinkDetection() {
        assertTrue(isExpiredLinkError("FAILED", "HTTP 403"))
        assertTrue(isExpiredLinkError("FAILED", "HTTP 410"))
        assertTrue(isExpiredLinkError("FAILED", "status: 401"))
        assertTrue(
            isExpiredLinkError("FAILED", "assinatura expirada")
        )
        assertTrue(isExpiredLinkError("FAILED", "signature expired"))
        assertFalse(isExpiredLinkError("DOWNLOADING", "HTTP 403"))
        assertFalse(isExpiredLinkError("FAILED", "HTTP 500"))
        assertFalse(isExpiredLinkError("FAILED", "sem espaço livre"))
        // Número solto dentro de outro dado não é código HTTP.
        assertFalse(isExpiredLinkError("FAILED", "baixou 4030 bytes"))
        assertFalse(isExpiredLinkError("FAILED", null))
    }
}
