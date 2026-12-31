package app.assistente

import app.assistente.TrackFinder.Song
import java.io.File
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class TrackFinderTest {
    private val id = "0pK7xotcYmRlwnJQUTwi17"

    private fun first(said: String, vararg songs: Song) =
        TrackFinder.pick(CommandParser.parse(said) as Command.Play, songs.toList()).firstOrNull()?.artist

    @Test
    fun `prefere a gravacao que a pessoa quis`() {
        val cover = Song("Flowers (De \"Miley Cyrus\")", "Ayu Brazil", 97_322)
        assertEquals("Miley Cyrus", first("toca Flowers da Miley Cyrus", cover, Song("Flowers", "Miley Cyrus", 931_827)))
        val telo = Song("Ai Se Eu Te Pego (Ao Vivo)", "Michel Teló", 763_060)
        assertEquals("Michel Teló", first("toca Ai Se Eu Te Pego", Song("Ai Se Eu Te Pego", "Caiaffa", 322_725), telo))
        assertEquals("Marcos & Belutti", first("toca Tonelada", Song("Quero Ver Quem Vai Pagar", "Tonelada", 500_000), Song("Tonelada", "Marcos & Belutti", 400_000)))
        assertEquals("Queen", first("toca Bohemian Rhapsody", Song("Bohemian Rhapsody (Karaoke)", "Banda", 900_000), Song("Bohemian Rhapsody", "Queen", 800_000)))
    }

    @Test
    fun `aceita esse no lugar de este e nome sem acento`() {
        val song = Song("Que Pais É Este", "Legiao Urbana", 624_033)
        assertEquals("Legiao Urbana", first("toque a música Que País é esse, da banda legião urbana no Spotify", song))
        assertEquals("Legiao Urbana", first("toca Legião Urbana", song))
    }

    @Test
    fun `recusa o que so tem um pedaco do pedido`() {
        assertNull(first("toca música para dormir", Song("Para Dormir Contigo Otra Vez", "Villa Carino", 273_029), Song("Para Dormir a un Elefante", "Cantajuego", 300_000)))
        assertNull(first("toca minha playlist de treino", Song("Treino", "Alguém", 500_000)))
        assertNull(first("toca Yellow da banda Coldplay", Song("Yellow", "Outra Banda", 500_000)))
    }

    @Test
    fun `confere se tocou a musica pedida`() {
        assertTrue(TrackFinder.sameTitle("Samurai - Ao Vivo, Djavan", "Samurai"))
        assertTrue(TrackFinder.sameTitle("Que País É Este, Legião Urbana", "Que País É Esse"))
        assertFalse(TrackFinder.sameTitle("Eu Te Devoro, Djavan", "Samurai"))
    }

    @Test
    fun `musica com o nome do artista e o artista`() {
        val found = TrackFinder { address, body ->
            when {
                body != null -> """[{"artist_name":"Charlie Brown Jr.","track_name":"Zóio de Lula","spotify_track_ids":["$id"]}]"""
                "/top" in address -> """{"data":[{"title":"Zóio de Lula","artist":{"name":"Charlie Brown Jr."},"rank":9}]}"""
                "/artist" in address -> """{"data":[{"id":7,"name":"Charlie Brown Jr.","nb_fan":2000000}]}"""
                else -> """{"data":[{"title":"Charlie Brown Jr.","artist":{"name":"Charlie Brown Jr."},"rank":9}]}"""
            }
        }.find(Command.Play("Charlie Brown Jr", song = "Charlie Brown Jr"))
        assertEquals("Zóio de Lula", found.found?.song?.title)
        assertEquals("Charlie Brown Jr.", found.order.artist)
    }

    @Test
    fun `junta o catalogo com o endereco`() {
        val found = TrackFinder { address, body ->
            if (body == null) {
                if ("/artist" in address) """{"data":[]}""" else """{"data":[{"title":"Tempo Perdido (Remasterizado)","artist":{"name":"Legião Urbana"},"rank":9}]}"""
            } else {
                """[{"artist_name":"Legião Urbana","track_name":"Tempo Perdido","spotify_track_ids":["$id"]}]"""
            }
        }.find(Command.Play("Tempo Perdido")).found
        assertEquals("spotify:track:$id", found?.address)
    }

    @Test
    fun `sem catalogo usa o que foi dito e sem rede nao inventa`() {
        val order = Command.Play("Tempo Perdido Legião Urbana", "Tempo Perdido", "Legião Urbana")
        val answer = """[{"artist_name":"Legião Urbana","track_name":"Tempo Perdido","spotify_track_ids":["$id"]}]"""
        assertEquals(id, TrackFinder { _, body -> if (body == null) throw IOException() else answer }.find(order).found?.id)
        var tries = 0
        assertEquals(id, TrackFinder { _, body -> if (body == null || tries++ == 0) throw IOException() else answer }.find(order).found?.id)
        assertNull(TrackFinder { _, _ -> throw IOException() }.find(order).found)
        assertNull(TrackFinder { _, body -> if (body == null) """{"data":[]}""" else answer }.find(Command.Play("Tempo Perdido")).found)
        assertNull(TrackFinder { _, body -> if (body == null) throw IOException() else answer.replace(id, "x&y") }.find(order).found)
    }

    private val file = File.createTempFile("musicas", ".tsv").apply { delete() }
    private val memory = MusicMemory(file).apply { clear() }

    @After
    fun apaga() = memory.clear()

    /** Catálogo de mentira: Santi é desconhecido, Sant é famoso, e só "Coragem" tem endereço. */
    private fun rap(address: String, body: String?) = when {
        body != null -> """[{"artist_name":"Sant","track_name":"Coragem","spotify_track_ids":["$id"]}]"""
        address.endsWith("search/artist?limit=15&q=Santi") -> """{"data":[{"id":1,"name":"Santi","nb_fan":513},{"id":2,"name":"Santigold","nb_fan":95420}]}"""
        address.endsWith("search/artist?limit=15&q=Sant") -> """{"data":[{"id":3,"name":"Sant","nb_fan":200041}]}"""
        "/artist/3/top" in address -> """{"data":[{"title":"Outra","artist":{"name":"Sant"}},{"title":"Coragem","artist":{"name":"Sant"}}]}"""
        else -> """{"data":[]}"""
    }

    @Test
    fun `resposta repetida e vazia nao esconde a que tem endereco`() {
        val body = """[{"artist_name":"Queen","track_name":"Bohemian Rhapsody","spotify_track_ids":["$id"]},
            {"artist_name":"Queen","track_name":"Bohemian rhapsody","spotify_track_ids":[]}]"""
        assertEquals(listOf(id), TrackFinder.match(listOf(Song("Bohemian Rhapsody", "Queen")), body).map { it.id })
    }

    @Test
    fun `Santi vira Sant`() {
        val answer = TrackFinder(fetch = ::rap).find(Command.Play("Santi"))
        assertEquals("Coragem", answer.found?.song?.title)
        assertEquals("Sant", answer.order.query)
        assertEquals("Sant", TrackFinder(fetch = ::rap).find(Command.Play("Ssanti"), listOf(Command.Play("Sant"))).order.query)
        assertEquals(listOf("Sant"), TrackFinder.variants("Santi"))
        assertEquals(emptyList<String>(), TrackFinder.variants("Djavan") + TrackFinder.variants("Bia"))
    }

    @Test
    fun `aprende a musica que a pessoa tocou depois do pedido`() {
        val none = TrackFinder(memory) { _, _ -> throw IOException() }
        val other = "7MnT7msJZg3XBAS0OTfGrB"
        memory.wait(listOf("Puxa o Lança"), now = 0)
        memory.heard(id, "Puxa o Lança", "Veigh, Outro", now = 5_000)
        memory.heard(other, "Novo Balanço", "Veigh", now = 9_000)
        assertEquals(id, none.find(Command.Play("puxa o lança")).found?.id)
        assertEquals(id, none.find(Command.Play("Puxa o Lança Veigh", "Puxa o Lança", "Veigh")).found?.id)
        assertEquals(other, none.find(Command.Play("novo balanço")).found?.id)
        assertNull(none.find(Command.Play("Balanço")).found)
        assertEquals(2, memory.size())
    }

    @Test
    fun `pedido de artista aprendido toca as musicas dele`() {
        memory.wait(listOf("Santi"), now = 0)
        memory.heard(id, "Coragem", "Sant", now = 5_000)
        memory.heard("7MnT7msJZg3XBAS0OTfGrB", "Outra", "Sant", now = 9_000)
        val none = TrackFinder(memory) { _, _ -> throw IOException() }
        assertEquals(setOf("Coragem", "Outra"), (1..40).map { none.find(Command.Play("Santi")).found?.song?.title }.toSet())
    }

    @Test
    fun `a escolha so vale por pouco tempo e codigo estranho nao entra`() {
        memory.wait(listOf("rock"), now = 0)
        memory.heard(id, "Coragem", "Sant", now = 200_000)
        assertNull(memory.chosen("rock"))
        memory.heard("spotify:ad:x", "Anúncio", "Marca")
        assertEquals(1, memory.size())
        assertEquals(id, MusicMemory.id("spotify:track:$id"))
        assertNull(MusicMemory.id("spotify:episode:$id"))
    }
}
