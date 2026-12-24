package com.deividpapps.fluxdl

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Trava da corrida autoritativo×lista dos segmentos (HLS/DASH):
 * em `SegmentRuntime.loadPersisted`, a lista carregada tem que
 * ser publicada ANTES de `_loadAuthoritative` subir — mesma
 * ordem do torrent (snapshot primeiro, listedOk depois). Na
 * ordem inversa, quem lê o par (downloads, loadAuthoritative)
 * via autoritativo=true com a lista pré-carga vazia/velha e
 * podava seleção/espera órfã de item que tinha acabado de
 * carregar. O ViewModel também combina os dois flows num
 * update só; esta trava cobre o lado do runtime, que os
 * outros consumidores (widget, automação) leem direto.
 *
 * Varredura de fonte no mesmo espírito do RegexIcuAuditTest:
 * a ordem é um fato do código, não de uma função pura, e
 * SegmentRuntime exige Context/Android pra exercitar de
 * verdade em JVM.
 */
class SegmentLoadOrderTest {

    private fun segmentRuntimeSource(): String {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            val candidates = listOf(
                File(
                    dir,
                    "app/src/main/java/com/deividpapps/fluxdl/" +
                        "service/SegmentRuntime.kt"
                ),
                File(
                    dir,
                    "src/main/java/com/deividpapps/fluxdl/" +
                        "service/SegmentRuntime.kt"
                )
            )
            candidates.firstOrNull { it.isFile }?.let {
                return it.readText()
            }
            dir = dir.parentFile
        }
        fail("SegmentRuntime.kt não encontrado a partir de user.dir")
        error("inalcançável")
    }

    @Test
    fun loadPersistedPublishesListBeforeRaisingAuthoritative() {
        val source = segmentRuntimeSource()
        val start = source.indexOf("private fun loadPersisted(")
        assertTrue("loadPersisted não encontrado", start >= 0)
        val end = source.indexOf("private fun cleanOrphanStateDir(", start)
        assertTrue("fim de loadPersisted não encontrado", end > start)
        val body = source.substring(start, end)
        val publishAt = body.lastIndexOf("publish()")
        val authoritativeAt =
            body.indexOf("_loadAuthoritative.value = !transientFailure")
        assertTrue("publish() final não encontrado", publishAt >= 0)
        assertTrue(
            "subida do autoritativo não encontrada",
            authoritativeAt >= 0
        )
        assertTrue(
            "autoritativo sobe antes de publicar a lista: " +
                "publish em $publishAt, autoritativo em " +
                "$authoritativeAt",
            publishAt < authoritativeAt
        )
    }
}
