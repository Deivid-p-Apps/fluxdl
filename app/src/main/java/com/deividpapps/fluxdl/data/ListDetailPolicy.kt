package com.deividpapps.fluxdl.data

/**
 * Política pura do layout lista+detalhe em telas largas
 * (testável em JVM; a tela só exibe e roteia).
 *
 * Breakpoint: 840dp, o início da classe de largura "expanded" do
 * Material 3 (compacto < 600dp, médio 600–839dp, expandido
 * ≥ 840dp). Abaixo disso os dois painéis não cabem com dignidade:
 * a lista única precisa de ~340dp pro card (badge, nome, ação de
 * 48dp, menu) e o detalhe de ~480dp pras estatísticas e seções;
 * 340 + 480 ≈ 840 com o divisor. Tablet pequeno em retrato e
 * foldable fechado (classe média) continuam em painel único,
 * idênticos ao telefone — nada muda em 320dp nem em retrato.
 *
 * Modelo de navegação (sem estado novo): a seleção É a tela de
 * detalhe. Em largura expandida, Home e Detalhe renderizam os
 * dois painéis lado a lado (sem seleção = painel de detalhe com
 * estado vazio honesto); em largura compacta, Detalhe é tela
 * cheia como sempre foi. Girar/redimensionar preserva a seleção
 * de graça, porque ela já vive no estado de tela salvo
 * (rememberSaveable): expandido→compacto vira detalhe em tela
 * cheia, compacto→expandido volta a mostrar lista+detalhe.
 */

/** Largura mínima (dp) do layout de dois painéis. */
const val LIST_DETAIL_EXPANDED_MIN_WIDTH_DP = 840

/** Verdadeiro quando a janela comporta lista e detalhe lado a lado. */
fun isExpandedListDetail(windowWidthDp: Int): Boolean =
    windowWidthDp >= LIST_DETAIL_EXPANDED_MIN_WIDTH_DP

/**
 * Largura do painel da lista dentro do layout expandido: 42% da
 * janela, entre 340dp (card legível no breakpoint) e 440dp (em
 * tablet grande quem cresce é o detalhe, não a lista).
 */
fun listPaneWidthDp(totalWidthDp: Int): Int =
    (totalWidthDp * 42 / 100).coerceIn(340, 440)

/** O que o botão/gesto de voltar faz na área lista+detalhe. */
enum class ListDetailBackAction {
    /** Sai da seleção múltipla (lote) sem fechar o detalhe. */
    CLOSE_BATCH_SELECTION,

    /** Fecha a seleção/detalhe e volta pra lista (painel vazio no expandido). */
    CLOSE_SELECTION,

    /** Sem seleção pra fechar: o sistema decide (sair do app). */
    SYSTEM
}

/**
 * Ordem do voltar na área lista+detalhe, nos dois layouts:
 * lote → detalhe → sistema. A seleção múltipla tem precedência
 * porque é o estado mais recente/transitório da lista: no largo
 * ela coexiste com o detalhe aberto ao lado, e fechar o detalhe
 * primeiro jogaria fora o contexto sem sair do lote; no compacto
 * o lote vive na Home (sem detalhe), e voltar tem que sair dele
 * em vez de sair do app. Só depois, voltar com detalhe aberto
 * fecha a seleção — no expandido a lista continua visível ao
 * lado do painel vazio; no compacto é o voltar pra lista de
 * sempre. Sem lote nem seleção, nada intercepta o voltar
 * (padrão do sistema). [expanded] não muda a decisão hoje; ele
 * entra na assinatura pra regra ficar explícita e testada nos
 * dois layouts, sem a tela reinventar a decisão.
 */
fun listDetailBackAction(
    expanded: Boolean,
    hasSelection: Boolean,
    batchSelectionMode: Boolean = false
): ListDetailBackAction = when {
    batchSelectionMode -> ListDetailBackAction.CLOSE_BATCH_SELECTION
    hasSelection -> ListDetailBackAction.CLOSE_SELECTION
    else -> ListDetailBackAction.SYSTEM
}

/**
 * Seleção de detalhe fantasma: o item sumiu da lista (excluído
 * em lote, sessão restaurada sem ele) e o painel/tela de detalhe
 * não pode ficar mostrando "não encontrado" pra sempre — a
 * seleção se limpa sozinha. Só com ausência autoritativa do
 * motor dono do item: durante a restauração "não está na lista"
 * é "ainda não sei", nunca prova de exclusão. Torrent exige
 * listagem ok fora do loading (o loading nasce false antes da
 * restauração começar — só ele limparia a seleção restaurada);
 * HLS/DASH exigem a carga persistida autoritativa; HTTP espera
 * o loading geral encerrar. Falha de restauração/listagem não
 * limpa: erro não prova que o item foi excluído.
 */
fun detailSelectionStale(
    hasSelection: Boolean,
    itemExists: Boolean,
    isTorrent: Boolean,
    isSegment: Boolean,
    loading: Boolean,
    torrentLoading: Boolean,
    torrentListedOk: Boolean,
    segmentLoadAuthoritative: Boolean
): Boolean {
    if (!hasSelection || itemExists) return false
    return when {
        isTorrent -> torrentListedOk && !torrentLoading
        isSegment -> segmentLoadAuthoritative
        else -> !loading
    }
}

/**
 * Diálogo do detalhe içado (sobrevive ao breakpoint) que deixou
 * de ser renderizável tem que ser LIMPO, não só escondido:
 * escondido ele ressuscita quando o item volta a casar (ex.:
 * atualizar link aberto, download conclui — diálogo some —,
 * retry reenfileira e o diálogo reaparece sozinho) ou pipoca
 * sobre outra área (navegador/configurações) ao navegar com ele
 * aberto. Espelha a limpeza dos diálogos da lista
 * (HomeDialogs): alvo que some pós-carga autoritativa limpa.
 *
 * [matchesSelection] é o diálogo pertencer à seleção atual:
 * fechar/trocar a seleção (voltar pra lista no compacto,
 * painel vazio no largo) limpa já na composição, sem um frame
 * do diálogo sobre a lista esperando efeito. [typeApplicable]
 * é o tipo de diálogo valer para o tipo do
 * item (atualizar link/retry-concluído só HTTP), conhecido pela
 * chave sem depender da carga: falso é não-renderizável
 * definitivo, limpa já. [statusApplicable] é valer para o
 * estado atual (atualizar link não vale com o item concluído);
 * com o item ausente o estado é desconhecido e quem decide é
 * [authoritativeAbsence], a ausência provada do motor dono
 * ([detailSelectionStale] com o item ausente): sem ela, item
 * sumido é "ainda não sei" e o diálogo espera escondido, sem
 * renderizar fantasma nem morrer antes da hora.
 */
fun detailDialogStale(
    hasDialog: Boolean,
    inListDetailArea: Boolean,
    matchesSelection: Boolean,
    itemExists: Boolean,
    typeApplicable: Boolean,
    statusApplicable: Boolean,
    authoritativeAbsence: Boolean
): Boolean {
    if (!hasDialog) return false
    if (!inListDetailArea) return true
    if (!matchesSelection) return true
    if (!typeApplicable) return true
    if (itemExists) return !statusApplicable
    return authoritativeAbsence
}
