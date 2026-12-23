package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.DashDelivery
import com.deividpapps.fluxdl.data.DashDiskCheck
import com.deividpapps.fluxdl.data.DashErrorKind
import com.deividpapps.fluxdl.data.DashException
import com.deividpapps.fluxdl.data.dashAssemblyNeededFreeBytes
import com.deividpapps.fluxdl.data.dashDeliveryFor
import com.deividpapps.fluxdl.data.dashDiskCheck
import com.deividpapps.fluxdl.data.dashMuxCodecsSupported
import com.deividpapps.fluxdl.data.dashQualityLabel
import com.deividpapps.fluxdl.data.parseDashManifest
import com.deividpapps.fluxdl.data.parseIso8601Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Parser DASH puro: fixtures no formato de manifestos reais
 * (template $Number$/$Time$, timeline com repeat, SegmentList,
 * SegmentBase, BaseURL em cascata) e recusas honestas (live, DRM,
 * multi-Period, tetos). Nenhum teste toca rede/Android.
 */
class DashManifestTest {

    private fun expectDashError(
        kind: DashErrorKind,
        mpd: String,
        base: String = "https://cdn.example.com/video/manifest.mpd"
    ): DashException {
        try {
            parseDashManifest(mpd, base)
            fail("esperava DashException $kind")
        } catch (e: DashException) {
            assertEquals(kind, e.kind)
            return e
        }
        throw AssertionError("inalcançável")
    }

    @Test
    fun templateNumberComAudioEQualidadesOrdenadas() {
        val mpd = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static"
                 mediaPresentationDuration="PT0H1M0.000S"
                 minBufferTime="PT1.500S">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video"
                               segmentAlignment="true">
                  <SegmentTemplate timescale="90000" duration="360000"
                      startNumber="1"
                      media="video-${'$'}RepresentationID${'$'}-${'$'}Number%05d${'$'}.m4s"
                      initialization="video-${'$'}RepresentationID${'$'}-init.m4s"/>
                  <Representation id="v360" bandwidth="800000"
                      width="640" height="360" codecs="avc1.4d401f"/>
                  <Representation id="v720" bandwidth="2500000"
                      width="1280" height="720" codecs="avc1.640028"/>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/mp4" contentType="audio"
                               lang="pt-BR">
                  <SegmentTemplate timescale="48000" duration="192000"
                      media="audio-${'$'}Number${'$'}.m4s"
                      initialization="audio-init.m4s"/>
                  <Representation id="a1" bandwidth="128000"
                      codecs="mp4a.40.2"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val manifest = parseDashManifest(
            mpd, "https://cdn.example.com/video/manifest.mpd"
        )
        assertEquals(60.0, manifest.durationSeconds, 0.001)
        assertTrue(manifest.hasVideo)
        assertTrue(manifest.hasAudio)
        assertEquals(2, manifest.qualities.size)
        val best = manifest.qualities[0]
        assertEquals("v720", best.video?.representationId)
        // 60s / 4s = 15 pedaços de vídeo e de áudio.
        assertEquals(15, best.video?.segments?.size)
        assertEquals(15, best.audio?.segments?.size)
        assertEquals(
            "https://cdn.example.com/video/video-v720-init.m4s",
            best.video?.init?.url
        )
        assertEquals(
            "https://cdn.example.com/video/video-v720-00001.m4s",
            best.video?.segments?.first()?.url
        )
        assertEquals(
            "https://cdn.example.com/video/video-v720-00015.m4s",
            best.video?.segments?.last()?.url
        )
        assertEquals(4.0, best.video?.segments?.first()?.durationSeconds!!, 0.001)
        assertEquals("pt-BR", best.audio?.language)
        assertEquals(2_628_000L, best.bandwidthBps)
        assertEquals(DashDelivery.MUX_MP4, dashDeliveryFor(best))
        val label = dashQualityLabel(best)
        assertTrue(label.contains("1280×720"))
        assertTrue(label.contains("H.264"))
        assertTrue(label.contains("AAC"))
        assertTrue(label.contains("áudio pt-BR"))
    }

    @Test
    fun templateTimeEBandwidth() {
        val mpd = """
            <MPD type="static" mediaPresentationDuration="PT30S">
              <Period duration="PT30S">
                <AdaptationSet mimeType="video/mp4">
                  <SegmentTemplate timescale="1000" duration="10000"
                      presentationTimeOffset="5000"
                      media="seg-${'$'}Bandwidth${'$'}-${'$'}Time${'$'}.m4s"
                      initialization="init-${'$'}Bandwidth${'$'}.m4s"/>
                  <Representation id="v" bandwidth="1000000"
                      codecs="avc1.640028"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val manifest = parseDashManifest(
            mpd, "https://cdn.example.com/m.mpd"
        )
        val video = manifest.qualities.single().video!!
        assertEquals(3, video.segments.size)
        assertEquals(
            "https://cdn.example.com/seg-1000000-5000.m4s",
            video.segments[0].url
        )
        assertEquals(
            "https://cdn.example.com/seg-1000000-25000.m4s",
            video.segments[2].url
        )
        assertEquals(
            "https://cdn.example.com/init-1000000.m4s", video.init?.url
        )
        assertNull(manifest.qualities.single().audio)
        assertTrue(
            dashQualityLabel(manifest.qualities.single())
                .contains("sem áudio")
        )
        assertEquals(
            DashDelivery.SINGLE_FILE,
            dashDeliveryFor(manifest.qualities.single())
        )
    }

    @Test
    fun timelineComRepeatEStartNumber() {
        val mpd = """
            <MPD type="static" mediaPresentationDuration="PT1M">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1000" startNumber="7"
                      media="s-${'$'}Number${'$'}-${'$'}Time${'$'}.m4s"
                      initialization="init.m4s">
                    <SegmentTimeline>
                      <S t="0" d="4000" r="4"/>
                      <S d="2000" r="1"/>
                      <S t="24000" d="6000" r="5"/>
                    </SegmentTimeline>
                  </SegmentTemplate>
                  <Representation id="v" bandwidth="900000"
                      codecs="avc1.4d401f"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val video = parseDashManifest(mpd, "https://x.example.com/m.mpd")
            .qualities.single().video!!
        // 5 + 2 + 6 = 13 pedaços; tempos 0..16000, 20000, 22000,
        // depois 24000..54000.
        assertEquals(13, video.segments.size)
        assertEquals(
            "https://x.example.com/s-7-0.m4s", video.segments[0].url
        )
        assertEquals(
            "https://x.example.com/s-13-22000.m4s", video.segments[6].url
        )
        assertEquals(
            "https://x.example.com/s-19-54000.m4s",
            video.segments[12].url
        )
        assertEquals(6.0, video.segments[12].durationSeconds, 0.001)
    }

    @Test
    fun timelineRepeatAbertoAteFimDoPeriodo() {
        val mpd = """
            <MPD type="static" mediaPresentationDuration="PT20S">
              <Period>
                <AdaptationSet mimeType="audio/mp4" contentType="audio">
                  <SegmentTemplate timescale="1"
                      media="a-${'$'}Number${'$'}.m4s"
                      initialization="a-init.m4s">
                    <SegmentTimeline>
                      <S t="0" d="4" r="-1"/>
                    </SegmentTimeline>
                  </SegmentTemplate>
                  <Representation id="a" bandwidth="64000"
                      codecs="mp4a.40.2"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val manifest = parseDashManifest(mpd, "https://x.example.com/m.mpd")
        val quality = manifest.qualities.single()
        assertNull(quality.video)
        assertEquals(5, quality.audio?.segments?.size)
        assertTrue(dashQualityLabel(quality).contains("Só áudio"))
    }

    @Test
    fun segmentListComInitERanges() {
        val mpd = """
            <MPD type="static" mediaPresentationDuration="PT12S">
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <Representation id="v" bandwidth="500000"
                      codecs="avc1.4d401f">
                    <SegmentList timescale="1" duration="4">
                      <Initialization sourceURL="init.mp4"
                          range="0-999"/>
                      <SegmentURL media="seg1.m4s"/>
                      <SegmentURL media="movie.mp4"
                          mediaRange="1000-4999"/>
                      <SegmentURL mediaRange="5000-8999"/>
                    </SegmentList>
                    <BaseURL>movie.mp4</BaseURL>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val video = parseDashManifest(
            mpd, "https://cdn.example.com/v/manifest.mpd"
        ).qualities.single().video!!
        assertEquals(
            "https://cdn.example.com/v/init.mp4", video.init?.url
        )
        assertEquals(1000L, video.init?.byteRange?.length)
        assertEquals(3, video.segments.size)
        assertEquals(
            "https://cdn.example.com/v/seg1.m4s", video.segments[0].url
        )
        assertEquals(4000L, video.segments[1].byteRange?.length)
        assertEquals(1000L, video.segments[1].byteRange?.offset)
        // Sem media: o arquivo é o BaseURL da representação.
        assertEquals(
            "https://cdn.example.com/v/movie.mp4", video.segments[2].url
        )
        assertEquals(5000L, video.segments[2].byteRange?.offset)
    }

