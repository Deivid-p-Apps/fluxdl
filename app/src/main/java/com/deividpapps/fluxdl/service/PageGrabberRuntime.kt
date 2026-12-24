package com.deividpapps.fluxdl.service

import com.deividpapps.fluxdl.data.AndroidCookieProvider
import com.deividpapps.fluxdl.data.GrabberCandidate
import com.deividpapps.fluxdl.data.extractHtmlGrabberPage
import com.deividpapps.fluxdl.data.resolveGrabberUrl
import com.deividpapps.fluxdl.data.stripUrlUserInfo
import com.deividpapps.fluxdl.data.hostFromUrl
import com.deividpapps.fluxdl.data.isHttpUrl
import com.deividpapps.fluxdl.data.isKnownPopunderUrl
import com.deividpapps.fluxdl.data.isLocalOrPrivateHost
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Coletor por endereço colado: busca SÓ o HTML público da página,
 * por ação explícita do usuário. Não roda o site, não fura login/
 * paywall/DRM (página de login devolve o que ela expõe, e a lista
 * mostra isso honestamente).
 *
 * Proteções (mesmo desenho do HLS/poster):
 * - proxy ligado => recusa (não vaza fora do proxy);
 * - host local/privado e rede popunder conhecida barrados em cada
 *   salto de redirect (SSRF por forma; DNS rebinding residual é o
 *   limite declarado do app);
 * - cookie só do host inicial e só enquanto o redirect fica nele
 *   (CookieManager já é por host; aqui nem lê pra outro host) —
 *   declarado na tela: colar endereço usa a sessão já logada
 *   daquele host, redirect pra outro host não leva cookie;
 * - userinfo (usuário:senha@) removido do endereço e de redirects;
 * - tetos: 5 redirects, 2 MiB de HTML, prazo total de 30 s.
 * Limite declarado na tela: host local/privado é barrado pelo
 * nome/IP escrito; domínio público que resolve pra rede local
 * (DNS rebinding) não é detectado aqui.
 */
object PageGrabberRuntime {

    /** Erro já humano em PT-BR (a tela exibe como veio). */
    class GrabberException(message: String) : Exception(message)

    data class PageFetch(
        val finalUrl: String,
        val candidates: List<GrabberCandidate>,
        /** HTML cortado no teto OU baldes de candidatos cheios:
         *  lista pode estar incompleta (folha declara). */
        val bodyTruncated: Boolean,
        /** <base href> resolvido contra a página (null = sem base):
         *  relativos resolvem contra ele, Referer continua a página. */
        val baseUrl: String? = null
    )

    private const val MAX_REDIRECTS = 5
    private const val MAX_BODY_BYTES = 2 * 1024 * 1024
    private const val TOTAL_TIMEOUT_MS = 30_000L

    suspend fun fetchPage(
        rawUrl: String,
        invalidMessage: String,
        proxyMessage: String,
        blockedMessage: String,
        notHtmlMessage: String,
        failedMessage: String
    ): PageFetch = withContext(Dispatchers.IO) {
        val start = rawUrl.trim()
        if (!isHttpUrl(start) || hostFromUrl(start) == null ||
            start.any { it.isWhitespace() || it.isISOControl() }
        ) {
            throw GrabberException(invalidMessage)
        }
        if (!DownloadRuntime.settingsStore?.current?.proxy
                .isNullOrBlank()
        ) {
            throw GrabberException(proxyMessage)
        }
        val startHost = hostFromUrl(start)
        // Credencial em URL colada não vai pra rede nem pra lista.
        var current = stripUrlUserInfo(start)
        var redirects = 0
        val deadlineMs = System.currentTimeMillis() + TOTAL_TIMEOUT_MS
        while (true) {
            val remainingMs = deadlineMs - System.currentTimeMillis()
            if (remainingMs <= 0L) throw GrabberException(failedMessage)
            val host = hostFromUrl(current)
            if (host == null || isLocalOrPrivateHost(host) ||
                isKnownPopunderUrl(current)
            ) {
                throw GrabberException(blockedMessage)
            }
            val connection = try {
                (URL(current).openConnection() as HttpURLConnection).apply {
                    connectTimeout = minOf(15_000L, remainingMs).toInt()
                    readTimeout = minOf(15_000L, remainingMs).toInt()
                    instanceFollowRedirects = false
                    setRequestProperty("Accept", "text/html,*/*;q=0.1")
                    // Cookie só same-host do endereço colado: em
                    // redirect pra outro host nem é lido.
                    if (host == startHost) {
                        AndroidCookieProvider().cookieForUrl(current)
                            ?.takeIf { it.isNotBlank() }
                            ?.let { setRequestProperty("Cookie", it) }
                    }
                }
            } catch (t: CancellationException) {
                throw t
            } catch (_: Throwable) {
                throw GrabberException(failedMessage)
            }
            try {
                val code = connection.responseCode
                if (code in 300..399) {
                    val location = connection
                        .getHeaderField("Location")?.trim()
                    if (location.isNullOrEmpty() ||
                        redirects >= MAX_REDIRECTS
                    ) {
                        throw GrabberException(failedMessage)
                    }
                    val next = try {
                        java.net.URI(current).resolve(location).toString()
                    } catch (_: Exception) {
                        throw GrabberException(failedMessage)
                    }
                    if (!isHttpUrl(next)) {
                        throw GrabberException(blockedMessage)
                    }
                    current = stripUrlUserInfo(next)
                    redirects++
                    continue
                }
                if (code !in 200..299) {
                    throw GrabberException(failedMessage)
                }
                val contentType = connection.contentType
                    ?.substringBefore(';')?.trim()?.lowercase()
                if (contentType != null &&
                    contentType != "text/html" &&
                    contentType != "application/xhtml+xml"
                ) {
                    throw GrabberException(notHtmlMessage)
                }
                val charset = connection.contentType
                    ?.substringAfter("charset=", "")
                    ?.trim()?.trim('"')
                    ?.takeIf { it.isNotEmpty() }
                    ?.let {
                        runCatching { charset(it) }.getOrNull()
                    } ?: Charsets.UTF_8
                val out = ByteArrayOutputStream()
                var truncated = false
                connection.inputStream.use { input ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        // Prazo total também no corpo pingando:
                        // readTimeout é por leitura, isto é o teto.
                        if (System.currentTimeMillis() > deadlineMs) {
                            throw GrabberException(failedMessage)
                        }
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (out.size() + read > MAX_BODY_BYTES) {
                            val room = MAX_BODY_BYTES - out.size()
                            if (room > 0) out.write(buffer, 0, room)
                            truncated = true
                            break
                        }
                        out.write(buffer, 0, read)
                    }
                }
                val html = String(out.toByteArray(), charset)
                val extracted = extractHtmlGrabberPage(html)
                return@withContext PageFetch(
                    finalUrl = current,
                    candidates = extracted.candidates,
                    bodyTruncated = truncated || extracted.truncated,
                    baseUrl = extracted.baseHref?.let { base ->
                        resolveGrabberUrl(base, current)
                    }
                )
            } catch (t: GrabberException) {
                throw t
            } catch (t: CancellationException) {
                throw t
            } catch (_: Throwable) {
                throw GrabberException(failedMessage)
            } finally {
                connection.disconnect()
            }
        }
        @Suppress("UNREACHABLE_CODE")
        throw GrabberException(failedMessage)
    }
}
