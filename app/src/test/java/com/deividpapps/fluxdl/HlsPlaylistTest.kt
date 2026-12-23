package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.HlsContainer
import com.deividpapps.fluxdl.data.HlsErrorKind
import com.deividpapps.fluxdl.data.HlsException
import com.deividpapps.fluxdl.data.HlsInitSegment
import com.deividpapps.fluxdl.data.HlsKey
import com.deividpapps.fluxdl.data.HlsParsedPlaylist
import com.deividpapps.fluxdl.data.HlsByteRange
import com.deividpapps.fluxdl.data.HlsSegment
import com.deividpapps.fluxdl.data.hlsPruneUnusedPieces
import com.deividpapps.fluxdl.data.hlsContentRangeMatches
import com.deividpapps.fluxdl.data.hlsEstimatedBytes
import com.deividpapps.fluxdl.data.hlsFirstSegmentSignatureOk
import com.deividpapps.fluxdl.data.hlsSniffContainer
import com.deividpapps.fluxdl.data.hlsSourceAllowed
import com.deividpapps.fluxdl.data.hlsFileNameBase
import com.deividpapps.fluxdl.data.hlsHeadersForTarget
import com.deividpapps.fluxdl.data.hlsIvBytes
import com.deividpapps.fluxdl.data.hlsVariantLabel
import com.deividpapps.fluxdl.data.hlsByteRangeSane
import com.deividpapps.fluxdl.data.hlsCookieAllowedForHop
import com.deividpapps.fluxdl.data.hlsDisplayUrl
import com.deividpapps.fluxdl.data.hlsHeadersAfterRedirectHop
import com.deividpapps.fluxdl.data.segmentRedirectDowngrade
import com.deividpapps.fluxdl.data.hlsInitSignatureOk
import com.deividpapps.fluxdl.data.hlsOriginKey
import com.deividpapps.fluxdl.data.hlsSegmentSignatureOk
import com.deividpapps.fluxdl.data.hlsReferencedInitIndices
import com.deividpapps.fluxdl.data.hlsReferencedKeyIndices
import com.deividpapps.fluxdl.data.parseHlsPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class HlsPlaylistTest {

    private fun master(text: String, base: String = "https://cdn.exemplo.com/v/master.m3u8") =
        (parseHlsPlaylist(text, base) as HlsParsedPlaylist.Master).playlist

    private fun media(text: String, base: String = "https://cdn.exemplo.com/v/720.m3u8") =
        (parseHlsPlaylist(text, base) as HlsParsedPlaylist.Media).playlist

    private fun expectKind(kind: HlsErrorKind, block: () -> Unit) {
        try {
            block()
            fail("esperava HlsException $kind")
        } catch (e: HlsException) {
            assertEquals(kind, e.kind)
            // Erro humano nunca carrega URL/token.
            assertFalse(e.message!!.contains("http"))
        }
    }

    @Test
    fun masterVariantesOrdenadasERelativasResolvidas() {
        val playlist = master(
            """
            #EXTM3U
            #EXT-X-VERSION:6
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360,CODECS="avc1.4d401f,mp4a.40.2"
            360/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2800000,AVERAGE-BANDWIDTH=2500000,RESOLUTION=1280x720,CODECS="avc1.640028,mp4a.40.2",FRAME-RATE=29.970
            ../720/index.m3u8?token=abc
            #EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080,CODECS="hvc1.2.4.L123,mp4a.40.2"
            https://outro.exemplo.com/1080.m3u8
            """.trimIndent()
        )
        assertEquals(3, playlist.variants.size)
        // Maior qualidade primeiro.
        assertEquals(1080, playlist.variants[0].height)
        assertEquals("https://outro.exemplo.com/1080.m3u8", playlist.variants[0].url)
        assertEquals(
            "https://cdn.exemplo.com/720/index.m3u8?token=abc",
            playlist.variants[1].url
        )
        assertEquals(2_500_000L, playlist.variants[1].averageBandwidthBps)
        assertEquals("1280×720 • 2,8 Mb/s • H.264 + AAC", hlsVariantLabel(playlist.variants[1]))
        assertFalse(playlist.hasSeparateAudio)
        assertFalse(playlist.variants.any { it.requiresSeparateAudio })
    }

    @Test
    fun masterAudioSeparadoMarcaVariante() {
        val playlist = master(
            """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Portugues",DEFAULT=YES,URI="audio/pt.m3u8"
            #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="leg",NAME="PT",URI="leg/pt.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=2800000,RESOLUTION=1280x720,CODECS="avc1.640028,mp4a.40.2",AUDIO="aud",SUBTITLES="leg"
            720.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=640x360,CODECS="avc1.4d401f,mp4a.40.2"
            360-muxado.m3u8
            """.trimIndent()
        )
        assertTrue(playlist.hasSeparateAudio)
        val separada = playlist.variants.first { it.height == 720 }
        val muxada = playlist.variants.first { it.height == 360 }
        assertTrue(separada.requiresSeparateAudio)
        assertFalse(muxada.requiresSeparateAudio)
    }

    @Test
    fun masterAudioMuxadoSemUriNaoMarca() {
        val playlist = master(
            """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Original",DEFAULT=YES
            #EXT-X-STREAM-INF:BANDWIDTH=1000000,AUDIO="aud"
            v.m3u8
            """.trimIndent()
        )
        assertFalse(playlist.hasSeparateAudio)
        assertFalse(playlist.variants[0].requiresSeparateAudio)
    }

    @Test
    fun mediaTsBasicaComSequenciaEDuracao() {
        val playlist = media(
            """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-MEDIA-SEQUENCE:42
            #EXT-X-PLAYLIST-TYPE:VOD
            #EXTINF:6.006,
            seg-42.ts
            #EXTINF:5.5,titulo qualquer
            /abs/seg-43.ts
            #EXT-X-DISCONTINUITY
            #EXTINF:6.0,
            https://cdn2.exemplo.com/seg-44.ts?sig=xyz
            #EXT-X-ENDLIST
            """.trimIndent()
        )
        assertEquals(3, playlist.segments.size)
        assertEquals(42L, playlist.segments[0].mediaSequence)
        assertEquals(44L, playlist.segments[2].mediaSequence)
        assertEquals("https://cdn.exemplo.com/v/seg-42.ts", playlist.segments[0].url)
        assertEquals("https://cdn.exemplo.com/abs/seg-43.ts", playlist.segments[1].url)
        assertEquals(17.506, playlist.totalDurationSeconds, 0.001)
        assertEquals(6.0, playlist.targetDurationSeconds!!, 0.001)
        assertEquals(HlsContainer.TS, playlist.container)
        assertEquals(1, playlist.discontinuities)
        assertNull(playlist.knownBytes)
    }

    @Test
    fun mediaAes128ComIvExplicitoERotacao() {
        val playlist = media(
            """
            #EXTM3U
            #EXT-X-TARGETDURATION:4
            #EXT-X-KEY:METHOD=AES-128,URI="chave1.bin",IV=0x0000000000000000000000000000002a
            #EXTINF:4,
            a.ts
            #EXT-X-KEY:METHOD=AES-128,URI="chave1.bin",IV=0x0000000000000000000000000000002a
            #EXTINF:4,
            b.ts
            #EXT-X-KEY:METHOD=AES-128,URI="https://chaves.exemplo.com/k2"
            #EXTINF:4,
            c.ts
            #EXT-X-KEY:METHOD=NONE
            #EXTINF:4,
            d.ts
            #EXT-X-ENDLIST
            """.trimIndent()
        )
        // Mesma chave repetida não duplica; rotação cria a segunda.
        assertEquals(2, playlist.keys.size)
        assertEquals(0, playlist.segments[0].keyIndex)
        assertEquals(0, playlist.segments[1].keyIndex)
        assertEquals(1, playlist.segments[2].keyIndex)
        assertEquals(-1, playlist.segments[3].keyIndex)
        assertEquals(
            "0000000000000000000000000000002a",
            playlist.segments[0].ivHex
        )
        assertNull(playlist.segments[2].ivHex)
        assertEquals(
            "https://cdn.exemplo.com/v/chave1.bin",
            playlist.keys[0].url
        )
    }

    @Test
    fun ivSemExplicitoUsaMediaSequence() {
        val iv = hlsIvBytes(null, 0x0102030405060708L)
        assertEquals(
            "00000000000000000102030405060708",
            iv.joinToString("") { "%02x".format(it) }
        )
        val explicit = hlsIvBytes("0000000000000000000000000000002a", 999)
        assertEquals(0x2a.toByte(), explicit[15])
    }

    @Test
    fun mediaFmp4ComMapEByteRange() {
        val playlist = media(
            """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-MAP:URI="init.mp4",BYTERANGE="800@0"
            #EXTINF:6,
            #EXT-X-BYTERANGE:100000@800
            video.m4s
            #EXTINF:6,
            #EXT-X-BYTERANGE:90000
            video.m4s
            #EXT-X-ENDLIST
            """.trimIndent()
        )
        assertEquals(HlsContainer.MP4_FRAGMENTED, playlist.container)
        assertEquals("mp4", playlist.container.extension)
        assertEquals(1, playlist.inits.size)
        assertEquals(800L, playlist.inits[0].byteRange!!.length)
        assertEquals(0, playlist.segments[0].initIndex)
        assertEquals(100_000L, playlist.segments[0].byteRange!!.length)
        assertEquals(800L, playlist.segments[0].byteRange!!.offset)
        // Sem offset: continua do fim do trecho anterior do mesmo arquivo.
        assertEquals(100_800L, playlist.segments[1].byteRange!!.offset)
        assertEquals(190_800L, playlist.knownBytes)
    }

    @Test
    fun liveSemEndlistRecusada() {
        expectKind(HlsErrorKind.LIVE) {
            media(
                """
                #EXTM3U
                #EXT-X-TARGETDURATION:4
                #EXT-X-MEDIA-SEQUENCE:100
                #EXTINF:4,
                live-100.ts
                #EXTINF:4,
                live-101.ts
                """.trimIndent()
            )
        }
    }

    @Test
    fun drmRecusado() {
        expectKind(HlsErrorKind.DRM) {
            media(
                """
                #EXTM3U
                #EXT-X-KEY:METHOD=SAMPLE-AES,URI="skd://chave",KEYFORMAT="com.apple.streamingkeydelivery"
                #EXTINF:4,
                a.ts
                #EXT-X-ENDLIST
                """.trimIndent()
            )
        }
        expectKind(HlsErrorKind.DRM) {
            master(
                """
                #EXTM3U
                #EXT-X-SESSION-KEY:METHOD=SAMPLE-AES-CTR,URI="data:text/plain;base64,AAAA",KEYFORMAT="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"
                #EXT-X-STREAM-INF:BANDWIDTH=1000000
                v.m3u8
                """.trimIndent()
            )
        }
    }

    @Test
    fun gapEDeltaRecusados() {
        expectKind(HlsErrorKind.GAP) {
            media(
                """
                #EXTM3U
                #EXTINF:4,
                a.ts
                #EXT-X-GAP
                #EXTINF:4,
                b.ts
                #EXT-X-ENDLIST
                """.trimIndent()
            )
        }
        expectKind(HlsErrorKind.DELTA_UPDATE) {
            media(
                """
                #EXTM3U
                #EXT-X-SKIP:SKIPPED-SEGMENTS=10
                #EXTINF:4,
                a.ts
                #EXT-X-ENDLIST
                """.trimIndent()
            )
        }
    }

    @Test
    fun naoPlaylistEInvalida() {
        expectKind(HlsErrorKind.NOT_PLAYLIST) {
            parseHlsPlaylist("<html>oi</html>", "https://exemplo.com/x.m3u8")
        }
        expectKind(HlsErrorKind.INVALID) {
            media("#EXTM3U\n#EXT-X-ENDLIST\n")
        }
        expectKind(HlsErrorKind.INVALID) {
            media("#EXTM3U\nseg.ts\n#EXT-X-ENDLIST\n")
        }
        // Credencial embutida vinda da playlist não é usada.
        expectKind(HlsErrorKind.INVALID) {
            media(
                "#EXTM3U\n#EXTINF:4,\nhttps://user:senha@exemplo.com/a.ts\n#EXT-X-ENDLIST\n"
            )
        }
    }

    @Test
    fun defineSubstituiVariavelEQueryParam() {
        val playlist = media(
            """
            #EXTM3U
            #EXT-X-DEFINE:NAME="host",VALUE="https://midia.exemplo.com"
            #EXT-X-DEFINE:NAME="tok",QUERYPARAM="token"
            #EXTINF:4,
            {${'$'}host}/a.ts?token={${'$'}tok}
            #EXT-X-ENDLIST
            """.trimIndent(),
            base = "https://cdn.exemplo.com/v/720.m3u8?token=segredo123"
        )
        assertEquals(
            "https://midia.exemplo.com/a.ts?token=segredo123",
            playlist.segments[0].url
        )
    }

    @Test
    fun tetosDeSegmentosETexto() {
        val many = buildString {
            append("#EXTM3U\n")
            repeat(20_001) { append("#EXTINF:4,\ns$it.ts\n") }
            append("#EXT-X-ENDLIST\n")
        }
        expectKind(HlsErrorKind.TOO_LARGE) { media(many) }
        expectKind(HlsErrorKind.TOO_LARGE) {
            parseHlsPlaylist("#EXTM3U\n" + "x".repeat(4_000_001), "https://e.com/a.m3u8")
        }
    }

    @Test
    fun conteinerPorExtensao() {
        fun containerOf(segment: String): HlsContainer = media(
            "#EXTM3U\n#EXTINF:4,\n$segment\n#EXT-X-ENDLIST\n"
        ).container
        assertEquals(HlsContainer.TS, containerOf("a.m2ts"))
        assertEquals(HlsContainer.AAC, containerOf("a.aac"))
        assertEquals(HlsContainer.MP3, containerOf("a.mp3"))
        assertEquals(HlsContainer.UNKNOWN, containerOf("a.m4s"))
        assertEquals(HlsContainer.UNKNOWN, containerOf("a.bin?x=1"))
    }

    @Test
    fun nomeBaseEEstimativa() {
        assertEquals("Meu Vídeo", hlsFileNameBase("Meu Vídeo", "https://e.com/v.m3u8"))
        assertEquals("playlist", hlsFileNameBase("", "https://e.com/dir/playlist.m3u8?t=1"))
        assertEquals("video", hlsFileNameBase(null, "https://e.com/.m3u8"))
        assertEquals(350_000L, hlsEstimatedBytes(2_800_000, 1.0))
        assertEquals(0L, hlsEstimatedBytes(0, 10.0))
    }

    @Test
    fun headersMesmoHostMantemCookieCrossHostNao() {
        val base = mapOf(
            "User-Agent" to "UA",
            "Cookie" to "sessao=segredo",
            "Referer" to "https://site.exemplo.com/pagina?token=x",
            "Authorization" to "Bearer segredo",
            "X-Custom" to "valor"
        )
        val same = hlsHeadersForTarget(
            base,
            playlistUrl = "https://cdn.exemplo.com/v/master.m3u8",
            targetUrl = "https://cdn.exemplo.com/v/seg1.ts",
            pageUrl = "https://site.exemplo.com/pagina?token=x"
        )!!
        assertEquals("sessao=segredo", same["Cookie"])
        assertEquals("Bearer segredo", same["Authorization"])
        // Referer cross-host vira só a origem da página.
        assertEquals("https://site.exemplo.com/", same["Referer"])

        val cross = hlsHeadersForTarget(
            base,
            playlistUrl = "https://cdn.exemplo.com/v/master.m3u8",
            targetUrl = "https://outro.exemplo.net/seg1.ts",
            pageUrl = "https://site.exemplo.com/pagina?token=x"
        )!!
        assertNull(cross["Cookie"])
        assertNull(cross["Authorization"])
        assertNull(cross["X-Custom"])
        assertEquals("UA", cross["User-Agent"])
        assertEquals("https://site.exemplo.com/", cross["Referer"])

        // Downgrade https -> http: sem cookie nem referer.
        val downgrade = hlsHeadersForTarget(
            base,
            playlistUrl = "https://cdn.exemplo.com/v/master.m3u8",
            targetUrl = "http://cdn.exemplo.com/v/seg1.ts",
            pageUrl = "https://site.exemplo.com/pagina"
        )!!
        assertNull(downgrade["Cookie"])
        assertNull(downgrade["Referer"])
    }

    @Test
    fun headersRedeLocalDePaginaPublicaBloqueado() {
        val base = mapOf("User-Agent" to "UA")
        assertNull(
            hlsHeadersForTarget(
                base,
                playlistUrl = "https://cdn.exemplo.com/v/master.m3u8",
                targetUrl = "http://192.168.0.10/seg1.ts",
                pageUrl = "https://site.exemplo.com/pagina"
            )
        )
        // Página local de verdade (dev server) continua funcionando.
        val local = hlsHeadersForTarget(
            base,
            playlistUrl = "http://192.168.0.10:8080/master.m3u8",
            targetUrl = "http://192.168.0.10:8080/seg1.ts",
            pageUrl = "http://192.168.0.10:8080/pagina"
        )
        assertTrue(local != null)
    }

    @Test
    fun aes128DecifraComIvDaMediaSequence() {
        // Mesmo caminho do motor: AES/CBC/PKCS5Padding com IV derivado
        // da media sequence quando a playlist não declara IV.
        val key = ByteArray(16) { it.toByte() }
        val plain = ByteArray(188 * 4) { i ->
            if (i % 188 == 0) 0x47 else (i % 251).toByte()
        }
        val cipher = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(key, "AES"),
            javax.crypto.spec.IvParameterSpec(hlsIvBytes(null, 42L))
        )
        val encrypted = cipher.doFinal(plain)
        val decipher = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding")
        decipher.init(
            javax.crypto.Cipher.DECRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(key, "AES"),
            javax.crypto.spec.IvParameterSpec(hlsIvBytes(null, 42L))
        )
        val decrypted = decipher.doFinal(encrypted)
        assertTrue(plain.contentEquals(decrypted))
        assertEquals(0x47.toByte(), decrypted[0])
    }

    @Test
    fun fonteLocalDePaginaPublicaBloqueada() {
        // Página pública plantando playlist na LAN: SSRF barrado.
        assertFalse(
            hlsSourceAllowed(
                "http://192.168.0.10/video.m3u8",
                "https://site.exemplo.com/pagina"
            )
        )
        assertFalse(
            hlsSourceAllowed(
                "http://127.0.0.1:8080/video.m3u8",
                "https://site.exemplo.com/pagina"
            )
        )
        // Digitado/colado pelo usuário (sem página) e página local: ok.
        assertTrue(hlsSourceAllowed("http://192.168.0.10/video.m3u8", ""))
        assertTrue(
            hlsSourceAllowed(
                "http://192.168.0.10/video.m3u8",
                "http://192.168.0.10/pagina"
            )
        )
        assertTrue(
            hlsSourceAllowed(
                "https://cdn.exemplo.com/video.m3u8",
                "https://site.exemplo.com/pagina"
            )
        )
        // Segmento local a partir de playlist pública digitada: barrado
        // (página vazia não conta como página local).
        assertNull(
            hlsHeadersForTarget(
                mapOf("User-Agent" to "UA"),
                playlistUrl = "https://cdn.exemplo.com/master.m3u8",
                targetUrl = "http://192.168.0.10/seg1.ts",
                pageUrl = ""
            )
        )
    }

    @Test
    fun codecsSoVideoComAudioSeparadoMarcaMudo() {
        val playlist = master(
            """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="PT",URI="audio.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=2800000,RESOLUTION=1280x720,CODECS="avc1.640028"
            720-sem-grupo.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=640x360,CODECS="avc1.4d401f,mp4a.40.2"
            360-muxado.m3u8
            """.trimIndent()
        )
        assertTrue(playlist.variants[0].requiresSeparateAudio)
        assertFalse(playlist.variants[1].requiresSeparateAudio)
    }

    @Test
    fun assinaturaPrimeiroSegmento() {
        val ts = ByteArray(376) {
            when {
                it % 188 == 0 -> 0x47
                it % 188 == 3 -> 0x10
                else -> 0
            }
        }
        assertEquals(HlsContainer.TS, hlsSniffContainer(ts))
        assertTrue(hlsFirstSegmentSignatureOk(HlsContainer.TS, ts))
        val ftyp = byteArrayOf(0, 0, 0, 24) +
            "ftyp".toByteArray() + "isom".toByteArray()
        assertEquals(HlsContainer.MP4_FRAGMENTED, hlsSniffContainer(ftyp))
        // moof solto sem init não é MP4 tocável nem assinatura válida
        // para farejar contêiner desconhecido.
        val moof = byteArrayOf(0, 0, 0, 16) +
            "moof".toByteArray() + ByteArray(8)
        assertNull(hlsSniffContainer(moof))
        // Página HTML de erro com 200 nunca passa.
        val html = "<html><body>erro</body></html>".toByteArray()
        assertNull(hlsSniffContainer(html))
        assertFalse(hlsFirstSegmentSignatureOk(HlsContainer.TS, html))
        assertFalse(
            hlsFirstSegmentSignatureOk(HlsContainer.UNKNOWN, html)
        )
        val adts = byteArrayOf(0xFF.toByte(), 0xF1.toByte(), 0x50, 0x80.toByte())
        assertEquals(HlsContainer.AAC, hlsSniffContainer(adts))
    }

    @Test
    fun contentRangeConfere() {
        val range = HlsByteRange(length = 1000, offset = 800)
        assertTrue(hlsContentRangeMatches("bytes 800-1799/5000", range))
        assertTrue(hlsContentRangeMatches("bytes 800-1799/*", range))
        assertFalse(hlsContentRangeMatches("bytes 0-999/5000", range))
        assertFalse(hlsContentRangeMatches("bytes 800-1800/5000", range))
        assertFalse(hlsContentRangeMatches(null, range))
        assertFalse(hlsContentRangeMatches("lixo", range))
    }

    @Test
    fun parserBaixaEstrito() {
        // Offset de byterange inválido não vira continuação silenciosa.
        expectKind(HlsErrorKind.INVALID) {
            media(
                "#EXTM3U\n#EXTINF:4,\n#EXT-X-BYTERANGE:100@abc\na.ts\n#EXT-X-ENDLIST\n"
            )
        }
        // Segmentos após ENDLIST não entram.
        val playlist = media(
            """
            #EXTM3U
            #EXTINF:4,
            a.ts
            #EXT-X-ENDLIST
            #EXTINF:4,
            depois.ts
            """.trimIndent()
        )
        assertEquals(1, playlist.segments.size)
        // IV curto recusado; EXTINF 0 recusado.
        expectKind(HlsErrorKind.INVALID) {
            media(
                "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\",IV=0x1234\n" +
                    "#EXTINF:4,\na.ts\n#EXT-X-ENDLIST\n"
            )
        }
        expectKind(HlsErrorKind.INVALID) {
            media("#EXTM3U\n#EXTINF:0,\na.ts\n#EXT-X-ENDLIST\n")
        }
        // MAP BYTERANGE sem offset começa do zero.
        val mapped = media(
            """
            #EXTM3U
            #EXT-X-MAP:URI="init.mp4",BYTERANGE="800"
            #EXTINF:4,
            a.m4s
            #EXT-X-ENDLIST
            """.trimIndent()
        )
        assertEquals(0L, mapped.inits[0].byteRange!!.offset)
        assertEquals(HlsContainer.MP4_FRAGMENTED, mapped.container)
        // SESSION-KEY com KEYFORMAT de DRM recusa mesmo AES-128.
        expectKind(HlsErrorKind.DRM) {
            master(
                """
                #EXTM3U
                #EXT-X-SESSION-KEY:METHOD=AES-128,URI="k",KEYFORMAT="com.apple.streamingkeydelivery"
                #EXT-X-STREAM-INF:BANDWIDTH=1000000
                v.m3u8
                """.trimIndent()
            )
        }
    }

    @Test
    fun mapRepetidoSemOffsetEhSempreZero() {
        // Descontinuidade repete o mesmo MAP sem offset: é o MESMO
        // init (offset 0), não a continuação do último trecho do
        // arquivo — continuar corrompia o fMP4.
        val playlist = media(
            """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-MAP:URI="video.mp4",BYTERANGE="800"
            #EXTINF:6,
            #EXT-X-BYTERANGE:100000@800
            video.mp4
            #EXT-X-DISCONTINUITY
            #EXT-X-MAP:URI="video.mp4",BYTERANGE="800"
            #EXTINF:6,
            #EXT-X-BYTERANGE:90000@100800
            video.mp4
            #EXT-X-ENDLIST
            """.trimIndent()
        )
        assertEquals(1, playlist.inits.size)
        assertEquals(0L, playlist.inits[0].byteRange!!.offset)
        assertEquals(800L, playlist.inits[0].byteRange!!.length)
        assertEquals(0, playlist.segments[1].initIndex)
    }

    @Test
    fun audioSeparadoSemCodecsNemGrupoMarcaMudo() {
        // Rendition de áudio separada + variante sem AUDIO= e sem
        // CODECS provando áudio muxado: não é completa.
        val playlist = master(
            """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="PT",URI="audio.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=2800000,RESOLUTION=1280x720
            720-sem-codecs.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=640x360,CODECS="avc1.4d401f,mp4a.40.2"
            360-muxado.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=500000,AUDIO="inexistente"
            240-grupo-fantasma.m3u8
            """.trimIndent()
        )
        val byHeight = playlist.variants.associateBy { it.height }
        assertTrue(byHeight[720]!!.requiresSeparateAudio)
        assertFalse(byHeight[360]!!.requiresSeparateAudio)
        assertTrue(
            playlist.variants.first { it.bandwidthBps == 500_000L }
                .requiresSeparateAudio
        )
    }

    @Test
    fun displayUrlSoEsquemaEHost() {
        // Token no path e na query nunca aparece na exibição.
        assertEquals(
            "https://cdn.exemplo.com",
            hlsDisplayUrl(
                "https://cdn.exemplo.com/token-secreto123/video.m3u8" +
                    "?sig=abc"
            )
        )
        assertEquals(
            "http://192.168.0.10:8080",
            hlsDisplayUrl("http://user:senha@192.168.0.10:8080/a/b.m3u8")
        )
        assertEquals(
            "https://[::1]:8443",
            hlsDisplayUrl("https://[::1]:8443/x.m3u8")
        )
        assertEquals("", hlsDisplayUrl("não é url"))
        assertFalse(
            hlsDisplayUrl("https://e.com/segredo/video.m3u8")
                .contains("segredo")
        )
    }

    @Test
    fun byteRangeComTetoEOverflow() {
        // Gigante, offset absurdo e fim com overflow: recusados.
        expectKind(HlsErrorKind.INVALID) {
            media(
                "#EXTM3U\n#EXTINF:4,\n" +
                    "#EXT-X-BYTERANGE:999999999999@0\na.ts\n" +
                    "#EXT-X-ENDLIST\n"
            )
        }
        expectKind(HlsErrorKind.INVALID) {
            media(
                "#EXTM3U\n#EXTINF:4,\n" +
                    "#EXT-X-BYTERANGE:100@9999999999999999\na.ts\n" +
                    "#EXT-X-ENDLIST\n"
            )
        }
        expectKind(HlsErrorKind.INVALID) {
            media(
                "#EXTM3U\n#EXT-X-MAP:URI=\"i.mp4\"," +
                    "BYTERANGE=\"999999999999@0\"\n#EXTINF:4,\na.m4s\n" +
                    "#EXT-X-ENDLIST\n"
            )
        }
        assertFalse(hlsByteRangeSane(HlsByteRange(Long.MAX_VALUE, 0)))
        assertFalse(
            hlsByteRangeSane(HlsByteRange(100, Long.MAX_VALUE - 50))
        )
        assertTrue(hlsByteRangeSane(HlsByteRange(1000, 800)))
        // Media sequence absurda e tardia: recusadas.
        expectKind(HlsErrorKind.INVALID) {
            media(
                "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:9999999999999999\n" +
                    "#EXTINF:4,\na.ts\n#EXT-X-ENDLIST\n"
            )
        }
        expectKind(HlsErrorKind.INVALID) {
            media(
                "#EXTM3U\n#EXTINF:4,\na.ts\n" +
                    "#EXT-X-MEDIA-SEQUENCE:10\n#EXTINF:4,\nb.ts\n" +
                    "#EXT-X-ENDLIST\n"
            )
        }
    }

    @Test
    fun cookieRedirectDowngradeEOrigem() {
        // Âncora http, salto https -> http: cookie barrado (era o
        // vazamento: previousScheme recebia o esquema da URL nova).
        assertFalse(
            hlsCookieAllowedForHop(
                anchorUrl = "http://cdn.exemplo.com/master.m3u8",
                previousUrl = "https://cdn.exemplo.com/seg.ts",
                currentUrl = "http://cdn.exemplo.com/seg.ts"
            )
        )
        assertFalse(
            hlsCookieAllowedForHop(
                anchorUrl = "https://cdn.exemplo.com/master.m3u8",
                previousUrl = null,
                currentUrl = "http://outro.exemplo.com/seg.ts"
            )
        )
        assertTrue(
            hlsCookieAllowedForHop(
                anchorUrl = "http://cdn.exemplo.com/master.m3u8",
                previousUrl = "http://cdn.exemplo.com/a.ts",
                currentUrl = "https://cdn.exemplo.com/b.ts"
            )
        )
        // Redirect https->http é downgrade recusado pelo motor
        // (manifesto/pedaço, HLS e DASH); os outros saltos seguem.
        assertTrue(
            segmentRedirectDowngrade(
                "https://cdn.exemplo.com/a.ts",
                "http://cdn.exemplo.com/a.ts"
            )
        )
        assertTrue(
            segmentRedirectDowngrade(
                "HTTPS://cdn.exemplo.com/a.ts",
                "http://outro.exemplo.com/a.ts"
            )
        )
        assertFalse(
            segmentRedirectDowngrade(
                "http://cdn.exemplo.com/a.ts",
                "https://cdn.exemplo.com/a.ts"
            )
        )
        assertFalse(
            segmentRedirectDowngrade(
                "https://cdn.exemplo.com/a.ts",
                "https://outro.exemplo.com/a.ts"
            )
        )
        assertFalse(
            segmentRedirectDowngrade(
                "http://cdn.exemplo.com/a.ts",
                "http://outro.exemplo.com/a.ts"
            )
        )
        assertFalse(segmentRedirectDowngrade("lixo", "http://x/a.ts"))
        // Cookie herdado sai dos headers no downgrade de salto.
        val headers = mapOf(
            "Cookie" to "sessao=segredo", "User-Agent" to "UA"
        )
        val downgraded = hlsHeadersAfterRedirectHop(
            headers,
            previousUrl = "https://cdn.exemplo.com/a.ts",
            currentUrl = "http://cdn.exemplo.com/b.ts"
        )
        assertNull(downgraded["Cookie"])
        assertEquals("UA", downgraded["User-Agent"])
        assertEquals(
            headers,
            hlsHeadersAfterRedirectHop(
                headers,
                previousUrl = "https://cdn.exemplo.com/a.ts",
                currentUrl = "https://cdn.exemplo.com/b.ts"
            )
        )
        // Cache por origem: esquema/porta diferentes não reusam.
        assertEquals(
            "https://cdn.exemplo.com:443",
            hlsOriginKey("https://cdn.exemplo.com/a.ts")
        )
        assertEquals(
            hlsOriginKey("https://cdn.exemplo.com/a.ts"),
            hlsOriginKey("https://cdn.exemplo.com:443/b.ts")
        )
        assertTrue(
            hlsOriginKey("https://cdn.exemplo.com/a.ts") !=
                hlsOriginKey("http://cdn.exemplo.com/a.ts")
        )
        assertTrue(
            hlsOriginKey("https://cdn.exemplo.com/a.ts") !=
                hlsOriginKey("https://cdn.exemplo.com:8443/a.ts")
        )
    }

    @Test
    fun assinaturaDeCadaSegmentoEInit() {
        val ts = ByteArray(188 * 4) { i ->
            when {
                i % 188 == 0 -> 0x47
                i % 188 == 3 -> 0x10 // adaptation_field_control = 01
                else -> 0
            }
        }
        assertTrue(hlsSegmentSignatureOk(HlsContainer.TS, ts, ts.size.toLong()))
        // HTML de erro no segmento >= 1 nunca passa.
        val html = "<html><body>erro 200</body></html>".toByteArray()
        assertFalse(
            hlsSegmentSignatureOk(
                HlsContainer.TS, html, html.size.toLong()
            )
        )
        assertFalse(
            hlsSegmentSignatureOk(
                HlsContainer.MP4_FRAGMENTED, html, html.size.toLong()
            )
        )
        // Texto começando com G (0x47) não é TS.
        val textoG = ("G" + "x".repeat(600)).toByteArray()
        assertNull(hlsSniffContainer(textoG))
        assertFalse(
            hlsSegmentSignatureOk(
                HlsContainer.TS, textoG, textoG.size.toLong()
            )
        )
        // TS truncado (não fecha em pacotes) não passa.
        assertFalse(
            hlsSegmentSignatureOk(HlsContainer.TS, ts, 500L)
        )
        // fMP4: segmento moof/sidx ok; init exige ftyp/styp/moov.
        val moof = byteArrayOf(0, 0, 0, 16) +
            "moof".toByteArray() + ByteArray(8)
        assertTrue(
            hlsSegmentSignatureOk(
                HlsContainer.MP4_FRAGMENTED, moof, 1000L
            )
        )
        assertFalse(hlsInitSignatureOk(moof))
        assertFalse(hlsInitSignatureOk(html))
        val ftyp = byteArrayOf(0, 0, 0, 24) +
            "ftyp".toByteArray() + "isom".toByteArray()
        assertTrue(hlsInitSignatureOk(ftyp))
        // Caixa com tamanho impossível não é assinatura.
        val caixaRuim = byteArrayOf(0, 0, 0, 4) +
            "ftyp".toByteArray() + "isom".toByteArray()
        assertFalse(hlsInitSignatureOk(caixaRuim))
        // Vazio nunca passa.
        assertFalse(
            hlsSegmentSignatureOk(HlsContainer.TS, ByteArray(0), 0L)
        )
    }

    @Test
    fun defineNaoSubstituiTituloNemComentario() {
        val playlist = media(
            """
            #EXTM3U
            #EXT-X-DEFINE:NAME="host",VALUE="https://midia.exemplo.com"
            # comentario com {${'$'}indefinida} literal
            #EXTINF:4,titulo {${'$'}indefinida} literal
            {${'$'}host}/a.ts
            #EXT-X-ENDLIST
            """.trimIndent()
        )
        assertEquals(
            "https://midia.exemplo.com/a.ts",
            playlist.segments[0].url
        )
        // Variável indefinida em URI continua erro.
        expectKind(HlsErrorKind.INVALID) {
            media(
                "#EXTM3U\n#EXTINF:4,\n{${'$'}indefinida}/a.ts\n" +
                    "#EXT-X-ENDLIST\n"
            )
        }
    }

    @Test
    fun mapTardioAposSegmentoSemInitRecusado() {
        // Segmento antes do primeiro EXT-X-MAP: montar escreveria
        // segmento sem init + init no meio = arquivo inválido.
        expectKind(HlsErrorKind.INVALID) {
            media(
                """
                #EXTM3U
                #EXT-X-TARGETDURATION:6
                #EXTINF:6,
                seg1.m4s
                #EXT-X-MAP:URI="init.mp4"
                #EXTINF:6,
                seg2.m4s
                #EXT-X-ENDLIST
                """.trimIndent()
            )
        }
        // MAP trocado após segmentos COM init (descontinuidade) é
        // válido e continua aceito.
        val playlist = media(
            """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-MAP:URI="init1.mp4"
            #EXTINF:6,
            seg1.m4s
            #EXT-X-DISCONTINUITY
            #EXT-X-MAP:URI="init2.mp4"
            #EXTINF:6,
            seg2.m4s
            #EXT-X-ENDLIST
            """.trimIndent()
        )
        assertEquals(2, playlist.inits.size)
        assertEquals(0, playlist.segments[0].initIndex)
        assertEquals(1, playlist.segments[1].initIndex)
        // MAP solto depois do ENDLIST não troca o contêiner dos
        // segmentos TS para MP4 sem init neles.
        val tsComMapNoFim = media(
            """
            #EXTM3U
            #EXTINF:6,
            seg1.ts
            #EXT-X-ENDLIST
            #EXT-X-MAP:URI="init.mp4"
            """.trimIndent()
        )
        assertEquals(HlsContainer.TS, tsComMapNoFim.container)
        assertTrue(tsComMapNoFim.inits.isEmpty())
    }

    @Test
    fun tagsAposEndlistSaoIgnoradas() {
        // KEY SAMPLE-AES, BYTERANGE inválido, MEDIA-SEQUENCE tardia,
        // GAP e SKIP soltos depois do ENDLIST não são parte do vídeo
        // e não recusam o VOD válido (como já valia p/ MAP/EXTINF).
        val playlist = media(
            """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-MEDIA-SEQUENCE:7
            #EXTINF:6,
            seg7.ts
            #EXT-X-ENDLIST
            #EXT-X-KEY:METHOD=SAMPLE-AES,URI="chave.bin"
            #EXT-X-BYTERANGE:100@abc
            #EXT-X-MEDIA-SEQUENCE:999
            #EXT-X-GAP
            #EXT-X-SKIP:SKIPPED-SEGMENTS=3
            #EXT-X-TARGETDURATION:lixo
            #EXT-X-DISCONTINUITY
            """.trimIndent()
        )
        assertEquals(1, playlist.segments.size)
        assertEquals(7L, playlist.segments[0].mediaSequence)
        assertEquals(-1, playlist.segments[0].keyIndex)
        assertTrue(playlist.keys.isEmpty())
        assertEquals(HlsContainer.TS, playlist.container)
        assertEquals(0, playlist.discontinuities)
        // Variável não definida numa tag pós-ENDLIST também não
        // recusa: o pré-passe nem substitui depois do ENDLIST.
        val comVariavel = media(
            "#EXTM3U\n#EXTINF:6,\nseg.ts\n#EXT-X-ENDLIST\n" +
                "#EXT-X-KEY:METHOD=AES-128,URI=\"{" + "\$indefinida}\"\n"
        )
        assertEquals(1, comVariavel.segments.size)
        assertTrue(comVariavel.keys.isEmpty())
        // Antes do ENDLIST as mesmas tags continuam valendo/recusando.
        expectKind(HlsErrorKind.DRM) {
            media(
                "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\"\n" +
                    "#EXTINF:6,\nseg.ts\n#EXT-X-ENDLIST\n"
            )
        }
    }

    @Test
    fun masterAposEndlistEhIgnorado() {
        // Variante, MEDIA de áudio separado e SESSION-KEY SAMPLE-AES
        // depois do ENDLIST não são parte do vídeo: a variante solta
        // não é oferecida, o áudio não marca separado e o DRM solto
        // não recusa a master válida.
        val playlist = master(
            """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=640x360,CODECS="avc1.4d401f,mp4a.40.2"
            360.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=9000000,RESOLUTION=1920x1080
            #EXT-X-ENDLIST
            1080.m3u8
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="PT",URI="audio.m3u8"
            #EXT-X-SESSION-KEY:METHOD=SAMPLE-AES,URI="chave.bin"
            #EXT-X-STREAM-INF:BANDWIDTH=20000000,RESOLUTION=3840x2160
            2160.m3u8
            """.trimIndent()
        )
        // Só a variante completa antes do ENDLIST; a pendente com
        // URI pós-ENDLIST também fica fora.
        assertEquals(1, playlist.variants.size)
        assertEquals(360, playlist.variants[0].height)
        assertFalse(playlist.hasSeparateAudio)
        assertFalse(playlist.variants[0].requiresSeparateAudio)
        // Media playlist com STREAM-INF solto depois do ENDLIST
        // continua media, não vira master.
        val direta = media(
            """
            #EXTM3U
            #EXTINF:6,
            seg.ts
            #EXT-X-ENDLIST
            #EXT-X-STREAM-INF:BANDWIDTH=9000000
            outra.m3u8
            """.trimIndent()
        )
        assertEquals(1, direta.segments.size)
        // Antes do ENDLIST as mesmas tags continuam valendo:
        // SESSION-KEY SAMPLE-AES recusa e áudio separado marca.
        expectKind(HlsErrorKind.DRM) {
            master(
                "#EXTM3U\n" +
                    "#EXT-X-SESSION-KEY:METHOD=SAMPLE-AES,URI=\"k\"\n" +
                    "#EXT-X-STREAM-INF:BANDWIDTH=1000000\nv.m3u8\n"
            )
        }
    }

    @Test
    fun chaveEInitFinaisNaoUsadosSaoPodados() {
        // KEY/MAP declarados depois do último segmento, sem nenhum
        // segmento referenciando: podados no parser, nunca baixados
        // (URL expirada de pedaço inútil não derruba o job) e o MAP
        // solto não troca o contêiner TS para MP4.
        val ts = media(
            """
            #EXTM3U
            #EXTINF:6,
            seg1.ts
            #EXTINF:6,
            seg2.ts
            #EXT-X-MAP:URI="init.mp4"
            #EXT-X-KEY:METHOD=AES-128,URI="chave-expirada.bin"
            #EXT-X-ENDLIST
            """.trimIndent()
        )
        assertTrue(ts.keys.isEmpty())
        assertTrue(ts.inits.isEmpty())
        assertEquals(HlsContainer.TS, ts.container)
        assertTrue(ts.segments.all { it.keyIndex < 0 })
        assertTrue(ts.segments.all { it.initIndex < 0 })
        // Init final não usado também não infla o tamanho conhecido.
        val fmp4 = media(
            """
            #EXTM3U
            #EXT-X-MAP:URI="init.mp4",BYTERANGE="100@0"
            #EXTINF:6,
            #EXT-X-BYTERANGE:1000@100
            seg.m4s
            #EXT-X-MAP:URI="outro-init.mp4",BYTERANGE="999@0"
            #EXT-X-KEY:METHOD=AES-128,URI="chave-expirada.bin"
            #EXT-X-ENDLIST
            """.trimIndent()
        )
        assertEquals(1, fmp4.inits.size)
        assertTrue(fmp4.keys.isEmpty())
        assertEquals(1100L, fmp4.knownBytes)
        assertEquals(HlsContainer.MP4_FRAGMENTED, fmp4.container)
    }

    @Test
    fun chaveEInitNaoUsadosNoMeioRemapeiamIndices() {
        // Declaração não usada no meio (trocada antes de qualquer
        // segmento) é podada e os índices seguintes remapeiam sem
        // apontar p/ a chave/init errados.
        val playlist = media(
            """
            #EXTM3U
            #EXT-X-MAP:URI="init1.mp4"
            #EXT-X-KEY:METHOD=AES-128,URI="chave1.bin"
            #EXTINF:6,
            seg1.m4s
            #EXT-X-MAP:URI="init-nao-usado.mp4"
            #EXT-X-KEY:METHOD=AES-128,URI="chave-nao-usada.bin"
            #EXT-X-MAP:URI="init2.mp4"
            #EXT-X-KEY:METHOD=AES-128,URI="chave2.bin"
            #EXTINF:6,
            seg2.m4s
            #EXT-X-ENDLIST
            """.trimIndent()
        )
        assertEquals(
            listOf(
                "https://cdn.exemplo.com/v/chave1.bin",
                "https://cdn.exemplo.com/v/chave2.bin"
            ),
            playlist.keys.map { it.url }
        )
        assertEquals(
            listOf(
                "https://cdn.exemplo.com/v/init1.mp4",
                "https://cdn.exemplo.com/v/init2.mp4"
            ),
            playlist.inits.map { it.url }
        )
        assertEquals(0, playlist.segments[0].keyIndex)
        assertEquals(0, playlist.segments[0].initIndex)
        assertEquals(1, playlist.segments[1].keyIndex)
        assertEquals(1, playlist.segments[1].initIndex)
        // O runtime busca só os referenciados (estado antigo idem).
        assertEquals(
            setOf(0, 1),
            hlsReferencedKeyIndices(playlist.segments)
        )
        assertEquals(
            setOf(0, 1),
            hlsReferencedInitIndices(playlist.segments)
        )
    }

    @Test
    fun estadoAntigoComMapEKeyFinaisNaoUsadosEhPodadoNaoRecusado() {
        // Estado persistido anterior à poda no parser: MAP/KEY
        // finais não usados, contêiner MP4 e knownBytes inflado
        // pelo init solto. A leitura poda/remapeia e recalcula —
        // recusar fazia o job sumir e a pasta ser apagada órfã.
        val segments = listOf(
            HlsSegment(
                url = "https://cdn.exemplo.com/v/seg1.ts",
                durationSeconds = 6.0,
                mediaSequence = 0,
                byteRange = HlsByteRange(1_000, 0)
            ),
            HlsSegment(
                url = "https://cdn.exemplo.com/v/seg2.ts",
                durationSeconds = 6.0,
                mediaSequence = 1,
                byteRange = HlsByteRange(2_000, 1_000)
            )
        )
        val pruned = hlsPruneUnusedPieces(
            segments = segments,
            keys = listOf(
                HlsKey("https://cdn.exemplo.com/v/chave-expirada.bin")
            ),
            inits = listOf(
                HlsInitSegment(
                    "https://cdn.exemplo.com/v/init.mp4",
                    HlsByteRange(999, 0)
                )
            ),
            persistedContainer = HlsContainer.MP4_FRAGMENTED
        )!!
        assertTrue(pruned.keys.isEmpty())
        assertTrue(pruned.inits.isEmpty())
        assertTrue(pruned.segments.all { it.keyIndex < 0 })
        assertTrue(pruned.segments.all { it.initIndex < 0 })
        // Contêiner recalculado sem o MAP solto: TS, não MP4.
        assertEquals(HlsContainer.TS, pruned.container)
        // knownBytes sem o init não usado: 1000 + 2000, sem os 999.
        assertEquals(3_000L, pruned.knownBytes)
    }

    @Test
    fun estadoAntigoComNaoUsadosNoMeioRemapeiaERecalcula() {
        // Não usados no meio do estado antigo: os usados seguintes
        // remapeiam (arquivo em disco segue o mesmo mapa) e o
        // knownBytes exclui o init podado.
        fun seg(
            name: String,
            sequence: Long,
            keyIndex: Int,
            initIndex: Int
        ) = HlsSegment(
            url = "https://cdn.exemplo.com/v/$name",
            durationSeconds = 6.0,
            mediaSequence = sequence,
            byteRange = HlsByteRange(1_000, sequence * 1_000),
            keyIndex = keyIndex,
            initIndex = initIndex
        )
        val pruned = hlsPruneUnusedPieces(
            segments = listOf(
                seg("seg1.m4s", 0, keyIndex = 0, initIndex = 0),
                seg("seg2.m4s", 1, keyIndex = 2, initIndex = 2)
            ),
            keys = listOf(
                HlsKey("https://cdn.exemplo.com/v/chave1.bin"),
                HlsKey("https://cdn.exemplo.com/v/chave-nao-usada.bin"),
                HlsKey("https://cdn.exemplo.com/v/chave2.bin")
            ),
            inits = listOf(
                HlsInitSegment(
                    "https://cdn.exemplo.com/v/init1.mp4",
                    HlsByteRange(100, 0)
                ),
                HlsInitSegment(
                    "https://cdn.exemplo.com/v/init-nao-usado.mp4",
                    HlsByteRange(999, 0)
                ),
                HlsInitSegment(
                    "https://cdn.exemplo.com/v/init2.mp4",
                    HlsByteRange(200, 0)
                )
            ),
            persistedContainer = HlsContainer.MP4_FRAGMENTED
        )!!
        assertEquals(
            listOf(
                "https://cdn.exemplo.com/v/chave1.bin",
                "https://cdn.exemplo.com/v/chave2.bin"
            ),
            pruned.keys.map { it.url }
        )
        assertEquals(2, pruned.inits.size)
        assertEquals(1, pruned.segments[1].keyIndex)
        assertEquals(1, pruned.segments[1].initIndex)
        assertEquals(mapOf(0 to 0, 2 to 1), pruned.keyRemap)
        assertEquals(mapOf(0 to 0, 2 to 1), pruned.initRemap)
        assertEquals(HlsContainer.MP4_FRAGMENTED, pruned.container)
        // 100 (init1) + 200 (init2) + 1000 + 1000, sem os 999.
        assertEquals(2_300L, pruned.knownBytes)
    }

    @Test
    fun estadoAntigoMapTardioUsadoEIndiceInvalidoContinuamRecusados() {
        // MAP tardio USADO (segmento sem init + outro com init)
        // continua inválido: podar não salva arquivo quebrado.
        val tardio = hlsPruneUnusedPieces(
            segments = listOf(
                HlsSegment(
                    url = "https://cdn.exemplo.com/v/seg1.m4s",
                    durationSeconds = 6.0,
                    mediaSequence = 0
                ),
                HlsSegment(
                    url = "https://cdn.exemplo.com/v/seg2.m4s",
                    durationSeconds = 6.0,
                    mediaSequence = 1,
                    initIndex = 0
                )
            ),
            keys = emptyList(),
            inits = listOf(
                HlsInitSegment("https://cdn.exemplo.com/v/init.mp4")
            ),
            persistedContainer = HlsContainer.MP4_FRAGMENTED
        )
        assertNull(tardio)
        // Índice fora do limite (estado adulterado) idem.
        val indiceRuim = hlsPruneUnusedPieces(
            segments = listOf(
                HlsSegment(
                    url = "https://cdn.exemplo.com/v/seg.ts",
                    durationSeconds = 6.0,
                    mediaSequence = 0,
                    keyIndex = 5
                )
            ),
            keys = listOf(HlsKey("https://cdn.exemplo.com/v/k.bin")),
            inits = emptyList(),
            persistedContainer = HlsContainer.TS
        )
        assertNull(indiceRuim)
    }

    @Test
    fun podaSemInitNaoRegrideConteinerFarejadoNemEstadoLimpo() {
        // Sem init nenhum, o contêiner persistido pode ser o
        // farejamento do UNKNOWN (segmento .m4s que é MP4 de
        // verdade): recalcular pela extensão regrediria p/ UNKNOWN.
        val farejado = hlsPruneUnusedPieces(
            segments = listOf(
                HlsSegment(
                    url = "https://cdn.exemplo.com/v/seg.m4s",
                    durationSeconds = 6.0,
                    mediaSequence = 0,
                    byteRange = HlsByteRange(1_000, 0)
                )
            ),
            keys = emptyList(),
            inits = emptyList(),
            persistedContainer = HlsContainer.MP4_FRAGMENTED
        )!!
        assertEquals(HlsContainer.MP4_FRAGMENTED, farejado.container)
        assertEquals(1_000L, farejado.knownBytes)
        // Estado limpo (concluído/cancelado): URLs em branco, sem
        // evidência de extensão — o contêiner persistido nomeia o
        // arquivo já montado e é mantido, mas o init não usado
        // ainda é podado e sai do knownBytes.
        val limpo = hlsPruneUnusedPieces(
            segments = listOf(
                HlsSegment(
                    url = "",
                    durationSeconds = 6.0,
                    mediaSequence = 0,
                    byteRange = HlsByteRange(1_000, 0)
                )
            ),
            keys = emptyList(),
            inits = listOf(
                HlsInitSegment("", HlsByteRange(999, 0))
            ),
            persistedContainer = HlsContainer.MP4_FRAGMENTED
        )!!
        assertTrue(limpo.inits.isEmpty())
        assertEquals(HlsContainer.MP4_FRAGMENTED, limpo.container)
        assertEquals(1_000L, limpo.knownBytes)
        // Sem byte-range de algum pedaço, knownBytes é null
        // (recalculado), nunca o persistido inflado.
        val semRange = hlsPruneUnusedPieces(
            segments = listOf(
                HlsSegment(
                    url = "https://cdn.exemplo.com/v/seg.ts",
                    durationSeconds = 6.0,
                    mediaSequence = 0
                )
            ),
            keys = emptyList(),
            inits = listOf(
                HlsInitSegment(
                    "https://cdn.exemplo.com/v/init.mp4",
                    HlsByteRange(999, 0)
                )
            ),
            persistedContainer = HlsContainer.MP4_FRAGMENTED
        )!!
        assertEquals(HlsContainer.TS, semRange.container)
        assertNull(semRange.knownBytes)
    }

    @Test
    fun variavelHostilNaoExpandeSemTetoNemRecursivo() {
        // Valor grande repetido milhares de vezes: expansão total
        // tem teto e recusa humano, em vez de expandir sem limite
        // (e o passe único não é quadrático nas ocorrências).
        val gigante = buildString {
            append("#EXTM3U\n")
            append("#EXT-X-DEFINE:NAME=\"x\",VALUE=\"")
            append("a".repeat(100_000))
            append("\"\n#EXTINF:4,\n")
            append("{\$x}".repeat(1_000))
            append(".ts\n#EXT-X-ENDLIST\n")
        }
        expectKind(HlsErrorKind.TOO_LARGE) { media(gigante) }
        // Variáveis distintas demais também recusam humano.
        val muitas = buildString {
            append("#EXTM3U\n")
            repeat(1_025) {
                append("#EXT-X-DEFINE:NAME=\"v$it\",VALUE=\"a\"\n")
            }
            append("#EXTINF:4,\nseg.ts\n#EXT-X-ENDLIST\n")
        }
        expectKind(HlsErrorKind.TOO_LARGE) { media(muitas) }
        // Repetição legítima em passe único continua funcionando,
        // e "$" dentro do valor é literal, não referência.
        val repetida = media(
            "#EXTM3U\n" +
                "#EXT-X-DEFINE:NAME=\"p\",VALUE=\"pre\$co\"\n" +
                "#EXTINF:4,\n{\$p}-{\$p}.ts\n#EXT-X-ENDLIST\n"
        )
        assertEquals(
            "https://cdn.exemplo.com/v/pre\$co-pre\$co.ts",
            repetida.segments[0].url
        )
        // Valor contendo "{\$outra}" não é expandido de novo
        // (sem recursão): sobra literal e a URI é recusada, em
        // vez de resolver p/ o segmento da outra variável.
        expectKind(HlsErrorKind.INVALID) {
            media(
                "#EXTM3U\n" +
                    "#EXT-X-DEFINE:NAME=\"a\",VALUE=\"{\$b}.ts\"\n" +
                    "#EXT-X-DEFINE:NAME=\"b\",VALUE=\"seg\"\n" +
                    "#EXTINF:4,\n{\$a}\n#EXT-X-ENDLIST\n"
            )
        }
    }

    @Test
    fun segmentoTsDeUmPacoteValidoAceito() {
        // Um pacote TS só (188 bytes), estrutura válida: aceito.
        val umPacote = ByteArray(188) { i ->
            when (i) {
                0 -> 0x47
                3 -> 0x10 // adaptation_field_control = 01
                else -> 0
            }
        }
        assertEquals(HlsContainer.TS, hlsSniffContainer(umPacote))
        assertTrue(hlsFirstSegmentSignatureOk(HlsContainer.TS, umPacote))
        assertTrue(
            hlsSegmentSignatureOk(HlsContainer.TS, umPacote, 188L)
        )
        // M2TS de um pacote só (192, sync no offset 4): idem.
        val umPacoteM2ts = ByteArray(192) { i ->
            when (i) {
                4 -> 0x47
                7 -> 0x10
                else -> 0
            }
        }
        assertTrue(
            hlsSegmentSignatureOk(HlsContainer.TS, umPacoteM2ts, 192L)
        )
        // 188 bytes de texto começando com G não é TS.
        val texto = ("G" + "x".repeat(187)).toByteArray()
        assertEquals(188, texto.size)
        assertFalse(hlsSegmentSignatureOk(HlsContainer.TS, texto, 188L))
        // Pacote com adaptation field impossível não passa.
        val adaptationRuim = ByteArray(188) { i ->
            when (i) {
                0 -> 0x47
                3 -> 0x30 // afc = 11 (adaptation + payload)
                4 -> 200.toByte() // comprimento > 183: impossível
                else -> 0
            }
        }
        assertFalse(
            hlsSegmentSignatureOk(HlsContainer.TS, adaptationRuim, 188L)
        )
        // Total que não fecha em pacote continua recusado.
        assertFalse(hlsSegmentSignatureOk(HlsContainer.TS, umPacote, 189L))
    }
}
