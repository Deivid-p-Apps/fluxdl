package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.core.TorrentFileInfo
import com.deividpapps.fluxdl.data.extractMagnet
import com.deividpapps.fluxdl.data.isTorrentActive
import com.deividpapps.fluxdl.core.TorrentSnapshot
import com.deividpapps.fluxdl.data.percent
import com.deividpapps.fluxdl.data.selectionTotalBytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentModelsTest {

    @Test
    fun extractMagnetFromSharedText() {
        val magnet = "magnet:?xt=urn:btih:" + "a".repeat(40) + "&dn=ubuntu"
        assertEquals(magnet, extractMagnet("olha isso $magnet valeu"))
        assertEquals(magnet, extractMagnet(magnet))
        assertNull(extractMagnet("https://exemplo.com/arquivo.zip"))
        assertNull(extractMagnet("magnet:?dn=sem-hash-valido-aqui"))
        assertEquals(magnet, extractMagnet("($magnet)"))
        assertNull(extractMagnet(null))
        assertNull(extractMagnet(""))
    }

    @Test
    fun activeStatusesKeepBackground() {
        assertTrue(isTorrentActive("LIVE"))
        assertTrue(isTorrentActive("SEEDING"))
        assertTrue(isTorrentActive("INITIALIZING"))
        assertFalse(isTorrentActive("PAUSED"))
        assertFalse(isTorrentActive("FINISHED"))
        assertFalse(isTorrentActive("ERROR"))
    }

    @Test
    fun percentUsesSelectedFilesOnly() {
        val snap = TorrentSnapshot(
            id = 1L, infoHash = "a".repeat(40), name = "x", status = "FINISHED",
            totalBytes = 1000L, progressBytes = 100L, uploadedBytes = 0L,
            downloadBps = 0L, uploadBps = 0L, etaSeconds = -1L,
            peersLive = 0, peersConnecting = 0, peersSeen = 0,
            error = null, outputFolder = "/tmp",
            files = listOf(
                TorrentFileInfo(0, "a", 100L, 100L, true),
                TorrentFileInfo(1, "b", 900L, 0L, false)
            )
        )
        assertEquals(100f, snap.percent(), 0.01f)
    }

    @Test
    fun selectionTotalSumsOnlySelected() {
        val files = listOf(
            TorrentFileInfo(0, "a.iso", 100L, 0L, true),
            TorrentFileInfo(1, "b.txt", 50L, 0L, true),
            TorrentFileInfo(2, "c.txt", 25L, 0L, false)
        )
        assertEquals(150L, selectionTotalBytes(files, setOf(0, 1)))
        assertEquals(0L, selectionTotalBytes(files, emptySet()))
    }
}
