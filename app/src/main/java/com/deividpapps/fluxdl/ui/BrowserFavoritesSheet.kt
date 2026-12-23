package com.deividpapps.fluxdl.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.BROWSER_MAX_FAVORITES
import com.deividpapps.fluxdl.data.BrowserFavorite
import com.deividpapps.fluxdl.data.FavoriteUndo
import com.deividpapps.fluxdl.data.FavoriteWriteResult
import com.deividpapps.fluxdl.data.formatAddressForDisplay

/** Texto humano do resultado de escrita de favorito (null = sucesso). */
@Composable
internal fun favoriteWriteErrorText(result: FavoriteWriteResult): String? =
    when (result) {
        FavoriteWriteResult.OK -> null
        FavoriteWriteResult.ALREADY_EXISTS ->
            stringResource(R.string.browser_favorite_duplicate)
        FavoriteWriteResult.LIMIT_REACHED -> stringResource(
            R.string.browser_favorite_limit, BROWSER_MAX_FAVORITES
        )
        FavoriteWriteResult.INVALID_URL ->
            stringResource(R.string.browser_favorite_invalid_url)
        FavoriteWriteResult.NOT_FOUND ->
            stringResource(R.string.browser_favorite_not_found)
    }

/**
 * Gerenciador de favoritos: abrir na guia atual (toque), abrir em
 * nova guia, editar nome/URL, excluir com Snackbar de desfazer e
 * criar manualmente. A decisão (dedupe/teto/sanitize) é da camada
 * de dados; aqui só exibe e roteia.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FavoritesSheet(
    favorites: List<BrowserFavorite>,
    onDismiss: () -> Unit,
    onOpen: (BrowserFavorite, Boolean) -> Unit,
    onAdd: (String, String) -> FavoriteWriteResult,
    onUpdate: (String, String, String) -> FavoriteWriteResult,
    onRemove: (BrowserFavorite) -> Unit,
    // Desfazer pendente mora FORA da folha (BrowserScreen, em
    // saved-state): fechar a folha transfere pro Snackbar do app e
    // rotacionar não mata. Aqui ele é só um banner inline — segunda
    // remoção substitui o banner, sem fila nem trava por mensagem.
    pendingUndo: FavoriteUndo?,
    // Aviso do desfazer que não coube/expirou (Snackbar atrás da
    // folha não aparece; o aviso mora aqui).
    undoNotice: String? = null,
    onUndo: () -> Unit
) {
    val sheetMaxHeight = (LocalConfiguration.current.screenHeightDp * 0.88f).dp
    // Diálogo aberto sobrevive à rotação (URL em edição, não objeto).
    var editingUrl by rememberSaveable { mutableStateOf<String?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }
    val editing = favorites.firstOrNull { it.url == editingUrl }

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
                SheetHeader(
                    stringResource(R.string.browser_favorites), onDismiss
                )
                if (favorites.isEmpty()) {
                    BrowserEmptyState(
                        icon = Icons.Filled.Star,
                        title = stringResource(
                            R.string.browser_favorites_empty_title
                        ),
                        description = stringResource(
                            R.string.browser_favorites_empty
                        )
                    )
                } else {
                    Text(
                        text = pluralStringResource(
                            R.plurals.browser_favorites_count_plural,
                            favorites.size,
                            favorites.size
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(4.dp))
                    Column(
                        Modifier
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState())
                    ) {
                        favorites.forEach { favorite ->
                            FavoriteRow(
                                favorite = favorite,
                                onOpen = { onOpen(favorite, false) },
                                onOpenNewTab = { onOpen(favorite, true) },
                                onEdit = { editingUrl = favorite.url },
                                onDelete = { onRemove(favorite) }
                            )
                        }
                    }
                }
                if (undoNotice != null) {
                    Spacer(Modifier.height(12.dp))
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth()
                            .semantics {
                                liveRegion = LiveRegionMode.Polite
                            }
                    ) {
                        Text(
                            text = undoNotice,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme
                                .onErrorContainer,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
                if (pendingUndo != null) {
                    Spacer(Modifier.height(12.dp))
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.inverseSurface,
                        modifier = Modifier.fillMaxWidth()
                            .semantics {
                                liveRegion = LiveRegionMode.Polite
                            }
                    ) {
                        Row(
                            Modifier.padding(
                                start = 16.dp, end = 8.dp,
                                top = 8.dp, bottom = 8.dp
                            ),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.browser_favorite_removed_named,
                                    pendingUndo.favorite.name
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme
                                    .inverseOnSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = onUndo,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(
                                    stringResource(
                                        R.string.browser_favorite_undo
                                    ),
                                    color = MaterialTheme.colorScheme
                                        .inversePrimary
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = { creating = true },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.browser_favorite_add))
                }
            }
    }

    if (creating) {
        FavoriteEditDialog(
            title = stringResource(R.string.browser_favorite_add),
            initialName = "",
            initialUrl = "",
            onDismiss = { creating = false },
            onSave = { name, url -> onAdd(name, url) },
            onSaved = { creating = false }
        )
    }
    editing?.let { favorite ->
        FavoriteEditDialog(
            title = stringResource(R.string.browser_favorite_edit),
            initialName = favorite.name,
            initialUrl = favorite.url,
            onDismiss = { editingUrl = null },
            onSave = { name, url -> onUpdate(favorite.url, name, url) },
            onSaved = { editingUrl = null }
        )
    }
}

@Composable
private fun FavoriteRow(
    favorite: BrowserFavorite,
    onOpen: () -> Unit,
    onOpenNewTab: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val displayUrl = formatAddressForDisplay(favorite.url)
    val openDescription = stringResource(
        R.string.browser_favorite_open, favorite.name
    ) + ", " + displayUrl
    // 320dp: avatar sai pra nome/endereço não espremerem entre os
    // três alvos de 48dp (alvo não encolhe, enfeite sim).
    val showAvatar = LocalConfiguration.current.screenWidthDp >= 360
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            Modifier.weight(1f)
                .clip(MaterialTheme.shapes.small)
                .semantics(mergeDescendants = true) {
                    contentDescription = openDescription
                }
                .clickable(role = Role.Button, onClick = onOpen)
                .heightIn(min = 56.dp)
                .padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (showAvatar) Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(44.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Filled.Star,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
            if (showAvatar) Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = favorite.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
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
        IconButton(onClick = onOpenNewTab, modifier = Modifier.size(48.dp)) {
            Icon(
                Icons.Filled.OpenInNew,
                contentDescription = stringResource(
                    R.string.browser_favorite_open_new_tab, favorite.name
                )
            )
        }
        IconButton(onClick = onEdit, modifier = Modifier.size(48.dp)) {
            Icon(
                Icons.Filled.Edit,
                contentDescription = stringResource(
                    R.string.browser_favorite_edit_named, favorite.name
                )
            )
        }
        IconButton(onClick = onDelete, modifier = Modifier.size(48.dp)) {
            Icon(
                Icons.Filled.Delete,
                contentDescription = stringResource(
                    R.string.browser_favorite_delete_named, favorite.name
                ),
                tint = MaterialTheme.colorScheme.error
            )
        }
    }
}

/** Criar/editar favorito: erro de validação fica no diálogo, humano. */
@Composable
private fun FavoriteEditDialog(
    title: String,
    initialName: String,
    initialUrl: String,
    onDismiss: () -> Unit,
    onSave: (String, String) -> FavoriteWriteResult,
    onSaved: () -> Unit
) {
    // Campos em saved-state chaveados pelo favorito: rotacionar com
    // o diálogo aberto não apaga o que foi digitado.
    var name by rememberSaveable(initialUrl) {
        mutableStateOf(initialName)
    }
    var url by rememberSaveable(initialUrl) {
        mutableStateOf(initialUrl)
    }
    var errorName by rememberSaveable(initialUrl) {
        mutableStateOf<String?>(null)
    }
    val errorResult = errorName?.let {
        runCatching { FavoriteWriteResult.valueOf(it) }.getOrNull()
    }
    val errorText = errorResult?.let { favoriteWriteErrorText(it) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = {
                        Text(stringResource(R.string.browser_favorite_name))
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = url,
                    onValueChange = {
                        url = it
                        errorName = null
                    },
                    label = {
                        Text(stringResource(R.string.browser_favorite_url))
                    },
                    singleLine = true,
                    isError = errorText != null,
                    supportingText = errorText?.let { { Text(it) } },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri
                    ),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val result = onSave(name, url)
                    if (result == FavoriteWriteResult.OK) {
                        onSaved()
                    } else {
                        errorName = result.name
                    }
                },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.browser_favorite_save))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}
