package com.deividpapps.fluxdl.data

import android.os.ParcelFileDescriptor
import com.deividpapps.fluxdl.core.ChunkInfo
import com.deividpapps.fluxdl.core.DownloadSnapshot
import com.deividpapps.fluxdl.core.DownloadSpec
import com.deividpapps.fluxdl.core.Engine
import com.deividpapps.fluxdl.core.ProbeOutcome
import com.deividpapps.fluxdl.core.ProbeResult
import kotlinx.coroutines.flow.StateFlow

/**
 * Fronteira entre a UI/ViewModel e o motor Rust.
 * Os métodos podem bloquear (JNI/IO): a ViewModel os chama em Dispatchers.IO.
 */
interface DownloadRepository {
    val snapshots: StateFlow<List<DownloadSnapshot>>

    fun probe(url: String, headers: Map<String, String>, proxy: String?): ProbeResult

    /** Probe com CookieProvider (CookieManager) por hop, tolerante a erro HTTP. */
    fun probeOutcome(url: String, headers: Map<String, String>, proxy: String?): ProbeOutcome

    fun add(
        url: String,
        fileName: String,
        connections: Int,
        priority: Int,
        perItemSpeedBps: Long,
        expectedSha256: String?,
        headers: Map<String, String>,
        scheduledAtMs: Long,
        proxy: String?,
        safTreeUri: String,
        startPaused: Boolean = false
    ): String

    fun pause(id: String)
    fun resume(id: String)
    fun retry(id: String)
    fun cancel(id: String)
    /**
     * Exclui (idempotente no motor). [knownOutputUri]/[knownOutputPath]
     * vêm da UI: se o item já sumiu do motor mas a tela ainda o mostrava
     * (fantasma), o arquivo ainda é limpo quando [deleteFile].
     */
    fun delete(
        id: String,
        deleteFile: Boolean,
        knownOutputUri: String? = null,
        knownOutputPath: String? = null
    )
    fun updateUrl(id: String, newUrl: String, startPaused: Boolean = false)
    /** Troca o link recomeçando do zero (sem prova de mesmo arquivo). */
    fun updateUrlRestart(
        id: String,
        newUrl: String,
        startPaused: Boolean = false
    )
    fun chunkMap(id: String): List<ChunkInfo>
    fun setLimits(maxConcurrent: Int, globalSpeedBps: Long, proxy: String?)
}

