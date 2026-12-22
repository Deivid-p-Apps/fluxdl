package com.deividpapps.fluxdl.data

import java.util.Locale

/** Formata bytes de forma compacta (ex.: "12,4 MB"). Locale pt-BR via padrão. */
fun formatBytes(bytes: Long): String {
    if (bytes < 0) return "—"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    return if (unit == 0) {
        "${bytes} B"
    } else {
        String.format(Locale.getDefault(), "%.1f %s", value, units[unit])
    }
}

fun formatSpeed(bytesPerSecond: Long): String =
    if (bytesPerSecond <= 0) "0 B/s" else "${formatBytes(bytesPerSecond)}/s"

/** Segundos -> "45s", "3m20s", "2h05m". -1 (desconhecido) -> "—". */
fun formatDuration(totalSeconds: Long): String {
    if (totalSeconds < 0) return "—"
    val h = totalSeconds / 3600
    val m = (totalSeconds % 3600) / 60
    val s = totalSeconds % 60
    return when {
        h > 0 -> String.format(Locale.getDefault(), "%dh%02dm", h, m)
        m > 0 -> String.format(Locale.getDefault(), "%dm%02ds", m, s)
        else -> "${s}s"
    }
}

enum class DownloadCategory {
    VIDEO, AUDIO, DOCUMENT, ARCHIVE, APK, OTHER
}

private val EXTENSIONS: Map<DownloadCategory, Set<String>> = mapOf(
    DownloadCategory.VIDEO to setOf("mp4", "mkv", "webm", "avi", "mov", "3gp", "ts"),
    DownloadCategory.AUDIO to setOf("mp3", "m4a", "ogg", "wav", "flac", "opus", "aac"),
    DownloadCategory.DOCUMENT to setOf("pdf", "doc", "docx", "txt", "md", "xls", "xlsx", "ppt", "pptx", "odt", "csv", "json"),
    DownloadCategory.ARCHIVE to setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "apk.zip"),
    DownloadCategory.APK to setOf("apk", "xapk", "apks")
)

fun categoryOf(fileName: String): DownloadCategory {
    val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
    if (ext.isEmpty()) return DownloadCategory.OTHER
    for ((cat, exts) in EXTENSIONS) {
        if (ext in exts) return cat
    }
    return DownloadCategory.OTHER
}

fun fileNameFromUrl(url: String): String {
    val path = url.substringBefore('?').substringBefore('#')
    val schemeEnd = path.indexOf("://")
    val afterScheme = if (schemeEnd >= 0) path.substring(schemeEnd + 3) else path
    val slash = afterScheme.indexOf('/')
    // URL sem caminho (ex.: https://example.com) não tem nome de arquivo: o
    // host não pode virar nome do download.
    if (slash < 0) return "download"
    val last = afterScheme.substring(slash + 1).substringAfterLast('/').ifBlank { "download" }
    return try {
        // '+' em caminho de URL é literal; URLDecoder o trataria como espaço.
        java.net.URLDecoder.decode(last.replace("+", "%2B"), "UTF-8")
    } catch (_: Exception) {
        last
    }
}

fun sanitizeFileName(name: String): String {
    val cleaned = name.map { if (it == '/' || it == '\\' || it == '\u0000') '_' else it }
        .joinToString("")
        .trim()
        .trim('.')
    return cleaned.ifBlank { "download" }
}

/**
 * Fração 0..1 da barra, ou null quando o total é desconhecido e o download
 * ainda não concluiu (barra indeterminada em vez de um 0% mentiroso).
 */
fun progressFraction(downloadedBytes: Long, totalBytes: Long, status: String): Float? = when {
    status == "COMPLETED" -> 1f
    totalBytes > 0 -> (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
    else -> null
}

/** Percentual curto e estável: "0%", "42,5%", "100%". */
fun formatPercent(percent: Float): String {
    val safe = if (percent.isNaN()) 0f else percent.coerceIn(0f, 100f)
    return when {
        safe >= 99.95f -> "100%"
        safe < 0.05f -> "0%"
        else -> {
            String.format(Locale.getDefault(), "%.1f%%", safe)
        }
    }
}
