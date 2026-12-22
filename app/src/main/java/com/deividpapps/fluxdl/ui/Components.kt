package com.deividpapps.fluxdl.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.DownloadCategory
import com.deividpapps.fluxdl.data.UiDownload

fun statusResId(status: String): Int = when (status) {
    "DOWNLOADING" -> R.string.status_downloading
    "VERIFYING" -> R.string.status_verifying
    "QUEUED" -> R.string.status_queued
    "SCHEDULED" -> R.string.status_scheduled
    "PAUSED" -> R.string.status_paused
    "COMPLETED" -> R.string.status_completed
    "FAILED" -> R.string.status_failed
    "CANCELLED" -> R.string.status_cancelled
    else -> R.string.status_queued
}

/** Chip de status theme-aware (containers do tema, funciona claro/escuro). */
@Composable
fun StatusChip(status: String) {
    val scheme = MaterialTheme.colorScheme
    val (bg, fg) = when (status) {
        "DOWNLOADING", "VERIFYING" -> scheme.primaryContainer to scheme.onPrimaryContainer
        "COMPLETED" -> scheme.secondaryContainer to scheme.onSecondaryContainer
        "FAILED" -> scheme.errorContainer to scheme.onErrorContainer
        "PAUSED" -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        else -> scheme.surfaceVariant to scheme.onSurfaceVariant
    }
    Surface(color = bg, shape = RoundedCornerShape(50)) {
        Text(
            text = stringResource(statusResId(status)),
            color = fg,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

fun categoryIcon(category: DownloadCategory): ImageVector = when (category) {
    DownloadCategory.VIDEO -> Icons.Filled.Movie
    DownloadCategory.AUDIO -> Icons.Filled.MusicNote
    DownloadCategory.DOCUMENT -> Icons.Filled.Description
    DownloadCategory.ARCHIVE -> Icons.Filled.Archive
    DownloadCategory.APK -> Icons.Filled.Android
    DownloadCategory.OTHER -> Icons.Filled.InsertDriveFile
}

fun categoryLabelRes(category: DownloadCategory): Int = when (category) {
    DownloadCategory.VIDEO -> R.string.cat_videos
    DownloadCategory.AUDIO -> R.string.cat_audios
    DownloadCategory.DOCUMENT -> R.string.cat_documents
    DownloadCategory.ARCHIVE -> R.string.cat_archives
    DownloadCategory.APK -> R.string.cat_apks
    DownloadCategory.OTHER -> R.string.cat_others
}

/** Ícone em quadrado arredondado tingido (categorias, configurações). */
@Composable
fun IconTile(
    icon: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp
) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.size(size)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(size * 0.55f)
            )
        }
    }
}

/** Ícone em caixinha arredondada, por categoria/tipo de arquivo. */
@Composable
fun CategoryBadge(category: DownloadCategory, modifier: Modifier = Modifier, size: Dp = 44.dp) {
    IconTile(
        icon = categoryIcon(category),
        contentDescription = stringResource(categoryLabelRes(category)),
        modifier = modifier,
        size = size
    )
}

/** Barra de progresso com marcas dos segmentos do Rust. */
@Composable
fun SegmentedProgress(download: UiDownload, modifier: Modifier = Modifier, height: Dp = 8.dp) {
    val track = MaterialTheme.colorScheme.surfaceVariant
    val fill = MaterialTheme.colorScheme.primary
    val tick = MaterialTheme.colorScheme.background.copy(alpha = 0.55f)
    Canvas(modifier = modifier.fillMaxWidth().height(height)) {
        val w = size.width
        val h = size.height
        drawRoundRect(
            color = track,
            cornerRadius = CornerRadius(h / 2, h / 2),
            size = Size(w, h)
        )
        val fraction = download.percent / 100f
        if (fraction > 0f) {
            drawRoundRect(
                color = fill,
                cornerRadius = CornerRadius(h / 2, h / 2),
                size = Size(w * fraction, h)
            )
        }
        val segments = download.segmentsTotal
        if (segments in 2..200) {
            var i = 1
            while (i < segments) {
                val x = w * i / segments
                drawLine(
                    color = tick,
                    start = Offset(x, 1f),
                    end = Offset(x, h - 1f),
                    strokeWidth = 1.5f
                )
                i++
            }
        }
    }
}

