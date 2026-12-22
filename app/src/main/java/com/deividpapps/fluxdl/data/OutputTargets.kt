package com.deividpapps.fluxdl.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.File

/**
 * Criação/reabertura do arquivo de destino.
 * API 29+: MediaStore (Downloads/FluxDL) com fd passado ao Rust.
 * Antes disso (ou reserva): arquivo comum na pasta externa do app.
 * Pasta SAF escolhida pelo usuário tem prioridade quando configurada.
 */
class OutputTargets(private val context: Context) {

    data class Created(val uri: String?, val path: String?, val fd: Int)

    private fun mimeFor(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: "application/octet-stream"
    }

    fun appDir(): File {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(context.filesDir, "Download")
        return File(base, "FluxDL").apply { mkdirs() }
    }

    private fun uniqueFile(dir: File, fileName: String): File {
        var candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val stem = fileName.substringBeforeLast('.', fileName)
        val ext = fileName.substringAfterLast('.', "")
        var n = 1
        while (candidate.exists()) {
            candidate = File(dir, if (ext.isEmpty()) "$stem ($n)" else "$stem ($n).$ext")
            n++
        }
        return candidate
    }

    fun create(fileName: String, safTreeUri: String): Created {
        // 1) Pasta SAF escolhida pelo usuário.
        if (safTreeUri.isNotBlank()) {
            try {
                val treeUri = Uri.parse(safTreeUri)
                val parent = DocumentsContract.buildDocumentUriUsingTree(
                    treeUri, DocumentsContract.getTreeDocumentId(treeUri)
                )
                val docUri = DocumentsContract.createDocument(
                    context.contentResolver, parent, mimeFor(fileName), fileName
                )
                if (docUri != null) {
                    val fd = context.contentResolver.openFileDescriptor(docUri, "rw")
                        ?.detachFd() ?: -1
                    if (fd >= 0) return Created(docUri.toString(), null, fd)
                }
            } catch (_: Exception) {
                // cai para o padrão abaixo
            }
        }

        // 2) MediaStore (Downloads/FluxDL), Android 10+.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeFor(fileName))
                    put(MediaStore.Downloads.RELATIVE_PATH, "Download/FluxDL")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                )
                if (uri != null) {
                    val fd = context.contentResolver.openFileDescriptor(uri, "rw")?.detachFd() ?: -1
                    if (fd >= 0) return Created(uri.toString(), null, fd)
                }
            } catch (_: Exception) {
                // cai para arquivo comum
            }
        }

        // 3) Arquivo comum.
        val file = uniqueFile(appDir(), sanitizeFileName(fileName))
        if (!file.exists()) file.createNewFile()
        return Created(null, file.absolutePath, -1)
    }

    /** Reabre o fd de um download existente (retomada). -1 = caminho comum. */
    fun openFd(outputUri: String?): Int {
        if (outputUri.isNullOrBlank()) return -1
        return try {
            context.contentResolver.openFileDescriptor(Uri.parse(outputUri), "rw")
                ?.detachFd() ?: -1
        } catch (_: Exception) {
            -1
        }
    }

    /** MediaStore: sai do estado pendente ao concluir. */
    fun markComplete(outputUri: String?) {
        if (outputUri.isNullOrBlank() || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        try {
            val values = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            context.contentResolver.update(Uri.parse(outputUri), values, null, null)
        } catch (_: Exception) {
            // URI pode ser SAF: nada a marcar.
        }
    }

    fun deleteOutput(outputUri: String?, outputPath: String?) {
        if (!outputUri.isNullOrBlank()) {
            try {
                context.contentResolver.delete(Uri.parse(outputUri), null, null)
            } catch (_: Exception) {
            }
        }
        if (!outputPath.isNullOrBlank()) {
            try {
                File(outputPath).delete()
            } catch (_: Exception) {
            }
        }
    }

    /** Uri legível para abrir/compartilhar o arquivo concluído. */
    fun openableUri(outputUri: String?, outputPath: String?): Uri? {
        if (!outputUri.isNullOrBlank()) {
            return try {
                Uri.parse(outputUri)
            } catch (_: Exception) {
                null
            }
        }
        if (!outputPath.isNullOrBlank()) {
            return try {
                androidx.core.content.FileProvider.getUriForFile(
                    context, "${context.packageName}.fileprovider", File(outputPath)
                )
            } catch (_: Exception) {
                null
            }
        }
        return null
    }
}
