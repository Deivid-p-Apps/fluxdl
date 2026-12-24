package com.deividpapps.fluxdl.data

/**
 * Atualizar link expirado sem misturar versões (decisão pura,
 * testada em JVM). O fluxo guiado sonda o link novo (probe do
 * motor) ANTES de trocar: manter o progresso só é seguro quando o
 * tamanho total é o mesmo E um validador (ETag ou Last-Modified)
 * prova que é o mesmo arquivo. Divergência ou falta de prova =
 * avisar e oferecer recomeçar do zero — nunca misturar pedaços de
 * duas versões em silêncio. Vale para HTTP; torrent/HLS/DASH não
 * têm atualizar link (qualidade/segmentos nascem do manifesto, e
 * torrent é endereçado por conteúdo).
 */

enum class LinkRefreshDecision {
    /** Mesmo arquivo provado: troca o link e mantém o progresso. */
    SAFE_KEEP,

    /** Não dá para provar que é o mesmo arquivo: só do zero. */
    RISK_RESTART,

    /** Nem do zero por este caminho (probe falhou/link inválido). */
    REFUSE
}

enum class LinkRefreshReason {
    NO_PROGRESS,
    SAME_SIZE_AND_VALIDATOR,
    SIZE_CHANGED,
    VALIDATOR_CHANGED,
    NO_VALIDATOR,
    SIZE_UNKNOWN,
    NO_RANGES,
    PROBE_FAILED
}

data class LinkRefreshVerdict(
    val decision: LinkRefreshDecision,
    val reason: LinkRefreshReason
)

/**
 * Tag opaca de um ETag, sem prefixo de fraqueza nem aspas. Só
 * serve para detectar DIVERGÊNCIA: tags opacas diferentes provam
 * outra versão mesmo fracas. Igualdade de tag opaca com fraqueza
 * envolvida NÃO prova byte a byte (RFC 9110: ETag fraco só garante
 * equivalência semântica) — prova de igualdade exige [strongEtagTag]
 * dos dois lados.
 */
fun etagOpaqueTag(etag: String?): String? {
    val tag = etag?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val bare = if (tag.startsWith("W/")) tag.substring(2).trim() else tag
    if (bare.length < 2 || !bare.startsWith("\"") || !bare.endsWith("\"")) {
        return null
    }
    return bare.substring(1, bare.length - 1).takeIf { it.isNotEmpty() }
}

/** Tag de ETag FORTE (sem W/); fraco ou inválido devolve null. */
fun strongEtagTag(etag: String?): String? {
    val tag = etag?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (tag.startsWith("W/")) return null
    return etagOpaqueTag(tag)
}

/**
 * Decide a troca de link. [probeOk] falso (403/410 de novo, rede,
 * link inválido) recusa sem tocar no download. Sem progresso não
 * há o que misturar: seguro mesmo sem validador. Com progresso, a
 * prova exige tamanho igual conhecido + ETag FORTE igual dos dois
 * lados ou, sem esse par (ETag fraco não prova byte a byte),
 * Last-Modified igual; servidor sem Range não retoma do meio,
 * então manter progresso é impossível.
 */
