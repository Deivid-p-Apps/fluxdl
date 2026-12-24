package com.deividpapps.fluxdl.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Button
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.AutomationBlock
import com.deividpapps.fluxdl.data.TorrentWaitReason
import com.deividpapps.fluxdl.data.DownloadCategory
import com.deividpapps.fluxdl.data.UiDownload
import com.deividpapps.fluxdl.data.progressFraction

fun statusResId(status: String): Int = when (status) {
    "DOWNLOADING" -> R.string.status_downloading
    "VERIFYING" -> R.string.status_verifying
    "QUEUED" -> R.string.status_queued
    "SCHEDULED" -> R.string.status_scheduled
    "PAUSED" -> R.string.status_paused
    "COMPLETED" -> R.string.status_completed
    "FAILED" -> R.string.status_failed
    "CANCELLED" -> R.string.status_cancelled
    // Status do torrent na mesma lista/detalhe (chip único).
    "LIVE" -> R.string.torrent_status_live
    "INITIALIZING" -> R.string.torrent_status_initializing
    "SEEDING" -> R.string.torrent_status_seeding
    "FINISHED" -> R.string.torrent_status_finished
    "ERROR" -> R.string.torrent_status_error
    else -> R.string.status_queued
}

/** Ícone de cada status: cor nunca é o único sinal (daltonismo/TalkBack). */
fun statusIcon(status: String): ImageVector = when (status) {
    "DOWNLOADING", "VERIFYING" -> Icons.Filled.Sync
    "QUEUED" -> Icons.Filled.HourglassEmpty
    "SCHEDULED" -> Icons.Filled.Schedule
    "PAUSED" -> Icons.Filled.PauseCircle
    "COMPLETED" -> Icons.Filled.CheckCircle
    "FAILED" -> Icons.Filled.Error
    "CANCELLED" -> Icons.Filled.WarningAmber
    "LIVE", "INITIALIZING" -> Icons.Filled.Sync
    "SEEDING" -> Icons.Filled.Upload
    "FINISHED" -> Icons.Filled.CheckCircle
    "ERROR" -> Icons.Filled.Error
    else -> Icons.Filled.HourglassEmpty
}

/**
 * Chip de status theme-aware, com ícone e transição de cor entre
 * estados. [highlighted] = sobre o card destacado
 * (primaryContainer): o fundo do chip caía a 1,00–1,11:1 contra
 * o card no claro (baixando é o próprio primaryContainer) e a
 * fronteira do chip sumia; contorno 1dp onPrimaryContainer
 * define a forma a >= 5,06:1 contra card e fundo do chip nos
 * 4 accents × claro/escuro (teste de contraste). Fora do card
 * destacado, chip idêntico ao de sempre, sem contorno.
 */
