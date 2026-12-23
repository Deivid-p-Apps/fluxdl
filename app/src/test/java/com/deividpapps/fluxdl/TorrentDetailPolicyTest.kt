package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.IdentityVersion
import com.deividpapps.fluxdl.data.TorrentCheckState
import com.deividpapps.fluxdl.data.TorrentFileFilter
import com.deividpapps.fluxdl.data.TorrentTreeFile
import com.deividpapps.fluxdl.data.buildTorrentTree
import com.deividpapps.fluxdl.data.defaultExpandedFolders
import com.deividpapps.fluxdl.data.normalizeTorrentSearch
import com.deividpapps.fluxdl.data.pieceCellsFilled
import com.deividpapps.fluxdl.data.TorrentTrackersMessage
import com.deividpapps.fluxdl.data.TorrentTreePublish
import com.deividpapps.fluxdl.data.torrentNotificationPeers
import com.deividpapps.fluxdl.data.torrentTreePublishDecision
import com.deividpapps.fluxdl.data.piecePercent
import com.deividpapps.fluxdl.data.toggleTorrentTreeRow
import com.deividpapps.fluxdl.data.torrentFileCanOpen
import com.deividpapps.fluxdl.data.torrentPeersKnown
import com.deividpapps.fluxdl.data.torrentTrackersMessage
import com.deividpapps.fluxdl.data.torrentEtaSeconds
import com.deividpapps.fluxdl.data.updateTorrentActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentDetailPolicyTest {

    private val files = listOf(
        TorrentTreeFile(0, "Filme/acao.mkv", 1000L, 1000L),
        TorrentTreeFile(1, "Filme/legenda.srt", 100L, 50L),
        TorrentTreeFile(2, "Extras/trailer.mp4", 500L, 0L),
        TorrentTreeFile(3, "leia-me.txt", 10L, 10L)
    )

    @Test
    fun folderTriStateAndAggregates() {
        val result = buildTorrentTree(
            files, selection = setOf(0, 3),
            expanded = setOf("Filme", "Extras")
        )
        val filme = result.rows.first { it.path == "Filme" }
        assertEquals(TorrentCheckState.PARTIAL, filme.checkState)
        assertEquals(2, filme.fileCount)
        assertEquals(1100L, filme.sizeBytes)
        assertEquals(1050L, filme.progressBytes)
        val extras = result.rows.first { it.path == "Extras" }
        assertEquals(TorrentCheckState.OFF, extras.checkState)
        // Pastas antes de arquivos da raiz, em ordem alfabética.
        assertEquals("Extras", result.rows[0].name)
        assertEquals("leia-me.txt", result.rows.last().name)
    }

    @Test
    fun collapsedFolderHidesChildren() {
        val result = buildTorrentTree(files, setOf(0, 1, 2, 3), emptySet())
        assertEquals(
            listOf("Extras", "Filme", "leia-me.txt"),
            result.rows.map { it.name }
        )
        assertEquals(
            TorrentCheckState.ON,
            result.rows.first { it.path == "Filme" }.checkState
        )
    }

    @Test
    fun toggleFolderPartialSelectsAllThenClears() {
        val partial = buildTorrentTree(files, setOf(0), setOf("Filme"))
            .rows.first { it.path == "Filme" }
        assertEquals(setOf(0, 1), toggleTorrentTreeRow(setOf(0), partial))
        val full = buildTorrentTree(files, setOf(0, 1), setOf("Filme"))
            .rows.first { it.path == "Filme" }
        assertEquals(emptySet<Int>(), toggleTorrentTreeRow(setOf(0, 1), full))
        // Linha desatualizada (checkState velho) com seleção
        // nova: deriva da seleção, toque rápido alterna.
        assertEquals(
            emptySet<Int>(), toggleTorrentTreeRow(setOf(0, 1), partial)
        )
        assertEquals(setOf(0, 1), toggleTorrentTreeRow(emptySet(), full))
    }

    @Test
    fun identityVersionComparesReferencesOnly() {
        val tracker = IdentityVersion()
        val filesA = listOf(1, 2, 3)
        val selectionA = setOf(1)
        val v1 = tracker.versionFor(filesA, selectionA, null)
        // Mesmas instâncias: mesma versão (sem equals O(n)).
        assertEquals(v1, tracker.versionFor(filesA, selectionA, null))
        // Instância nova com conteúdo igual (poll): versão nova.
        val filesB = listOf(1, 2, 3)
        val v2 = tracker.versionFor(filesB, selectionA, null)
        assertTrue(v2 != v1)
        assertEquals(v2, tracker.versionFor(filesB, selectionA, null))
        // null -> valor e valor -> null mudam a versão.
        val v3 = tracker.versionFor(filesA, selectionA, "x")
        val v4 = tracker.versionFor(filesA, selectionA, null)
        assertTrue(v3 != v4)
        assertEquals(v4, tracker.versionFor(filesA, selectionA, null))
    }

    @Test
    fun searchWithoutAccentOpensAncestors() {
        assertEquals("acao", normalizeTorrentSearch(" Ação "))
        val result = buildTorrentTree(
            files, emptySet(), emptySet(), query = "acao"
        )
        assertEquals(1, result.matchedFiles)
        assertEquals(listOf("Filme", "acao.mkv"), result.rows.map { it.name })
        assertTrue(result.rows.first().expanded)
    }

    @Test
    fun filterDoneAndPending() {
        val done = buildTorrentTree(
            files, emptySet(), emptySet(), filter = TorrentFileFilter.DONE
        )
        assertEquals(2, done.matchedFiles)
        val pending = buildTorrentTree(
            files, emptySet(), emptySet(), filter = TorrentFileFilter.PENDING
        )
        assertEquals(2, pending.matchedFiles)
        assertTrue(pending.rows.none { it.name == "acao.mkv" })
    }

    @Test
    fun rowCapIsDeclared() {
        val many = (0 until 50).map {
            TorrentTreeFile(it, "pasta/arquivo-$it.bin", 10L, 0L)
        }
        val result = buildTorrentTree(
            many, emptySet(), setOf("pasta"), maxRows = 10
        )
        assertEquals(10, result.rows.size)
        assertEquals(51, result.totalRows)
    }

    @Test
    fun defaultExpansionScales() {
        assertEquals(
            setOf("Filme", "Extras"), defaultExpandedFolders(files)
        )
        val many = (0 until 500).map {
            TorrentTreeFile(it, "raiz/sub/arquivo-$it.bin", 10L, 0L)
        }
        assertEquals(setOf("raiz"), defaultExpandedFolders(many))
    }

    @Test
    fun activityAccumulatesOnlyActiveWithCap() {
        var state = updateTorrentActivity(null, "LIVE", 0L)
        state = updateTorrentActivity(state, "LIVE", 5_000L)
        assertEquals(5L, state.activeSeconds)
        assertEquals(0L, state.seedingSeconds)
        state = updateTorrentActivity(state, "SEEDING", 8_000L)
        state = updateTorrentActivity(state, "PAUSED", 20_000L)
        // Amostra longa é limitada a 10 s (poll suspenso não inventa).
        assertEquals(5L + 3L + 10L, state.activeSeconds)
        assertEquals(10L, state.seedingSeconds)
        state = updateTorrentActivity(state, "PAUSED", 30_000L)
        assertEquals(18L, state.activeSeconds)
    }

    @Test
    fun filterKeepsFolderAggregatesOverAllDescendants() {
        // Filme tem 1 concluído + 1 pendente; filtro DONE mostra só
        // o concluído, mas a pasta continua 2 arquivos/1100 bytes e
        // tri-state parcial com 1 de 2 selecionado.
        val result = buildTorrentTree(
            files, selection = setOf(0), expanded = emptySet(),
            filter = TorrentFileFilter.DONE
        )
        val filme = result.rows.first { it.path == "Filme" }
        assertEquals(2, filme.fileCount)
        assertEquals(1100L, filme.sizeBytes)
        assertEquals(1050L, filme.progressBytes)
        assertEquals(1, filme.selectedCount)
        assertEquals(TorrentCheckState.PARTIAL, filme.checkState)
        assertEquals(listOf(0, 1), filme.fileIndices.sorted())
        // Toggle sob filtro marca TODOS os descendentes.
        assertEquals(setOf(0, 1), toggleTorrentTreeRow(setOf(0), filme))
        assertTrue(result.filtering)
    }

    @Test
    fun searchKeepsFolderAggregatesOverAllDescendants() {
        val result = buildTorrentTree(
            files, selection = setOf(1), expanded = emptySet(),
            query = "acao"
        )
        val filme = result.rows.first { it.path == "Filme" }
        assertEquals(2, filme.fileCount)
        assertEquals(1100L, filme.sizeBytes)
        assertEquals(TorrentCheckState.PARTIAL, filme.checkState)
        assertEquals(setOf(0, 1), toggleTorrentTreeRow(setOf(1), filme))
    }

    @Test
    fun zeroByteFileIsComplete() {
        val zero = listOf(TorrentTreeFile(0, "pasta/vazio.txt", 0L, 0L))
        assertTrue(zero.single().isComplete)
        val done = buildTorrentTree(
            zero, setOf(0), setOf("pasta"),
            filter = TorrentFileFilter.DONE
        )
        assertEquals(1, done.matchedFiles)
        assertEquals(100f, done.rows.last().percent, 0.01f)
        val pending = buildTorrentTree(
            zero, setOf(0), setOf("pasta"),
            filter = TorrentFileFilter.PENDING
        )
        assertEquals(0, pending.matchedFiles)
    }

    @Test
    fun craftedDeepPathDoesNotOverflow() {
        val deep = (1..5000).joinToString("/") { "nivel$it" } + "/fim.bin"
        val result = buildTorrentTree(
            listOf(TorrentTreeFile(0, deep, 10L, 0L)),
            setOf(0), defaultExpandedFolders(
                listOf(TorrentTreeFile(0, deep, 10L, 0L))
            )
        )
        assertTrue(result.rows.size <= 34)
        assertEquals("fim.bin", result.rows.last().name)
    }

    @Test
    fun etaHasFloorAndCap() {
        assertEquals(-1L, torrentEtaSeconds(0L, 1000L))
        assertEquals(-1L, torrentEtaSeconds(1000L, 0L))
        assertEquals(1L, torrentEtaSeconds(1L, 1_000_000L))
        assertEquals(2L, torrentEtaSeconds(1500L, 1000L))
        assertEquals(
            365L * 24 * 3600,
            torrentEtaSeconds(Long.MAX_VALUE / 2, 1L)
        )
    }

    @Test
    fun piecesProportionAndTotal() {
        assertEquals(25, pieceCellsFilled(50L, 100L, 50))
        assertEquals(-1, pieceCellsFilled(-1L, 100L, 50))
        assertEquals(-1, pieceCellsFilled(10L, 0L, 50))
        // checked * 100 estourava: percentual satura sem overflow.
        assertEquals(100, piecePercent(Long.MAX_VALUE, Long.MAX_VALUE))
        assertEquals(50, piecePercent(Long.MAX_VALUE / 2, Long.MAX_VALUE))
        assertEquals(-1, piecePercent(-1L, 100L))
        assertEquals(-1, piecePercent(10L, 0L))
    }

    @Test
    fun etaDoesNotOverflow() {
        assertEquals(
            365L * 24 * 3600,
            torrentEtaSeconds(Long.MAX_VALUE, 1L)
        )
        assertEquals(1L, torrentEtaSeconds(Long.MAX_VALUE, Long.MAX_VALUE))
    }

    @Test
    fun openButtonFollowsCurrentProgressAndZeroByteRule() {
        // Arquivo que conclui com detalhe aberto: progresso atual
        // da linha libera o Abrir (sem mapa congelado).
        assertFalse(torrentFileCanOpen(1000L, 999L, selected = true))
        assertTrue(torrentFileCanOpen(1000L, 1000L, selected = true))
        // Completo e desmarcado depois: bytes já estão no aparelho.
        assertTrue(torrentFileCanOpen(1000L, 1000L, selected = false))
        // Zero-byte desmarcado nunca foi baixado: sem Abrir.
        assertFalse(torrentFileCanOpen(0L, 0L, selected = false))
        assertTrue(torrentFileCanOpen(0L, 0L, selected = true))
        assertFalse(torrentFileCanOpen(-1L, 0L, selected = true))
    }

    @Test
    fun peersKnownOnlyWithLiveStats() {
        // INITIALIZING sem stats.live: fetched -1 = desconhecido.
        assertFalse(torrentPeersKnown(-1L))
        assertTrue(torrentPeersKnown(0L))
        assertTrue(torrentPeersKnown(123L))
    }

    @Test
    fun trackersMessageDistinguishesUnknownEmptyAndPrivate() {
        assertEquals(
            TorrentTrackersMessage.LIST,
            torrentTrackersMessage(listOf("udp://t.exemplo.com"), 1)
        )
        assertEquals(
            TorrentTrackersMessage.UNKNOWN_PRIVATE,
            torrentTrackersMessage(null, 1)
        )
        assertEquals(
            TorrentTrackersMessage.UNKNOWN_PUBLIC,
            torrentTrackersMessage(null, 0)
        )
        assertEquals(
            TorrentTrackersMessage.UNKNOWN_NEUTRAL,
            torrentTrackersMessage(null, -1)
        )
        assertEquals(
            TorrentTrackersMessage.NONE_PRIVATE,
            torrentTrackersMessage(emptyList(), 1)
        )
        assertEquals(
            TorrentTrackersMessage.NONE_PUBLIC,
            torrentTrackersMessage(emptyList(), 0)
        )
        assertEquals(
            TorrentTrackersMessage.NONE_NEUTRAL,
            torrentTrackersMessage(emptyList(), -1)
        )
        // Declarado não exibível (IDN/teto): nunca "nenhum".
        assertEquals(
            TorrentTrackersMessage.HIDDEN_ONLY,
            torrentTrackersMessage(emptyList(), 1, trackersHidden = 1)
        )
        assertEquals(
            TorrentTrackersMessage.HIDDEN_ONLY,
            torrentTrackersMessage(emptyList(), 0, trackersHidden = 6)
        )
        // Lista com omitidos continua lista (nota à parte).
        assertEquals(
            TorrentTrackersMessage.LIST,
            torrentTrackersMessage(
                listOf("udp://t.exemplo.com"), 0, trackersHidden = 6
            )
        )
        // Legado/incompleto (hidden < 0) com vazio: desconhecido,
        // não vazio-verdade.
        assertEquals(
            TorrentTrackersMessage.UNKNOWN_PRIVATE,
            torrentTrackersMessage(emptyList(), 1, trackersHidden = -2)
        )
        assertEquals(
            TorrentTrackersMessage.UNKNOWN_NEUTRAL,
            torrentTrackersMessage(emptyList(), -1, trackersHidden = -2)
        )
    }

    @Test
    fun searchFoldsSharpSAndOStroke() {
        assertEquals("strasse", normalizeTorrentSearch("Straße"))
        assertEquals("oresund", normalizeTorrentSearch("Øresund"))
        val result = buildTorrentTree(
            listOf(
                TorrentTreeFile(0, "pasta/Straße.mkv", 10L, 0L),
                TorrentTreeFile(1, "pasta/Øresund.mkv", 10L, 0L)
            ),
            emptySet(), emptySet(), query = "strasse"
        )
        assertEquals(1, result.matchedFiles)
        assertEquals("Straße.mkv", result.rows.last().name)
    }

    @Test
    fun deepBranchesBeyondCapDoNotMerge() {
        val prefix = (1..31).joinToString("/") { "nivel$it" }
        val a = TorrentTreeFile(0, "$prefix/ramoA/x/fim-a.bin", 10L, 0L)
        val b = TorrentTreeFile(1, "$prefix/ramoB/y/fim-b.bin", 10L, 0L)
        val expanded = defaultExpandedFolders(listOf(a, b))
        val result = buildTorrentTree(
            listOf(a, b), setOf(0, 1), expanded
        )
        val names = result.rows.map { it.name }
        assertTrue("fim-a.bin" in names)
        assertTrue("fim-b.bin" in names)
        // Pastas sintéticas distintas por ramo.
        val synthetic = result.rows.filter {
            it.isFolder && it.name.startsWith("…/")
        }
        assertEquals(2, synthetic.size)
        assertTrue(synthetic[0].name != synthetic[1].name)
    }

    @Test
    fun syntheticFolderKeyNeverCollidesWithRealPath() {
        val prefix = (1..31).joinToString("/") { "nivel$it" }
        val deep = TorrentTreeFile(
            0, "$prefix/ramoA/x/fim-a.bin", 10L, 0L
        )
        // Pasta real crafted tentando imitar o prefixo da
        // sintética (NUL + "synthetic" no nome).
        val crafted = TorrentTreeFile(
            1, "\u0000synthetic\u0000…/ramoA/fim-b.bin", 10L, 0L
        )
        val expanded = defaultExpandedFolders(listOf(deep, crafted))
        val result = buildTorrentTree(
            listOf(deep, crafted), setOf(0, 1), expanded
        )
        val names = result.rows.map { it.name }
        assertTrue("fim-a.bin" in names)
        assertTrue("fim-b.bin" in names)
        // Chaves únicas (LazyColumn) e prefixo impossível só
        // na sintética; a real crafted vai marcada como real.
        val keys = result.rows.map { it.key }
        assertEquals(keys.size, keys.toSet().size)
        val synthetic = result.rows.single {
            it.isFolder && it.name.startsWith("…/")
        }
        assertTrue(synthetic.key.contains("/\u0000synthetic\u0000…/"))
        assertTrue(synthetic.path.contains("/\u0000synthetic\u0000…/"))
        val craftedFolder = result.rows.single {
            it.isFolder && it.name.startsWith("\u0000synthetic\u0000")
        }
        assertTrue(craftedFolder.key.startsWith("d:\u0000real\u0000"))
        // Caminho "real-looking" sem o prefixo não expande a
        // sintética: expansão dela só casa com a chave dela.
        val unencoded = synthetic.path.replace("\u0000synthetic\u0000", "")
        val closed = buildTorrentTree(
            listOf(deep), setOf(0),
            expanded.filter { it != synthetic.path }.toSet() +
                unencoded
        )
        assertTrue(closed.rows.none { it.name == "fim-a.bin" })
        // E expandir só a crafted não abre a sintética.
        val onlyCrafted = buildTorrentTree(
            listOf(deep, crafted), setOf(0, 1),
            expanded.filter { it != synthetic.path }.toSet()
        )
        assertTrue(onlyCrafted.rows.any { it.name == "fim-b.bin" })
        assertTrue(onlyCrafted.rows.none { it.name == "fim-a.bin" })
    }

    @Test
    fun rootOnlyTreePublishesOnFirstOpen() {
        // Regressão do spinner eterno: só arquivos na raiz =>
        // expansão padrão vazia. Prévia (showProgress=false) e
        // detalhe pausado usam a mesma árvore/decisão: o
        // resultado calculado é publicado já na primeira
        // abertura, sem esperar efeito que nunca religa.
        val rootOnly = listOf(
            TorrentTreeFile(0, "filme.mkv", 1000L, 0L),
            TorrentTreeFile(1, "legenda.srt", 100L, 0L)
        )
        assertEquals(emptySet<String>(), defaultExpandedFolders(rootOnly))
        assertEquals(
            TorrentTreePublish.PUBLISH,
            torrentTreePublishDecision(
                expandedInitialized = false,
                fileCount = rootOnly.size,
                expanded = emptySet(),
                defaultExpanded = defaultExpandedFolders(rootOnly)
            )
        )
        // E há linhas para publicar (não é lista vazia morta).
        val result = buildTorrentTree(
            rootOnly, setOf(0, 1), emptySet()
        )
        assertEquals(
            listOf("filme.mkv", "legenda.srt"),
            result.rows.map { it.name }
        )
        // Com pastas, primeira abertura publica E expande.
        assertEquals(
            TorrentTreePublish.PUBLISH_AND_EXPAND,
            torrentTreePublishDecision(
                expandedInitialized = false,
                fileCount = files.size,
                expanded = emptySet(),
                defaultExpanded = defaultExpandedFolders(files)
            )
        )
        // Já inicializado ou usuário já expandiu: só publica.
        assertEquals(
            TorrentTreePublish.PUBLISH,
            torrentTreePublishDecision(
                expandedInitialized = true,
                fileCount = files.size,
                expanded = emptySet(),
                defaultExpanded = defaultExpandedFolders(files)
            )
        )
        assertEquals(
            TorrentTreePublish.PUBLISH,
            torrentTreePublishDecision(
                expandedInitialized = false,
                fileCount = files.size,
                expanded = setOf("Filme"),
                defaultExpanded = defaultExpandedFolders(files)
            )
        )
    }

    @Test
    fun notificationPeersUnknownWhileInitializing() {
        // INITIALIZING sem stats.live: fetched -1 => "peers —".
        assertEquals("peers —", torrentNotificationPeers(0, -1L))
        assertEquals("3 peers", torrentNotificationPeers(3, 0L))
        assertEquals("0 peers", torrentNotificationPeers(0, 10L))
    }

    @Test
    fun pathPartsArePrecomputedOnce() {
        val file = TorrentTreeFile(0, "pasta/sub/arquivo.txt", 10L, 0L)
        assertEquals(
            listOf("pasta", "sub", "arquivo.txt"), file.pathParts
        )
        assertEquals("arquivo.txt", file.fileName)
        // Mesma instância reusada (não reparseia por acesso).
        assertTrue(file.pathParts === file.pathParts)
        val root = TorrentTreeFile(1, "solto.bin", 10L, 0L)
        assertEquals(listOf("solto.bin"), root.pathParts)
        assertEquals("solto.bin", root.fileName)
    }

    @Test
    fun aggregatesSaturateInsteadOfWrapping() {
        val huge = listOf(
            TorrentTreeFile(0, "pasta/a.bin", Long.MAX_VALUE, Long.MAX_VALUE),
            TorrentTreeFile(1, "pasta/b.bin", Long.MAX_VALUE, Long.MAX_VALUE)
        )
        val result = buildTorrentTree(huge, setOf(0, 1), setOf("pasta"))
        val folder = result.rows.first { it.isFolder }
        assertEquals(Long.MAX_VALUE, folder.sizeBytes)
        assertEquals(Long.MAX_VALUE, folder.progressBytes)
    }
}
