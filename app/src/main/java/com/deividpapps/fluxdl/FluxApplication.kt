package com.deividpapps.fluxdl

import android.app.Application
import com.deividpapps.fluxdl.service.DownloadRuntime

class FluxApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        DownloadRuntime.init(this)
    }
}