@Composable
fun StatusChip(
    status: String,
    automationBlock: AutomationBlock? = null,
    torrentWait: TorrentWaitReason? = null,
    highlighted: Boolean = false
) {
    val scheme = MaterialTheme.colorScheme
    val (bgTarget, fgTarget) = when (status) {
        "DOWNLOADING", "VERIFYING", "LIVE", "INITIALIZING", "SEEDING" ->
            scheme.primaryContainer to scheme.onPrimaryContainer
        "COMPLETED", "FINISHED" -> scheme.secondaryContainer to scheme.onSecondaryContainer
        "FAILED", "ERROR" -> scheme.errorContainer to scheme.onErrorContainer
        "PAUSED" -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        // Esperando automação usa o mesmo papel do pausado; o
        // rótulo/ícone é que dizem o motivo (cor nunca é o único sinal).
        else -> scheme.surfaceVariant to scheme.onSurfaceVariant
    }
    // Fundo animado lido só na fase de desenho (drawBehind): mudar de
    // status não recompõe o chip a cada frame da transição. O primeiro
    // plano vai direto ao alvo, sem animação própria.
    val bgState = animateColorAsState(bgTarget, tween(300), label = "statusChipBg")
    val fg = fgTarget
    Surface(
        color = Color.Transparent,
        shape = RoundedCornerShape(50),
        border = if (highlighted) {
            BorderStroke(1.dp, scheme.onPrimaryContainer)
        } else {
            null
        },
        modifier = Modifier.drawBehind {
            drawRoundRect(
                color = bgState.value,
                cornerRadius = CornerRadius(size.height / 2, size.height / 2)
            )
        }
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
            Icon(
                imageVector = if (torrentWait != null) {
                    Icons.Filled.HourglassEmpty
                } else if (automationBlock != null) {
                    Icons.Filled.Schedule
                } else {
                    statusIcon(status)
                },
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(14.dp)
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = stringResource(
                    when {
                        // Fila/teto é quem segura agora: rótulo dele
                        // vence o da automação e o status cru.
                        torrentWait != null ->
                            torrentWaitLabelRes(torrentWait)
                        automationBlock != null ->
                            automationBlockLabelRes(automationBlock)
                        else -> statusResId(status)
                    }
                ),
                color = fg,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}

/**
 * Tipo como detalhe discreto do card único: só o torrent ganha
 * marca (download comum é o padrão e não precisa de rótulo).
 * [highlighted] = sobre o card destacado: mesmo contorno 1dp
 * onPrimaryContainer do chip de status (surfaceVariant caía a
 * 1,04–1,11:1 contra o card no claro e a forma sumia).
 */
@Composable
fun TorrentKindChip(highlighted: Boolean = false) =
    KindChip(R.string.torrent_kind, Icons.Filled.Hub, highlighted)

/**
 * Marca discreta do vídeo em partes (HLS/DASH) no card/detalhe
 * únicos (mesma anatomia do chip Torrent): o formato real vai na
 * mensagem do item.
 */
@Composable
fun HlsKindChip(highlighted: Boolean = false) =
    KindChip(R.string.hls_kind, Icons.Filled.Movie, highlighted)

@Composable
fun DashKindChip(highlighted: Boolean = false) =
    KindChip(R.string.dash_kind, Icons.Filled.Movie, highlighted)

@Composable
private fun KindChip(
    labelRes: Int,
    icon: ImageVector,
    highlighted: Boolean
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        shape = RoundedCornerShape(50),
        border = if (highlighted) {
            BorderStroke(
                1.dp, MaterialTheme.colorScheme.onPrimaryContainer
            )
        } else {
            null
        }
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(14.dp)
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = stringResource(labelRes),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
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
    size: Dp = 44.dp,
    containerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer
) {
    Surface(
        color = containerColor,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.size(size)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = contentColor,
                modifier = Modifier.size(size * 0.55f)
            )
        }
    }
}

/** Badge por categoria: cada tipo tem seu par container/onContainer do tema. */
@Composable
fun CategoryBadge(category: DownloadCategory, modifier: Modifier = Modifier, size: Dp = 44.dp) {
    val scheme = MaterialTheme.colorScheme
    val (container, content) = when (category) {
        DownloadCategory.VIDEO -> scheme.primaryContainer to scheme.onPrimaryContainer
        DownloadCategory.AUDIO -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        DownloadCategory.DOCUMENT -> scheme.secondaryContainer to scheme.onSecondaryContainer
        DownloadCategory.ARCHIVE -> scheme.surfaceVariant to scheme.onSurfaceVariant
        DownloadCategory.APK -> scheme.primaryContainer to scheme.onPrimaryContainer
        DownloadCategory.OTHER -> scheme.surfaceVariant to scheme.onSurfaceVariant
    }
    IconTile(
        icon = categoryIcon(category),
        contentDescription = stringResource(categoryLabelRes(category)),
        modifier = modifier,
        size = size,
        containerColor = container,
        contentColor = content
    )
}

/**
 * Barra de progresso com marcas dos segmentos do Rust.
 * Fração animada entre atualizações, cor por status, estado indeterminado
 * honesto quando o total é desconhecido (nada de 0% parado) e semântica de
 * progresso pro TalkBack. A animação infinita só existe no indeterminado:
 * card comum não fica redesenhando pra sempre.
 */
@Composable
fun SegmentedProgress(
    download: UiDownload,
    modifier: Modifier = Modifier,
    height: Dp = 8.dp,
    highlighted: Boolean = false
) {
    SegmentedProgress(
        status = download.status,
        downloadedBytes = download.downloadedBytes,
        totalBytes = download.totalBytes,
        segments = download.segmentsTotal,
        isActive = download.isActive,
        modifier = modifier,
        height = height,
        highlighted = highlighted
    )
}

/**
 * Mesma barra para o item da lista única (torrent sem marcas de
 * segmento: [segments] 0/1 não desenha ticks). Visual idêntico ao
 * do download HTTP — tipo é detalhe, não outra anatomia.
 */
