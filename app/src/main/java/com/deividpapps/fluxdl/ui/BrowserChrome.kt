package com.deividpapps.fluxdl.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Language
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.BrowserHistoryEntry
import com.deividpapps.fluxdl.data.formatAddressForDisplay

/** Chrome do navegador: item da barra inferior, erro, histórico e sugestões. */

/**
 * Item da barra inferior flutuante do navegador (cartão em
 * BrowserScreen, anatomia do SectionCard: surfaceContainerHigh +
 * borda outlineVariant + raio large).
 *
 * Hierarquia sem cor fora do Theme.kt: Downloads é o destino
 * principal do app e ganha pill primaryContainer (mesmo par do
 * IconTile/ação primária do card); os demais são ícone onSurface +
 * rótulo onSurfaceVariant; desabilitado é onSurfaceVariant a 38%
 * (padrão M3) e não clica nem finge clique. [emphasized] é só
 * visual — não é estado "selecionado" pro TalkBack, porque
 * Downloads sai do navegador em vez de ser a aba atual.
 *
 * 320dp: barra com margem 8+8, borda 1+1 e padding interno 4+4
 * deixa 294dp pros 6 itens = 49dp cada (alvo >= 48dp) e altura
 * mínima de 62dp. Fonte grande: rótulo quebra em até 2 linhas e a
 * barra cresce, sem elipsar a ação.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BottomNavItem(
    icon: ImageVector,
    label: String,
    accessibilityLabel: String = label,
    enabled: Boolean,
    emphasized: Boolean = false,
    modifier: Modifier = Modifier,
    badgeCount: Int = 0,
    // Ponto de alerta (pendência em guia de fundo): substitui o contador
    // porque pede decisão do usuário, não é só informação.
    alertDot: Boolean = false,
    onClick: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val iconColor = when {
        !enabled -> scheme.onSurfaceVariant.copy(alpha = 0.38f)
        emphasized -> scheme.onPrimaryContainer
        else -> scheme.onSurface
    }
    val labelColor = when {
        !enabled -> scheme.onSurfaceVariant.copy(alpha = 0.38f)
        emphasized -> scheme.onSurface
        else -> scheme.onSurfaceVariant
    }
    Column(
        modifier = modifier
            .clip(MaterialTheme.shapes.medium)
            .semantics(mergeDescendants = true) {
                // O contador do badge entra pelo accessibilityLabel de
                // quem chama (plural e significado corretos), nunca como
                // número solto depois do rótulo.
                contentDescription = accessibilityLabel
            }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 62.dp)
            .padding(horizontal = 2.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Top
    ) {
        // Pill do ícone: preenchida só no destino principal, como o
        // indicador do NavigationBar M3 — sem fingir seleção nos outros.
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                // background com shape em vez de clip: o badge do
                // BadgedBox transborda a pill e não pode ser cortado.
                .background(
                    color = if (emphasized && enabled) {
                        scheme.primaryContainer
                    } else {
                        androidx.compose.ui.graphics.Color.Transparent
                    },
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(50)
                )
                .padding(horizontal = 12.dp, vertical = 4.dp)
        ) {
            BadgedBox(
                badge = {
                    when {
                        // Alerta em error (pede decisão); contador em
                        // primary (informação), não o vermelho padrão
                        // do Badge pra tudo. Cor nunca é o único sinal:
                        // ponto x número e o rótulo TalkBack diferem.
                        // Offset pra dentro: em 320dp o badge não é
                        // cortado pelo clip do item.
                        alertDot -> Badge(
                            containerColor = scheme.error,
                            contentColor = scheme.onError,
                            modifier = Modifier.offset(x = (-4).dp, y = 2.dp)
                        )
                        badgeCount > 0 -> Badge(
                            containerColor = scheme.primary,
                            contentColor = scheme.onPrimary,
                            modifier = Modifier.offset(x = (-4).dp, y = 2.dp)
                        ) {
                            Text(if (badgeCount > 99) "99+" else badgeCount.toString())
                        }
                    }
                }
            ) {
                Icon(
                    icon, contentDescription = null, tint = iconColor,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
        Spacer(Modifier.height(3.dp))
        // Fonte grande: rótulo quebra em 2 linhas em vez de elipsar.
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (emphasized) FontWeight.SemiBold else FontWeight.Medium,
            color = labelColor,
            maxLines = 2,
            textAlign = TextAlign.Center,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp)
        )
    }
}

@Composable
internal fun BrowserErrorOverlay(
    message: String,
    onRetry: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.background.copy(alpha = 0.96f),
        modifier = Modifier.fillMaxSize()
    ) {
        Column(
            Modifier.fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                Icons.Filled.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(48.dp)
            )
            Spacer(Modifier.height(16.dp))
            Text(
                text = stringResource(R.string.browser_error_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(20.dp))
            Button(onClick = onRetry) {
                Text(stringResource(R.string.browser_retry))
            }
        }
    }
}

/**
 * Aviso de erro HTTP: banner no topo, NUNCA overlay — o corpo de um
 * 404/500 que renderizou continua visível, rolável e utilizável atrás.
 * Dispensável porque a página existe; erro de carga/SSL usa o overlay
 * sem "ver mesmo assim".
 */
@Composable
internal fun BrowserHttpErrorBanner(
    message: String,
    onRetry: () -> Unit,
    onDismiss: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shadowElevation = 6.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.ErrorOutline,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(
                    onClick = onRetry,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.browser_retry))
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.browser_dismiss_error))
                }
            }
        }
    }
}

@Composable
internal fun HistoryRow(entry: BrowserHistoryEntry, onClick: () -> Unit) {
    val displayUrl = formatAddressForDisplay(entry.url)
    val description = if (entry.title.isBlank() || entry.title == displayUrl) {
        displayUrl
    } else {
        "${entry.title}, $displayUrl"
    }
    Row(
        Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = description
            }
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            Icons.Filled.History,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = entry.title.ifBlank { displayUrl },
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = displayUrl,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun SuggestionRow(
    title: String,
    url: String,
    isShortcut: Boolean,
    onClick: () -> Unit
) {
    val displayUrl = formatAddressForDisplay(url)
    val description = if (isShortcut) {
        stringResource(R.string.browser_shortcut_description, title) +
            ", $displayUrl"
    } else if (title == displayUrl) {
        displayUrl
    } else {
        "$title, $displayUrl"
    }
    Row(
        Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = description
            }
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            if (isShortcut) Icons.Filled.Language else Icons.Filled.History,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = displayUrl,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** Estado vazio único das folhas: ícone, título e explicação centrados. */
@Composable
internal fun BrowserEmptyState(
    icon: ImageVector,
    title: String,
    description: String
) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 32.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(40.dp)
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}
