package com.deividpapps.fluxdl

import androidx.compose.ui.graphics.Color
import com.deividpapps.fluxdl.ui.FluxDarkCard
import com.deividpapps.fluxdl.ui.FluxDarkOnSurfaceVariant
import com.deividpapps.fluxdl.ui.FluxLightCard
import com.deividpapps.fluxdl.ui.FluxLightOnSurfaceVariant
import com.deividpapps.fluxdl.ui.accentColorFor
import com.deividpapps.fluxdl.ui.lightPrimaryFor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contraste da barra de progresso/peças do torrent (AGENTS.md:
 * >= 4,5:1), calculado dos tokens reais do tema:
 * - trilho (borda onSurfaceVariant sólida) x cartão;
 * - preenchimento primary x interior do trilho (transparente,
 *   ou seja o próprio cartão) nos 4 accents, claro e escuro.
 * O trilho preenchido com alpha 0,65 dava 4,27:1 (escuro) e
 * 2,92:1 (claro) x cartão e ~1,5:1 primary x trilho.
 */
class TorrentContrastTest {

    private fun luminance(color: Color): Double {
        fun channel(value: Float): Double {
            val c = value.toDouble()
            return if (c <= 0.04045) {
                c / 12.92
            } else {
                ((c + 0.055) / 1.055).pow(2.4)
            }
        }
        return 0.2126 * channel(color.red) +
            0.7152 * channel(color.green) +
            0.0722 * channel(color.blue)
    }

    private fun ratio(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    @Test
    fun trackBorderAndPrimaryPass45InBothThemes() {
        val accents = listOf("VERDE", "AZUL", "ROXO", "AMBAR")
        val darkTrack = ratio(FluxDarkOnSurfaceVariant, FluxDarkCard)
        val lightTrack = ratio(FluxLightOnSurfaceVariant, FluxLightCard)
        assertTrue("trilho escuro $darkTrack < 4,5", darkTrack >= 4.5)
        assertTrue("trilho claro $lightTrack < 4,5", lightTrack >= 4.5)
        for (accent in accents) {
            val darkPrimary = ratio(accentColorFor(accent), FluxDarkCard)
            val lightPrimary = ratio(lightPrimaryFor(accent), FluxLightCard)
            assertTrue(
                "primary escuro $accent $darkPrimary < 4,5",
                darkPrimary >= 4.5
            )
            assertTrue(
                "primary claro $accent $lightPrimary < 4,5",
                lightPrimary >= 4.5
            )
        }
    }
}