class EngineRepository(
    private val engineProvider: () -> Engine,
    private val targetsProvider: () -> OutputTargets,
    override val snapshots: StateFlow<List<DownloadSnapshot>>,
    // Avisa a lista de snapshots que o item sumiu: sem isto o excluído
    // virava fantasma na Home/detalhes (motor não emite remoção).
    private val onDeleted: (String) -> Unit = {},
    // Pausa/cancelamento MANUAL tira o item da lista de pausados por
    // Wi-Fi: sem isto, voltar o Wi-Fi retomava o que o usuário pausou
    // (ou ressuscitava o que ele cancelou).
    private val onManualPauseOrCancel: (String) -> Unit = {}
) : DownloadRepository {

    // Resolvidos por chamada (em IO): o motor sobe assíncrono na abertura
    // e a primeira ação espera ele em vez de falhar ou travar a UI.
    private val engine: Engine get() = engineProvider()
    private val targets: OutputTargets get() = targetsProvider()

    /** O Rust faz dup do fd; a posse do fd original é sempre do Kotlin. */
    private fun closeQuietly(fd: Int) {
        if (fd < 0) return
        try {
            ParcelFileDescriptor.adoptFd(fd).close()
        } catch (_: Exception) {
        }
    }

    private val cookieProvider = AndroidCookieProvider()

    private fun spec(
        url: String,
        fileName: String,
        connections: Int,
        priority: Int,
        perItemSpeedBps: Long,
        expectedSha256: String?,
        headers: Map<String, String>,
        scheduledAtMs: Long,
        proxy: String?,
        outputUri: String?,
        outputPath: String?,
        startPaused: Boolean = false
    ): DownloadSpec = DownloadSpec(
        url = url,
        fileName = fileName,
        outputUri = outputUri,
        outputPath = outputPath,
        headers = headers,
        connections = connections,
        priority = priority,
        perItemSpeedBps = perItemSpeedBps,
        expectedSha256 = expectedSha256?.ifBlank { null },
        proxy = proxy?.ifBlank { null },
        scheduledAtMs = scheduledAtMs,
        startPaused = startPaused
    )

    override fun probe(
        url: String,
        headers: Map<String, String>,
        proxy: String?
    ): ProbeResult = engine.probe(
        spec(url, fileNameFromUrl(url), 1, 0, 0, null, headers, 0, proxy, null, null)
    )

    override fun probeOutcome(
        url: String,
        headers: Map<String, String>,
        proxy: String?
    ): ProbeOutcome = engine.probeWithCookies(
        spec(url, fileNameFromUrl(url), 1, 0, 0, null, headers, 0, proxy, null, null),
        cookieProvider
    )

    override fun add(
        url: String,
        fileName: String,
        connections: Int,
        priority: Int,
        perItemSpeedBps: Long,
        expectedSha256: String?,
        headers: Map<String, String>,
        scheduledAtMs: Long,
        proxy: String?,
        safTreeUri: String,
        startPaused: Boolean
    ): String {
        val safeName = sanitizeFileName(fileName)
        val created = targets.create(safeName, safTreeUri)
        val spec = spec(
            url, safeName, connections, priority, perItemSpeedBps,
            expectedSha256, headers, scheduledAtMs, proxy, created.uri, created.path,
            startPaused = startPaused
        )
        var failed = false
        return try {
            engine.addDownload(spec, created.fd)
        } catch (t: Throwable) {
            failed = true
            throw t
        } finally {
            // O Rust duplica o fd internamente; o fd original é sempre nosso.
            // Fecha uma única vez e, em falha, apaga o destino criado.
            closeQuietly(created.fd)
            if (failed) targets.deleteOutput(created.uri, created.path)
        }
    }

    override fun pause(id: String) {
        onManualPauseOrCancel(id)
        engine.pauseDownload(id)
    }

    /**
     * fd do destino existente. URI presente mas impossível de abrir
     * (permissão SAF revogada, arquivo apagado fora do app) é ERRO
     * honesto: retomar sem fd deixava o item QUEUED para sempre,
     * sem destino e sem mensagem. Sem URI (caminho comum ou item
     * sumido, que o motor resolve) segue com -1.
     */
    private fun requiredFd(snap: DownloadSnapshot?): Int {
        val fd = targets.openFd(snap?.outputUri)
        if (fd < 0 && !snap?.outputUri.isNullOrBlank() &&
            snap?.outputPath.isNullOrBlank()
        ) {
            throw IllegalStateException(
                "Não consegui gravar na pasta escolhida. " +
                    "Confira a pasta em Configurações → Armazenamento."
            )
        }
        return fd
    }

    override fun resume(id: String) {
        val snap = engine.getDownload(id)
        val fd = requiredFd(snap)
        try {
            engine.resumeDownload(id, fd)
        } finally {
            closeQuietly(fd)
        }
    }

    override fun retry(id: String) {
        val snap = engine.getDownload(id)
        val fd = requiredFd(snap)
        try {
            engine.retryDownload(id, fd)
        } finally {
            closeQuietly(fd)
        }
    }

    override fun cancel(id: String) {
        onManualPauseOrCancel(id)
        engine.cancelDownload(id)
    }

    override fun delete(
        id: String,
        deleteFile: Boolean,
        knownOutputUri: String?,
        knownOutputPath: String?
    ) {
        val snap = engine.getDownload(id)
        // Idempotente no motor: já excluído/concorrente retorna Ok
        // (concorrente só retorna após a primeira terminar, então
        // apagar o arquivo aqui nunca corre com o worker).
        engine.deleteDownload(id, false)
        // Some da lista imediatamente, antes mesmo de limpar o arquivo.
        onDeleted(id)
        if (deleteFile) {
            val removed = targets.deleteOutput(
                snap?.outputUri ?: knownOutputUri,
                snap?.outputPath ?: knownOutputPath
            )
            if (!removed) {
                // Item já saiu do motor/lista; o arquivo ficou.
                // Dizer isso em vez de sucesso mentiroso.
                throw IllegalStateException(
                    "O download foi excluído, mas o arquivo não pôde " +
                        "ser apagado. Apague-o manualmente na pasta."
                )
            }
        }
    }

    override fun updateUrl(id: String, newUrl: String, startPaused: Boolean) {
        val snap = engine.getDownload(id)
        val fd = requiredFd(snap)
        try {
            engine.updateUrl(id, newUrl, fd, startPaused)
        } finally {
            closeQuietly(fd)
        }
    }

    override fun updateUrlRestart(
        id: String,
        newUrl: String,
        startPaused: Boolean
    ) {
        val snap = engine.getDownload(id)
        val fd = requiredFd(snap)
        try {
            engine.updateUrlRestart(id, newUrl, fd, startPaused)
        } finally {
            closeQuietly(fd)
        }
    }

    override fun chunkMap(id: String): List<ChunkInfo> = engine.chunkMap(id)

    override fun setLimits(maxConcurrent: Int, globalSpeedBps: Long, proxy: String?) {
        engine.setLimits(maxConcurrent, globalSpeedBps, proxy?.ifBlank { null })
    }
}