fun decideLinkRefresh(
    downloadedBytes: Long,
    oldTotalBytes: Long,
    oldEtag: String?,
    oldLastModified: String?,
    probeOk: Boolean,
    probeTotalBytes: Long,
    probeSupportsRanges: Boolean,
    probeEtag: String?,
    probeLastModified: String?
): LinkRefreshVerdict {
    if (!probeOk) {
        return LinkRefreshVerdict(
            LinkRefreshDecision.REFUSE, LinkRefreshReason.PROBE_FAILED
        )
    }
    if (downloadedBytes <= 0L) {
        return LinkRefreshVerdict(
            LinkRefreshDecision.SAFE_KEEP, LinkRefreshReason.NO_PROGRESS
        )
    }
    if (!probeSupportsRanges) {
        return LinkRefreshVerdict(
            LinkRefreshDecision.RISK_RESTART, LinkRefreshReason.NO_RANGES
        )
    }
    if (oldTotalBytes <= 0L || probeTotalBytes <= 0L) {
        return LinkRefreshVerdict(
            LinkRefreshDecision.RISK_RESTART, LinkRefreshReason.SIZE_UNKNOWN
        )
    }
    if (oldTotalBytes != probeTotalBytes) {
        return LinkRefreshVerdict(
            LinkRefreshDecision.RISK_RESTART, LinkRefreshReason.SIZE_CHANGED
        )
    }
    val oldOpaque = etagOpaqueTag(oldEtag)
    val newOpaque = etagOpaqueTag(probeEtag)
    if (oldOpaque != null && newOpaque != null &&
        oldOpaque != newOpaque
    ) {
        // Tag opaca diferente prova outra versão, forte ou fraca.
        return LinkRefreshVerdict(
            LinkRefreshDecision.RISK_RESTART,
            LinkRefreshReason.VALIDATOR_CHANGED
        )
    }
    val oldStrong = strongEtagTag(oldEtag)
    val newStrong = strongEtagTag(probeEtag)
    if (oldStrong != null && newStrong != null) {
        // Iguais aqui (divergência já saiu acima): prova forte.
        return LinkRefreshVerdict(
            LinkRefreshDecision.SAFE_KEEP,
            LinkRefreshReason.SAME_SIZE_AND_VALIDATOR
        )
    }
    // ETag fraco (de um lado ou dos dois) com a mesma tag opaca
    // NÃO prova mesmo arquivo: cai para o Last-Modified abaixo e,
    // sem ele, para NO_VALIDATOR.
    val oldModified = oldLastModified?.trim()?.takeIf { it.isNotEmpty() }
    val newModified = probeLastModified?.trim()?.takeIf { it.isNotEmpty() }
    if (oldModified != null && newModified != null) {
        return if (oldModified == newModified) {
            LinkRefreshVerdict(
                LinkRefreshDecision.SAFE_KEEP,
                LinkRefreshReason.SAME_SIZE_AND_VALIDATOR
            )
        } else {
            LinkRefreshVerdict(
                LinkRefreshDecision.RISK_RESTART,
                LinkRefreshReason.VALIDATOR_CHANGED
            )
        }
    }
    // Mesmo tamanho sem validador NÃO prova mesmo arquivo (dois
    // arquivos diferentes podem ter o mesmo tamanho): risco.
    return LinkRefreshVerdict(
        LinkRefreshDecision.RISK_RESTART, LinkRefreshReason.NO_VALIDATOR
    )
}

/**
 * O erro parece link expirado/recusado (candidato à ação guiada
 * "Atualizar link" no card/detalhe)? O motor grava "HTTP 403" e
 * afins; assinatura vencida de CDN também chega como 403. Só
 * status FAILED conta — download rodando não ganha ação de erro.
 */
fun isExpiredLinkError(status: String, error: String?): Boolean {
    if (status != "FAILED") return false
    val text = error?.lowercase()?.trim().orEmpty()
    if (text.isEmpty()) return false
    if (text.contains("expirad") || text.contains("expired") ||
        text.contains("assinatura") || text.contains("signature")
    ) {
        return true
    }
    // Código HTTP como palavra própria ("http 403", "status: 410"),
    // nunca dígito solto dentro de outro número/identificador.
    for (code in listOf("401", "403", "404", "410")) {
        var index = text.indexOf(code)
        while (index >= 0) {
            val beforeOk = index == 0 ||
                !text[index - 1].isLetterOrDigit()
            val afterIndex = index + code.length
            val afterOk = afterIndex >= text.length ||
                !text[afterIndex].isLetterOrDigit()
            val context = text.substring(
                maxOf(0, index - 12), index
            )
            if (beforeOk && afterOk &&
                (context.contains("http") || context.contains("status") ||
                    context.contains("código") || context.contains("codigo") ||
                    context.contains("("))
            ) {
                return true
            }
            index = text.indexOf(code, index + 1)
        }
    }
    return false
}