    @Test
    fun segmentBaseArquivoUnicoEProgressivo() {
        val mpd = """
            <MPD type="static" mediaPresentationDuration="PT45S">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <Representation id="v" bandwidth="700000"
                      codecs="avc1.4d401f">
                    <BaseURL>filme.mp4</BaseURL>
                    <SegmentBase indexRange="1000-1999">
                      <Initialization range="0-999"/>
                    </SegmentBase>
                  </Representation>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/mp4" contentType="audio">
                  <Representation id="a" bandwidth="96000"
                      codecs="mp4a.40.2">
                    <BaseURL>audio.m4a</BaseURL>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val quality = parseDashManifest(
            mpd, "https://cdn.example.com/v/manifest.mpd"
        ).qualities.single()
        assertEquals(1, quality.video?.segments?.size)
        assertNull(quality.video?.init)
        assertEquals(
            "https://cdn.example.com/v/filme.mp4",
            quality.video?.segments?.single()?.url
        )
        assertEquals(
            "https://cdn.example.com/v/audio.m4a",
            quality.audio?.segments?.single()?.url
        )
    }

    @Test
    fun baseUrlEmCascata() {
        val mpd = """
            <MPD type="static" mediaPresentationDuration="PT8S">
              <BaseURL>https://media.example.com/raiz/</BaseURL>
              <Period>
                <BaseURL>periodo/</BaseURL>
                <AdaptationSet mimeType="video/mp4">
                  <BaseURL>video/</BaseURL>
                  <SegmentTemplate timescale="1" duration="4"
                      media="${'$'}RepresentationID${'$'}/seg-${'$'}Number${'$'}.m4s"
                      initialization="${'$'}RepresentationID${'$'}/init.m4s"/>
                  <Representation id="hd" bandwidth="1000000"
                      codecs="avc1.640028">
                    <BaseURL>hd/</BaseURL>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val video = parseDashManifest(
            mpd, "https://cdn.example.com/manifest.mpd"
        ).qualities.single().video!!
        assertEquals(
            "https://media.example.com/raiz/periodo/video/hd/hd/init.m4s",
            video.init?.url
        )
        assertEquals(
            "https://media.example.com/raiz/periodo/video/hd/hd/seg-1.m4s",
            video.segments[0].url
        )
    }

    @Test
    fun dynamicRecusadoComoLive() {
        val error = expectDashError(
            DashErrorKind.LIVE,
            """<MPD type="dynamic"><Period/></MPD>"""
        )
        assertTrue(error.message!!.contains("ao vivo"))
    }

