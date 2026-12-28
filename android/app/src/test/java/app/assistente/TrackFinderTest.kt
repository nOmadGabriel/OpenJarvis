package app.assistente

import app.assistente.TrackFinder.Song
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun `junta o catalogo com o endereco`() {
        val found = TrackFinder { address, body ->
            if (body == null) {
                assertTrue(address, "q=Tempo+Perdido" in address)
                """{"data":[{"title":"Tempo Perdido (Remasterizado)","artist":{"name":"Legião Urbana"},"rank":9}]}"""
            } else {
                """[{"artist_name":"Legião Urbana","track_name":"Tempo Perdido","spotify_track_ids":["$id"]}]"""
            }
        }.find(Command.Play("Tempo Perdido"))
        assertEquals("spotify:track:$id", found?.address)
    }

    @Test
    fun `sem catalogo usa o que foi dito e sem rede nao inventa`() {
        val order = Command.Play("Tempo Perdido Legião Urbana", "Tempo Perdido", "Legião Urbana")
        val answer = """[{"artist_name":"Legião Urbana","track_name":"Tempo Perdido","spotify_track_ids":["$id"]}]"""
        assertEquals(id, TrackFinder { _, body -> if (body == null) throw IOException() else answer }.find(order)?.id)
        var tries = 0
        assertEquals(id, TrackFinder { _, body -> if (body == null || tries++ == 0) throw IOException() else answer }.find(order)?.id)
        assertNull(TrackFinder { _, _ -> throw IOException() }.find(order))
        assertNull(TrackFinder { _, body -> if (body == null) """{"data":[]}""" else answer }.find(Command.Play("Tempo Perdido")))
        assertNull(TrackFinder { _, body -> if (body == null) throw IOException() else answer.replace(id, "x&y") }.find(order))
    }
}
