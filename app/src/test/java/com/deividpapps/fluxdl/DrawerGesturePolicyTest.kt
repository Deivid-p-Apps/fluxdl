package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.drawerEdgeGestureEnabled
import com.deividpapps.fluxdl.data.hiddenBrowserBlockerConsumes
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawerGesturePolicyTest {

    @Test
    fun edgeGestureOnlyOnHomeOrWithDrawerOpen() {
        // Home: gesto de borda abre o drawer (inclusive depois de
        // voltar do navegador — a tela é Home de novo).
        assertTrue(drawerEdgeGestureEnabled(onHome = true, drawerOpen = false))
        assertTrue(drawerEdgeGestureEnabled(onHome = true, drawerOpen = true))
        // Navegador/Configurações/Detalhes com drawer fechado: sem
        // gesto de borda (decisão antiga, não regredir).
        assertFalse(drawerEdgeGestureEnabled(onHome = false, drawerOpen = false))
        // Aberto, fecha por gesto em qualquer tela.
        assertTrue(drawerEdgeGestureEnabled(onHome = false, drawerOpen = true))
    }

    @Test
    fun hiddenBrowserBlockerConsumesOnlyPressTransitions() {
        // Down e up/cancel: consome, pra nenhum clique invisível
        // chegar em botão/WebView do navegador oculto.
        assertTrue(
            hiddenBrowserBlockerConsumes(previousPressed = false, pressed = true)
        )
        assertTrue(
            hiddenBrowserBlockerConsumes(previousPressed = true, pressed = false)
        )
        // Movimento com dedo pressionado: NÃO consome — é o que
        // permite ao drawer reivindicar o arrasto da borda ao voltar
        // pra Home (bug do vídeo de 23/12/2026).
        assertFalse(
            hiddenBrowserBlockerConsumes(previousPressed = true, pressed = true)
        )
        // Hover sem pressionar: nada a bloquear.
        assertFalse(
            hiddenBrowserBlockerConsumes(previousPressed = false, pressed = false)
        )
    }
}
