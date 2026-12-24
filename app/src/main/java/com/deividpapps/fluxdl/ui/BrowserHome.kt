package com.deividpapps.fluxdl.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.BrowserFavorite
import com.deividpapps.fluxdl.data.BrowserHistoryEntry
import com.deividpapps.fluxdl.data.browserSuggestions
import com.deividpapps.fluxdl.data.hostFromUrl

/** Página inicial interna do navegador e atalhos. */
internal data class BrowserShortcut(val label: String, val url: String)

/**
 * Atalhos da página inicial. Nomes próprios iguais nos dois
 * idiomas ficam literais; Wikipédia/Wikipedia vem de
 * strings.xml (paridade pt/en).
 */
@Composable
internal fun browserShortcuts(): List<BrowserShortcut> = listOf(
    BrowserShortcut("Google", "https://www.google.com/"),
    BrowserShortcut("YouTube", "https://www.youtube.com/"),
    BrowserShortcut("GitHub", "https://github.com/"),
    BrowserShortcut(
        stringResource(R.string.wikipedia),
        "https://www.wikipedia.org/"
    )
)

/** Página inicial interna limpa: marca, busca grande, atalhos e recentes. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BrowserHome(
    history: List<BrowserHistoryEntry>,
    onNavigate: (String) -> Unit,
    onClearHistory: () -> Unit,
    favorites: List<BrowserFavorite> = emptyList(),
    incognito: Boolean = false,
    tabId: String = "",
    onManageFavorites: () -> Unit = {}
) {
    // Query chaveada por guia+modo: o que foi digitado na home
    // anônima não aparece na home normal (nem em outra guia) ao
    // trocar de guia — a composição é a mesma, o estado não.
    var query by remember(tabId, incognito) { mutableStateOf("") }
    val shortcuts = browserShortcuts()
    val searchFieldLabel = stringResource(R.string.browser_address_label)
    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxSize()
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                modifier = Modifier.size(72.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Filled.Download,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(36.dp)
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                text = "FluxDL",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.browser_home_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            if (incognito) {
                Spacer(Modifier.height(16.dp))
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        Modifier.padding(14.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            Icons.Filled.VisibilityOff,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme
                                .onSecondaryContainer,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = stringResource(
                                    R.string.browser_incognito_home_title
                                ),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme
                                    .onSecondaryContainer
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = stringResource(
                                    R.string.browser_incognito_home_desc
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSecondaryContainer
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = {
                    Text(
                        stringResource(R.string.browser_address_hint),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                leadingIcon = {
                    Icon(
                        Icons.Filled.Search,
                        contentDescription = null
                    )
                },
                singleLine = true,
                shape = MaterialTheme.shapes.extraLarge,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Go
                ),
                keyboardActions = KeyboardActions(onGo = { onNavigate(query) }),
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    .semantics {
                        contentDescription = searchFieldLabel
                    }
            )
            if (query.isNotBlank()) {
                val suggestions = browserSuggestions(
                    // Guia anônima: histórico não sugere nada (quem
                    // chama já passa vazio; aqui é a segunda trava).
                    if (incognito) emptyList() else history,
                    favorites.map { it.name to it.url } +
                        shortcuts.map { it.label to it.url },
                    query
                )
                if (suggestions.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(vertical = 4.dp)) {
                            suggestions.forEach { suggestion ->
                                SuggestionRow(
                                    title = suggestion.title,
                                    url = suggestion.url,
                                    isShortcut = suggestion.isShortcut
                                ) { onNavigate(suggestion.url) }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(28.dp))
            Text(
                text = stringResource(R.string.browser_shortcuts),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(12.dp))
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                // Em 320dp sobram 272dp: 4 itens de 76dp estouravam a
                // linha. Item encolhe até caber, teto de 76dp no resto.
                val itemWidth = minOf(76.dp, maxWidth / shortcuts.size)
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                shortcuts.forEach { shortcut ->
                    val shortcutDescription = stringResource(
                        R.string.browser_shortcut_description, shortcut.label
                    ) + ", " + (hostFromUrl(shortcut.url) ?: shortcut.url)
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .width(itemWidth)
                            .clip(MaterialTheme.shapes.medium)
                            .semantics(mergeDescendants = true) {
                                contentDescription = shortcutDescription
                            }
                            .clickable(role = Role.Button) { onNavigate(shortcut.url) }
                            .padding(vertical = 8.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.size(56.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = shortcut.label.take(1),
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = shortcut.label,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                }
            }
            if (favorites.isNotEmpty()) {
                Spacer(Modifier.height(28.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.browser_favorites),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = onManageFavorites,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(
                            stringResource(
                                R.string.browser_favorites_manage
                            )
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    favorites.forEach { favorite ->
                        val favoriteHost = hostFromUrl(favorite.url)
                        val favoriteDescription = stringResource(
                            R.string.browser_favorite_open, favorite.name
                        ) + if (
                            favoriteHost != null &&
                            favoriteHost != favorite.name
                        ) {
                            ", " + favoriteHost
                        } else {
                            ""
                        }
                        Surface(
                            shape = MaterialTheme.shapes.extraLarge,
                            color = MaterialTheme.colorScheme
                                .surfaceVariant,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                // 320dp: nome longo não estoura a
                                // largura; corta com reticências.
                                .widthIn(max = 272.dp)
                                .clip(MaterialTheme.shapes.extraLarge)
                                .semantics(mergeDescendants = true) {
                                    contentDescription =
                                        favoriteDescription
                                }
                                .clickable(role = Role.Button) {
                                    onNavigate(favorite.url)
                                }
                        ) {
                            Row(
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .padding(
                                        horizontal = 14.dp, vertical = 10.dp
                                    ),
                                verticalAlignment =
                                    Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Filled.Star,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme
                                        .primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = favorite.name,
                                    style = MaterialTheme.typography
                                        .labelLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
            // Recentes não existem na guia anônima: nem a seção.
            if (!incognito) {
            Spacer(Modifier.height(28.dp))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.browser_recent),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                if (history.isNotEmpty()) {
                    TextButton(onClick = onClearHistory) {
                        Text(stringResource(R.string.browser_clear_history))
                    }
                }
            }
            if (history.isEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.browser_no_recent),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                history.take(8).forEach { entry ->
                    HistoryRow(entry = entry) { onNavigate(entry.url) }
                }
            }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