    @Test
    fun contentProtectionRecusadoComoDrm() {
        val mpd = """
            <MPD type="static" mediaPresentationDuration="PT8S">
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <ContentProtection
                      schemeIdUri="urn:mpeg:dash:mp4protection:2011"
                      value="cenc"/>
                  <SegmentTemplate timescale="1" duration="4"
                      media="s-${'$'}Number${'$'}.m4s"/>
                  <Representation id="v" bandwidth="1"
                      codecs="avc1.640028"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val error = expectDashError(DashErrorKind.DRM, mpd)
        assertTrue(error.message!!.contains("DRM"))
    }

    @Test
    fun multiPeriodRecusadoComExplicacao() {
        val mpd = """
            <MPD type="static" mediaPresentationDuration="PT16S">
              <Period duration="PT8S"/>
              <Period duration="PT8S"/>
            </MPD>
        """.trimIndent()
        expectDashError(DashErrorKind.MULTI_PERIOD, mpd)
    }

    @Test
    fun naoManifestoEDoctypeRecusados() {
        expectDashError(
            DashErrorKind.NOT_MANIFEST,
            "<html><body>erro</body></html>"
        )
        // DOCTYPE nunca é processado: sem XXE nem expansão.
        expectDashError(
            DashErrorKind.INVALID,
            """<?xml version="1.0"?>
               <!DOCTYPE MPD [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
               <MPD type="static"><Period/></MPD>"""
        )
    }

    @Test
    fun limitesDeSegmentosEDuracao() {
        // 10 horas de pedaços de 1s = 36000 pedaços: acima do teto.
        val muitos = """
            <MPD type="static" mediaPresentationDuration="PT10H">
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <SegmentTemplate timescale="1" duration="1"
                      media="s-${'$'}Number${'$'}.m4s"/>
                  <Representation id="v" bandwidth="1000000"
                      codecs="avc1.640028"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        expectDashError(DashErrorKind.TOO_LARGE, muitos)
        // Timeline com repeat gigante também bate no teto.
        val repeat = """
            <MPD type="static" mediaPresentationDuration="PT1H">
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <SegmentTemplate timescale="1"
                      media="s-${'$'}Number${'$'}.m4s">
                    <SegmentTimeline><S t="0" d="1" r="999999"/></SegmentTimeline>
                  </SegmentTemplate>
                  <Representation id="v" bandwidth="1000000"
                      codecs="avc1.640028"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        expectDashError(DashErrorKind.TOO_LARGE, repeat)
        // Duração declarada absurda (30 dias) é recusada, não truncada.
        val duracao = """
            <MPD type="static" mediaPresentationDuration="P30D">
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <SegmentTemplate timescale="1" duration="3600"
                      media="s-${'$'}Number${'$'}.m4s"/>
                  <Representation id="v" bandwidth="1000000"
                      codecs="avc1.640028"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        expectDashError(DashErrorKind.TOO_LARGE, duracao)
    }

    @Test
    fun webmRecusadoEAudioInutilizavelNaoSaiMudo() {
        val webm = """
            <MPD type="static" mediaPresentationDuration="PT8S">
              <Period>
                <AdaptationSet mimeType="video/webm">
                  <SegmentTemplate timescale="1" duration="4"
                      media="s-${'$'}Number${'$'}.webm"/>
                  <Representation id="v" bandwidth="1000000"
                      codecs="vp09.00.10.08"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        expectDashError(DashErrorKind.UNSUPPORTED, webm)
        // Vídeo MP4 com áudio WebM: recusar, nunca entregar mudo.
        val audioWebm = """
            <MPD type="static" mediaPresentationDuration="PT8S">
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <SegmentTemplate timescale="1" duration="4"
                      media="v-${'$'}Number${'$'}.m4s"
                      initialization="v-init.m4s"/>
                  <Representation id="v" bandwidth="1000000"
                      codecs="avc1.640028"/>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/webm">
                  <SegmentTemplate timescale="1" duration="4"
                      media="a-${'$'}Number${'$'}.webm"/>
                  <Representation id="a" bandwidth="64000"
                      codecs="opus"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        expectDashError(DashErrorKind.UNSUPPORTED, audioWebm)
    }

    @Test
    fun enderecoComCredencialOuForaDeHttpRecusado() {
        val credencial = """
            <MPD type="static" mediaPresentationDuration="PT8S">
              <BaseURL>https://usuario:senha@cdn.example.com/</BaseURL>
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <SegmentTemplate timescale="1" duration="4"
                      media="s-${'$'}Number${'$'}.m4s"/>
                  <Representation id="v" bandwidth="1"
                      codecs="avc1.640028"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        expectDashError(DashErrorKind.INVALID, credencial)
        val ftp = credencial.replace(
            "https://usuario:senha@cdn.example.com/",
            "ftp://cdn.example.com/"
        )
        expectDashError(DashErrorKind.INVALID, ftp)
    }

    @Test
    fun entidadesEAtributosComAspasSimples() {
        val mpd = """
            <MPD type='static' mediaPresentationDuration='PT4S'>
              <Period>
                <AdaptationSet mimeType='video/mp4'>
                  <SegmentTemplate timescale='1' duration='4'
                      media='s-${'$'}Number${'$'}.m4s?token=a&amp;b=1'
                      initialization='init.m4s'/>
                  <Representation id='v' bandwidth='1000'
                      codecs='avc1.640028'/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val video = parseDashManifest(mpd, "https://x.example.com/m.mpd")
            .qualities.single().video!!
        assertEquals(
            "https://x.example.com/s-1.m4s?token=a&b=1",
            video.segments.single().url
        )
    }

    @Test
    fun duracaoIso8601() {
        assertEquals(3723.5, parseIso8601Duration("PT1H2M3.5S")!!, 0.001)
        assertEquals(90.0, parseIso8601Duration("PT90S")!!, 0.001)
        assertEquals(90000.0, parseIso8601Duration("P1DT1H")!!, 0.001)
        assertNull(parseIso8601Duration("PT"))
        assertNull(parseIso8601Duration("abc"))
        assertNull(parseIso8601Duration("PT0S"))
    }

    @Test
    fun politicaDeEntregaEMux() {
        assertTrue(dashMuxCodecsSupported("avc1.640028", "mp4a.40.2"))
        assertTrue(dashMuxCodecsSupported("hev1.1.6", "mp4a.40.2"))
        assertTrue(!dashMuxCodecsSupported("vp09.00.10.08", "mp4a.40.2"))
        assertTrue(!dashMuxCodecsSupported("avc1.640028", "opus"))
        assertTrue(!dashMuxCodecsSupported(null, null))
    }

    @Test
    fun audioPrincipalRoleMainVencePrimeiro() {
        val mpd = """
            <MPD type="static" mediaPresentationDuration="PT4S">
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <SegmentTemplate timescale="1" duration="4"
                      media="v.m4s" initialization="v-init.m4s"/>
                  <Representation id="v" bandwidth="1000000"
                      codecs="avc1.640028"/>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/mp4" lang="en">
                  <SegmentTemplate timescale="1" duration="4"
                      media="en.m4s" initialization="en-init.m4s"/>
                  <Representation id="en" bandwidth="64000"
                      codecs="mp4a.40.2"/>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/mp4" lang="pt-BR">
                  <Role schemeIdUri="urn:mpeg:dash:role:2011"
                        value="main"/>
                  <SegmentTemplate timescale="1" duration="4"
                      media="pt.m4s" initialization="pt-init.m4s"/>
                  <Representation id="pt" bandwidth="96000"
                      codecs="mp4a.40.2"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val quality = parseDashManifest(mpd, "https://x.example.com/m.mpd")
            .qualities.single()
        assertEquals("pt", quality.audio?.representationId)
        assertEquals("pt-BR", quality.audio?.language)
    }

    // ---------------------------------------------------------------
    // Rodada de correção (crítico 6,5/10): adversariais e bordas
    // ---------------------------------------------------------------

    @Test
    fun tetoGlobalNaoMaterializaUmMilhaoDeSegmentos() {
        // Manifesto pequeno, explosão combinatória: 64 qualidades
        // × 20.000 pedaços = 1,28 milhão. O teto global contado
        // ANTES de expandir limita o materializado; as maiores
        // qualidades ficam, o resto não é oferecido.
        val reps = (1..64).joinToString("") { i ->
            """<Representation id="v$i" bandwidth="${i * 100000}"
                codecs="avc1.640028"/>"""
        }
        val mpd = """
            <MPD type="static" mediaPresentationDuration="PT20000S">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1" duration="1"
                      media="s-${'$'}RepresentationID${'$'}-${'$'}Number${'$'}.m4s"
                      initialization="init-${'$'}RepresentationID${'$'}.m4s"/>
                  $reps
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        assertTrue(mpd.length < 10_000)
        val manifest = parseDashManifest(
            mpd, "https://cdn.example.com/m.mpd"
        )
        val materialized = manifest.qualities.sumOf {
            it.video?.segments?.size ?: 0
        }
        assertTrue(
            "materializou $materialized",
            materialized <= 60_000
        )
        // 3 qualidades de 20.000 cabem no teto; a maior é a 1ª.
        assertEquals(3, manifest.qualities.size)
        assertEquals(
            "v64", manifest.qualities[0].video?.representationId
        )
    }

    @Test
    fun timelineOverflowEDuracaoCalculadaRecusados() {
        fun timelineMpd(sAttrs: String, extra: String = "") = """
            <MPD type="static" $extra>
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1"
                      media="s-${'$'}Time${'$'}.m4s"
                      initialization="init.m4s">
                    <SegmentTimeline><S $sAttrs/></SegmentTimeline>
                  </SegmentTemplate>
                  <Representation id="v" bandwidth="1000000"
                      codecs="avc1.640028"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        // t gigante + k*d transbordaria p/ $Time$ negativo.
        expectDashError(
            DashErrorKind.INVALID,
            timelineMpd(
                """t="9223372036854775800" d="100" r="10""""
            )
        )
        // r gigante: r+1 não pode transbordar antes do teto.
        expectDashError(
            DashErrorKind.TOO_LARGE,
            timelineMpd("""t="0" d="1" r="9223372036854775807"""")
        )
        // Duração calculada de 10^12 s sem duração declarada.
        expectDashError(
            DashErrorKind.TOO_LARGE,
            timelineMpd("""t="0" d="1000000000000" r="0"""")
        )
        // Muitos pedaços somando além de 7 dias, sem declarado.
        expectDashError(
            DashErrorKind.TOO_LARGE,
            timelineMpd("""t="0" d="86400" r="100"""")
        )
        // PTO gigante jogando a apresentação p/ muito negativo.
        val pto = """
            <MPD type="static" mediaPresentationDuration="PT8S">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1" duration="4"
                      presentationTimeOffset="9223372036854775807"
                      media="s-${'$'}Number${'$'}.m4s"
                      initialization="init.m4s"/>
                  <Representation id="v" bandwidth="1000000"
                      codecs="avc1.640028"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        try {
            parseDashManifest(pto, "https://x.example.com/m.mpd")
            fail("PTO gigante devia recusar")
        } catch (e: DashException) {
            assertTrue(
                e.kind == DashErrorKind.INVALID ||
                    e.kind == DashErrorKind.TOO_LARGE
            )
        }
        // Lista: duração calculada além do teto também recusa.
        val lista = """
            <MPD type="static">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <Representation id="v" bandwidth="1000000"
                      codecs="avc1.640028">
                    <SegmentList timescale="1" duration="864000">
                      <Initialization sourceURL="init.mp4"/>
                      <SegmentURL media="s1.m4s"/>
                    </SegmentList>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        expectDashError(DashErrorKind.TOO_LARGE, lista)
    }

    @Test
    fun bandwidthSemValorValidoRecusadoNaoViraZero() {
        fun mpd(bandwidthAttr: String) = """
            <MPD type="static" mediaPresentationDuration="PT8S">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1" duration="4"
                      media="s-${'$'}Bandwidth${'$'}-${'$'}Number${'$'}.m4s"
                      initialization="init.m4s"/>
                  <Representation id="v" $bandwidthAttr
                      codecs="avc1.640028"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        // Ausente, zero e lixo: nunca s-0-... em silêncio.
        expectDashError(DashErrorKind.INVALID, mpd(""))
        expectDashError(
            DashErrorKind.INVALID, mpd("""bandwidth="0"""")
        )
        expectDashError(
            DashErrorKind.INVALID, mpd("""bandwidth="abc"""")
        )
    }

    @Test
    fun downgradeHttpsParaHttpRecusado() {
        // BaseURL http cross-host a partir de manifesto https.
        val baseHttp = """
            <MPD type="static" mediaPresentationDuration="PT8S">
              <BaseURL>http://media.example.com/raiz/</BaseURL>
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1" duration="4"
                      media="s-${'$'}Number${'$'}.m4s"
                      initialization="init.m4s"/>
                  <Representation id="v" bandwidth="1000000"
                      codecs="avc1.640028"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val error = expectDashError(DashErrorKind.INVALID, baseHttp)
        assertTrue(error.message!!.contains("http"))
        // Segmento absoluto http com base https também recusa.
        val segHttp = baseHttp
            .replace(
                "<BaseURL>http://media.example.com/raiz/</BaseURL>",
                ""
            )
            .replace(
                "media=\"s-",
                "media=\"http://media.example.com/s-"
            )
        expectDashError(DashErrorKind.INVALID, segHttp)
        // Manifesto http com pedaços http continua válido.
        val manifest = parseDashManifest(
            baseHttp, "http://cdn.example.com/m.mpd"
        )
        assertEquals(2, manifest.qualities.single().video?.segments?.size)
    }

    @Test
    fun bordasParserNbspLegendaDrmTrickMuxedEIdiomas() {
        // &nbsp; vazado pelo gerador não derruba o manifesto.
        val nbsp = """
            <MPD type="static" mediaPresentationDuration="PT4S">
              <BaseURL>&nbsp;https://media.example.com/v/&nbsp;</BaseURL>
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1" duration="4"
                      media="s-${'$'}Number${'$'}.m4s"
                      initialization="init.m4s"/>
                  <Representation id="v" bandwidth="1000000"
                      codecs="avc1.640028"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        assertEquals(
            "https://media.example.com/v/s-1.m4s",
            parseDashManifest(nbsp, "https://x.example.com/m.mpd")
                .qualities.single().video?.segments?.single()?.url
        )
        // ContentProtection só na legenda: vídeo baixa normalmente.
        val legendaDrm = """
            <MPD type="static" mediaPresentationDuration="PT4S">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1" duration="4"
                      media="v.m4s" initialization="v-init.m4s"/>
                  <Representation id="v" bandwidth="1000000"
                      codecs="avc1.640028"/>
                </AdaptationSet>
                <AdaptationSet mimeType="text/vtt" contentType="text"
                                lang="pt-BR">
                  <ContentProtection
                      schemeIdUri="urn:mpeg:dash:mp4protection:2011"
                      value="cenc"/>
                  <Representation id="leg" bandwidth="1000"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        assertTrue(
            parseDashManifest(
                legendaDrm, "https://x.example.com/m.mpd"
            ).hasVideo
        )
        // Trick-mode com bandwidth maior não vira qualidade padrão.
        val trick = """
            <MPD type="static" mediaPresentationDuration="PT4S">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1" duration="4"
                      media="s-${'$'}RepresentationID${'$'}.m4s"
                      initialization="init-${'$'}RepresentationID${'$'}.m4s"/>
                  <Representation id="normal" bandwidth="1000000"
                      codecs="avc1.640028"/>
                  <Representation id="trick" bandwidth="9000000"
                      codecs="avc1.640028">
                    <SupplementalProperty
                        schemeIdUri="urn:mpeg:dash:trickmode:2013"
                        value="normal"/>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val trickManifest = parseDashManifest(
            trick, "https://x.example.com/m.mpd"
        )
        assertEquals(1, trickManifest.qualities.size)
        assertEquals(
            "normal",
            trickManifest.qualities.single().video?.representationId
        )
        // Representação muxed não é rotulada "sem áudio".
        val muxed = """
            <MPD type="static" mediaPresentationDuration="PT4S">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1" duration="4"
                      media="v.m4s" initialization="v-init.m4s"/>
                  <Representation id="v" bandwidth="1000000"
                      codecs="avc1.640028,mp4a.40.2"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val muxedQuality = parseDashManifest(
            muxed, "https://x.example.com/m.mpd"
        ).qualities.single()
        assertTrue(muxedQuality.video?.hasMuxedAudio == true)
        assertTrue(
            dashQualityLabel(muxedQuality)
                .contains("áudio junto no vídeo")
        )
        // Idiomas declarados expostos p/ a UI declarar a escolha.
        val idiomas = """
            <MPD type="static" mediaPresentationDuration="PT4S">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1" duration="4"
                      media="v.m4s" initialization="v-init.m4s"/>
                  <Representation id="v" bandwidth="1000000"
                      codecs="avc1.640028"/>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/mp4" contentType="audio"
                                lang="en">
                  <SegmentTemplate timescale="1" duration="4"
                      media="en.m4s" initialization="en-init.m4s"/>
                  <Representation id="en" bandwidth="64000"
                      codecs="mp4a.40.2"/>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/mp4" contentType="audio"
                                lang="pt-BR">
                  <Role schemeIdUri="urn:mpeg:dash:role:2011"
                        value="main"/>
                  <SegmentTemplate timescale="1" duration="4"
                      media="pt.m4s" initialization="pt-init.m4s"/>
                  <Representation id="pt" bandwidth="96000"
                      codecs="mp4a.40.2"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val idiomasManifest = parseDashManifest(
            idiomas, "https://x.example.com/m.mpd"
        )
        assertEquals(
            listOf("en", "pt-BR"), idiomasManifest.audioLanguages
        )
        assertEquals(
            "pt-BR",
            idiomasManifest.qualities.single().audio?.language
        )
    }

    @Test
    fun repeatAbertoSemTempoSeguinteETemplateSemInitRecusados() {
        // r=-1 seguido de S sem t gerava pedaços além da duração.
        val repeat = """
            <MPD type="static" mediaPresentationDuration="PT20S">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1"
                      media="s-${'$'}Number${'$'}.m4s"
                      initialization="init.m4s">
                    <SegmentTimeline>
                      <S t="0" d="4" r="-1"/>
                      <S d="4"/>
                    </SegmentTimeline>
                  </SegmentTemplate>
                  <Representation id="v" bandwidth="1000000"
                      codecs="avc1.640028"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        expectDashError(DashErrorKind.INVALID, repeat)
        // Template sem initialization: recusa explicada antes de
        // baixar, não falha em retry na montagem.
        val semInit = """
            <MPD type="static" mediaPresentationDuration="PT8S">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1" duration="4"
                      media="s-${'$'}Number${'$'}.m4s"/>
                  <Representation id="v" bandwidth="1000000"
                      codecs="avc1.640028"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val error = expectDashError(
            DashErrorKind.UNSUPPORTED, semInit
        )
        assertTrue(error.message!!.contains("inicialização"))
    }

    // ---------------------------------------------------------------
    // Rodada de correção 2 (crítico 8,6/10)
    // ---------------------------------------------------------------

    @Test
    fun audioReservadoAntesDoVideoNaoMorreDeFomeNoTetoGlobal() {
        // Cenário do crítico: 64 representações × 20.000 pedaços +
        // áudio. Vídeo primeiro consumia os 60.000 e o áudio
        // falhava no teto, recusando o manifesto INTEIRO. Com o
        // áudio reservado antes: 20.000 de áudio + 2 qualidades
        // de vídeo cabem; as outras 62 são cortadas e contadas.
        val reps = (1..64).joinToString("") { i ->
            """<Representation id="v$i" bandwidth="${i * 100000}"
                codecs="avc1.640028"/>"""
        }
        val mpd = """
            <MPD type="static" mediaPresentationDuration="PT20000S">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1" duration="1"
                      media="s-${'$'}RepresentationID${'$'}-${'$'}Number${'$'}.m4s"
                      initialization="init-${'$'}RepresentationID${'$'}.m4s"/>
                  $reps
                </AdaptationSet>
                <AdaptationSet mimeType="audio/mp4" contentType="audio"
                               lang="pt-BR">
                  <SegmentTemplate timescale="1" duration="1"
                      media="a-${'$'}Number${'$'}.m4s"
                      initialization="a-init.m4s"/>
                  <Representation id="a1" bandwidth="128000"
                      codecs="mp4a.40.2"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val manifest = parseDashManifest(
            mpd, "https://cdn.example.com/m.mpd"
        )
        assertTrue(manifest.hasAudio)
        assertEquals(2, manifest.qualities.size)
        assertEquals(
            "v64", manifest.qualities[0].video?.representationId
        )
        assertTrue(
            manifest.qualities.all {
                it.audio?.segments?.size == 20_000
            }
        )
        assertEquals(62, manifest.omittedQualityCount)
    }

    @Test
    fun filmeRealistaDuasHorasDezesseisQualidadesComAudio() {
        // Filme realista do crítico: 2 h, pedaços de 2 s (3.600
        // por trilha), 16 qualidades + áudio = 61.200 > 60.000.
        // Não recusa inteiro: 15 qualidades COM áudio, 1 cortada
        // e contada p/ a folha avisar.
        val reps = (1..16).joinToString("") { i ->
            """<Representation id="v$i" bandwidth="${i * 500000}"
                width="${640 + i * 40}" height="${360 + i * 20}"
                codecs="avc1.640028"/>"""
        }
        val mpd = """
            <MPD type="static" mediaPresentationDuration="PT7200S">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1" duration="2"
                      media="s-${'$'}RepresentationID${'$'}-${'$'}Number${'$'}.m4s"
                      initialization="init-${'$'}RepresentationID${'$'}.m4s"/>
                  $reps
                </AdaptationSet>
                <AdaptationSet mimeType="audio/mp4" contentType="audio"
                               lang="pt-BR">
                  <SegmentTemplate timescale="1" duration="2"
                      media="a-${'$'}Number${'$'}.m4s"
                      initialization="a-init.m4s"/>
                  <Representation id="a1" bandwidth="128000"
                      codecs="mp4a.40.2"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val manifest = parseDashManifest(
            mpd, "https://cdn.example.com/filme/manifest.mpd"
        )
        assertEquals(15, manifest.qualities.size)
        assertEquals(1, manifest.omittedQualityCount)
        assertEquals(
            "v16", manifest.qualities[0].video?.representationId
        )
        assertTrue(
            manifest.qualities.all {
                it.video?.segments?.size == 3_600 &&
                    it.audio?.segments?.size == 3_600
            }
        )
        // Sem corte, a conta é zero (folha não avisa à toa).
        val pequeno = parseDashManifest(
            mpd.replace("PT7200S", "PT60S"),
            "https://cdn.example.com/filme/manifest.mpd"
        )
        assertEquals(16, pequeno.qualities.size)
        assertEquals(0, pequeno.omittedQualityCount)
    }

    @Test
    fun langEXmlLangNoMesmoElementoAceitos() {
        fun mpd(langAttrs: String) = """
            <MPD type="static" mediaPresentationDuration="PT4S"
                 xmlns:xml="http://www.w3.org/XML/1998/namespace">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1" duration="4"
                      media="v.m4s" initialization="v-init.m4s"/>
                  <Representation id="v" bandwidth="1000000"
                      codecs="avc1.640028"/>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/mp4" contentType="audio"
                               $langAttrs>
                  <SegmentTemplate timescale="1" duration="4"
                      media="a.m4s" initialization="a-init.m4s"/>
                  <Representation id="a" bandwidth="128000"
                      codecs="mp4a.40.2"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        // Os dois, mesmo valor, nas duas ordens: aceito.
        for (attrs in listOf(
            """lang="pt-BR" xml:lang="pt-BR"""",
            """xml:lang="pt-BR" lang="pt-BR"""",
            """xml:lang="pt-BR""""
        )) {
            val manifest = parseDashManifest(
                mpd(attrs), "https://x.example.com/m.mpd"
            )
            assertEquals(
                attrs, "pt-BR",
                manifest.qualities.single().audio?.language
            )
        }
        // Valores diferentes: o lang do DASH manda.
        val diferente = parseDashManifest(
            mpd("""xml:lang="en" lang="pt-BR""""),
            "https://x.example.com/m.mpd"
        )
        assertEquals(
            "pt-BR", diferente.qualities.single().audio?.language
        )
        // Repetição de verdade continua recusada.
        expectDashError(
            DashErrorKind.NOT_MANIFEST,
            mpd("""lang="pt-BR" lang="en"""")
        )
        expectDashError(
            DashErrorKind.NOT_MANIFEST,
            mpd("""lang="pt-BR" outro:lang="en"""")
        )
    }

    @Test
    fun prechecagemDiscoPicoDoisVezesEDesconhecidoNaoPula() {
        val margin = 8L * 1024 * 1024
        // Pico ~2× em qualquer entrega (cópia p/ destino no mesmo
        // volume inclusa), não 1×.
        assertEquals(
            2_000_000L + margin,
            dashAssemblyNeededFreeBytes(1_000_000L)
        )
        assertEquals(margin, dashAssemblyNeededFreeBytes(0L))
        assertEquals(margin, dashAssemblyNeededFreeBytes(-5L))
        // Saturante: nunca transborda p/ negativo e aprova.
        assertEquals(
            Long.MAX_VALUE,
            dashAssemblyNeededFreeBytes(Long.MAX_VALUE)
        )
        val needed = dashAssemblyNeededFreeBytes(1_000_000L)
        assertEquals(
            DashDiskCheck.OK, dashDiskCheck(needed, needed)
        )
        assertEquals(
            DashDiskCheck.OK, dashDiskCheck(needed, needed + 1)
        )
        assertEquals(
            DashDiskCheck.INSUFFICIENT,
            dashDiskCheck(needed, needed - 1)
        )
        // 0/desconhecido NÃO pula a checagem.
        assertEquals(
            DashDiskCheck.UNKNOWN_FREE_SPACE,
            dashDiskCheck(needed, 0L)
        )
        assertEquals(
            DashDiskCheck.UNKNOWN_FREE_SPACE,
            dashDiskCheck(needed, -1L)
        )
    }

    @Test
    fun epochSoPassaComPtoCompensando() {
        fun mpd(pto: String) = """
            <MPD type="static" mediaPresentationDuration="PT8S">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1" $pto
                      media="s-${'$'}Time${'$'}.m4s"
                      initialization="init.m4s">
                    <SegmentTimeline>
                      <S t="1700000000" d="4" r="1"/>
                    </SegmentTimeline>
                  </SegmentTemplate>
                  <Representation id="v" bandwidth="1000000"
                      codecs="avc1.640028"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        // Epoch sem PTO: apresentação além do teto, recusado
        // (o comentário antigo dizia que passava — não passava).
        expectDashError(DashErrorKind.TOO_LARGE, mpd(""))
        // Epoch com PTO compensando: passa, $Time$ em epoch.
        val manifest = parseDashManifest(
            mpd("""presentationTimeOffset="1700000000""""),
            "https://x.example.com/m.mpd"
        )
        val segments = manifest.qualities.single().video!!.segments
        assertEquals(2, segments.size)
        assertTrue(segments[0].url.endsWith("s-1700000000.m4s"))
        assertTrue(segments[1].url.endsWith("s-1700000004.m4s"))
    }

    // ---------------------------------------------------------------
    // Rodada de correção 3 (crítico 9,1/10)
    // ---------------------------------------------------------------

    @Test
    fun orcamentoNaoEnvenenadoPorRepresentacoesInvalidas() {
        // 3 representações grandes inválidas (media http a partir
        // de manifesto https = downgrade) + 1 válida + áudio, cada
        // trilha com 20.000 pedaços. Cobrar antes de resolver as
        // URLs e nunca devolver fazia as inválidas consumirem os
        // 60.000 e a válida (e o manifesto inteiro) ser recusada.
        fun invalidRep(id: String, bandwidth: Long) = """
            <Representation id="$id" bandwidth="$bandwidth"
                codecs="avc1.640028">
              <SegmentTemplate timescale="1" duration="1"
                  media="http://media.example.com/s-${'$'}Number${'$'}.m4s"
                  initialization="init-$id.m4s"/>
            </Representation>
        """.trimIndent()
        val videoInvalido = """
            <MPD type="static" mediaPresentationDuration="PT20000S">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1" duration="1"
                      media="v-${'$'}Number${'$'}.m4s"
                      initialization="v-init.m4s"/>
                  ${invalidRep("bad1", 9_000_000)}
                  ${invalidRep("bad2", 8_000_000)}
                  ${invalidRep("bad3", 7_000_000)}
                  <Representation id="boa" bandwidth="1000000"
                      codecs="avc1.640028"/>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/mp4" contentType="audio"
                               lang="pt-BR">
                  <SegmentTemplate timescale="1" duration="1"
                      media="a-${'$'}Number${'$'}.m4s"
                      initialization="a-init.m4s"/>
                  <Representation id="a1" bandwidth="128000"
                      codecs="mp4a.40.2"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val manifest = parseDashManifest(
            videoInvalido, "https://cdn.example.com/m.mpd"
        )
        assertEquals(1, manifest.qualities.size)
        assertEquals(
            "boa", manifest.qualities.single().video?.representationId
        )
        assertEquals(
            20_000, manifest.qualities.single().audio?.segments?.size
        )
        // Inválida não é corte de teto: nada omitido.
        assertEquals(0, manifest.omittedQualityCount)

        // Idem no áudio: 3 representações grandes inválidas antes
        // da válida não podem envenenar o orçamento do vídeo.
        fun invalidAudioRep(id: String, bandwidth: Long) = """
            <Representation id="$id" bandwidth="$bandwidth"
                codecs="mp4a.40.2">
              <SegmentTemplate timescale="1" duration="1"
                  media="http://media.example.com/a-${'$'}Number${'$'}.m4s"
                  initialization="a-init-$id.m4s"/>
            </Representation>
        """.trimIndent()
        val audioInvalido = """
            <MPD type="static" mediaPresentationDuration="PT20000S">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1" duration="1"
                      media="v-${'$'}Number${'$'}.m4s"
                      initialization="v-init.m4s"/>
                  <Representation id="v1" bandwidth="1000000"
                      codecs="avc1.640028"/>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/mp4" contentType="audio"
                               lang="pt-BR">
                  <SegmentTemplate timescale="1" duration="1"
                      media="a-${'$'}Number${'$'}.m4s"
                      initialization="a-init.m4s"/>
                  ${invalidAudioRep("abad1", 320_000)}
                  ${invalidAudioRep("abad2", 256_000)}
                  ${invalidAudioRep("abad3", 192_000)}
                  <Representation id="aboa" bandwidth="128000"
                      codecs="mp4a.40.2"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val audioManifest = parseDashManifest(
            audioInvalido, "https://cdn.example.com/m.mpd"
        )
        assertEquals(1, audioManifest.qualities.size)
        assertEquals(
            "aboa",
            audioManifest.qualities.single().audio?.representationId
        )
        assertEquals(
            20_000,
            audioManifest.qualities.single().video?.segments?.size
        )
        assertEquals(0, audioManifest.omittedQualityCount)

        // Idem SegmentList: lista grande com downgrade no último
        // pedaço não cobra o orçamento das válidas seguintes.
        fun invalidListRep(id: String, bandwidth: Long): String {
            val entries = (1..15_000).joinToString("") { i ->
                if (i < 15_000) {
                    """<SegmentURL media="s$i.m4s"/>"""
                } else {
                    """<SegmentURL media="http://media.example.com/s$i.m4s"/>"""
                }
            }
            return """
                <Representation id="$id" bandwidth="$bandwidth"
                    codecs="avc1.640028">
                  <SegmentList timescale="1" duration="1">
                    <Initialization sourceURL="init-$id.mp4"/>
                    $entries
                  </SegmentList>
                </Representation>
            """.trimIndent()
        }
        val listaInvalida = """
            <MPD type="static" mediaPresentationDuration="PT20000S">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1" duration="1"
                      media="v-${'$'}Number${'$'}.m4s"
                      initialization="v-init.m4s"/>
                  ${invalidListRep("lbad1", 9_000_000)}
                  ${invalidListRep("lbad2", 8_000_000)}
                  ${invalidListRep("lbad3", 7_000_000)}
                  <Representation id="lboa" bandwidth="1000000"
                      codecs="avc1.640028"/>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/mp4" contentType="audio">
                  <SegmentTemplate timescale="1" duration="1"
                      media="a-${'$'}Number${'$'}.m4s"
                      initialization="a-init.m4s"/>
                  <Representation id="a1" bandwidth="128000"
                      codecs="mp4a.40.2"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val listaManifest = parseDashManifest(
            listaInvalida, "https://cdn.example.com/m.mpd"
        )
        assertEquals(
            "lboa",
            listaManifest.qualities.single().video?.representationId
        )
        assertEquals(0, listaManifest.omittedQualityCount)
    }

    @Test
    fun multiSetVideoConcorreGlobalPorBandwidth() {
        // Filme AVC+HEVC: conjunto AVC declarado primeiro com 16
        // qualidades menores, HEVC depois com 8 maiores. Pedaços
        // de 2 s num filme de 2 h = 3.600/trilha; com o áudio
        // reservado cabem 15 qualidades. Ordenar só dentro do
        // conjunto oferecia 15 AVC e a melhor HEVC nem aparecia.
        val avcReps = (1..16).joinToString("") { i ->
            """<Representation id="avc$i" bandwidth="${i * 100_000}"
                codecs="avc1.640028"/>"""
        }
        val hevcReps = (1..8).joinToString("") { i ->
            """<Representation id="hevc$i"
                bandwidth="${2_000_000 + i * 500_000}"
                codecs="hev1.1.6.L120"/>"""
        }
        val filme = """
            <MPD type="static" mediaPresentationDuration="PT7200S">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1" duration="2"
                      media="avc-${'$'}RepresentationID${'$'}-${'$'}Number${'$'}.m4s"
                      initialization="avc-init.m4s"/>
                  $avcReps
                </AdaptationSet>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1" duration="2"
                      media="hevc-${'$'}RepresentationID${'$'}-${'$'}Number${'$'}.m4s"
                      initialization="hevc-init.m4s"/>
                  $hevcReps
                </AdaptationSet>
                <AdaptationSet mimeType="audio/mp4" contentType="audio"
                               lang="pt-BR">
                  <SegmentTemplate timescale="1" duration="2"
                      media="a-${'$'}Number${'$'}.m4s"
                      initialization="a-init.m4s"/>
                  <Representation id="a1" bandwidth="128000"
                      codecs="mp4a.40.2"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val manifest = parseDashManifest(
            filme, "https://cdn.example.com/filme/manifest.mpd"
        )
        assertEquals(15, manifest.qualities.size)
        assertEquals(
            (8 downTo 1).map { "hevc$it" } +
                (16 downTo 10).map { "avc$it" },
            manifest.qualities.map { it.video?.representationId }
        )
        // As 9 cortadas são mesmo as menores (avc1..avc9): o
        // aviso "qualidades menores" é verdade.
        assertEquals(9, manifest.omittedQualityCount)
        assertTrue(manifest.qualities.all { it.audio != null })

        // Conjunto fraco primeiro consumindo o teto: a qualidade
        // forte do segundo conjunto entra, as fracas é que cortam.
        val fracoPrimeiro = """
            <MPD type="static" mediaPresentationDuration="PT20000S">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1" duration="1"
                      media="fraco-${'$'}RepresentationID${'$'}-${'$'}Number${'$'}.m4s"
                      initialization="fraco-init.m4s"/>
                  <Representation id="fraco1" bandwidth="100000"
                      codecs="avc1.640028"/>
                  <Representation id="fraco2" bandwidth="200000"
                      codecs="avc1.640028"/>
                  <Representation id="fraco3" bandwidth="300000"
                      codecs="avc1.640028"/>
                </AdaptationSet>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1" duration="1"
                      media="forte-${'$'}Number${'$'}.m4s"
                      initialization="forte-init.m4s"/>
                  <Representation id="forte" bandwidth="5000000"
                      codecs="hev1.1.6.L120"/>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/mp4" contentType="audio">
                  <SegmentTemplate timescale="1" duration="1"
                      media="a-${'$'}Number${'$'}.m4s"
                      initialization="a-init.m4s"/>
                  <Representation id="a1" bandwidth="128000"
                      codecs="mp4a.40.2"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val fracoManifest = parseDashManifest(
            fracoPrimeiro, "https://cdn.example.com/m.mpd"
        )
        assertEquals(
            listOf("forte", "fraco3"),
            fracoManifest.qualities.map { it.video?.representationId }
        )
        assertEquals(2, fracoManifest.omittedQualityCount)
    }

    @Test
    fun alemDoTetoDeQualidadesInvalidaNaoContaComoCortada() {
        // 64 válidas + 2 válidas menores + 3 inválidas menores:
        // só as 2 válidas além do teto são "cortadas"; chamar as
        // quebradas de qualidade menor cortada era falso.
        val validReps = (1..64).joinToString("") { i ->
            """<Representation id="v$i" bandwidth="${i * 100_000}"
                codecs="avc1.640028"/>"""
        }
        fun invalidRep(id: String, bandwidth: Long) = """
            <Representation id="$id" bandwidth="$bandwidth"
                codecs="avc1.640028">
              <SegmentTemplate timescale="1" duration="4"
                  media="http://media.example.com/s.m4s"
                  initialization="init-$id.m4s"/>
            </Representation>
        """.trimIndent()
        val mpd = """
            <MPD type="static" mediaPresentationDuration="PT4S">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1" duration="4"
                      media="v-${'$'}RepresentationID${'$'}.m4s"
                      initialization="v-init.m4s"/>
                  $validReps
                  <Representation id="extra1" bandwidth="50000"
                      codecs="avc1.640028"/>
                  <Representation id="extra2" bandwidth="40000"
                      codecs="avc1.640028"/>
                  ${invalidRep("bad1", 30_000)}
                  ${invalidRep("bad2", 20_000)}
                  ${invalidRep("bad3", 10_000)}
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val manifest = parseDashManifest(
            mpd, "https://cdn.example.com/m.mpd"
        )
        assertEquals(64, manifest.qualities.size)
        assertEquals(2, manifest.omittedQualityCount)

        // Idem só-áudio além do teto.
        val audioReps = (1..64).joinToString("") { i ->
            """<Representation id="a$i" bandwidth="${i * 10_000}"
                codecs="mp4a.40.2"/>"""
        }
        fun invalidAudioRep(id: String, bandwidth: Long) = """
            <Representation id="$id" bandwidth="$bandwidth"
                codecs="mp4a.40.2">
              <SegmentTemplate timescale="1" duration="4"
                  media="http://media.example.com/a.m4s"
                  initialization="a-init-$id.m4s"/>
            </Representation>
        """.trimIndent()
        val audioMpd = """
            <MPD type="static" mediaPresentationDuration="PT4S">
              <Period>
                <AdaptationSet mimeType="audio/mp4" contentType="audio">
                  <SegmentTemplate timescale="1" duration="4"
                      media="a-${'$'}RepresentationID${'$'}.m4s"
                      initialization="a-init.m4s"/>
                  $audioReps
                  <Representation id="aextra" bandwidth="5000"
                      codecs="mp4a.40.2"/>
                  ${invalidAudioRep("abad1", 4_000)}
                  ${invalidAudioRep("abad2", 3_000)}
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val audioManifest = parseDashManifest(
            audioMpd, "https://cdn.example.com/m.mpd"
        )
        assertEquals(64, audioManifest.qualities.size)
        assertEquals(1, audioManifest.omittedQualityCount)
    }

    @Test
    fun qualidadeSemAudioEmbutidoDescartadaEContada() {
        // Áudio separado inutilizável (WebM/Opus) + vídeo misto:
        // só a muxed continua, e as 2 sem áudio embutido são
        // contadas p/ a folha avisar — não somem em silêncio nem
        // entram na conta de cortadas pelo limite.
        val mpd = """
            <MPD type="static" mediaPresentationDuration="PT4S">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1" duration="4"
                      media="v-${'$'}RepresentationID${'$'}.m4s"
                      initialization="v-init.m4s"/>
                  <Representation id="muda1" bandwidth="3000000"
                      codecs="avc1.640028"/>
                  <Representation id="muda2" bandwidth="2000000"
                      codecs="avc1.640028"/>
                  <Representation id="muxed" bandwidth="1000000"
                      codecs="avc1.640028,mp4a.40.2"/>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/webm" contentType="audio">
                  <SegmentTemplate timescale="1" duration="4"
                      media="a.webm" initialization="a-init.webm"/>
                  <Representation id="a" bandwidth="64000"
                      codecs="opus"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val manifest = parseDashManifest(
            mpd, "https://cdn.example.com/m.mpd"
        )
        assertEquals(1, manifest.qualities.size)
        assertEquals(
            "muxed", manifest.qualities.single().video?.representationId
        )
        assertEquals(2, manifest.discardedNoAudioCount)
        assertEquals(0, manifest.omittedQualityCount)
        assertTrue(!manifest.hasAudio)
        assertTrue(
            dashQualityLabel(manifest.qualities.single())
                .contains("áudio junto no vídeo")
        )

        // As condenadas não consomem o orçamento: 3 não-muxed de
        // 20.000 pedaços construídas e descartadas depois
        // enchiam os 60.000 e a muxed (única oferecível) morria
        // no teto, recusando o manifesto inteiro.
        val faminto = """
            <MPD type="static" mediaPresentationDuration="PT20000S">
              <Period>
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1" duration="1"
                      media="v-${'$'}RepresentationID${'$'}-${'$'}Number${'$'}.m4s"
                      initialization="v-init.m4s"/>
                  <Representation id="muda1" bandwidth="3000000"
                      codecs="avc1.640028"/>
                  <Representation id="muda2" bandwidth="2000000"
                      codecs="avc1.640028"/>
                  <Representation id="muda3" bandwidth="1500000"
                      codecs="avc1.640028"/>
                  <Representation id="muxed" bandwidth="1000000"
                      codecs="avc1.640028,mp4a.40.2"/>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/webm" contentType="audio">
                  <SegmentTemplate timescale="1" duration="1"
                      media="a-${'$'}Number${'$'}.webm"
                      initialization="a-init.webm"/>
                  <Representation id="a" bandwidth="64000"
                      codecs="opus"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val famintoManifest = parseDashManifest(
            faminto, "https://cdn.example.com/m.mpd"
        )
        assertEquals(
            "muxed",
            famintoManifest.qualities.single().video?.representationId
        )
        assertEquals(3, famintoManifest.discardedNoAudioCount)
        assertEquals(0, famintoManifest.omittedQualityCount)
    }

    @Test
    fun mimeIncompativelComTipoDaTrilhaEhInvalida() {
        // audio/mp4 em conjunto de vídeo (e o inverso) é
        // representação rotulada errado: inválida, nunca
        // oferecida com o tipo trocado. application/mp4 vale
        // p/ os dois tipos.
        val video = """
            <MPD type="static" mediaPresentationDuration="PT4S">
              <Period>
                <AdaptationSet contentType="video">
                  <SegmentTemplate timescale="1" duration="4"
                      media="v-${'$'}RepresentationID${'$'}.m4s"
                      initialization="v-init.m4s"/>
                  <Representation id="rotulada-audio"
                      bandwidth="3000000" mimeType="audio/mp4"
                      codecs="avc1.640028"/>
                  <Representation id="app" bandwidth="2000000"
                      mimeType="application/mp4"
                      codecs="avc1.640028"/>
                  <Representation id="ok" bandwidth="1000000"
                      mimeType="video/mp4" codecs="avc1.640028"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val videoManifest = parseDashManifest(
            video, "https://cdn.example.com/m.mpd"
        )
        assertEquals(
            listOf("app", "ok"),
            videoManifest.qualities.map {
                it.video?.representationId
            }
        )
        assertEquals(0, videoManifest.omittedQualityCount)
        assertEquals(0, videoManifest.discardedNoAudioCount)

        val audio = """
            <MPD type="static" mediaPresentationDuration="PT4S">
              <Period>
                <AdaptationSet contentType="audio">
                  <SegmentTemplate timescale="1" duration="4"
                      media="a-${'$'}RepresentationID${'$'}.m4s"
                      initialization="a-init.m4s"/>
                  <Representation id="rotulada-video"
                      bandwidth="300000" mimeType="video/mp4"
                      codecs="mp4a.40.2"/>
                  <Representation id="app" bandwidth="200000"
                      mimeType="application/mp4"
                      codecs="mp4a.40.2"/>
                  <Representation id="ok" bandwidth="100000"
                      mimeType="audio/mp4" codecs="mp4a.40.2"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val audioManifest = parseDashManifest(
            audio, "https://cdn.example.com/m.mpd"
        )
        assertEquals(
            listOf("app", "ok"),
            audioManifest.qualities.map {
                it.audio?.representationId
            }
        )
        assertEquals(0, audioManifest.omittedQualityCount)
        assertEquals(0, audioManifest.discardedNoAudioCount)

        // Só a rotulada errado: recusa inválida explicada, nos
        // dois sentidos (não "formato não suportado").
        val soVideoErrado = """
            <MPD type="static" mediaPresentationDuration="PT4S">
              <Period>
                <AdaptationSet contentType="video"
                    mimeType="audio/mp4">
                  <SegmentTemplate timescale="1" duration="4"
                      media="v.m4s" initialization="v-init.m4s"/>
                  <Representation id="v" bandwidth="1000000"
                      codecs="avc1.640028"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        assertTrue(
            expectDashError(DashErrorKind.INVALID, soVideoErrado)
                .message!!.contains("não bate")
        )
        val soAudioErrado = """
            <MPD type="static" mediaPresentationDuration="PT4S">
              <Period>
                <AdaptationSet contentType="audio"
                    mimeType="video/mp4">
                  <SegmentTemplate timescale="1" duration="4"
                      media="a.m4s" initialization="a-init.m4s"/>
                  <Representation id="a" bandwidth="100000"
                      codecs="mp4a.40.2"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        assertTrue(
            expectDashError(DashErrorKind.INVALID, soAudioErrado)
                .message!!.contains("não bate")
        )

        // Não conta como descartada sem áudio: com o áudio
        // separado inutilizável, só a muda VÁLIDA entra na
        // conta; a rotulada errado é inválida e não infla o
        // aviso da folha.
        val descartadas = """
            <MPD type="static" mediaPresentationDuration="PT4S">
              <Period>
                <AdaptationSet mimeType="video/mp4"
                    contentType="video">
                  <SegmentTemplate timescale="1" duration="4"
                      media="v-${'$'}RepresentationID${'$'}.m4s"
                      initialization="v-init.m4s"/>
                  <Representation id="muda-valida"
                      bandwidth="3000000" codecs="avc1.640028"/>
                  <Representation id="muda-invalida"
                      bandwidth="2000000" mimeType="audio/mp4"
                      codecs="avc1.640028"/>
                  <Representation id="muxed" bandwidth="1000000"
                      codecs="avc1.640028,mp4a.40.2"/>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/webm"
                    contentType="audio">
                  <SegmentTemplate timescale="1" duration="4"
                      media="a.webm" initialization="a-init.webm"/>
                  <Representation id="a" bandwidth="64000"
                      codecs="opus"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val descartadasManifest = parseDashManifest(
            descartadas, "https://cdn.example.com/m.mpd"
        )
        assertEquals(
            "muxed",
            descartadasManifest.qualities.single()
                .video?.representationId
        )
        assertEquals(1, descartadasManifest.discardedNoAudioCount)
        assertEquals(0, descartadasManifest.omittedQualityCount)

        // Nem como cortada além do teto de qualidades: 64
        // válidas + 1 rotulada errado menor = nenhuma cortada.
        val validReps = (1..64).joinToString("") { i ->
            """<Representation id="v$i" bandwidth="${i * 100_000}"
                codecs="avc1.640028"/>"""
        }
        val alemDoTeto = """
            <MPD type="static" mediaPresentationDuration="PT4S">
              <Period>
                <AdaptationSet mimeType="video/mp4"
                    contentType="video">
                  <SegmentTemplate timescale="1" duration="4"
                      media="v-${'$'}RepresentationID${'$'}.m4s"
                      initialization="v-init.m4s"/>
                  $validReps
                  <Representation id="rotulada-audio"
                      bandwidth="50000" mimeType="audio/mp4"
                      codecs="avc1.640028"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val tetoManifest = parseDashManifest(
            alemDoTeto, "https://cdn.example.com/m.mpd"
        )
        assertEquals(64, tetoManifest.qualities.size)
        assertEquals(0, tetoManifest.omittedQualityCount)
    }

    @Test
    fun segmentListSoMediaRangeSemBaseUrlRecusado() {
        // SegmentURL só com mediaRange: o arquivo seria o
        // BaseURL em cascata. Sem BaseURL ele é o próprio
        // manifesto — baixar trechos do .mpd como vídeo é
        // recusado antes de baixar, com explicação.
        fun listaMpd(extra: String) = """
            <MPD type="static" mediaPresentationDuration="PT8S">
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <Representation id="v" bandwidth="500000"
                      codecs="avc1.4d401f">
                    $extra
                    <SegmentList timescale="1" duration="4">
                      <Initialization sourceURL="init.mp4"
                          range="0-999"/>
                      <SegmentURL mediaRange="1000-4999"/>
                      <SegmentURL mediaRange="5000-8999"/>
                    </SegmentList>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val semBase = expectDashError(
            DashErrorKind.INVALID, listaMpd(""),
            "https://cdn.example.com/v/manifest.mpd"
        )
        assertTrue(semBase.message!!.contains("mediaRange"))
        assertTrue(semBase.message!!.contains("BaseURL"))
        // BaseURL de pasta também não é arquivo p/ o trecho.
        expectDashError(
            DashErrorKind.INVALID,
            listaMpd("<BaseURL>files/</BaseURL>"),
            "https://cdn.example.com/v/manifest.mpd"
        )

        // Com BaseURL de arquivo na cascata o trecho resolve
        // p/ ele e continua válido (controle positivo; o de
        // BaseURL na representação já é coberto em
        // segmentListComInitERanges).
        val comBase = """
            <MPD type="static" mediaPresentationDuration="PT8S">
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <BaseURL>movie.mp4</BaseURL>
                  <Representation id="v" bandwidth="500000"
                      codecs="avc1.4d401f">
                    <SegmentList timescale="1" duration="4">
                      <Initialization sourceURL="init.mp4"
                          range="0-999"/>
                      <SegmentURL mediaRange="1000-4999"/>
                    </SegmentList>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val comBaseVideo = parseDashManifest(
            comBase, "https://cdn.example.com/v/manifest.mpd"
        ).qualities.single().video!!
        assertEquals(
            "https://cdn.example.com/v/movie.mp4",
            comBaseVideo.segments.single().url
        )
        assertEquals(
            1000L, comBaseVideo.segments.single().byteRange?.offset
        )

        // Lista mista (media + só mediaRange sem BaseURL) é
        // inválida inteira, mas não derruba a qualidade válida
        // ao lado nem conta como cortada/descartada.
        val mista = """
            <MPD type="static" mediaPresentationDuration="PT8S">
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <Representation id="quebrada" bandwidth="2000000"
                      codecs="avc1.640028">
                    <SegmentList timescale="1" duration="4">
                      <Initialization sourceURL="init.mp4"/>
                      <SegmentURL media="seg1.m4s"/>
                      <SegmentURL mediaRange="1000-4999"/>
                    </SegmentList>
                  </Representation>
                  <Representation id="ok" bandwidth="1000000"
                      codecs="avc1.640028">
                    <SegmentList timescale="1" duration="4">
                      <Initialization sourceURL="init.mp4"/>
                      <SegmentURL media="ok.m4s"/>
                    </SegmentList>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val mistaManifest = parseDashManifest(
            mista, "https://cdn.example.com/v/manifest.mpd"
        )
        assertEquals(
            "ok",
            mistaManifest.qualities.single().video?.representationId
        )
        assertEquals(
            "https://cdn.example.com/v/ok.m4s",
            mistaManifest.qualities.single()
                .video?.segments?.single()?.url
        )
        assertEquals(0, mistaManifest.omittedQualityCount)
        assertEquals(0, mistaManifest.discardedNoAudioCount)
    }
}
