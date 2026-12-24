package com.deividpapps.fluxdl

import androidx.compose.ui.graphics.Color
import com.deividpapps.fluxdl.ui.FluxDarkCard
import com.deividpapps.fluxdl.ui.FluxDarkOnSurfaceVariant
import com.deividpapps.fluxdl.ui.FluxLightCard
import com.deividpapps.fluxdl.ui.FluxLightOnSurfaceVariant
import com.deividpapps.fluxdl.ui.accentColorFor
import com.deividpapps.fluxdl.ui.fluxColorScheme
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

    /**
     * Card selecionado (lote ou detalhe aberto no painel largo):
     * fundo primaryContainer. Meta/progresso/percentual usam
     * onPrimaryContainer nesse estado — onSurfaceVariant caía a
     * 3,61:1 (ÂMBAR escuro) e primary/secondary/error do
     * percentual a 2,80–4,32:1 no escuro. Nome (onSurface) e o
     * preenchimento da barra contra o trilho (surfaceVariant)
     * também ficam >= 4,5:1; cancelado destacado usa
     * onPrimaryContainer no preenchimento (outline não passava).
     * Números por accent/tema registrados no DESIGN.md.
     */
    @Test
    fun selectedCardTextAndProgressPass45InBothThemes() {
        val accents = listOf("VERDE", "AZUL", "ROXO", "AMBAR")
        for (accent in accents) {
            for (dark in listOf(true, false)) {
                val scheme = fluxColorScheme(accent, dark)
                val theme = if (dark) "escuro" else "claro"
                val text = ratio(
                    scheme.onPrimaryContainer, scheme.primaryContainer
                )
                assertTrue(
                    "meta/progresso/% $accent $theme $text < 4,5",
                    text >= 4.5
                )
                val name = ratio(
                    scheme.onSurface, scheme.primaryContainer
                )
                assertTrue(
                    "nome $accent $theme $name < 4,5", name >= 4.5
                )
                val fills = listOf(
                    "primary" to scheme.primary,
                    "secondary" to scheme.secondary,
                    "tertiary" to scheme.tertiary,
                    "error" to scheme.error,
                    // Cancelado em card destacado.
                    "onPrimaryContainer" to scheme.onPrimaryContainer
                )
                for ((label, fill) in fills) {
                    val fillRatio = ratio(fill, scheme.surfaceVariant)
                    assertTrue(
                        "barra $label $accent $theme $fillRatio < 4,5",
                        fillRatio >= 4.5
                    )
                }
            }
        }
    }

    /**
     * Fronteira não-texto sobre o card destacado: sem contorno,
     * o trilho da barra (surfaceVariant) e os fundos dos chips
     * (primary/secondary/tertiary/errorContainer e
     * surfaceVariant do chip de tipo/fila) caíam a 1,00–1,11:1
     * contra o card (primaryContainer) no claro — forma do
     * chip e extensão da barra sumiam (no escuro, 1,00–2,11:1).
     * O contorno 1dp onPrimaryContainer dos chips e da barra
     * destacados fica >= 4,5:1 contra TODOS os adjacentes
     * (card, trilho e cada fundo de chip): claro 5,06–7,54:1,
     * escuro 6,34–12,53:1 nos 4 accents — acima do mínimo
     * não-texto de 3:1 com folga, sem trocar fundo/texto de
     * nenhum chip (estilo preservado fora do destacado).
     */
    @Test
    fun highlightedOutlineDefinesChipAndTrackInBothThemes() {
        val accents = listOf("VERDE", "AZUL", "ROXO", "AMBAR")
        for (accent in accents) {
            for (dark in listOf(true, false)) {
                val scheme = fluxColorScheme(accent, dark)
                val theme = if (dark) "escuro" else "claro"
                val outline = scheme.onPrimaryContainer
                val adjacent = listOf(
                    "card" to scheme.primaryContainer,
                    "trilho/tipo/fila" to scheme.surfaceVariant,
                    "chip baixando" to scheme.primaryContainer,
                    "chip concluído" to scheme.secondaryContainer,
                    "chip pausado" to scheme.tertiaryContainer,
                    "chip erro" to scheme.errorContainer
                )
                for ((label, bg) in adjacent) {
                    val outlineRatio = ratio(outline, bg)
                    assertTrue(
                        "contorno x $label $accent $theme " +
                            "$outlineRatio < 4,5",
                        outlineRatio >= 4.5
                    )
                }
            }
        }
    }
}