@Composable
fun SegmentedProgress(
    status: String,
    downloadedBytes: Long,
    totalBytes: Long,
    segments: Int,
    isActive: Boolean,
    modifier: Modifier = Modifier,
    height: Dp = 8.dp,
    // Card selecionado (primaryContainer): preenchimentos de
    // status já passam >= 4,5:1 contra o trilho nos 4 accents;
    // só o cancelado (outline) não passava e vira
    // onPrimaryContainer nesse estado. O trilho em si
    // (surfaceVariant) caía a 1,04–1,11:1 contra o card no
    // claro — a extensão da barra sumia — então destacado ganha
    // contorno 1dp onPrimaryContainer (>= 5,45:1 contra card e
    // trilho, 4 accents × claro/escuro; teste de contraste).
    highlighted: Boolean = false
) {
    val scheme = MaterialTheme.colorScheme
    val track = scheme.surfaceVariant
    val fillTarget = when (status) {
        "COMPLETED", "FINISHED", "SEEDING" -> scheme.secondary
        "FAILED", "ERROR" -> scheme.error
        "PAUSED" -> scheme.tertiary
        "CANCELLED" -> if (highlighted) {
            scheme.onPrimaryContainer
        } else {
            scheme.outline
        }
        else -> scheme.primary
    }
    val fillState = animateColorAsState(fillTarget, tween(300), label = "progressColor")
    val tick = scheme.background.copy(alpha = 0.55f)
    val fraction = progressFraction(
        downloadedBytes, totalBytes,
        // progressFraction conhece COMPLETED; concluído torrent idem.
        if (status == "FINISHED" || status == "SEEDING") "COMPLETED" else status
    )
    val animatedFractionState = animateFloatAsState(
        targetValue = fraction ?: 0f,
        animationSpec = tween(450),
        label = "progressFraction"
    )
    val outline = if (highlighted) scheme.onPrimaryContainer else null
    if (fraction == null && isActive) {
        IndeterminateProgress(
            track = track, fillState = fillState, tick = tick,
            outline = outline,
            segments = segments, modifier = modifier, height = height
        )
        return
    }
    val semanticsModifier = if (fraction != null) {
        Modifier.progressSemantics(fraction)
    } else {
        Modifier.progressSemantics()
    }
    // clip pill: Canvas não clipa o desenho aos bounds por conta própria.
    Canvas(
        modifier = modifier.fillMaxWidth().height(height)
            .clip(RoundedCornerShape(50)).then(semanticsModifier)
    ) {
        drawProgressTrack(track)
        val w = size.width
        val h = size.height
        // Leitura dos estados animados só aqui, na fase de desenho:
        // a animação de 450ms não recompõe a tela a cada frame.
        val animatedFraction = animatedFractionState.value
        if (animatedFraction > 0f) {
            drawRoundRect(
                color = fillState.value,
                cornerRadius = CornerRadius(h / 2, h / 2),
                size = Size((w * animatedFraction).coerceAtLeast(h), h)
            )
        }
        drawSegmentTicks(tick, segments)
        outline?.let { drawProgressOutline(it) }
    }
}

@Composable
private fun IndeterminateProgress(
    track: Color,
    fillState: State<Color>,
    tick: Color,
    outline: Color?,
    segments: Int,
    modifier: Modifier,
    height: Dp
) {
    val transition = rememberInfiniteTransition(label = "progressIndeterminate")
    val sweepState = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Restart),
        label = "progressSweep"
    )
    Canvas(
        modifier = modifier.fillMaxWidth().height(height)
            .clip(RoundedCornerShape(50)).progressSemantics()
    ) {
        drawProgressTrack(track)
        val w = size.width
        val h = size.height
        val segW = w * 0.35f
        // Sweep linear de -segW até w: o segmento entra e sai por inteiro,
        // sem parar nas bordas. O clip pill do modifier recorta o que está
        // fora da trilha (Canvas sozinho não clipa aos bounds). Sweep e
        // cor lidos só na fase de desenho.
        val x = sweepState.value * (w + segW) - segW
        drawRoundRect(
            color = fillState.value,
            cornerRadius = CornerRadius(h / 2, h / 2),
            topLeft = Offset(x, 0f),
            size = Size(segW.coerceAtMost(w), h)
        )
        drawSegmentTicks(tick, segments)
        outline?.let { drawProgressOutline(it) }
    }
}

