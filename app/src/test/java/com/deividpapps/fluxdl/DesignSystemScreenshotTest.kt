package com.deividpapps.fluxdl

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.deividpapps.fluxdl.data.AppSettings
import com.deividpapps.fluxdl.ui.FluxTheme
import com.deividpapps.fluxdl.ui.InfoRow
import com.deividpapps.fluxdl.ui.NoticeBanner
import com.deividpapps.fluxdl.ui.NoticeKind
import com.deividpapps.fluxdl.ui.SectionCard
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Screenshot tests do design system (Roborazzi + Robolectric Native
 * Graphics, sem emulador). Renderizam átomos reais do app
 * (FluxTheme/SectionCard/InfoRow/NoticeBanner) com dados fixos —
 * determinístico, sem ViewModel/rede/relógio.
 *
 * Goldens em src/test/snapshots/images/. Gravar/atualizar:
 *   ./gradlew :app:recordRoborazziDebug
 * Conferir (CI):
 *   ./gradlew :app:verifyRoborazziDebug
 * Roda também no testDebugUnitTest (captura sem comparar); quem
 * reprova divergência é o verifyRoborazziDebug no CI.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// Janela 400x1000dp: maior que o Frame (360dp) pra golden não
// recortar banner/progresso na borda (janela padrão 320x470 cortava).
@Config(sdk = [35], qualifiers = "pt-rBR-w400dp-h1000dp")
class DesignSystemScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Composable
    private fun Frame(
        themeMode: String,
        widthDp: Int = 360,
        fontScale: Float = 1f
    ) {
        val density = LocalDensity.current
        CompositionLocalProvider(
            LocalDensity provides Density(density.density, fontScale)
        ) {
            FluxTheme(AppSettings(themeMode = themeMode)) {
                // Surface fornece LocalContentColor do tema: sem ele o
                // título sem cor caía no preto padrão sobre fundo
                // escuro (golden dark ilegível, crítico rodada 3).
                Surface(color = MaterialTheme.colorScheme.background) {
                Box(
                    Modifier
                        .width(widthDp.dp)
                        .padding(16.dp)
                ) {
                    Column {
                        Text(
                            "Downloads",
                            style = MaterialTheme.typography.headlineSmall
                        )
                        Spacer(Modifier.height(12.dp))
                        SectionCard(title = "Baixando") {
                            Text(
                                "arquivo-exemplo.zip",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "128 MB de 256 MB • 4,2 MB/s",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(10.dp))
                            LinearProgressIndicator(
                                progress = { 0.5f },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(Modifier.height(10.dp))
                            Row {
                                AssistChip(onClick = {}, label = { Text("Torrent") })
                                Spacer(Modifier.width(8.dp))
                                AssistChip(onClick = {}, label = { Text("50%") })
                            }
                            Spacer(Modifier.height(10.dp))
                            Button(onClick = {}) { Text("Pausar") }
                        }
                        Spacer(Modifier.height(12.dp))
                        SectionCard(title = "Detalhes") {
                            InfoRow("Tamanho", "256 MB")
                            InfoRow("Destino", "Download/FluxDL")
                        }
                        Spacer(Modifier.height(12.dp))
                        NoticeBanner(
                            "Sem anúncios. O download continua em segundo plano.",
                            NoticeKind.INFO
                        )
                    }
                }
                }
            }
        }
    }

    private fun capture(name: String, themeMode: String, widthDp: Int = 360, fontScale: Float = 1f) {
        composeRule.setContent { Frame(themeMode, widthDp, fontScale) }
        // Semântica junto da imagem: texto essencial presente e visível
        // (TalkBack lê o mesmo que a screenshot mostra).
        composeRule.onNodeWithText("Downloads").assertIsDisplayed()
        composeRule.onNodeWithText("Pausar").assertIsDisplayed()
        composeRule.onRoot().captureRoboImage("src/test/snapshots/images/$name.png")
    }

    @Test fun designSystem_dark() = capture("design_system_dark", "DARK")

    @Test fun designSystem_light() = capture("design_system_light", "LIGHT")

    @Test fun designSystem_dark_320dp() = capture("design_system_dark_320dp", "DARK", widthDp = 320)

    @Test fun designSystem_light_fonteGrande() =
        capture("design_system_light_fonte_grande", "LIGHT", fontScale = 1.3f)
}
