package com.deividpapps.fluxdl

import android.app.Application
import com.deividpapps.fluxdl.service.DownloadRuntime

class FluxApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Motor Rust (nativo + SQLite + retomada) fora da main thread:
        // bloquear aqui atrasava o primeiro frame e todo toque inicial.
        DownloadRuntime.initAsync(this)
    }
}
