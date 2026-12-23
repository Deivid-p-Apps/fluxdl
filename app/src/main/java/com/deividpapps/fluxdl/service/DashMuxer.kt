package com.deividpapps.fluxdl.service

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/**
 * Remux vídeo+áudio DASH (arquivos fMP4 concatenados init+segmentos)
 * num MP4 único via MediaExtractor/MediaMuxer da plataforma — sem
 * biblioteca nova e sem re-encodar (amostras copiadas como vieram).
 *
 * Limite declarado: este caminho NÃO foi provado em aparelho neste
 * ciclo. Por isso quem chama valida a saída (reabre e confere as
 * duas trilhas, amostras e duração) e, se qualquer passo falhar,
 * cai para o fallback honesto de dois arquivos declarados no
 * item — nunca entrega vídeo mudo fingindo estar completo.
 */
internal object DashMuxer {

    /** Codec que o muxer MPEG-4 não junta: fallback, sem insistir. */
    class UnsupportedTrackException : Exception("trilha não suportada")

    private val SUPPORTED_VIDEO_MIMES = setOf(
        MediaFormat.MIMETYPE_VIDEO_AVC,
        MediaFormat.MIMETYPE_VIDEO_HEVC
    )
    private val SUPPORTED_AUDIO_MIMES = setOf(
        MediaFormat.MIMETYPE_AUDIO_AAC
    )