/** Gráfico de velocidade em matriz de pontos (referência do app escuro). */
@Composable
fun DotSpeedGraph(
    historyKbPerSec: List<Float>,
    modifier: Modifier = Modifier,
    height: Dp = 92.dp,
    maxPoints: Int = 42
) {
    val accent = MaterialTheme.colorScheme.primary
    val faint = accent.copy(alpha = 0.14f)
    val values = historyKbPerSec.takeLast(maxPoints)
    Canvas(modifier = modifier.fillMaxWidth().height(height)) {
        val cols = maxPoints
        val rows = 7
        val cellW = size.width / cols
        val cellH = size.height / rows
        val radius = minOf(cellW, cellH) * 0.30f
        val peak = (values.maxOrNull() ?: 1f).coerceAtLeast(1f)
        val offsetCols = cols - values.size
        for (c in 0 until cols) {
            val v = if (c < offsetCols) 0f else values[c - offsetCols]
            val level = (v / peak * rows).toInt().coerceIn(0, rows)
            for (r in 0 until rows) {
                val fromBottom = r
                val isOn = fromBottom < level
                val cx = cellW * c + cellW / 2f
                val cy = size.height - cellH * fromBottom - cellH / 2f
                drawCircle(
                    color = if (isOn) accent else faint,
                    radius = radius,
                    center = Offset(cx, cy)
                )
            }
        }
    }
}

/** Linha de velocidade simples para os Detalhes. */
@Composable
fun SpeedLineGraph(
    historyKbPerSec: List<Float>,
    modifier: Modifier = Modifier,
    height: Dp = 80.dp
) {
    val accent = MaterialTheme.colorScheme.primary
    val values = historyKbPerSec.takeLast(60)
    Canvas(modifier = modifier.fillMaxWidth().height(height)) {
        if (values.size < 2) {
            drawLine(
                accent.copy(alpha = 0.35f),
                Offset(0f, size.height / 2),
                Offset(size.width, size.height / 2),
                strokeWidth = 2f,
                cap = StrokeCap.Round
            )
            return@Canvas
        }
        val peak = (values.maxOrNull() ?: 1f).coerceAtLeast(1f)
        val dx = size.width / (values.size - 1).coerceAtLeast(1)
        val path = Path()
        values.forEachIndexed { index, v ->
            val x = index * dx
            val y = size.height - (v / peak * size.height * 0.92f) - size.height * 0.04f
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, accent.copy(alpha = 0.18f), style = Stroke(width = 10f))
        drawPath(
            path, accent,
            style = Stroke(width = 3f, cap = StrokeCap.Round)
        )
    }
}

@Composable
fun SectionCard(
    title: String?,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        ),
        shape = MaterialTheme.shapes.large
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            if (!title.isNullOrBlank()) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
            }
            content()
        }
    }
}

@Composable
fun InfoRow(label: String, value: String, modifier: Modifier = Modifier) {
    Row(modifier = modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1.4f)
        )
    }
}

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.size(72.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(36.dp)
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(text = title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(20.dp))
            androidx.compose.material3.Button(onClick = onAction) {
                Text(actionLabel)
            }
        }
    }
}

/** Cabeçalho de seção reutilizado em todas as telas. */
@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(top = 8.dp, bottom = 4.dp)
    )
}

/**
 * Linha padrão de configuração/lista: ícone opcional em tile, título,
 * subtítulo resumindo o valor atual e controle/chevron à direita.
 * Alvo de toque >= 56dp.
 */
@Composable
fun SettingsRow(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    showChevron: Boolean = false,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                when {
                    // Linha clicável: um nó só pro TalkBack, com papel de botão
                    // (título+subtítulo são o rótulo; ícone/chevron decorativos).
                    onClick != null -> Modifier.clickable(
                        role = Role.Button, onClick = onClick
                    )
                    // Linha com controle (switch): funde rótulo e controle num
                    // nó só, pro TalkBack anunciar o que o switch liga/desliga.
                    trailing != null -> Modifier.semantics(mergeDescendants = true) {}
                    else -> Modifier
                }
            )
            .heightIn(min = 56.dp)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            IconTile(icon = icon, contentDescription = null)
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
        }
        if (showChevron) {
            Icon(
                Icons.Filled.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Divisor padrão entre linhas de uma seção. */
@Composable
fun RowDivider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

/**
 * Linha de checkbox dos diálogos de exclusão: texto clicável junto da caixa,
 * semântica fundida num nó só (role Checkbox + estado), alvo >= 48dp.
 */
@Composable
fun DeleteFileCheckboxRow(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(
                value = checked,
                role = Role.Checkbox,
                onValueChange = onCheckedChange
            )
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Spacer(Modifier.width(8.dp))
        Text(
            text = stringResource(R.string.delete_file_too),
            style = MaterialTheme.typography.bodyMedium
        )
    }
}
