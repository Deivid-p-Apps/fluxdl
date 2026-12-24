package com.deividpapps.fluxdl

import android.app.Application
import com.deividpapps.fluxdl.data.AdBlockFilterStore
import com.deividpapps.fluxdl.service.AutomationRuntime
import com.deividpapps.fluxdl.service.DownloadRuntime
import com.deividpapps.fluxdl.service.SegmentRuntime
import com.deividpapps.fluxdl.service.TorrentRuntime

class FluxApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Motor Rust (nativo + SQLite + retomada) fora da main thread:
        // bloquear aqui atrasava o primeiro frame e todo toque inicial.
        DownloadRuntime.initAsync(this)
        // Filtros do bloqueador: metadados/toggles baratos aqui, texto das
        // listas instaladas carrega em IO e troca o snapshot quando pronto.
        AdBlockFilterStore.init(this)
        // Torrent: só restaura se já houver sessão persistida (torrent
        // ativo sobrevive à morte do processo sem abrir a tela).
        TorrentRuntime.startIfPersisted(this)
        // HLS: segmentos já baixados sobrevivem à morte do processo.
        SegmentRuntime.startIfPersisted(this)
        // Automação (janela/Wi-Fi/bateria) + widget: avaliação fora
        // da main; sem regra ligada ela é só uma leitura barata.
        AutomationRuntime.start(this)
    }
}
