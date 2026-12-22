package com.deividpapps.fluxdl.data

import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import com.deividpapps.fluxdl.core.CookieProvider
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Implementação Android do callback UniFFI CookieProvider.
 *
 * O callback é chamado do lado Rust durante o probe (thread de IO/tokio).
 * Para não acessar o CookieManager fora da main thread, posta a leitura no
 * Handler principal e espera com timeout curto; se já estiver na main thread,
 * lê diretamente (sem deadlock). Nenhuma exceção atravessa o callback JNI:
 * qualquer falha vira null.
 */
class AndroidCookieProvider(
    private val timeoutMs: Long = 1000L
) : CookieProvider {
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun cookieForUrl(url: String): String? {
        return try {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                readCookie(url)
            } else {
                val latch = CountDownLatch(1)
                var result: String? = null
                val posted = mainHandler.post {
                    try {
                        result = readCookie(url)
                    } finally {
                        latch.countDown()
                    }
                }
                if (!posted) {
                    null
                } else if (latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                    result
                } else {
                    null
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } catch (_: Throwable) {
            null
        }
    }

    private fun readCookie(url: String): String? {
        return try {
            CookieManager.getInstance().getCookie(url)
        } catch (_: Exception) {
            null
        }
    }
}
