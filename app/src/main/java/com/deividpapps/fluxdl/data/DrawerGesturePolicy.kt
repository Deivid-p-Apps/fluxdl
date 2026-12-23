package com.deividpapps.fluxdl.data

/**
 * Política pura do gesto de borda do drawer (testável em JVM).
 *
 * Decisão antiga, mantida: arrastar da borda só abre o drawer na
 * Home (no navegador brigava com a rolagem da página e com o gesto
 * de voltar do Android); drawer já aberto continua fechável por
 * gesto em qualquer tela. Voltar do navegador pra Home tem que
 * restaurar o gesto — quem quebrava isso não era esta regra, e sim
 * o navegador oculto consumindo todo toque (ver abaixo).
 */
fun drawerEdgeGestureEnabled(onHome: Boolean, drawerOpen: Boolean): Boolean =
    onHome || drawerOpen

/**
 * O que a camada que protege o navegador oculto pode consumir.
 *
 * O navegador fica composto atrás da Home (guias/WebView preservadas,
 * alpha 0). Sem proteção, toque numa faixa que a Home não cobre
 * (ex.: os 16dp de margem lateral da lista) cairia num botão/link
 * invisível da página. A proteção antiga consumia TODA mudança de
 * ponteiro, inclusive o movimento — e o detector de arrasto do
 * drawer (ancestral, passe Main depois dos filhos) cancela quando a
 * mudança de posição já chega consumida. Resultado (vídeo do
 * Deivid, 23/12/2026): depois de abrir o navegador e voltar, o
 * drawer não abria mais arrastando da borda, só pelo hambúrguer.
 *
 * Correção: consumir só as transições de pressionado (down/up/
 * cancel). Down consumido impede clique/long-press invisível
 * (detectores de toque exigem down não consumido e a WebView nem
 * recebe o ACTION_DOWN); movimento livre deixa o drawer (e a
 * rolagem da Home) reivindicarem o arrasto.
 */
fun hiddenBrowserBlockerConsumes(
    previousPressed: Boolean,
    pressed: Boolean
): Boolean = previousPressed != pressed
