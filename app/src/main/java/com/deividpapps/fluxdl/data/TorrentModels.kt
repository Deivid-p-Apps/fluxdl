package com.deividpapps.fluxdl.data

import com.deividpapps.fluxdl.core.TorrentFileInfo
import com.deividpapps.fluxdl.core.TorrentSnapshot

/**
 * Regras puras da frente torrent (testadas em JVM). O motor de verdade
 * é o `TorrentEngine` Rust (librqbit); aqui só decisão de interface.
 */

/** Extrai um magnet de texto colado/compartilhado, ou null. */
fun extractMagnet(text: String?): String? {
    if (text.isNullOrBlank()) return null
    val start = text.indexOf("magnet:?", ignoreCase = true)
    if (start < 0) return null
    val candidate = text.substring(start).trim()
        .substringBefore(' ').substringBefore('\n').substringBefore('\t')
        .substringBefore('"').substringBefore(')').substringBefore(']')
        .substringBefore('>')
    if (candidate.length !in 20..8192) return null
    // Só sequestra o fluxo se tiver infohash v1 válido (hex40/base32).
    val hash = candidate.lowercase().split('&')
        .firstNotNullOfOrNull { part ->
            part.removePrefix("magnet:?").removePrefix("xt=urn:btih:")
                .takeIf { part.contains("xt=urn:btih:") }
        } ?: return null
    val valid = (hash.length == 40 && hash.all { it in '0'..'9' || it in 'a'..'f' }) ||
        (hash.length == 32 && hash.all { it in 'a'..'z' || it in '2'..'7' })
    return candidate.takeIf { valid }
}

/** Status que mantêm o processo vivo em segundo plano. */
fun isTorrentActive(status: String): Boolean =
    status == "LIVE" || status == "SEEDING" || status == "INITIALIZING"

/**
 * Percentual sobre os arquivos SELECIONADOS (progresso por arquivo da
 * lib), não sobre o total do torrent: selecionar 1 de 10 arquivos não
 * pode travar em ~10% depois de concluído.
 */
fun TorrentSnapshot.percent(): Float {
    val selected = files.filter { it.selected }
    val total = if (selected.isNotEmpty()) {
        selected.sumOf { it.sizeBytes }
    } else {
        totalBytes
    }
    val done = if (selected.isNotEmpty()) {
        selected.sumOf { it.progressBytes }
    } else {
        progressBytes
    }
    return if (total > 0) {
        (done.toFloat() / total.toFloat() * 100f).coerceIn(0f, 100f)
    } else {
        0f
    }
}

/** Bytes restantes dos selecionados (ETA honesto com seleção parcial). */
fun TorrentSnapshot.remainingBytes(): Long {
    val selected = files.filter { it.selected }
    return if (selected.isNotEmpty()) {
        selected.sumOf { (it.sizeBytes - it.progressBytes).coerceAtLeast(0L) }
    } else {
        (totalBytes - progressBytes).coerceAtLeast(0L)
    }
}

/**
 * Erro de torrent para a tela: mensagens do motor Rust já vêm
 * humanizadas em PT-BR; o humanizador central (pensado para o HTTP)
 * reescrevia algumas errado. Só cai nele o que não for nosso.
 */
fun torrentErrorText(t: Throwable?, action: UserAction = UserAction.GENERIC): String {
    // Mesmo mecanismo do ErrorText: propriedade Kotlin `msg` do
    // UniFFI é campo privado + getter getMsg (getField não acha).
    val raw = runCatching {
        t?.javaClass?.methods
            ?.firstOrNull { it.name == "getMsg" && it.parameterCount == 0 }
            ?.invoke(t) as? String
    }.getOrNull()?.trim().orEmpty()
    val ours = listOf(
        "Link magnet", "Magnet sem", "Arquivo .torrent", "Cole um link",
        "Selecione pelo menos", "Arquivo selecionado", "Nenhum peer",
        "Sem espaço", "Sem permissão", "Tempo esgotado",
        "Não foi possível", "Torrent não encontrado", "A porta de entrada",
        "Este torrent tem nome", "O link do arquivo"
    )
    return if (raw.isNotEmpty() && ours.any { raw.startsWith(it) }) {
        raw
    } else {
        humanizeError(t, action)
    }
}

/** Razão upload/download (seed); null quando ainda não baixou nada. */
fun TorrentSnapshot.ratio(): Float? =
    if (progressBytes > 0) uploadedBytes.toFloat() / progressBytes.toFloat() else null

/** Total dos arquivos marcados na prévia/seleção. */
fun selectionTotalBytes(files: List<TorrentFileInfo>, selected: Set<Int>): Long =
    files.filter { it.index in selected }.sumOf { it.sizeBytes }
