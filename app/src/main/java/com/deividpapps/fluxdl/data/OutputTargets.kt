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

    /**
     * [displayName] é o nome REAL no destino, já com o sufixo de
     * colisão ("video (1).mp4") quando houve: quem entrega em
     * dois arquivos nomeia este na nota/diálogo, nunca o nome
     * pretendido antes da colisão.
     */
    data class Created(
        val uri: String?,
        val path: String?,
        val fd: Int,
        val displayName: String? = null
    )

    /** Nome real de um documento recém-criado (colisão inclusa). */
    private fun queryDisplayName(uri: Uri): String? = try {
        context.contentResolver.query(
            uri,
            arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
            null, null, null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                cursor.getString(0)?.takeIf { it.isNotBlank() }
            } else {
                null
            }
        }
    } catch (_: Exception) {
        null
    }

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

    /**
     * Reserva o nome criando o arquivo atomicamente (`createNewFile`
     * falha se já existe): dois adds simultâneos com o mesmo nome não
     * podem cair no mesmo arquivo e escrever um por cima do outro —
     * o check-then-create anterior tinha essa corrida.
     */
    private fun uniqueFile(dir: File, fileName: String): File {
        val stem = fileName.substringBeforeLast('.', fileName)
        val ext = fileName.substringAfterLast('.', "")
        var n = 0
        while (true) {
            val name = when {
                n == 0 -> fileName
                ext.isEmpty() -> "$stem ($n)"
                else -> "$stem ($n).$ext"
            }
            val candidate = File(dir, name)
            if (candidate.createNewFile()) return candidate
            n++
        }
    }

    private fun deleteUriQuietly(uri: Uri?) {
        if (uri == null) return
        try {
            context.contentResolver.delete(uri, null, null)
        } catch (_: Exception) {
        }
    }

    fun create(fileName: String, safTreeUri: String): Created {
        // 1) Pasta SAF escolhida pelo usuário (nome único " (n)" em duplicidade).
        if (safTreeUri.isNotBlank()) {
            var createdUri: Uri? = null
            try {
                val treeUri = Uri.parse(safTreeUri)
                val parent = DocumentsContract.buildDocumentUriUsingTree(
                    treeUri, DocumentsContract.getTreeDocumentId(treeUri)
                )
                val stem = fileName.substringBeforeLast('.', fileName)
                val ext = fileName.substringAfterLast('.', "")
                for (attempt in 0 until 20) {
                    val candidate = if (attempt == 0) {
                        fileName
                    } else if (ext.isEmpty()) {
                        "$stem ($attempt)"
                    } else {
                        "$stem ($attempt).$ext"
                    }
                    val docUri = DocumentsContract.createDocument(
                        context.contentResolver, parent, mimeFor(candidate), candidate
                    )
                    if (docUri != null) {
                        createdUri = docUri
                        val fd = context.contentResolver.openFileDescriptor(docUri, "rw")
                            ?.detachFd() ?: -1
                        if (fd >= 0) {
                            return Created(
                                docUri.toString(), null, fd,
                                queryDisplayName(docUri) ?: candidate
                            )
                        }
                        deleteUriQuietly(docUri)
                        createdUri = null
                        break
                    }
                }
            } catch (e: Exception) {
                deleteUriQuietly(createdUri)
                // Pasta ESCOLHIDA pelo usuário que falha (permissão
                // revogada, URI inválida, provedor fora) NÃO cai em
                // silêncio para Downloads: o arquivo iria para outro
                // lugar sem o usuário saber. Erro honesto, com a
                // saída (escolher a pasta de novo).
                throw IllegalStateException(
                    "Não foi possível gravar na pasta escolhida. " +
                        "Confira a pasta em Configurações → Armazenamento.",
                    e
                )
            }
            // createDocument recusou todos os nomes candidatos.
            throw IllegalStateException(
                "Não foi possível gravar na pasta escolhida. " +
                    "Confira a pasta em Configurações → Armazenamento."
            )
        }

        // 2) MediaStore (Downloads/FluxDL), Android 10+.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var pendingUri: Uri? = null
            try {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeFor(fileName))
                    put(MediaStore.Downloads.RELATIVE_PATH, "Download/FluxDL")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                pendingUri = context.contentResolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                )
                if (pendingUri != null) {
                    val fd = context.contentResolver.openFileDescriptor(pendingUri, "rw")
                        ?.detachFd() ?: -1
                    if (fd >= 0) {
                        return Created(
                            pendingUri.toString(), null, fd,
                            queryDisplayName(pendingUri) ?: fileName
                        )
                    }
                    deleteUriQuietly(pendingUri)
                }
            } catch (_: Exception) {
                deleteUriQuietly(pendingUri)
                // cai para arquivo comum
            }
        }

        // 3) Arquivo comum (nome já reservado por uniqueFile).
        val file = uniqueFile(appDir(), sanitizeFileName(fileName))
        return Created(null, file.absolutePath, -1, file.name)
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

    /**
     * MediaStore: sai do estado pendente ao concluir. False = a
     * atualização falhou (arquivo pode ficar invisível em Downloads);
     * quem chama loga — engolir em silêncio escondia o arquivo
     * concluído. Só a autoridade "media" tem IS_PENDING: URI SAF não
     * passa por aqui (update nela retornaria 0 sem ser falha). Na
     * autoridade media, 0 linhas = entrada sumiu/não é nossa: falha
     * de verdade, não sucesso.
     */
    fun markComplete(outputUri: String?): Boolean {
        if (outputUri.isNullOrBlank() ||
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
        ) {
            return true
        }
        val uri = try {
            Uri.parse(outputUri)
        } catch (_: Exception) {
            return false
        }
        if (uri.authority != MediaStore.AUTHORITY) return true
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            context.contentResolver.update(uri, values, null, null) > 0
        } catch (_: Exception) {
            false
        }
    }

    /** O documento ainda existe/abre? Só p/ desempatar delete=0. */
    private fun uriStillExists(uri: Uri): Boolean = try {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { true }
            ?: false
    } catch (_: java.io.FileNotFoundException) {
        false
    } catch (_: Exception) {
        // Sem permissão/provedor fora: não dá para afirmar que sumiu.
        true
    }

    /**
     * Em falha, não deixa a entrada do MediaStore presa em IS_PENDING, mas
     * mantém o arquivo parcial para permitir retomada/retry.
     */
    fun markFailed(outputUri: String?): Boolean = markComplete(outputUri)

    /**
     * Apaga o arquivo de destino. False = algo que devia sumir
     * continua lá (permissão revogada, arquivo travado): quem pediu
     * "excluir arquivo" precisa saber, não receber sucesso mentiroso.
     * Arquivo já ausente é sucesso (objetivo atingido).
     */
    fun deleteOutput(outputUri: String?, outputPath: String?): Boolean {
        var ok = true
        if (!outputUri.isNullOrBlank()) {
            try {
                val uri = Uri.parse(outputUri)
                val rows = context.contentResolver.delete(uri, null, null)
                // 0 linhas não é sucesso automático: ou já tinha
                // sumido (objetivo atingido) ou o provedor recusou e
                // o arquivo continua lá. Desempata abrindo: alguns
                // provedores SAF retornam 0 mesmo apagando.
                if (rows == 0 && uriStillExists(uri)) ok = false
            } catch (_: Exception) {
                ok = false
            }
        }
        if (!outputPath.isNullOrBlank()) {
            try {
                val file = File(outputPath)
                if (file.exists() && !file.delete()) ok = false
            } catch (_: Exception) {
                ok = false
            }
        }
        return ok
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
