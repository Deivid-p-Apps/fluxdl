package com.deividpapps.fluxdl.data

import android.os.ParcelFileDescriptor
import com.deividpapps.fluxdl.core.ChunkInfo
import com.deividpapps.fluxdl.core.DownloadSnapshot
import com.deividpapps.fluxdl.core.DownloadSpec
import com.deividpapps.fluxdl.core.Engine
import com.deividpapps.fluxdl.core.ProbeResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Fronteira entre a UI/ViewModel e o motor Rust.
 * Os métodos podem bloquear (JNI/IO): a ViewModel os chama em Dispatchers.IO.
 */
interface DownloadRepository {
    val snapshots: StateFlow<List<DownloadSnapshot>>

    fun probe(url: String, headers: Map<String, String>, proxy: String?): ProbeResult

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
        safTreeUri: String
    ): String

    fun pause(id: String)
    fun resume(id: String)
    fun retry(id: String)
    fun cancel(id: String)
    fun delete(id: String, deleteFile: Boolean)
    fun updateUrl(id: String, newUrl: String)
    fun chunkMap(id: String): List<ChunkInfo>
    fun setLimits(maxConcurrent: Int, globalSpeedBps: Long, proxy: String?)
}

class EngineRepository(
    private val engine: Engine,
    private val targets: OutputTargets,
    override val snapshots: StateFlow<List<DownloadSnapshot>>
) : DownloadRepository {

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
        outputPath: String?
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
        scheduledAtMs = scheduledAtMs
    )

    override fun probe(
        url: String,
        headers: Map<String, String>,
        proxy: String?
    ): ProbeResult = engine.probe(
        spec(url, fileNameFromUrl(url), 1, 0, 0, null, headers, 0, proxy, null, null)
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
        safTreeUri: String
    ): String {
        val safeName = sanitizeFileName(fileName)
        val created = targets.create(safeName, safTreeUri)
        val spec = spec(
            url, safeName, connections, priority, perItemSpeedBps,
            expectedSha256, headers, scheduledAtMs, proxy, created.uri, created.path
        )
        return try {
            engine.addDownload(spec, created.fd)
        } catch (t: Throwable) {
            // O Rust pode ter recusado antes de assumir o fd (URL/headers inválidos):
            // fecha o fd e apaga o destino criado para não deixar lixo pendente.
            if (created.fd >= 0) {
                try {
                    ParcelFileDescriptor.adoptFd(created.fd).close()
                } catch (_: Exception) {
                }
            }
            targets.deleteOutput(created.uri, created.path)
            throw t
        }
    }

    override fun pause(id: String) {
        engine.pauseDownload(id)
    }

    override fun resume(id: String) {
        val snap = engine.getDownload(id)
        engine.resumeDownload(id, targets.openFd(snap?.outputUri))
    }

    override fun retry(id: String) {
        val snap = engine.getDownload(id)
        engine.retryDownload(id, targets.openFd(snap?.outputUri))
    }

    override fun cancel(id: String) {
        engine.cancelDownload(id)
    }

    override fun delete(id: String, deleteFile: Boolean) {
        val snap = engine.getDownload(id)
        engine.deleteDownload(id, false)
        if (deleteFile && snap != null) {
            targets.deleteOutput(snap.outputUri, snap.outputPath)
        }
    }

    override fun updateUrl(id: String, newUrl: String) {
        val snap = engine.getDownload(id)
        engine.updateUrl(id, newUrl, targets.openFd(snap?.outputUri))
    }

    override fun chunkMap(id: String): List<ChunkInfo> = engine.chunkMap(id)

    override fun setLimits(maxConcurrent: Int, globalSpeedBps: Long, proxy: String?) {
        engine.setLimits(maxConcurrent, globalSpeedBps, proxy?.ifBlank { null })
    }
}

/** Usado apenas se a biblioteca Rust falhar ao carregar (erro visível na UI). */
class EmptyDownloadRepository : DownloadRepository {
    override val snapshots: StateFlow<List<DownloadSnapshot>> =
        MutableStateFlow(emptyList())

    private fun unavailable(): Nothing =
        throw IllegalStateException("Motor Rust indisponível neste aparelho")

    override fun probe(url: String, headers: Map<String, String>, proxy: String?): ProbeResult =
        unavailable()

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
        safTreeUri: String
    ): String = unavailable()

    override fun pause(id: String) = unavailable()
    override fun resume(id: String) = unavailable()
    override fun retry(id: String) = unavailable()
    override fun cancel(id: String) = unavailable()
    override fun delete(id: String, deleteFile: Boolean) = unavailable()
    override fun updateUrl(id: String, newUrl: String) = unavailable()
    override fun chunkMap(id: String): List<ChunkInfo> = unavailable()
    override fun setLimits(maxConcurrent: Int, globalSpeedBps: Long, proxy: String?) = Unit
}