    /**
     * Junta [videoFile] + [audioFile] em [outputFile] (temporário do
     * job; quem chama copia para o destino do usuário). [shouldStop]
     * é consultado entre amostras: pausar/cancelar no meio do mux
     * para aqui e o parcial é descartado por quem chama.
     */
    fun remux(
        videoFile: File,
        audioFile: File,
        outputFile: File,
        shouldStop: () -> Boolean
    ) {
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var expectedVideoSamples = 0L
        var expectedAudioSamples = 0L
        var expectedVideoLastUs = -1L
        var expectedAudioLastUs = -1L
        try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            audioExtractor.setDataSource(audioFile.absolutePath)
            val videoTrack = selectTrack(
                videoExtractor, "video/", SUPPORTED_VIDEO_MIMES
            )
            val audioTrack = selectTrack(
                audioExtractor, "audio/", SUPPORTED_AUDIO_MIMES
            )
            val videoFormat = videoExtractor.getTrackFormat(videoTrack)
            val audioFormat = audioExtractor.getTrackFormat(audioTrack)
            outputFile.delete()
            muxer = MediaMuxer(
                outputFile.absolutePath,
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            )
            // Whitelist de chaves no addTrack: o formato do
            // extractor carrega chaves que o muxer rejeita ou
            // interpreta mal (KEY_MAX_INPUT_SIZE, color aspects,
            // HDR, duração, rotação) — só passa o que o muxer
            // precisa; rotação vai pelo setOrientationHint.
            val muxVideoTrack = muxer.addTrack(
                whitelistedFormat(videoFormat)
            )
            val muxAudioTrack = muxer.addTrack(
                whitelistedFormat(audioFormat)
            )
            if (videoFormat.containsKey(MediaFormat.KEY_ROTATION)) {
                val rotation = videoFormat.getInteger(
                    MediaFormat.KEY_ROTATION
                )
                if (rotation in setOf(0, 90, 180, 270)) {
                    muxer.setOrientationHint(rotation)
                }
            }
            muxer.start()
            muxerStarted = true
            val videoReader = TrackReader(videoExtractor, muxVideoTrack)
            val audioReader = TrackReader(audioExtractor, muxAudioTrack)
            copyInterleaved(muxer, videoReader, audioReader, shouldStop)
            expectedVideoSamples = videoReader.samplesWritten
            expectedAudioSamples = audioReader.samplesWritten
            expectedVideoLastUs = videoReader.lastWrittenUs
            expectedAudioLastUs = audioReader.lastWrittenUs
            muxer.stop()
            muxerStarted = false
        } finally {
            if (muxerStarted) {
                // Parada/falha no meio: stop() pode lançar com muxer
                // incompleto; o parcial é apagado por quem chama.
                runCatching { muxer?.stop() }
            }
            runCatching { muxer?.release() }
            videoExtractor.release()
            audioExtractor.release()
        }
        verifyTwoTracks(
            outputFile,
            expectedVideoSamples, expectedAudioSamples,
            expectedVideoLastUs, expectedAudioLastUs
        )
    }

    /**
     * Cópia só das chaves que o MediaMuxer MPEG-4 aceita/precisa.
     * Todo o resto do formato do extractor (max-input-size, color
     * standard/transfer/range, hdr-static-info, duration,
     * rotation, capture-rate etc.) fica fora de propósito.
     */
    private fun whitelistedFormat(source: MediaFormat): MediaFormat {
        val out = MediaFormat()
        val intKeys = listOf(
            MediaFormat.KEY_WIDTH,
            MediaFormat.KEY_HEIGHT,
            MediaFormat.KEY_FRAME_RATE,
            MediaFormat.KEY_BIT_RATE,
            MediaFormat.KEY_SAMPLE_RATE,
            MediaFormat.KEY_CHANNEL_COUNT,
            MediaFormat.KEY_AAC_PROFILE,
            MediaFormat.KEY_PROFILE,
            MediaFormat.KEY_LEVEL
        )
        for (key in intKeys) {
            if (source.containsKey(key)) {
                runCatching { out.setInteger(key, source.getInteger(key)) }
            }
        }
        for (key in listOf(MediaFormat.KEY_MIME, MediaFormat.KEY_LANGUAGE)) {
            if (source.containsKey(key)) {
                source.getString(key)?.let { out.setString(key, it) }
            }
        }
        for (key in listOf("csd-0", "csd-1", "csd-2")) {
            if (source.containsKey(key)) {
                runCatching {
                    source.getByteBuffer(key)?.let { buffer ->
                        out.setByteBuffer(key, buffer.duplicate())
                    }
                }
            }
        }
        return out
    }

    private fun selectTrack(
        extractor: MediaExtractor,
        mimePrefix: String,
        supportedMimes: Set<String>
    ): Int {
        for (index in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(index)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (!mime.startsWith(mimePrefix)) continue
            if (mime !in supportedMimes) throw UnsupportedTrackException()
            extractor.selectTrack(index)
            return index
        }
        throw UnsupportedTrackException()
    }

    private class TrackReader(
        val extractor: MediaExtractor,
        val muxTrack: Int
    ) {
        var buffer: ByteBuffer = ByteBuffer.allocate(1024 * 1024)
        val info = MediaCodec.BufferInfo()
        var done = false
        var lastPresentationUs = -1L
        var samplesWritten = 0L
        var lastWrittenUs = -1L

        /** Lê a próxima amostra; false = trilha acabou. */
        fun advance(): Boolean {
            if (done) return false
            while (true) {
                // getSampleSize() exige API 28 (minSdk 24): le e, se
                // encheu o buffer, dobra e rele a mesma amostra
                // (extractor nao avanca ate advance()).
                var read: Int
                while (true) {
                    buffer.clear()
                    read = extractor.readSampleData(buffer, 0)
                    if (read < buffer.capacity()) break
                    if (buffer.capacity() >= MAX_SAMPLE_BYTES) {
                        throw UnsupportedTrackException()
                    }
                    buffer = ByteBuffer.allocate(
                        minOf(buffer.capacity() * 2, MAX_SAMPLE_BYTES)
                    )
                }
                if (read < 0) {
                    done = true
                    return false
                }
                if (read == 0) {
                    // Amostra vazia não entra no muxer; avança.
                    if (!extractor.advance()) {
                        done = true
                        return false
                    }
                    continue
                }
                info.offset = 0
                info.size = read
                // B-frames: o extractor entrega em ordem de
                // decodificação e o PTS pode andar para trás entre
                // amostras vizinhas; o muxer exige PTS crescente
                // por trilha. Grampo monotônico mínimo (+1µs): o
                // PTS original volta a mandar assim que passa do
                // grampo, sem acumular desvio de sincronia.
                val presentationUs = maxOf(
                    extractor.sampleTime, lastPresentationUs + 1
                )
                info.presentationTimeUs = presentationUs
                lastPresentationUs = presentationUs
                info.flags = if (
                    extractor.sampleFlags and
                    MediaExtractor.SAMPLE_FLAG_SYNC != 0
                ) {
                    MediaCodec.BUFFER_FLAG_KEY_FRAME
                } else {
                    0
                }
                return true
            }
        }

        fun writeTo(muxer: MediaMuxer) {
            muxer.writeSampleData(muxTrack, buffer, info)
            samplesWritten++
            lastWrittenUs = info.presentationTimeUs
            extractor.advance()
        }
    }

    private fun copyInterleaved(
        muxer: MediaMuxer,
        video: TrackReader,
        audio: TrackReader,
        shouldStop: () -> Boolean
    ) {
        var hasVideo = video.advance()
        var hasAudio = audio.advance()
        if (!hasVideo || !hasAudio) throw UnsupportedTrackException()
        while (hasVideo || hasAudio) {
            if (shouldStop()) throw MuxStoppedException()
            val writeVideo = when {
                !hasAudio -> true
                !hasVideo -> false
                else -> video.info.presentationTimeUs <=
                    audio.info.presentationTimeUs
            }
            if (writeVideo) {
                video.writeTo(muxer)
                hasVideo = video.advance()
            } else {
                audio.writeTo(muxer)
                hasAudio = audio.advance()
            }
        }
    }

    /**
     * Saída só vale se reabrir com vídeo E áudio de verdade, com
     * TODAS as amostras escritas e duração compatível com o último
     * PTS escrito — muxer que truncou a trilha no meio não passa
     * como sucesso.
     */
    private fun verifyTwoTracks(
        outputFile: File,
        expectedVideoSamples: Long,
        expectedAudioSamples: Long,
        expectedVideoLastUs: Long,
        expectedAudioLastUs: Long
    ) {
        if (!outputFile.isFile || outputFile.length() <= 0) {
            throw UnsupportedTrackException()
        }
        if (expectedVideoSamples <= 0 || expectedAudioSamples <= 0) {
            throw UnsupportedTrackException()
        }
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(outputFile.absolutePath)
            var videoIndex = -1
            var audioIndex = -1
            for (index in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(index)
                    .getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && videoIndex < 0) {
                    videoIndex = index
                }
                if (mime.startsWith("audio/") && audioIndex < 0) {
                    audioIndex = index
                }
            }
            if (videoIndex < 0 || audioIndex < 0) {
                throw UnsupportedTrackException()
            }
            extractor.selectTrack(videoIndex)
            extractor.selectTrack(audioIndex)
            var videoSamples = 0L
            var audioSamples = 0L
            var videoLastUs = -1L
            var audioLastUs = -1L
            var guard = 0L
            while (extractor.sampleTrackIndex >= 0) {
                if (++guard > MAX_VERIFY_SAMPLES) {
                    throw UnsupportedTrackException()
                }
                when (extractor.sampleTrackIndex) {
                    videoIndex -> {
                        videoSamples++
                        videoLastUs = maxOf(
                            videoLastUs, extractor.sampleTime
                        )
                    }
                    audioIndex -> {
                        audioSamples++
                        audioLastUs = maxOf(
                            audioLastUs, extractor.sampleTime
                        )
                    }
                }
                if (!extractor.advance()) break
            }
            if (videoSamples != expectedVideoSamples ||
                audioSamples != expectedAudioSamples
            ) {
                throw UnsupportedTrackException()
            }
            // Último PTS relido tem que acompanhar o escrito
            // (tolerância de 1 s p/ edit list/priming do AAC).
            if (videoLastUs < expectedVideoLastUs - 1_000_000 ||
                audioLastUs < expectedAudioLastUs - 1_000_000
            ) {
                throw UnsupportedTrackException()
            }
        } finally {
            extractor.release()
        }
    }

    /** Pausa/cancelamento/exclusão durante o mux. */
    class MuxStoppedException : Exception("mux parado")

    // Teto por amostra: 16 MiB já é keyframe 4K folgado; 64 MiB
    // × 2 leitores era risco de OOM (Error fora do fallback).
    // Amostra maior cai p/ dois arquivos, e OutOfMemoryError no
    // mux também é capturado por quem chama.
    private const val MAX_SAMPLE_BYTES = 16 * 1024 * 1024
    private const val MAX_VERIFY_SAMPLES = 5_000_000L
}
