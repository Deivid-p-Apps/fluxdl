package com.deividpapps.fluxdl

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.deividpapps.fluxdl.data.AppSettings
import com.deividpapps.fluxdl.data.isExpandedListDetail
import com.deividpapps.fluxdl.data.listPaneWidthDp
import com.deividpapps.fluxdl.ui.EmptyState
import com.deividpapps.fluxdl.ui.FluxTheme
import com.deividpapps.fluxdl.ui.InfoRow
import com.deividpapps.fluxdl.ui.SectionCard
import com.deividpapps.fluxdl.ui.StatusChip
import com.deividpapps.fluxdl.ui.TorrentKindChip
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Screenshot tests do breakpoint lista+detalhe (Roborazzi, mesmo
 * padrão do DesignSystemScreenshotTest): compacto (360dp, painel
 * único) e expandido (1000dp, dois painéis), claro e escuro, mais
 * o painel de detalhe vazio no expandido.
 *
 * O frame usa a decisão real da policy (isExpandedListDetail /
 * listPaneWidthDp) e átomos reais (SectionCard/InfoRow/StatusChip/
 * EmptyState + strings reais). Não é a HomeScreen/DetailsScreen de
 * verdade — elas exigem ViewModel/motor; o card selecionado aqui
 * reproduz o token de destacado do DESIGN.md (primaryContainer
 * + borda primary 2dp + meta onPrimaryContainer + olho do
 * detalhe aberto + contorno onPrimaryContainer nos chips) só
 * pra captura do layout.
 *
 * Goldens em src/test/snapshots/images/, gravados SÓ pelo job
 * record-screenshots do CI (branch, fora da main):
 *   ./gradlew :app:recordRoborazziDebug
 * Conferir (CI): ./gradlew :app:verifyRoborazziDebug
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// Janela maior que o frame expandido (1000dp) pra golden não recortar.
@Config(sdk = [35], qualifiers = "pt-rBR-w1100dp-h900dp")
class ListDetailScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Composable
    private fun ListPane(selected: Boolean, modifier: Modifier = Modifier) {
        Column(modifier.fillMaxHeight().padding(16.dp)) {
            Text(
                stringResource(R.string.downloads_section),
                style = MaterialTheme.typography.headlineSmall
            )
            Spacer(Modifier.height(12.dp))
            Card(
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(
                    containerColor = if (selected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    }
                ),
                border = BorderStroke(
                    width = if (selected) 2.dp else 1.dp,
                    color = if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    }
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp)) {
                    Row {
                        Text(
                            "arquivo-exemplo.zip",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (selected) {
                            Spacer(Modifier.width(6.dp))
                            Icon(
                                Icons.Filled.Visibility,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme
                                    .onPrimaryContainer,
                                modifier = Modifier
                                    .width(16.dp)
                                    .height(16.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "128 MB de 256 MB • 50%",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (selected) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                    Spacer(Modifier.height(8.dp))
                    Row {
                        StatusChip(
                            "DOWNLOADING", highlighted = selected
                        )
                        Spacer(Modifier.width(6.dp))
                        TorrentKindChip(highlighted = selected)
                    }
                }
            }
        }
    }

    @Composable
    private fun DetailPaneContent(withSelection: Boolean) {
        if (!withSelection) {
            EmptyState(
                icon = Icons.Filled.Download,
                title = stringResource(R.string.detail_pane_empty_title),
                description = stringResource(R.string.detail_pane_empty_desc),
                modifier = Modifier.fillMaxSize()
            )
            return
        }
        Column(Modifier.fillMaxHeight().padding(16.dp)) {
            Text(
                stringResource(R.string.details),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(12.dp))
            SectionCard(title = "arquivo-exemplo.zip") {
                InfoRow(stringResource(R.string.folder), "Download/FluxDL")
                InfoRow(stringResource(R.string.connections), "8")
            }
        }
    }

    @Composable
    private fun Frame(themeMode: String, widthDp: Int, withSelection: Boolean) {
        FluxTheme(AppSettings(themeMode = themeMode)) {
            Surface(color = MaterialTheme.colorScheme.background) {
                Box(Modifier.width(widthDp.dp).height(640.dp)) {
                    if (isExpandedListDetail(widthDp)) {
                        Row(Modifier.fillMaxSize()) {
                            ListPane(
                                selected = withSelection,
                                modifier = Modifier.width(
                                    listPaneWidthDp(widthDp).dp
                                )
                            )
                            VerticalDivider(
                                color = MaterialTheme
                                    .colorScheme.outlineVariant
                            )
                            Box(Modifier.weight(1f).fillMaxHeight()) {
                                DetailPaneContent(withSelection)
                            }
                        }
                    } else {
                        ListPane(
                            selected = false,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }

    private fun capture(
        name: String,
        themeMode: String,
        widthDp: Int,
        withSelection: Boolean = true
    ) {
        composeRule.setContent { Frame(themeMode, widthDp, withSelection) }
        // No expandido o nome aparece na lista E no detalhe.
        composeRule.onAllNodesWithText("arquivo-exemplo.zip")[0]
            .assertIsDisplayed()
        if (isExpandedListDetail(widthDp) && !withSelection) {
            composeRule.onNodeWithText(
                "Nenhum download selecionado"
            ).assertIsDisplayed()
        }
        composeRule.onRoot()
            .captureRoboImage("src/test/snapshots/images/$name.png")
    }

    @Test fun listDetail_compact_dark() =
        capture("list_detail_compact_dark", "DARK", widthDp = 360)

    @Test fun listDetail_compact_light() =
        capture("list_detail_compact_light", "LIGHT", widthDp = 360)

    @Test fun listDetail_expanded_dark() =
        capture("list_detail_expanded_dark", "DARK", widthDp = 1000)

    @Test fun listDetail_expanded_light() =
        capture("list_detail_expanded_light", "LIGHT", widthDp = 1000)

    @Test fun listDetail_expanded_dark_empty() = capture(
        "list_detail_expanded_dark_empty", "DARK",
        widthDp = 1000, withSelection = false
    )
}
