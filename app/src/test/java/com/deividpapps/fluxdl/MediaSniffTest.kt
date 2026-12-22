package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.BROWSER_MAX_VIDEOS
import com.deividpapps.fluxdl.data.DetectedMediaKind
import com.deividpapps.fluxdl.data.DetectedVideo
import com.deividpapps.fluxdl.data.addDetectedVideo
import com.deividpapps.fluxdl.data.classifyDetectedMedia
import com.deividpapps.fluxdl.data.extractDomVideos
import com.deividpapps.fluxdl.data.formatVideoDuration
import com.deividpapps.fluxdl.data.isLocalOrPrivateHost
import com.deividpapps.fluxdl.data.posterRedirectAllowed
import com.deividpapps.fluxdl.data.posterRequestHeaders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MediaSniffTest {

    @Test
    fun classifyByExtensionAndMime() {
        assertEquals(
            DetectedMediaKind.VIDEO,
            classifyDetectedMedia("https://cdn.example.com/v.mp4?token=1")
        )
        assertEquals(
            DetectedMediaKind.VIDEO,
            classifyDetectedMedia("https://cdn.example.com/watch?id=9", "video/webm")
        )
        assertEquals(
            DetectedMediaKind.HLS,
            classifyDetectedMedia("https://cdn.example.com/master.m3u8")
        )
        assertEquals(
            DetectedMediaKind.HLS,
            classifyDetectedMedia(
                "https://cdn.example.com/playlist",
                "application/vnd.apple.mpegurl"
            )
        )
        assertEquals(
            DetectedMediaKind.DASH,
            classifyDetectedMedia("https://cdn.example.com/manifest.mpd")
        )
    }

    @Test
    fun segmentsAndAudioAreNotVideos() {
        assertNull(classifyDetectedMedia("https://cdn.example.com/seg-001.ts"))
        assertNull(classifyDetectedMedia("https://cdn.example.com/init.m4s"))
        assertNull(classifyDetectedMedia("https://cdn.example.com/audio.mp3"))
        assertNull(classifyDetectedMedia("blob:https://example.com/abc"))
        assertNull(classifyDetectedMedia("https://example.com/page.html"))
    }

    @Test
    fun dedupeEnrichesWithoutDuplicating() {
        val base = DetectedVideo(
            url = "https://cdn.example.com/v.mp4#t=10",
            pageUrl = "https://example.com/watch"
        )
        var list = addDetectedVideo(emptyList(), base)
        list = addDetectedVideo(
            list,
            base.copy(
                url = "https://cdn.example.com/v.mp4",
                title = "Meu vídeo",
                posterUrl = "https://example.com/p.jpg",
                durationSeconds = 754.0
            )
        )
        assertEquals(1, list.size)
        assertEquals("Meu vídeo", list[0].title)
        assertEquals("https://example.com/p.jpg", list[0].posterUrl)
        assertEquals(754.0, list[0].durationSeconds!!, 0.001)
        assertEquals("MP4", list[0].format)
    }

    @Test
    fun domVideosParsePosterTitleDuration() {
        val json = """["V|https://cdn.example.com/v.webm|https://example.com/p.jpg|Título do vídeo|125","M|https://cdn.example.com/a.mp3","V|/relativo.mp4||Outro|"]"""
        val videos = extractDomVideos(json, "https://example.com/watch")
        assertEquals(2, videos.size)
        assertEquals("Título do vídeo", videos[0].title)
        assertEquals("https://example.com/p.jpg", videos[0].posterUrl)
        assertEquals(125.0, videos[0].durationSeconds!!, 0.001)
        assertEquals(DetectedMediaKind.VIDEO, videos[0].kind)
        assertEquals("https://example.com/relativo.mp4", videos[1].url)
        assertNull(videos[1].durationSeconds)
    }

    @Test
    fun fullListEvictsWeakestForDomVideo() {
        var list = emptyList<DetectedVideo>()
        repeat(BROWSER_MAX_VIDEOS) { i ->
            list = addDetectedVideo(
                list,
                DetectedVideo(
                    url = "https://ads.example.com/ad$i.mp4",
                    pageUrl = "https://example.com/watch"
                )
            )
        }
        assertEquals(BROWSER_MAX_VIDEOS, list.size)
        // Outro anúncio solto não entra; o vídeo principal do DOM expulsa um.
        val withAd = addDetectedVideo(
            list,
            DetectedVideo(
                url = "https://ads.example.com/ad-extra.mp4",
                pageUrl = "https://example.com/watch"
            )
        )
        assertEquals(BROWSER_MAX_VIDEOS, withAd.size)
        assertNull(withAd.firstOrNull { it.url.endsWith("ad-extra.mp4") })
        val withMain = addDetectedVideo(
            list,
            DetectedVideo(
                url = "https://cdn.example.com/main.mp4",
                pageUrl = "https://example.com/watch",
                posterUrl = "https://example.com/p.jpg",
                durationSeconds = 600.0,
                fromDom = true
            )
        )
        assertEquals(BROWSER_MAX_VIDEOS, withMain.size)
        assertEquals(
            "https://cdn.example.com/main.mp4", withMain.last().url
        )
    }

    @Test
    fun posterHeadersNeverLeakCookieCrossHost() {
        val headers = mapOf(
            "User-Agent" to "UA",
            "Cookie" to "session=secret",
            "Referer" to "https://example.com/watch?token=1"
        )
        val cross = posterRequestHeaders(
            posterUrl = "https://img.other.com/p.jpg",
            videoUrl = "https://cdn.example.com/v.mp4",
            pageUrl = "https://example.com/watch?token=1",
            videoHeaders = headers
        )!!
        assertNull(cross["Cookie"])
        assertEquals("UA", cross["User-Agent"])
        // Referer reduzido à origem, sem caminho/query.
        assertEquals("https://example.com/", cross["Referer"])
        val same = posterRequestHeaders(
            posterUrl = "https://cdn.example.com/p.jpg",
            videoUrl = "https://cdn.example.com/v.mp4",
            pageUrl = "https://example.com/watch",
            videoHeaders = headers
        )!!
        assertEquals("session=secret", same["Cookie"])
        // Downgrade https -> http: sem cookie e sem referer.
        val down = posterRequestHeaders(
            posterUrl = "http://cdn.example.com/p.jpg",
            videoUrl = "https://cdn.example.com/v.mp4",
            pageUrl = "https://example.com/watch",
            videoHeaders = headers
        )!!
        assertNull(down["Cookie"])
        assertNull(down["Referer"])
        // Poster local com página pública: nem baixa.
        assertNull(
            posterRequestHeaders(
                posterUrl = "http://192.168.0.10/p.jpg",
                videoUrl = "https://cdn.example.com/v.mp4",
                pageUrl = "https://example.com/watch",
                videoHeaders = headers
            )
        )
    }

    @Test
    fun posterRedirectAndLocalHostRules() {
        assertEquals(true, isLocalOrPrivateHost("192.168.1.1"))
        assertEquals(true, isLocalOrPrivateHost("10.0.0.5"))
        assertEquals(true, isLocalOrPrivateHost("localhost"))
        assertEquals(true, isLocalOrPrivateHost("::1"))
        assertEquals(true, isLocalOrPrivateHost("fd00::1"))
        assertEquals(false, isLocalOrPrivateHost("example.com"))
        assertEquals(false, isLocalOrPrivateHost("2606:4700:4700::1111"))
        assertEquals(
            false,
            posterRedirectAllowed(
                "https://img.example.com/p.jpg",
                "http://img.example.com/p.jpg",
                "https://example.com/watch"
            )
        )
        assertEquals(
            false,
            posterRedirectAllowed(
                "https://img.example.com/p.jpg",
                "http://127.0.0.1/admin",
                "https://example.com/watch"
            )
        )
        assertEquals(
            true,
            posterRedirectAllowed(
                "https://img.example.com/p.jpg",
                "https://cdn.example.com/p.jpg",
                "https://example.com/watch"
            )
        )
    }

    @Test
    fun durationFormat() {
        assertEquals("0:45", formatVideoDuration(45.0))
        assertEquals("12:34", formatVideoDuration(754.0))
        assertEquals("1:02:03", formatVideoDuration(3723.0))
        assertNull(formatVideoDuration(null))
        assertNull(formatVideoDuration(0.0))
    }
}
