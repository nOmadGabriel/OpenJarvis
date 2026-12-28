package app.assistente

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject

/**
 * Descobre o endereço de uma música no Spotify, porque ele só toca sozinho quando recebe o endereço exato.
 * Um catálogo público acerta o nome e o artista; o ListenBrainz, que é aberto, dá o endereço.
 * Só o nome da música e do artista saem do celular.
 */
class TrackFinder(private val fetch: (address: String, body: String?) -> String = ::request) {
    data class Song(val title: String, val artist: String, val fame: Int = 0)

    data class Found(val song: Song, val id: String) {
        val address get() = "spotify:track:$id"
    }

    /** Demora: chame fora da thread principal. Nulo se não achou, com os passos em [note]. */
    fun find(order: Command.Play, note: (String) -> Unit = {}): Found? {
        val songs = CATALOGS.firstNotNullOfOrNull { catalog ->
            runCatching { pick(order, catalog.read(fetch(catalog.address + URLEncoder.encode(order.query, "UTF-8"), null))) }
                .onFailure { note("${catalog.name}: falhou (${it.javaClass.simpleName})") }
                .getOrNull()
                ?.also { note("${catalog.name}: ${it.firstOrNull()?.run { "$title, $artist" } ?: "nada parecido"}") }
                ?.takeIf { it.isNotEmpty() }
        }.orEmpty()
        // Sem catálogo, ainda dá para tentar com o que a pessoa disse.
        val asked = songs.ifEmpty {
            if (order.song != null && order.artist != null) listOf(Song(order.song, order.artist)) else return null
        }
        // O ListenBrainz às vezes demora no primeiro pedido e responde logo no segundo.
        val answer = runCatching { fetch(LISTENBRAINZ, question(asked)) }
            .recoverCatching { note("ListenBrainz: de novo (${it.javaClass.simpleName})"); fetch(LISTENBRAINZ, question(asked)) }
        return answer.mapCatching { match(asked, it) }
            .onFailure { note("ListenBrainz: falhou (${it.javaClass.simpleName})") }
            .getOrNull()
            .also { note("Endereço: ${it?.run { "$id (${song.title}, ${song.artist})" } ?: "não encontrado"}") }
    }

    companion object {
        private class Catalog(val name: String, val address: String, val read: (String) -> List<Song>)

        private const val LISTENBRAINZ = "https://labs.api.listenbrainz.org/spotify-id-from-metadata/json"
        private const val MANY = 8
        private val CATALOGS = listOf(
            Catalog("Deezer", "https://api.deezer.com/search?limit=15&q=", ::deezer),
            Catalog("iTunes", "https://itunes.apple.com/search?country=BR&media=music&entity=song&limit=15&term=", ::itunes),
        )
        private val small = setOf("a", "o", "as", "os", "e", "de", "da", "do", "das", "dos", "um", "uma", "the", "of", "no", "na")
        private val imitation = Regex("\\b(?:karaoke|cover|tribut\\w*|remix|instrumental|playback|sped up|slowed|version|versao)\\b")
        private val live = Regex("\\b(?:ao vivo|live|acustic[ao]|acoustic)\\b")
        private val extra = Regex("\\s*(?:[(\\[].*?[)\\]]|\\s-\\s.*)")

        fun deezer(body: String) = list(JSONObject(body).optJSONArray("data")) {
            Song(it.optString("title"), it.optJSONObject("artist")?.optString("name").orEmpty(), it.optInt("rank"))
        }

        fun itunes(body: String) = list(JSONObject(body).optJSONArray("results")) {
            Song(it.optString("trackName"), it.optString("artistName"))
        }.mapIndexed { i, song -> song.copy(fame = 700_000 - i * 40_000) }

        private fun list(items: JSONArray?, read: (JSONObject) -> Song) =
            (0 until (items?.length() ?: 0)).mapNotNull { items?.optJSONObject(it) }.map(read)
                .filter { it.title.isNotBlank() && it.artist.isNotBlank() }

        /** Só o que tem a ver com o pedido. O mais famoso vem primeiro, com vantagem para quem bate exatamente. */
        fun pick(order: Command.Play, songs: List<Song>): List<Song> {
            val query = words(order.query)
            fun covers(wanted: Set<String>, has: Set<String>, part: Double) = wanted.count(has::contains) >= wanted.size * part
            fun fits(song: Song): Boolean {
                val title = words(core(song.title))
                val artist = words(song.artist)
                return covers(query, words(song.title) + artist, 0.6) &&
                    // "Para dormir" não é "Para dormir contigo otra vez".
                    (covers(query, artist, 1.0) || covers(title, query, 0.6)) &&
                    (order.artist == null || covers(words(order.artist), artist, 0.5)) &&
                    (order.song == null || covers(words(order.song), title, 0.5))
            }
            fun weight(song: Song): Double {
                val title = words(core(song.title))
                val artist = words(song.artist)
                // O nome também pode ser de um artista pouco conhecido; a música ganha.
                val exact = if (query == title || query == title + artist) 4.0 else if (query == artist) 2.0 else 1.0
                val name = AppointmentParser.fold(song.title)
                val asked = AppointmentParser.fold(order.query)
                return song.fame.coerceAtLeast(1) * exact * when {
                    imitation.containsMatchIn(name) && !imitation.containsMatchIn(asked) -> 0.1
                    live.containsMatchIn(name) && !live.containsMatchIn(asked) -> 0.7
                    else -> 1.0
                }
            }
            return songs.filter(::fits).sortedByDescending(::weight)
                .distinctBy { AppointmentParser.fold("${it.title}|${it.artist}") }.take(MANY)
        }

        private fun core(title: String) = title.replace(extra, "").trim().ifEmpty { title }

        private fun words(text: String): Set<String> {
            val all = AppointmentParser.fold(text).split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
            return all.filter { it !in small }.ifEmpty { all }.toSet()
        }

        /** Cada música vai com o nome completo e, se tiver "(Remastered)" ou parecido, também sem isso. */
        private fun spellings(songs: List<Song>) = songs.flatMap { song ->
            listOf(song, song.copy(title = core(song.title))).distinct()
        }

        private fun question(songs: List<Song>) = JSONArray(
            spellings(songs).map {
                JSONObject().put("artist_name", it.artist).put("release_name", "").put("track_name", it.title)
            },
        ).toString()

        /** A primeira da ordem pedida que tem endereço; a resposta pode vir fora de ordem. */
        fun match(songs: List<Song>, body: String): Found? {
            val answers = JSONArray(body).let { all -> (0 until all.length()).mapNotNull(all::optJSONObject) }
            fun same(a: String, b: String) = AppointmentParser.fold(a) == AppointmentParser.fold(b)
            return spellings(songs).firstNotNullOfOrNull { song ->
                answers.filter { same(it.optString("track_name"), song.title) && same(it.optString("artist_name"), song.artist) }
                    .firstNotNullOfOrNull { it.optJSONArray("spotify_track_ids")?.optString(0)?.takeIf(ID::matches) }
                    ?.let { Found(song, it) }
            }
        }

        private val ID = Regex("[A-Za-z0-9]{22}")

        private fun request(address: String, body: String?): String {
            val connection = URL(address).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 4_000
                connection.readTimeout = 6_000
                connection.setRequestProperty("User-Agent", "AssistenteAndroid/1.0 (app de uso pessoal)")
                if (body != null) {
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.outputStream.use { it.write(body.toByteArray()) }
                }
                return connection.inputStream.use { it.readBytes().decodeToString() }
            } finally {
                connection.disconnect()
            }
        }
    }
}