/**
 * Contorno da barra sobre o card destacado, por cima de
 * trilho/preenchimento/ticks: define a extensão total da barra
 * mesmo com preenchimento parcial. Traço de 1dp centrado na
 * borda interna do pill (inset de meio traço), sem mudar a
 * altura nem o raio externo.
 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope
    .drawProgressOutline(color: Color) {
    val stroke = 1.dp.toPx()
    val inset = stroke / 2f
    drawRoundRect(
        color = color,
        topLeft = Offset(inset, inset),
        size = Size(size.width - stroke, size.height - stroke),
        cornerRadius = CornerRadius(
            (size.height - stroke) / 2f, (size.height - stroke) / 2f
        ),
        style = Stroke(width = stroke)
    )
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawProgressTrack(track: Color) {
    drawRoundRect(
        color = track,
        cornerRadius = CornerRadius(size.height / 2, size.height / 2),
        size = Size(size.width, size.height)
    )
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawSegmentTicks(
    tick: Color,
    segments: Int
) {
    if (segments in 2..200) {
        var i = 1
        while (i < segments) {
            val x = size.width * i / segments
            drawLine(
                color = tick,
                start = Offset(x, 1f),
                end = Offset(x, size.height - 1f),
                strokeWidth = 1.5f
            )
            i++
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
    val graphDescription = stringResource(R.string.speed_graph_description)
    Canvas(
        modifier = modifier.fillMaxWidth().height(height)
            .semantics { contentDescription = graphDescription }
    ) {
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
                    color = if (isOn) {
                        accent.copy(alpha = 0.45f + 0.55f * (fromBottom + 1) / rows)
                    } else {
                        faint
                    },
                    radius = radius,
                    center = Offset(cx, cy)
                )
            }
        }
    }
}

/** Linha de velocidade dos Detalhes, com grade, área preenchida e ponto final. */
@Composable
fun SpeedLineGraph(
    historyKbPerSec: List<Float>,
    modifier: Modifier = Modifier,
    height: Dp = 80.dp
) {
    val accent = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
    val values = historyKbPerSec.takeLast(60)
    val graphDescription = stringResource(R.string.speed_graph_description)
    Canvas(
        modifier = modifier.fillMaxWidth().height(height)
            .semantics { contentDescription = graphDescription }
    ) {
        for (i in 1..3) {
            val y = size.height * i / 4f
            drawLine(grid, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
        }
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
        val area = Path().apply {
            addPath(path)
            lineTo(size.width, size.height)
            lineTo(0f, size.height)
            close()
        }
        drawPath(area, accent.copy(alpha = 0.14f))
        drawPath(path, accent.copy(alpha = 0.18f), style = Stroke(width = 10f))
        drawPath(path, accent, style = Stroke(width = 3f, cap = StrokeCap.Round))
        val lastY = size.height -
            (values.last() / peak * size.height * 0.92f) - size.height * 0.04f
        drawCircle(accent, radius = 5f, center = Offset(size.width, lastY))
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
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = MaterialTheme.shapes.large
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            if (!title.isNullOrBlank()) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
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
            modifier = Modifier.weight(0.9f)
        )
        Spacer(Modifier.width(12.dp))
        // URL/hash/pasta selecionáveis: copiar sem precisar de botão novo.
        SelectionContainer(Modifier.weight(1.5f)) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

enum class NoticeKind { INFO, SUCCESS, ERROR }

/** Aviso em container tingido com ícone (probe, erro, mensagem do motor). */
@Composable
fun NoticeBanner(text: String, kind: NoticeKind, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val (container, content, icon) = when (kind) {
        NoticeKind.INFO -> Triple(
            scheme.surfaceVariant, scheme.onSurfaceVariant, Icons.Filled.Info
        )
        NoticeKind.SUCCESS -> Triple(
            scheme.secondaryContainer, scheme.onSecondaryContainer, Icons.Filled.CheckCircle
        )
        NoticeKind.ERROR -> Triple(
            scheme.errorContainer, scheme.onErrorContainer, Icons.Filled.Error
        )
    }
    Surface(
        color = container,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = content,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    actionIcon: ImageVector? = null,
    onAction: (() -> Unit)? = null
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(contentAlignment = Alignment.Center) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                modifier = Modifier.size(104.dp)
            ) {}
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(76.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(38.dp)
                    )
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(20.dp))
            Button(onClick = onAction, modifier = Modifier.heightIn(min = 52.dp)) {
                if (actionIcon != null) {
                    Icon(actionIcon, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                }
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
    iconContainerColor: Color? = null,
    iconContentColor: Color? = null,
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
            IconTile(
                icon = icon,
                contentDescription = null,
                containerColor = iconContainerColor
                    ?: MaterialTheme.colorScheme.primaryContainer,
                contentColor = iconContentColor
                    ?: MaterialTheme.colorScheme.onPrimaryContainer
            )
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                // Sem teto de linhas: resumo de pasta/proxy/valor precisa
                // continuar legível inteiro, inclusive com fonte grande.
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
