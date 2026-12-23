package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.BROWSER_MAX_FAVORITES
import com.deividpapps.fluxdl.data.BrowserFavorite
import com.deividpapps.fluxdl.data.FavoriteRestoreResult
import com.deividpapps.fluxdl.data.FavoriteWriteResult
import com.deividpapps.fluxdl.data.addFavorite
import com.deividpapps.fluxdl.data.browserFavorite
import com.deividpapps.fluxdl.data.decodeBrowserFavorites
import com.deividpapps.fluxdl.data.favoriteUndo
import com.deividpapps.fluxdl.data.favoriteUndoActive
import com.deividpapps.fluxdl.data.favoriteUndoRemainingMs
import com.deividpapps.fluxdl.data.encodeBrowserFavorites
import com.deividpapps.fluxdl.data.favoriteUrlFromInput
import com.deividpapps.fluxdl.data.isFavoriteUrl
import com.deividpapps.fluxdl.data.removeFavorite
import com.deividpapps.fluxdl.data.restoreFavorite
import com.deividpapps.fluxdl.data.restoreFavoriteOutcome
import com.deividpapps.fluxdl.data.sanitizeFavoriteName
import com.deividpapps.fluxdl.data.sanitizeFavorites
import com.deividpapps.fluxdl.data.updateFavorite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserFavoritesTest {

    @Test
    fun urlFromInputNormalizesHostAndStripsSecrets() {
        assertEquals(
            "https://example.com/pagina",
            favoriteUrlFromInput("example.com/pagina")
        )
        assertEquals(
            "http://localhost:8080/x",
            favoriteUrlFromInput("localhost:8080/x")
        )
        // Token, userinfo e fragmento nunca entram no favorito.
        assertEquals(
            "https://example.com/pagina?id=7",
            favoriteUrlFromInput(
                "https://user:senha@example.com/pagina?id=7&token=abc#topo"
            )
        )
    }

    @Test
    fun urlFromInputRejectsSearchAndBadSchemes() {
        assertNull(favoriteUrlFromInput("palavra solta"))
        assertNull(favoriteUrlFromInput("busca"))
        assertNull(favoriteUrlFromInput("javascript:alert(1)"))
        assertNull(favoriteUrlFromInput("file:///etc/passwd"))
        assertNull(favoriteUrlFromInput("  "))
        assertNull(favoriteUrlFromInput("https://"))
    }

    @Test
    fun addDedupesBySanitizedUrlAndCaps() {
        val first = browserFavorite("Exemplo", "example.com", 1L)!!
        val (one, result1) = addFavorite(emptyList(), first)
        assertEquals(FavoriteWriteResult.OK, result1)
        // Mesmo endereço com token/fragmento é o mesmo favorito.
        val same = browserFavorite(
            "Outro nome", "https://example.com/?token=xyz#fim", 2L
        )!!
        val (stillOne, result2) = addFavorite(one, same)
        assertEquals(FavoriteWriteResult.ALREADY_EXISTS, result2)
        assertEquals(1, stillOne.size)
        assertEquals("Exemplo", stillOne[0].name)

        val full = (1..BROWSER_MAX_FAVORITES).map {
            BrowserFavorite("Site $it", "https://site$it.example.com/", it.toLong())
        }
        val (capped, result3) = addFavorite(
            full, browserFavorite("Novo", "novo.example.com", 9L)!!
        )
        assertEquals(FavoriteWriteResult.LIMIT_REACHED, result3)
        assertEquals(BROWSER_MAX_FAVORITES, capped.size)
    }

    @Test
    fun addPutsNewestFirst() {
        val a = browserFavorite("A", "a.example.com", 1L)!!
        val b = browserFavorite("B", "b.example.com", 2L)!!
        val (list, _) = addFavorite(addFavorite(emptyList(), a).first, b)
        assertEquals(listOf("B", "A"), list.map { it.name })
    }

    @Test
    fun editKeepsOrderAndRejectsDuplicate() {
        val list = listOf(
            browserFavorite("A", "a.example.com", 1L)!!,
            browserFavorite("B", "b.example.com", 2L)!!
        )
        val (edited, ok) = updateFavorite(
            list, "https://a.example.com/", "A novo", "a.example.com/pagina"
        )
        assertEquals(FavoriteWriteResult.OK, ok)
        assertEquals("A novo", edited[0].name)
        assertEquals("https://a.example.com/pagina", edited[0].url)
        assertEquals("B", edited[1].name)

        val (_, duplicate) = updateFavorite(
            list, "https://a.example.com/", "A", "b.example.com"
        )
        assertEquals(FavoriteWriteResult.ALREADY_EXISTS, duplicate)

        val (_, invalid) = updateFavorite(
            list, "https://a.example.com/", "A", "não é endereço"
        )
        assertEquals(FavoriteWriteResult.INVALID_URL, invalid)

        val (_, missing) = updateFavorite(
            list, "https://nada.example.com/", "X", "x.example.com"
        )
        assertEquals(FavoriteWriteResult.NOT_FOUND, missing)
    }

    @Test
    fun removeAndUndoRestoreAtIndex() {
        val list = listOf(
            browserFavorite("A", "a.example.com", 1L)!!,
            browserFavorite("B", "b.example.com", 2L)!!,
            browserFavorite("C", "c.example.com", 3L)!!
        )
        val (without, removed, index) = removeFavorite(
            list, "https://b.example.com/"
        )
        assertEquals(listOf("A", "C"), without.map { it.name })
        assertEquals("B", removed?.name)
        assertEquals(1, index)
        val restored = restoreFavorite(without, removed!!, index)
        assertEquals(listOf("A", "B", "C"), restored.map { it.name })
        // Desfazer duas vezes não duplica.
        assertEquals(restored, restoreFavorite(restored, removed, index))
    }

    @Test
    fun nameSanitizedAndFallbackToHost() {
        val favorite = browserFavorite(
            "  Veja https://example.com/?token=segredo  agora ",
            "example.com",
            1L
        )!!
        assertFalse(favorite.name.contains("segredo"))
        assertEquals(
            "example.com",
            browserFavorite("", "example.com", 1L)!!.name
        )
    }

    @Test
    fun encodeDecodeRoundTripSanitizes() {
        val list = listOf(
            BrowserFavorite("Com\ttab\ne quebra", "https://a.example.com/?q=1", 5L),
            BrowserFavorite("B", "https://b.example.com/", 6L)
        )
        val decoded = decodeBrowserFavorites(encodeBrowserFavorites(list))
        assertEquals(2, decoded.size)
        assertEquals("https://a.example.com/?q=1", decoded[0].url)
        assertEquals(5L, decoded[0].createdAtMs)
        assertFalse(decoded[0].name.contains("\t"))
        // Linha adulterada com token é purgada na leitura.
        val dirty = "https%3A%2F%2Fexample.com%2F%3Ftoken%3Dabc\tNome\t1"
        val cleaned = decodeBrowserFavorites(dirty)
        assertEquals("https://example.com/", cleaned[0].url)
        assertEquals(emptyList<BrowserFavorite>(), decodeBrowserFavorites(""))
        assertEquals(emptyList<BrowserFavorite>(), decodeBrowserFavorites("lixo"))
    }

    @Test
    fun sanitizeDedupesAndCaps() {
        val many = (1..BROWSER_MAX_FAVORITES + 20).map {
            BrowserFavorite("S$it", "https://s$it.example.com/", 0L)
        } + BrowserFavorite("dup", "https://s1.example.com/?token=x", 0L)
        val clean = sanitizeFavorites(many)
        assertEquals(BROWSER_MAX_FAVORITES, clean.size)
        assertTrue(isFavoriteUrl(clean, "https://s1.example.com/?token=outro"))
        assertFalse(isFavoriteUrl(clean, "https://nada.example.com/"))
    }

    @Test
    fun userinfoWithoutSchemeNeverBecomesSearchFavorite() {
        // O vazamento original: sem esquema, "user:senha@host" caía
        // no fallback de busca e a senha era persistida. Agora é
        // recusado inteiro — nunca vira busca, nunca guarda senha.
        assertNull(favoriteUrlFromInput("user:senha@example.com"))
        assertNull(favoriteUrlFromInput("user:senha@example.com/pagina"))
        assertNull(favoriteUrlFromInput("user@example.com"))
        assertNull(browserFavorite("X", "user:senha@example.com", 1L))
        // Com esquema, userinfo é removido (não persiste).
        assertEquals(
            "https://example.com/",
            favoriteUrlFromInput("https://user:senha@example.com/")
        )
        // Nome também não guarda userinfo solto.
        val named = browserFavorite(
            "user:senha@example.com", "example.com", 1L
        )!!
        assertFalse(named.name.contains("senha"))
    }

    @Test
    fun canonicalDedupeCasePortTrailingDotAndSlash() {
        assertEquals(
            "https://example.com/",
            favoriteUrlFromInput("EXAMPLE.COM.")
        )
        assertEquals(
            "https://example.com/",
            favoriteUrlFromInput("https://Example.Com:443")
        )
        assertEquals(
            "http://example.com/",
            favoriteUrlFromInput("http://example.com:80/")
        )
        assertEquals(
            "https://example.com:8443/",
            favoriteUrlFromInput("example.com:8443")
        )
        val (one, _) = addFavorite(
            emptyList(), browserFavorite("A", "example.com", 1L)!!
        )
        val (_, duplicate) = addFavorite(
            one,
            browserFavorite("B", "https://EXAMPLE.com.:443/", 2L)!!
        )
        assertEquals(FavoriteWriteResult.ALREADY_EXISTS, duplicate)
        assertTrue(isFavoriteUrl(one, "https://EXAMPLE.COM:443"))
        // Editar/remover por URL equivalente encontra o favorito.
        val (edited, editResult) = updateFavorite(
            one, "https://EXAMPLE.com:443", "A2", "example.com"
        )
        assertEquals(FavoriteWriteResult.OK, editResult)
        assertEquals("A2", edited[0].name)
        val (_, removed, _) = removeFavorite(
            one, "EXAMPLE.com."
        )
        assertEquals("A", removed?.name)
    }

    @Test
    fun idnHostBecomesPunycode() {
        assertEquals(
            "https://xn--exmple-cua.com/",
            favoriteUrlFromInput("exämple.com")
        )
        assertEquals(
            favoriteUrlFromInput("exämple.com"),
            favoriteUrlFromInput("https://EXÄMPLE.com:443/")
        )
        assertEquals(
            "https://xn--exmple-cua.com/",
            favoriteUrlFromInput("xn--exmple-cua.com")
        )
    }

    @Test
    fun invalidHostAndPortRejected() {
        assertNull(favoriteUrlFromInput("example.com:99999"))
        assertNull(favoriteUrlFromInput("example.com:65536"))
        assertNull(favoriteUrlFromInput("example.com:0"))
        assertNull(favoriteUrlFromInput("example.com:abc"))
        assertNull(favoriteUrlFromInput("example.com:"))
        assertNull(favoriteUrlFromInput("https://example.com:99999/"))
        assertNull(favoriteUrlFromInput("example..com"))
        assertNull(favoriteUrlFromInput("-example.com"))
        assertNull(favoriteUrlFromInput("example-.com"))
        assertNull(favoriteUrlFromInput("%65xample.com"))
        assertNull(favoriteUrlFromInput("999.1.1.1"))
        assertNull(favoriteUrlFromInput("01.2.3.4"))
        assertNull(favoriteUrlFromInput("example.123"))
        assertNull(favoriteUrlFromInput("data:text/html,oi"))
        assertNull(favoriteUrlFromInput("mailto:a@example.com"))
        assertNull(favoriteUrlFromInput("https:example.com"))
        assertNull(favoriteUrlFromInput("::1"))
        assertEquals(
            "http://[::1]:8080/x",
            favoriteUrlFromInput("http://[::1]:8080/x")
        )
        assertEquals(
            "https://[::1]:8080/x",
            favoriteUrlFromInput("[::1]:8080/x")
        )
        assertEquals(
            "https://192.168.0.1/admin",
            favoriteUrlFromInput("192.168.0.1/admin")
        )
    }

    @Test
    fun matrixParamStrippedButPathTokenIsDeclaredLimit() {
        assertEquals(
            "https://example.com/app;v=2/pagina",
            favoriteUrlFromInput(
                "https://example.com/app;jsessionid=abc;v=2/pagina"
            )
        )
        // Limite declarado na UI: segredo no caminho não é
        // detectável sem quebrar o endereço; fica como salvo.
        assertEquals(
            "https://example.com/token/abc/pagina",
            favoriteUrlFromInput("https://example.com/token/abc/pagina")
        )
    }

    @Test
    fun undoWindowPureLogic() {
        val favorite = browserFavorite("A", "a.example.com", 1L)!!
        val undo = favoriteUndo(favorite to 2, nowMs = 1_000L)
        assertTrue(favoriteUndoActive(undo, 1_000L))
        assertTrue(favoriteUndoActive(undo, 10_999L))
        assertFalse(favoriteUndoActive(undo, 11_000L))
        assertFalse(favoriteUndoActive(null, 1_000L))
        assertEquals(9_000L, favoriteUndoRemainingMs(undo, 2_000L))
        assertEquals(0L, favoriteUndoRemainingMs(undo, 99_000L))
    }

    @Test
    fun decodeHostileManyLinesIsCapped() {
        val valid = encodeBrowserFavorites(
            listOf(browserFavorite("A", "a.example.com", 1L)!!)
        )
        val hostile = valid + "\n" + "lixo\t".repeat(50_000)
        assertEquals(1, decodeBrowserFavorites(hostile).size)
    }

    @Test
    fun backslashInAuthorityRefusedNotTurnedIntoOtherHost() {
        // Navegador trata "\\" como "/" em http/https: ler do
        // nosso jeito viraria evil.com. Recusa, não chuta host.
        assertNull(
            favoriteUrlFromInput("https://example.com\\@evil.com")
        )
        assertNull(favoriteUrlFromInput("example.com\\@evil.com"))
        assertNull(
            favoriteUrlFromInput("https://user:senha\\@evil.com/")
        )
        // Barra normal continua valendo.
        assertEquals(
            "https://example.com/pagina",
            favoriteUrlFromInput("https://example.com/pagina")
        )
    }

    @Test
    fun intranetSingleLabelNeedsExplicitPort() {
        // Sem ponto + porta = intranet (http sem esquema).
        assertEquals(
            "http://nas:5000/",
            favoriteUrlFromInput("nas:5000")
        )
        assertEquals(
            "http://servidor:8080/pagina",
            favoriteUrlFromInput("servidor:8080/pagina")
        )
        assertEquals(
            "https://nas:5000/",
            favoriteUrlFromInput("https://nas:5000/")
        )
        // Esquema explícito também é intranet (porta padrão some
        // na forma canônica e a página casa de volta).
        assertEquals(
            "http://nas/",
            favoriteUrlFromInput("nas:80")
        )
        assertEquals(
            "http://nas/",
            favoriteUrlFromInput("http://nas/")
        )
        // Sem porta continua palavra de busca; só dígitos é IP
        // pela metade; porta inválida não salva.
        assertNull(favoriteUrlFromInput("nas"))
        assertNull(favoriteUrlFromInput("nas/pagina"))
        assertNull(favoriteUrlFromInput("1234:8080"))
        assertNull(favoriteUrlFromInput("nas:99999"))
    }

    @Test
    fun nameUserinfoWithSlashAndSpaceInPasswordStripped() {
        // Senha com "/" e espaço não vaza pedaço no nome.
        assertEquals(
            "example.com",
            sanitizeFavoriteName(
                "user:a/b c@example.com", "https://example.com/"
            )
        )
        assertEquals(
            "example.com/pagina",
            sanitizeFavoriteName(
                "user:minha senha secreta@example.com/pagina",
                "https://example.com/"
            )
        )
        assertEquals(
            "Nota: veja example.com agora",
            sanitizeFavoriteName(
                "Nota: veja user:senha/com espaco@example.com agora",
                "https://example.com/"
            )
        )
        val named = browserFavorite(
            "https://user:minha senha@example.com/",
            "example.com",
            1L
        )!!
        assertFalse(named.name.contains("minha"))
        assertFalse(named.name.contains("senha"))
        // Host de intranet sem ponto também é userinfo.
        assertEquals(
            "nas",
            sanitizeFavoriteName(
                "user:senha@nas", "http://nas:5000/"
            )
        )
        // Sem userinfo, texto fica (e-mail e hora não são senha).
        assertEquals(
            "contato user@example.com",
            sanitizeFavoriteName(
                "contato user@example.com", "https://example.com/"
            )
        )
        assertEquals(
            "12:30 reuniao@example.com",
            sanitizeFavoriteName(
                "12:30 reuniao@example.com", "https://example.com/"
            )
        )
    }

    @Test
    fun namePasswordWithAtSignDoesNotLeakFragment() {
        // Senha com '@': o separador é o ÚLTIMO '@' com host
        // válido depois — "p@ss@" não pode virar "ss@example.com".
        assertEquals(
            "example.com",
            sanitizeFavoriteName(
                "user:p@ss@example.com", "https://example.com/"
            )
        )
        assertEquals(
            "example.com",
            sanitizeFavoriteName(
                "user:p@ss@word@example.com", "https://example.com/"
            )
        )
        // '@' na senha junto com espaço, antes e depois dele.
        assertEquals(
            "example.com",
            sanitizeFavoriteName(
                "user:minha p@ss@example.com", "https://example.com/"
            )
        )
        assertEquals(
            "example.com",
            sanitizeFavoriteName(
                "user:p@ss secreta@example.com",
                "https://example.com/"
            )
        )
        // Texto antes/depois preservado; caminho depois do host fica.
        assertEquals(
            "Nota: veja example.com agora",
            sanitizeFavoriteName(
                "Nota: veja user:p@ss@example.com agora",
                "https://example.com/"
            )
        )
        assertEquals(
            "example.com/pagina",
            sanitizeFavoriteName(
                "user:p@ss@example.com/pagina", "https://example.com/"
            )
        )
        // Host de intranet sem ponto também é o último separador.
        assertEquals(
            "nas",
            sanitizeFavoriteName(
                "user:p@ss@nas", "http://nas:5000/"
            )
        )
        // Favorito inteiro: nenhum fragmento da senha no nome.
        val named = browserFavorite(
            "user:p@ss@example.com", "example.com", 1L
        )!!
        assertEquals("example.com", named.name)
        assertFalse(named.name.contains("ss"))
        // Dois userinfos no nome: cada um sai na sua vez, o
        // segundo não é engolido como fragmento do primeiro.
        assertEquals(
            "host1.com host2.com",
            sanitizeFavoriteName(
                "user:a@host1.com user:b@host2.com",
                "https://example.com/"
            )
        )
        // Fragmento de rótulo único + várias palavras continua
        // senha até o último '@': parar no meio vazava pedaço.
        assertEquals(
            "example.com",
            sanitizeFavoriteName(
                "user:p@ss secreta demais aqui@example.com",
                "https://example.com/"
            )
        )
        // Texto longo depois de host com ponto é outro trecho
        // do nome: e-mail seguinte fica.
        assertEquals(
            "example.com e depois contato@site.com",
            sanitizeFavoriteName(
                "user:senha@example.com e depois contato@site.com",
                "https://example.com/"
            )
        )
        // Caminho depois do host encerra a ocorrência: e-mail
        // seguinte é texto, não fragmento de senha.
        assertEquals(
            "example.com/pagina contato@site.com",
            sanitizeFavoriteName(
                "user:senha@example.com/pagina contato@site.com",
                "https://example.com/"
            )
        )
    }

    @Test
    fun restoreOutcomeDeclaresLimitAndDuplicate() {
        val full = (1..BROWSER_MAX_FAVORITES).map {
            BrowserFavorite(
                "Site $it", "https://site$it.example.com/", it.toLong()
            )
        }
        val removed = browserFavorite("Fora", "fora.example.com", 1L)!!
        val (stillFull, limit) =
            restoreFavoriteOutcome(full, removed, 0)
        assertEquals(FavoriteRestoreResult.LIMIT_REACHED, limit)
        assertEquals(BROWSER_MAX_FAVORITES, stillFull.size)

        val one = listOf(
            browserFavorite("A", "a.example.com", 1L)!!
        )
        assertEquals(
            FavoriteRestoreResult.ALREADY_EXISTS,
            restoreFavoriteOutcome(one, one[0], 0).second
        )
        val (restored, ok) = restoreFavoriteOutcome(
            one, browserFavorite("B", "b.example.com", 2L)!!, 1
        )
        assertEquals(FavoriteRestoreResult.RESTORED, ok)
        assertEquals(listOf("A", "B"), restored.map { it.name })
    }

    @Test
    fun isFavoriteUrlComparesCanonicalDirectly() {
        // Lista da camada de dados já é canônica: só a página é
        // canonicalizada (1x), favorito não é recanonicalizado.
        val favorites = listOf(
            BrowserFavorite("A", "https://example.com/", 1L)
        )
        assertTrue(isFavoriteUrl(favorites, "https://EXAMPLE.com:443"))
        assertTrue(
            isFavoriteUrl(favorites, "https://example.com/?token=x")
        )
        assertFalse(isFavoriteUrl(favorites, "https://outro.com/"))
        // Entrada fora do contrato (não canônica) não casa: quem
        // guarda favorito é decode/sanitize, sempre canônico.
        assertFalse(
            isFavoriteUrl(
                listOf(
                    BrowserFavorite(
                        "A", "https://EXAMPLE.com:443/", 1L
                    )
                ),
                "https://example.com/"
            )
        )
    }

    @Test
    fun undoIdentityDistinguishesSecondRemoval() {
        val favorite = browserFavorite("A", "a.example.com", 1L)!!
        val first = favoriteUndo(favorite to 0, nowMs = 1_000L, id = 10L)
        val second = favoriteUndo(favorite to 0, nowMs = 1_000L, id = 11L)
        assertEquals(first.expiresAtMs, second.expiresAtMs)
        assertTrue(first.id != second.id)
    }
}
