package com.deividpapps.fluxdl

import android.app.Application
import com.deividpapps.fluxdl.data.AdBlockFilterStore
import com.deividpapps.fluxdl.service.DownloadRuntime

class FluxApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Motor Rust (nativo + SQLite + retomada) fora da main thread:
        // bloquear aqui atrasava o primeiro frame e todo toque inicial.
        DownloadRuntime.initAsync(this)
        // Filtros do bloqueador: metadados/toggles baratos aqui, texto das
        // listas instaladas carrega em IO e troca o snapshot quando pronto.
        AdBlockFilterStore.init(this)
    }
}
