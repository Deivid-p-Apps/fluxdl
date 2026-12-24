package com.deividpapps.fluxdl.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Tab
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.BrowserHistoryEntry

/** Sheets do navegador: histórico e menu (coletor em PageGrabberSheet). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SheetHeader(title: String, onDismiss: () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f)
        )
        IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
            Icon(
                Icons.Filled.Close,
                contentDescription = stringResource(
                    R.string.browser_close_named, title
                )
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HistorySheet(
    entries: List<BrowserHistoryEntry>,
    onDismiss: () -> Unit,
    onClear: () -> Unit,
    onOpen: (BrowserHistoryEntry) -> Unit,
    incognito: Boolean = false
) {
    val sheetMaxHeight = (LocalConfiguration.current.screenHeightDp * 0.88f).dp
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = sheetMaxHeight)
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
        ) {
            SheetHeader(stringResource(R.string.browser_history), onDismiss)
            if (entries.isEmpty()) {
                // Na anônima o vazio é por desenho, não falta de
                // uso: texto próprio, sem fingir histórico vazio.
                BrowserEmptyState(
                    icon = Icons.Filled.History,
                    title = stringResource(
                        if (incognito) {
                            R.string.browser_history_incognito_title
                        } else {
                            R.string.browser_history_empty_title
                        }
                    ),
                    description = stringResource(
                        if (incognito) {
                            R.string.browser_history_incognito_desc
                        } else {
                            R.string.browser_history_empty
                        }
                    )
                )
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(
                        onClick = onClear,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.browser_clear_history))
                    }
                }
                Column(
                    Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                ) {
                    entries.forEach { entry ->
                        HistoryRow(entry = entry) { onOpen(entry) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MenuSectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 16.dp, bottom = 4.dp)
    )
}

@Composable
internal fun MenuRow(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    subtitle: String? = null,
    onClick: () -> Unit
) {
    val color = if (enabled) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .semantics(mergeDescendants = true) {
                contentDescription =
                    if (subtitle == null) label else "$label. $subtitle"
            }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = color
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MenuSheet(
    blockedCount: Int,
    pageTitle: String,
    pageHost: String,
    canUsePage: Boolean,
    desktopMode: Boolean,
    isFavorite: Boolean = false,
    favoriteCount: Int = 0,
    incognito: Boolean = false,
    onDismiss: () -> Unit,
    onDownloadCurrent: () -> Unit,
    onCopyLink: () -> Unit,
    onShareLink: () -> Unit,
    onOpenExternal: () -> Unit,
    onVideos: () -> Unit,
    videoCount: Int,
    onLinks: () -> Unit,
    linkCount: Int,
    onTabs: () -> Unit,
    onNewTab: () -> Unit,
    onNewIncognitoTab: () -> Unit = {},
    onToggleFavorite: () -> Unit = {},
    onFavorites: () -> Unit = {},
    onHistory: () -> Unit,
    onHome: () -> Unit,
    onDesktopMode: (Boolean) -> Unit,
    onClearHistory: () -> Unit
) {
    val sheetMaxHeight = (LocalConfiguration.current.screenHeightDp * 0.9f).dp
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = sheetMaxHeight)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
        ) {
            SheetHeader(stringResource(R.string.browser_menu), onDismiss)

            if (incognito) {
                // Rótulo + limites também com página aberta: quem
                // entrou na anônima e já navegou não vê a home de novo.
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Filled.VisibilityOff,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(
                            R.string.browser_incognito_menu_title
                        ),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(
                        R.string.browser_incognito_limits_short
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Página atual no topo do menu (o título saiu com a barra dupla).
            if (pageHost.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = pageTitle.ifBlank { pageHost },
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = pageHost,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            MenuSectionLabel(stringResource(R.string.browser_menu_page))
            MenuRow(
                if (isFavorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                stringResource(
                    if (isFavorite) {
                        R.string.browser_favorite_remove_current
                    } else {
                        R.string.browser_favorite_add_current
                    }
                ),
                enabled = canUsePage,
                onClick = onToggleFavorite
            )
            MenuRow(
                Icons.Filled.Download,
                stringResource(R.string.browser_download_current),
                enabled = canUsePage,
                onClick = onDownloadCurrent
            )
            MenuRow(
                Icons.Filled.ContentCopy,
                stringResource(R.string.browser_copy_link),
                enabled = canUsePage,
                onClick = onCopyLink
            )
            MenuRow(
                Icons.Filled.Share,
                stringResource(R.string.browser_share_link),
                enabled = canUsePage,
                onClick = onShareLink
            )
            MenuRow(
                Icons.Filled.OpenInBrowser,
                stringResource(R.string.browser_open_external),
                enabled = canUsePage,
                onClick = onOpenExternal
            )

            HorizontalDivider(Modifier.padding(top = 12.dp))
            MenuSectionLabel(stringResource(R.string.browser_menu_navigation))
            MenuRow(
                Icons.Filled.Movie,
                if (videoCount > 0) {
                    stringResource(
                        R.string.browser_menu_with_count,
                        stringResource(R.string.browser_videos_title),
                        videoCount
                    )
                } else {
                    stringResource(R.string.browser_videos_title)
                },
                onClick = onVideos
            )
            MenuRow(
                Icons.Filled.Link,
                if (linkCount > 0) {
                    stringResource(
                        R.string.browser_menu_with_count,
                        stringResource(R.string.browser_found_links),
                        linkCount
                    )
                } else {
                    stringResource(R.string.browser_found_links)
                },
                onClick = onLinks
            )
            MenuRow(
                Icons.Filled.Tab,
                stringResource(R.string.browser_tabs),
                onClick = onTabs
            )
            MenuRow(
                Icons.Filled.Star,
                if (favoriteCount > 0) {
                    stringResource(
                        R.string.browser_menu_with_count,
                        stringResource(R.string.browser_favorites),
                        favoriteCount
                    )
                } else {
                    stringResource(R.string.browser_favorites)
                },
                onClick = onFavorites
            )
            MenuRow(
                Icons.Filled.Add,
                stringResource(R.string.browser_new_tab),
                onClick = onNewTab
            )
            MenuRow(
                Icons.Filled.VisibilityOff,
                stringResource(R.string.browser_new_incognito_tab),
                subtitle = stringResource(
                    R.string.browser_incognito_limits_short
                ),
                onClick = onNewIncognitoTab
            )
            MenuRow(
                Icons.Filled.History,
                stringResource(R.string.browser_history),
                onClick = onHistory
            )
            MenuRow(
                Icons.Filled.Home,
                stringResource(R.string.browser_home),
                onClick = onHome
            )

            HorizontalDivider(Modifier.padding(top = 12.dp))
            MenuSectionLabel(stringResource(R.string.browser_menu_options))
            // Linha inteira alterna (rótulo incluso), um nó Switch só:
            // antes só o interruptor respondia ao toque.
            Row(
                Modifier
                    .fillMaxWidth()
                    .toggleable(
                        value = desktopMode,
                        role = Role.Switch,
                        onValueChange = onDesktopMode
                    )
                    .heightIn(min = 52.dp)
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Filled.Language,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.browser_desktop_mode_tab),
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Text(
                        text = stringResource(
                            R.string.browser_desktop_mode_tab_desc
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(checked = desktopMode, onCheckedChange = null)
            }
            MenuRow(
                Icons.Filled.Close,
                stringResource(R.string.browser_clear_history),
                onClick = onClearHistory
            )

            HorizontalDivider(Modifier.padding(top = 12.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) {}
                    .padding(horizontal = 8.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Filled.Shield,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(16.dp))
                Text(
                    text = stringResource(R.string.browser_blocked_count, blockedCount),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
