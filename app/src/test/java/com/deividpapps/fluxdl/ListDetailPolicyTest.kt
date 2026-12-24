package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.LIST_DETAIL_EXPANDED_MIN_WIDTH_DP
import com.deividpapps.fluxdl.data.ListDetailBackAction
import com.deividpapps.fluxdl.data.detailDialogStale
import com.deividpapps.fluxdl.data.detailSelectionStale
import com.deividpapps.fluxdl.data.isExpandedListDetail
import com.deividpapps.fluxdl.data.listDetailBackAction
import com.deividpapps.fluxdl.data.listPaneWidthDp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListDetailPolicyTest {

    @Test
    fun breakpointIsMaterial3Expanded840dp() {
        assertEquals(840, LIST_DETAIL_EXPANDED_MIN_WIDTH_DP)
        // 320dp e telefone em retrato: painel único, como sempre.
        assertFalse(isExpandedListDetail(320))
        assertFalse(isExpandedListDetail(360))
        assertFalse(isExpandedListDetail(412))
        // Classe média (tablet pequeno retrato/foldable): ainda
        // painel único — lista+detalhe não cabem com dignidade.
        assertFalse(isExpandedListDetail(600))
        assertFalse(isExpandedListDetail(839))
        // Expandido: tablet, fold aberto, landscape grande.
        assertTrue(isExpandedListDetail(840))
        assertTrue(isExpandedListDetail(1024))
        assertTrue(isExpandedListDetail(1280))
        // Largura absurda/zero nunca vira expandido por acidente.
        assertFalse(isExpandedListDetail(0))
        assertFalse(isExpandedListDetail(-1))
    }

    @Test
    fun listPaneWidthIsClampedShareOfWindow() {
        // No breakpoint: lista ~352dp, detalhe fica com ~488dp.
        assertEquals(352, listPaneWidthDp(840))
        // Cresce com a janela até o teto; depois quem cresce é o
        // detalhe.
        assertEquals(420, listPaneWidthDp(1000))
        assertEquals(440, listPaneWidthDp(1280))
        assertEquals(440, listPaneWidthDp(1920))
        // Piso protege o card mesmo se chamarem fora do expandido.
        assertEquals(340, listPaneWidthDp(600))
        // Detalhe sempre sobra com pelo menos ~480dp no expandido.
        for (total in 840..1920 step 40) {
            assertTrue(
                "detalhe estreito demais em ${total}dp",
                total - listPaneWidthDp(total) >= 480
            )
        }
    }

    @Test
    fun backClosesSelectionOnlyWhenThereIsOne() {
        // Expandido com seleção: voltar fecha o detalhe, lista fica.
        assertEquals(
            ListDetailBackAction.CLOSE_SELECTION,
            listDetailBackAction(expanded = true, hasSelection = true)
        )
        // Expandido sem seleção: voltar é do sistema (sair).
        assertEquals(
            ListDetailBackAction.SYSTEM,
            listDetailBackAction(expanded = true, hasSelection = false)
        )
        // Compacto: detalhe aberto volta pra lista (comportamento
        // de sempre); na lista, voltar é do sistema.
        assertEquals(
            ListDetailBackAction.CLOSE_SELECTION,
            listDetailBackAction(expanded = false, hasSelection = true)
        )
        assertEquals(
            ListDetailBackAction.SYSTEM,
            listDetailBackAction(expanded = false, hasSelection = false)
        )
    }

    @Test
    fun backOrderIsBatchThenDetailThenSystemInBothLayouts() {
        for (expanded in listOf(true, false)) {
            // Lote + detalhe (largo) ou lote na Home (compacto):
            // voltar sai do lote primeiro, sem fechar o detalhe
            // nem sair do app.
            assertEquals(
                ListDetailBackAction.CLOSE_BATCH_SELECTION,
                listDetailBackAction(
                    expanded = expanded,
                    hasSelection = true,
                    batchSelectionMode = true
                )
            )
            assertEquals(
                ListDetailBackAction.CLOSE_BATCH_SELECTION,
                listDetailBackAction(
                    expanded = expanded,
                    hasSelection = false,
                    batchSelectionMode = true
                )
            )
            // Sem lote: detalhe fecha; sem nada: sistema.
            assertEquals(
                ListDetailBackAction.CLOSE_SELECTION,
                listDetailBackAction(
                    expanded = expanded,
                    hasSelection = true,
                    batchSelectionMode = false
                )
            )
            assertEquals(
                ListDetailBackAction.SYSTEM,
                listDetailBackAction(
                    expanded = expanded,
                    hasSelection = false,
                    batchSelectionMode = false
                )
            )
        }
    }

    @Test
    fun staleSelectionClearsOnlyWithAuthoritativeAbsence() {
        fun stale(
            hasSelection: Boolean = true,
            itemExists: Boolean = false,
            isTorrent: Boolean = false,
            isSegment: Boolean = false,
            loading: Boolean = false,
            torrentLoading: Boolean = false,
            torrentListedOk: Boolean = false,
            segmentLoadAuthoritative: Boolean = false
        ) = detailSelectionStale(
            hasSelection, itemExists, isTorrent, isSegment,
            loading, torrentLoading, torrentListedOk,
            segmentLoadAuthoritative
        )
        // Sem seleção ou item presente: nada a limpar.
        assertFalse(stale(hasSelection = false))
        assertFalse(
            stale(
                itemExists = true, isTorrent = true,
                torrentListedOk = true
            )
        )
        // HTTP sumido: só com o loading geral encerrado; os
        // sinais de torrent/segmento não seguram item HTTP.
        assertFalse(stale(loading = true))
        assertTrue(stale())
        // Torrent sumido: loading nasce false antes da
        // restauração — sem listagem ok não limpa (seleção
        // restaurada de processo morto sobrevive); com listagem
        // ok e fora do loading, limpa. Falha de listagem
        // (listedOk false) não prova exclusão.
        assertFalse(stale(isTorrent = true))
        assertFalse(
            stale(
                isTorrent = true, torrentListedOk = true,
                torrentLoading = true
            )
        )
        assertTrue(stale(isTorrent = true, torrentListedOk = true))
        // HLS/DASH sumido: só com carga persistida autoritativa,
        // mesmo com o loading geral já encerrado.
        assertFalse(stale(isSegment = true))
        assertTrue(
            stale(
                isSegment = true, segmentLoadAuthoritative = true
            )
        )
    }

    @Test
    fun detailDialogClearsWhenNotRenderableInsteadOfResurrecting() {
        fun stale(
            hasDialog: Boolean = true,
            inListDetailArea: Boolean = true,
            matchesSelection: Boolean = true,
            itemExists: Boolean = true,
            typeApplicable: Boolean = true,
            statusApplicable: Boolean = true,
            authoritativeAbsence: Boolean = false
        ) = detailDialogStale(
            hasDialog, inListDetailArea, matchesSelection,
            itemExists, typeApplicable, statusApplicable,
            authoritativeAbsence
        )
        // Sem diálogo, nada a limpar.
        assertFalse(stale(hasDialog = false, inListDetailArea = false))
        // Renderizável na área lista/detalhe: sobrevive inclusive
        // ao cruzamento de breakpoint (área não muda).
        assertFalse(stale())
        // Fora da área (navegador/configurações): limpa mesmo
        // com o item presente — nunca pipoca sobre outra tela
        // nem ressuscita ao voltar.
        assertTrue(stale(inListDetailArea = false))
        // Seleção fechada/trocada: limpa já, sem frame do
        // diálogo sobre a lista/painel vazio.
        assertTrue(stale(matchesSelection = false))
        // Estado que não vale mais pro item presente (atualizar
        // link e o download concluiu com o diálogo aberto):
        // limpa, senão retry reenfileirando ressuscitava o
        // diálogo sozinho.
        assertTrue(stale(statusApplicable = false))
        // Tipo que nunca vale pro tipo do item (atualizar link
        // em torrent/HLS, conhecido pela chave): não-renderizável
        // definitivo, limpa já mesmo sem carga autoritativa.
        assertTrue(stale(typeApplicable = false))
        assertTrue(
            stale(itemExists = false, typeApplicable = false)
        )
        // Item sumido sem ausência autoritativa (restauração em
        // andamento/falha): espera escondido, não mata cedo.
        assertFalse(stale(itemExists = false))
        // Item sumido com ausência provada pelo motor dono:
        // limpa (espelha HomeDialogs), não exclui/automatiza
        // fantasma nem ressuscita se o id reaparecer.
        assertTrue(
            stale(itemExists = false, authoritativeAbsence = true)
        )
    }

}
