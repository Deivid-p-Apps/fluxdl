package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.AppSettings
import com.deividpapps.fluxdl.data.BACKUP_MAX_CHARS
import com.deividpapps.fluxdl.data.BackupDecodeResult
import com.deividpapps.fluxdl.data.BackupError
import com.deividpapps.fluxdl.data.BrowserFavorite
import com.deividpapps.fluxdl.data.BackupFilterList
import com.deividpapps.fluxdl.data.BackupSettingValue
import com.deividpapps.fluxdl.data.BackupSettings
import com.deividpapps.fluxdl.data.FilterListInfo
import com.deividpapps.fluxdl.data.FluxBackup
import com.deividpapps.fluxdl.data.applyBackupSettings
import com.deividpapps.fluxdl.data.backupPreview
import com.deividpapps.fluxdl.data.backupPreviewFavoriteSummary
import com.deividpapps.fluxdl.data.decodeBackup
import com.deividpapps.fluxdl.data.decodeBrowserFavorites
import com.deividpapps.fluxdl.data.encodeBackup
import com.deividpapps.fluxdl.data.encodeBackupForExport
import com.deividpapps.fluxdl.data.encodeBrowserFavorites
import com.deividpapps.fluxdl.data.fluxBackupFromState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupTest {

    private fun sampleSettings() = AppSettings(
        themeMode = "DARK",
        accent = "AZUL",
        wifiOnly = true,
        maxConcurrent = 5,
        proxy = "http://usuario:senha-secreta@proxy.example.com:8080",
        browserHistory = "historico",
        browserTabs = "guias",
        safTreeUri = "content://pasta",
        pinnedIds = setOf("http:1"),
        ignoredClipboardHashes = listOf("a".repeat(64))
    )

    private fun sampleBackup() = fluxBackupFromState(
        settings = sampleSettings(),
        favorites = listOf(
            BrowserFavorite("Exemplo", "https://example.com/", 10L)
        ),
        adBlockEnabled = false,
        adBlockBuiltinEnabled = true,
        filterLists = listOf(
            FilterListInfo(
                id = "x",
                name = "EasyList",
                url = "https://lists.example.com/easylist.txt?token=abc",
                enabled = true
            )
        ),
        exportedAtMs = 123L
    )

    @Test
    fun encodeDecodeRoundTrip() {
        val encoded = encodeBackup(sampleBackup())
        val result = decodeBackup(encoded)
        val backup = (result as BackupDecodeResult.Success).backup
        assertEquals(123L, backup.exportedAtMs)
        assertEquals("DARK", backup.settings.themeMode)
        assertEquals("AZUL", backup.settings.accent)
        assertTrue(backup.settings.wifiOnly)
        assertEquals(5, backup.settings.maxConcurrent)
        assertEquals(1, backup.favorites.size)
        assertEquals("Exemplo", backup.favorites[0].name)
        assertFalse(backup.adBlockEnabled)
        assertTrue(backup.adBlockBuiltinEnabled)
        assertEquals(1, backup.filterLists.size)
        // Token da URL da lista não viaja.
        assertEquals(
            "https://lists.example.com/easylist.txt",
            backup.filterLists[0].url
        )
    }

    @Test
    fun exportNeverContainsSecrets() {
        val encoded = encodeBackup(sampleBackup())
        assertFalse(encoded.contains("senha-secreta"))
        assertFalse(encoded.contains("proxy"))
        assertFalse(encoded.contains("historico"))
        assertFalse(encoded.contains("content://pasta"))
        assertFalse(encoded.contains("a".repeat(64)))
    }

    @Test
    fun importIgnoresSensitiveFieldsInTamperedFile() {
        val tampered = """
            {
              "app": "fluxdl", "kind": "backup", "version": 1,
              "exportedAtMs": 5,
              "settings": {"themeMode": "LIGHT",
                           "proxy": "http://u:p@evil.example.com",
                           "cookie": "sessao=abc"},
              "browserHistory": "roubado",
              "favorites": [{"name": "Ok", "url": "https://ok.example.com/?token=x"}],
              "adBlock": {"enabled": true, "builtinEnabled": true,
                          "lists": []}
            }
        """.trimIndent()
        val backup = (decodeBackup(tampered)
            as BackupDecodeResult.Success).backup
        assertEquals("LIGHT", backup.settings.themeMode)
        assertEquals("https://ok.example.com/", backup.favorites[0].url)
        val applied = applyBackupSettings(sampleSettings(), backup)
        // Proxy atual fica; o do arquivo nunca é aplicado.
        assertEquals(sampleSettings().proxy, applied.proxy)
        assertEquals("historico", applied.browserHistory)
    }

    @Test
    fun applyPreservesExcludedFieldsAndReplacesFavorites() {
        val current = sampleSettings().copy(
            browserFavorites = encodeBrowserFavorites(
                listOf(BrowserFavorite("Velho", "https://velho.example.com/", 1L))
            )
        )
        val applied = applyBackupSettings(current, sampleBackup())
        assertEquals(current.proxy, applied.proxy)
        assertEquals(current.browserHistory, applied.browserHistory)
        assertEquals(current.browserTabs, applied.browserTabs)
        assertEquals(current.safTreeUri, applied.safTreeUri)
        assertEquals(current.pinnedIds, applied.pinnedIds)
        assertEquals(
            current.ignoredClipboardHashes, applied.ignoredClipboardHashes
        )
        val favorites = decodeBrowserFavorites(applied.browserFavorites)
        assertEquals(listOf("Exemplo"), favorites.map { it.name })
        assertEquals("DARK", applied.themeMode)
    }

    @Test
    fun applyCapChangeClearsSeedExemptions() {
        val exempt = setOf("1:" + "a".repeat(40))
        val current = sampleSettings().copy(
            torrentSeedRatioCapX100 = 100,
            torrentSeedExemptKeys = exempt
        )
        // Backup com teto diferente: isenção morre (teto restaurado
        // vale pra todos, como ao mudar nas Configurações).
        val changed = applyBackupSettings(
            current,
            FluxBackup(
                settings = BackupSettings(torrentSeedRatioCapX100 = 200)
            )
        )
        assertEquals(200, changed.torrentSeedRatioCapX100)
        assertTrue(changed.torrentSeedExemptKeys.isEmpty())
        // Mesmo teto: isenção fica.
        val same = applyBackupSettings(
            current,
            FluxBackup(
                settings = BackupSettings(torrentSeedRatioCapX100 = 100)
            )
        )
        assertEquals(exempt, same.torrentSeedExemptKeys)
    }

    @Test
    fun validationRejectsWrongFileVersionAndBrokenJson() {
        fun errorOf(text: String) =
            (decodeBackup(text) as BackupDecodeResult.Failure).error
        assertEquals(BackupError.NOT_BACKUP, errorOf("{}"))
        assertEquals(
            BackupError.NOT_BACKUP,
            errorOf("""{"app":"outro","kind":"backup","version":1,"exportedAtMs":0,"settings":{},"favorites":[],"adBlock":{"lists":[]}}""")
        )
        assertEquals(
            BackupError.UNSUPPORTED_VERSION,
            errorOf("""{"app":"fluxdl","kind":"backup","version":99,"exportedAtMs":0,"settings":{},"favorites":[],"adBlock":{"lists":[]}}""")
        )
        assertEquals(BackupError.MALFORMED, errorOf("{quebrado"))
        assertEquals(
            BackupError.MALFORMED,
            errorOf("""{"app":"fluxdl","kind":"backup","version":1}""")
        )
        assertEquals(
            BackupError.MALFORMED,
            errorOf(
                """{"app":"fluxdl","kind":"backup","version":1,""" +
                    """"exportedAtMs":0,"settings":{"maxConcurrent":"cinco"},""" +
                    """"favorites":[],"adBlock":{"lists":[]}}"""
            )
        )
        assertEquals(
            BackupError.TOO_LARGE,
            errorOf("x".repeat(BACKUP_MAX_CHARS + 1))
        )
        // Profundidade hostil não estoura a pilha.
        val deep = "[".repeat(500) + "]".repeat(500)
        assertEquals(BackupError.MALFORMED, errorOf(deep))
    }

    @Test
    fun decodeClampsRangesAndDropsOverCapItems() {
        val favorites = (1..130).joinToString(",") {
            """{"name":"S$it","url":"https://s$it.example.com/"}"""
        }
        val text = """
            {"app":"fluxdl","kind":"backup","version":1,"exportedAtMs":0,
             "settings":{"maxConcurrent":999,"globalSpeedBps":-5,
                         "themeMode":"ROXO-NEON"},
             "favorites":[$favorites],
             "adBlock":{"enabled":true,"builtinEnabled":true,"lists":[]}}
        """.trimIndent()
        val backup = (decodeBackup(text)
            as BackupDecodeResult.Success).backup
        assertEquals(8, backup.settings.maxConcurrent)
        assertEquals(0L, backup.settings.globalSpeedBps)
        assertEquals("SYSTEM", backup.settings.themeMode)
        assertEquals(100, backup.favorites.size)
        assertEquals(30, backup.droppedFavorites)
    }

    @Test
    fun previewShowsWhatChanges() {
        val current = AppSettings(themeMode = "LIGHT")
        val currentFavorites = listOf(
            BrowserFavorite("Fica", "https://example.com/", 1L),
            BrowserFavorite("Sai", "https://sai.example.com/", 2L)
        )
        val installed = listOf(
            FilterListInfo(
                id = "a", name = "EasyList",
                url = "https://lists.example.com/easylist.txt",
                enabled = false
            )
        )
        val preview = backupPreview(
            current = current,
            currentFavorites = currentFavorites,
            adBlockEnabled = true,
            adBlockBuiltinEnabled = true,
            currentFilterLists = installed,
            backup = sampleBackup()
        )
        assertTrue("themeMode" in preview.settingsChangedKeys)
        assertFalse("browserFavorites" in preview.settingsChangedKeys)
        assertEquals(2, preview.favoritesCurrent)
        assertEquals(1, preview.favoritesBackup)
        assertEquals(0, preview.favoritesAdded.size)
        assertEquals(1, preview.favoritesRemoved.size)
        assertEquals("Sai", preview.favoritesRemoved[0].name)
        assertTrue(preview.adBlockTogglesChanged)
        // Direção dos toggles: bloqueador desliga, embutida não muda.
        assertEquals(false, preview.adBlockEnabledChange)
        assertEquals(null, preview.adBlockBuiltinEnabledChange)
        // Direção da configuração: tema claro -> escuro.
        val themeChange = preview.settingsChanges
            .first { it.key == "themeMode" }
        assertEquals(
            BackupSettingValue.Text("LIGHT"), themeChange.current
        )
        assertEquals(
            BackupSettingValue.Text("DARK"), themeChange.backup
        )
        assertEquals(0, preview.filterListsToInstall.size)
        assertEquals(1, preview.filterListsAlreadyInstalled)
        assertEquals(1, preview.filterListsEnabledChanges.size)
        assertEquals(
            "EasyList",
            preview.filterListsEnabledChanges[0].list.name
        )
        assertEquals(
            false, preview.filterListsEnabledChanges[0].currentEnabled
        )
        assertEquals(
            true, preview.filterListsEnabledChanges[0].list.enabled
        )
        assertTrue(preview.hasAnyChange)
    }

    @Test
    fun previewCountsHttpAndOverLimitLists() {
        val installed = (1..19).map {
            FilterListInfo(
                id = "$it", name = "L$it",
                url = "https://l$it.example.com/lista.txt"
            )
        }
        val backup = fluxBackupFromState(
            settings = AppSettings(),
            favorites = emptyList(),
            adBlockEnabled = true,
            adBlockBuiltinEnabled = true,
            filterLists = listOf(
                FilterListInfo(
                    id = "h", name = "Http",
                    url = "http://lists.example.com/http.txt"
                ),
                FilterListInfo(
                    id = "s", name = "Https",
                    url = "https://lists.example.com/https.txt"
                ),
                FilterListInfo(
                    id = "s2", name = "Https2",
                    url = "https://lists.example.com/https2.txt"
                )
            ),
            exportedAtMs = 0L
        )
        val preview = backupPreview(
            current = AppSettings(),
            currentFavorites = emptyList(),
            adBlockEnabled = true,
            adBlockBuiltinEnabled = true,
            currentFilterLists = installed,
            backup = backup
        )
        // 19 instaladas + teto 20 = 1 vaga: ela é da HTTPS (HTTP
        // não ocupa vaga nem entra nas instaláveis), a outra HTTPS
        // fica fora do teto e a HTTP é pendência manual nomeada.
        assertEquals(1, preview.filterListsToInstall.size)
        assertEquals(
            "https://lists.example.com/https.txt",
            preview.filterListsToInstall[0].url
        )
        assertEquals("Https", preview.filterListsToInstall[0].name)
        assertEquals(1, preview.filterListsSkippedOverLimit.size)
        assertEquals(
            "Https2", preview.filterListsSkippedOverLimit[0].name
        )
        assertEquals(1, preview.filterListsHttpPending.size)
        assertEquals("Http", preview.filterListsHttpPending[0].name)
        assertEquals(
            "http://lists.example.com/http.txt",
            preview.filterListsHttpPending[0].url
        )
    }

    @Test
    fun jsonEscapesRoundTrip() {
        val backup = fluxBackupFromState(
            settings = AppSettings(),
            favorites = listOf(
                BrowserFavorite(
                    "Aspas \"e\" barra \\ çãõ 😀",
                    "https://example.com/busca?q=a+b",
                    7L
                )
            ),
            adBlockEnabled = true,
            adBlockBuiltinEnabled = true,
            filterLists = emptyList(),
            exportedAtMs = 0L
        )
        val decoded = (decodeBackup(encodeBackup(backup))
            as BackupDecodeResult.Success).backup
        assertEquals(backup.favorites, decoded.favorites)
    }

    @Test
    fun strictDecodeRejectsMissingSectionWrongTypeAndGiantNumber() {
        fun errorOf(text: String) =
            (decodeBackup(text) as BackupDecodeResult.Failure).error
        val head = """{"app":"fluxdl","kind":"backup","version":1,""" +
            """"exportedAtMs":0,"settings":{},"""
        val tail = """"favorites":[],"adBlock":{"enabled":true,""" +
            """"builtinEnabled":true,"lists":[]}}"""
        // Seção ausente = danificado.
        assertEquals(BackupError.MALFORMED, errorOf(head + "}"))
        assertEquals(
            BackupError.MALFORMED,
            errorOf(head + """"favorites":[]}""")
        )
        assertEquals(
            BackupError.MALFORMED,
            errorOf(head + """"favorites":[],"adBlock":{}}""")
        )
        assertEquals(
            BackupError.MALFORMED,
            errorOf(
                """{"app":"fluxdl","kind":"backup","version":1,""" +
                    """"settings":{},"favorites":[],"adBlock":{"lists":[]}}"""
            )
        )
        // Versão não inteira.
        assertEquals(
            BackupError.MALFORMED,
            errorOf(
                """{"app":"fluxdl","kind":"backup","version":1.0,""" +
                    """"exportedAtMs":0,"settings":{},"favorites":[],"adBlock":{"lists":[]}}"""
            )
        )
        assertEquals(
            BackupError.MALFORMED,
            errorOf(
                """{"app":"fluxdl","kind":"backup","version":"1",""" +
                    """"exportedAtMs":0,"settings":{},"favorites":[],"adBlock":{"lists":[]}}"""
            )
        )
        // Tipo errado em campo conhecido (inclusive null e 3.0).
        assertEquals(
            BackupError.MALFORMED,
            errorOf(
                """{"app":"fluxdl","kind":"backup","version":1,"exportedAtMs":0,""" +
                    """"settings":{"wifiOnly":"sim"},"favorites":[],"adBlock":{"lists":[]}}"""
            )
        )
        assertEquals(
            BackupError.MALFORMED,
            errorOf(
                """{"app":"fluxdl","kind":"backup","version":1,"exportedAtMs":0,""" +
                    """"settings":{"wifiOnly":null},"favorites":[],"adBlock":{"lists":[]}}"""
            )
        )
        assertEquals(
            BackupError.MALFORMED,
            errorOf(
                """{"app":"fluxdl","kind":"backup","version":1,"exportedAtMs":0,""" +
                    """"settings":{"maxConcurrent":3.0},"favorites":[],"adBlock":{"lists":[]}}"""
            )
        )
        assertEquals(
            BackupError.MALFORMED,
            errorOf(
                head + """"favorites":[{"name":7,"url":"https://a.example.com/"}],""" +
                    """"adBlock":{"lists":[]}}"""
            )
        )
        assertEquals(
            BackupError.MALFORMED,
            errorOf(
                head + """"favorites":[{"name":"A","url":"https://a.example.com/","createdAtMs":"ontem"}],""" +
                    """"adBlock":{"lists":[]}}"""
            )
        )
        assertEquals(
            BackupError.MALFORMED,
            errorOf(
                head + """"favorites":[],"adBlock":{"enabled":"sim","lists":[]}}"""
            )
        )
        // Número gigante / não finito / chave duplicada.
        assertEquals(
            BackupError.MALFORMED,
            errorOf(
                """{"app":"fluxdl","kind":"backup","version":1,"exportedAtMs":0,""" +
                    """"settings":{"globalSpeedBps":99999999999999999999},"favorites":[],"adBlock":{"lists":[]}}"""
            )
        )
        assertEquals(
            BackupError.MALFORMED,
            errorOf(
                """{"app":"fluxdl","kind":"backup","version":1,"exportedAtMs":0,""" +
                    """"settings":{"globalSpeedBps":1e999},"favorites":[],"adBlock":{"lists":[]}}"""
            )
        )
        assertEquals(
            BackupError.MALFORMED,
            errorOf(
                """{"app":"fluxdl","app":"fluxdl","kind":"backup","version":1,""" +
                    """"exportedAtMs":0,"settings":{},"favorites":[],"adBlock":{"lists":[]}}"""
            )
        )
        // Schema completo válido passa.
        assertTrue(decodeBackup(head + tail) is BackupDecodeResult.Success)
    }

    @Test
    fun encodeBackupSanitizesInsideTheFunction() {
        val dirty = FluxBackup(
            exportedAtMs = -5L,
            settings = BackupSettings(
                themeMode = "ROXO-NEON", maxConcurrent = 999
            ),
            favorites = listOf(
                BrowserFavorite(
                    "user:senha@example.com",
                    "https://user:senha@example.com/?token=abc",
                    1L
                )
            ),
            filterLists = listOf(
                BackupFilterList(
                    "user:senha@lists.example.com",
                    "https://lists.example.com/l.txt?token=abc",
                    true
                )
            )
        )
        val encoded = encodeBackup(dirty)
        assertFalse(encoded.contains("senha"))
        assertFalse(encoded.contains("token=abc"))
        val decoded = (decodeBackup(encoded)
            as BackupDecodeResult.Success).backup
        assertEquals(0L, decoded.exportedAtMs)
        assertEquals("SYSTEM", decoded.settings.themeMode)
        assertEquals(8, decoded.settings.maxConcurrent)
        assertEquals("https://example.com/", decoded.favorites[0].url)
        assertEquals(
            "https://lists.example.com/l.txt",
            decoded.filterLists[0].url
        )
    }

    @Test
    fun previewRenameAndOrderAreChanges() {
        val current = listOf(
            BrowserFavorite("A", "https://a.example.com/", 1L),
            BrowserFavorite("B", "https://b.example.com/", 2L)
        )
        fun previewOf(favorites: List<BrowserFavorite>) = backupPreview(
            current = AppSettings(),
            currentFavorites = current,
            adBlockEnabled = true,
            adBlockBuiltinEnabled = true,
            currentFilterLists = emptyList(),
            backup = FluxBackup(favorites = favorites)
        )
        val renamed = previewOf(
            listOf(
                BrowserFavorite("A novo", "https://a.example.com/", 1L),
                BrowserFavorite("B", "https://b.example.com/", 2L)
            )
        )
        assertEquals(1, renamed.favoritesRenamed.size)
        assertEquals("A", renamed.favoritesRenamed[0].currentName)
        assertEquals("A novo", renamed.favoritesRenamed[0].backupName)
        assertTrue(renamed.hasAnyChange)

        val reordered = previewOf(current.reversed())
        assertTrue(reordered.favoritesOrderChanged)
        assertTrue(reordered.hasAnyChange)

        val identical = previewOf(current)
        assertFalse(identical.hasAnyChange)
        assertTrue(identical.settingsChanges.isEmpty())
    }

    @Test
    fun previewHttpDoesNotConsumeSlotAndCanonicalListMatches() {
        val installed = (1..19).map {
            FilterListInfo(
                id = "$it", name = "L$it",
                url = "https://l$it.example.com/lista.txt"
            )
        } + FilterListInfo(
            id = "same", name = "Mesma",
            url = "https://EXAMPLE.com:443/lista.txt?token=velho"
        )
        // 20 instaladas = teto cheio; usa 19 + a mesma = 20, então
        // tira uma pra sobrar exatamente 1 vaga.
        val backup = FluxBackup(
            filterLists = listOf(
                BackupFilterList(
                    "Http", "http://lists.example.com/http.txt", true
                ),
                BackupFilterList(
                    "Https", "https://lists.example.com/https.txt", true
                ),
                BackupFilterList(
                    "Mesma", "https://example.com/lista.txt", true
                )
            )
        )
        val preview = backupPreview(
            current = AppSettings(),
            currentFavorites = emptyList(),
            adBlockEnabled = true,
            adBlockBuiltinEnabled = true,
            currentFilterLists = installed.drop(1),
            backup = backup
        )
        // A mesma lista (caixa/porta/token diferentes) casa como
        // instalada; a vaga única vai pra HTTPS, HTTP é pendência.
        assertEquals(1, preview.filterListsAlreadyInstalled)
        assertEquals(1, preview.filterListsToInstall.size)
        assertEquals("Https", preview.filterListsToInstall[0].name)
        assertEquals(1, preview.filterListsHttpPending.size)
        assertEquals(0, preview.filterListsSkippedOverLimit.size)
    }

    @Test
    fun decodeHostileManyFavoritesCountsDroppedWithoutValidatingAll() {
        val favorites = (1..10_000).joinToString(",") {
            """{"name":"S$it","url":"https://s$it.example.com/"}"""
        }
        val text = """{"app":"fluxdl","kind":"backup","version":1,""" +
            """"exportedAtMs":0,"settings":{},"favorites":[$favorites],""" +
            """"adBlock":{"lists":[]}}"""
        val backup = (decodeBackup(text)
            as BackupDecodeResult.Success).backup
        assertEquals(100, backup.favorites.size)
        assertEquals(9_900, backup.droppedFavorites)
    }

    @Test
    fun exportRefusesJsonThatWouldNotImportBack() {
        // Extremo: 100 favoritos com URL perto do teto e aspas no
        // caminho (escape JSON dobra cada uma) estouram o teto de
        // caracteres da importação, mesmo cada item válido sozinho.
        val favorites = (1..100).map { i ->
            BrowserFavorite(
                "Site $i",
                "https://site$i.example.com/" + "\"".repeat(3500),
                i.toLong()
            )
        }
        val backup = FluxBackup(favorites = favorites)
        assertTrue(encodeBackup(backup).length > BACKUP_MAX_CHARS)
        assertEquals(
            BackupError.TOO_LARGE,
            (decodeBackup(encodeBackup(backup))
                as BackupDecodeResult.Failure).error
        )
        // Exportação recusa em vez de gravar arquivo morto.
        assertNull(encodeBackupForExport(backup))

        // Tamanho normal exporta e volta (roundtrip de verdade).
        val exported = encodeBackupForExport(sampleBackup())!!
        assertTrue(exported.length <= BACKUP_MAX_CHARS)
        assertTrue(
            decodeBackup(exported) is BackupDecodeResult.Success
        )
    }

    @Test
    fun decodeAcceptsUtf8Bom() {
        val encoded = encodeBackup(sampleBackup())
        val withBom = decodeBackup("\uFEFF" + encoded)
        assertTrue(withBom is BackupDecodeResult.Success)
        // BOM no meio continua dano.
        assertTrue(
            decodeBackup("{\uFEFF}") is BackupDecodeResult.Failure
        )
    }

    @Test
    fun previewFavoriteSummaryHasDomainPathNoToken() {
        assertEquals(
            "example.com/conta/pedidos",
            backupPreviewFavoriteSummary(
                "https://user:senha@example.com/conta/pedidos" +
                    "?token=segredo#topo"
            )
        )
        assertEquals(
            "example.com",
            backupPreviewFavoriteSummary(
                "https://example.com/?token=segredo"
            )
        )
        val long = backupPreviewFavoriteSummary(
            "https://example.com/" + "a".repeat(200) +
                "?token=segredo"
        )
        assertFalse(long.contains("segredo"))
        assertTrue(long.length < 60)
    }

    @Test
    fun previewDeclaresRenamedInstalledList() {
        val installed = listOf(
            FilterListInfo(
                id = "a", name = "Nome atual",
                url = "https://lists.example.com/lista.txt",
                enabled = true
            )
        )
        val preview = backupPreview(
            current = AppSettings(),
            currentFavorites = emptyList(),
            adBlockEnabled = true,
            adBlockBuiltinEnabled = true,
            currentFilterLists = installed,
            backup = FluxBackup(
                filterLists = listOf(
                    BackupFilterList(
                        "Nome do backup",
                        "https://lists.example.com/lista.txt",
                        true
                    )
                )
            )
        )
        assertEquals(1, preview.filterListsRenamed.size)
        assertEquals(
            "Nome atual", preview.filterListsRenamed[0].currentName
        )
        assertEquals(
            "Nome do backup", preview.filterListsRenamed[0].list.name
        )
        // Renomear é mudança de verdade, não "igual ao atual".
        assertTrue(preview.hasAnyChange)
        assertEquals(0, preview.filterListsToInstall.size)
    }
}
