package app.assistente

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.abs
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject

/**
 * Descobre o endereço de uma música no Spotify, porque ele só toca sozinho quando recebe o endereço exato.
 * Primeiro olha as músicas que já tocaram neste celular. Depois, um catálogo público acerta o nome e o artista,
 * e o ListenBrainz, que é aberto, dá o endereço de parte delas.
 * Só o nome da música e do artista saem do celular.
 */
class TrackFinder(
    private val memory: MusicMemory? = null,
    private val random: Random = Random.Default,
    private val fetch: (address: String, body: String?) -> String = ::request,
) {
    data class Song(val title: String, val artist: String, val fame: Int = 0)

    data class Found(val song: Song, val id: String) {
        val address get() = "spotify:track:$id"
    }

    /** [order] é o pedido como o catálogo o entendeu, para a busca no Spotify quando não há endereço. */
    class Answer(val found: Found?, val order: Command.Play)

    private class Artist(val id: Long, val name: String, val fans: Int)

    /** Demora: chame fora da thread principal. [others] são outras formas de entender a mesma fala. */
    fun find(order: Command.Play, others: List<Command.Play> = emptyList(), note: (String) -> Unit = {}): Answer {
        memory?.chosen(order.query)?.let { track ->
            if (resembles(order.query, track.title)) return Answer(known(track, "Escolhida antes", note), order)
            // A pessoa pediu um artista e tocou em uma música dele.
            note("Pedido conhecido: ${track.artist}")
            byArtist(track.artist, null, note)?.let { return Answer(it, order) }
        }
        remembered(order)?.let { return Answer(known(it, "Já tocou aqui", note), order) }
        if (order.song == null) {
            val songs = songs(order, note)
            val fame = songs.filter { same(core(it.title), order.query) }.maxOfOrNull { it.fame } ?: 0
            artist(order, others, fame, note)?.let { artist ->
                note("Artista: ${artist.name}, ${artist.fans} fãs")
                return Answer(byArtist(artist.name, artist.id, note), Command.Play(artist.name, artist = artist.name))
            }
            return song(order, songs, others, note)
        }
        val songs = songs(order, note)
        // "A música Charlie Brown Jr" costuma ser o cantor, não a faixa com o nome dele.
        if (order.artist == null && songs.firstOrNull().let { it == null || same(core(it.title), it.artist) }) {
            artist(Command.Play(order.query, artist = order.query), emptyList(), 0, note)?.let { artist ->
                note("Artista: ${artist.name}, ${artist.fans} fãs")
                byArtist(artist.name, artist.id, note)?.let { return Answer(it, Command.Play(artist.name, artist = artist.name)) }
            }
        }
        return song(order, songs, others, note)
    }

    private fun song(order: Command.Play, songs: List<Song>, others: List<Command.Play>, note: (String) -> Unit): Answer {
        if (songs.isNotEmpty()) {
            // Outro artista só serve se for quase tão conhecido quanto o mais provável; senão, é uma regravação qualquer.
            val fair = songs.filter { order.artist != null || same(it.artist, songs[0].artist) || it.fame >= songs[0].fame * 0.3 }
            return Answer(address(fair, note), order)
        }
        for (other in (others + variants(order.query).map { Command.Play(it) }).distinct().take(3)) {
            remembered(other)?.let { return Answer(known(it, "Já tocou aqui", note), other) }
            val again = songs(other, note)
            if (again.isNotEmpty()) return Answer(address(again, note), other)
        }
        // Sem catálogo, ainda dá para tentar com o que a pessoa disse.
        val said = if (order.song != null && order.artist != null) address(listOf(Song(order.song, order.artist)), note) else null
        return Answer(said, order)
    }

    private fun songs(order: Command.Play, note: (String) -> Unit): List<Song> = CATALOGS.firstNotNullOfOrNull { catalog ->
        runCatching { pick(order, catalog.read(fetch(catalog.address + encode(order.query), null))) }
            .onFailure { note("${catalog.name}: falhou (${it.javaClass.simpleName})") }
            .getOrNull()
            ?.also { note("${catalog.name}: ${it.firstOrNull()?.run { "$title, $artist" } ?: "nada parecido"}") }
            ?.takeIf { it.isNotEmpty() }
    }.orEmpty()

    /** O artista com exatamente este nome, se for mais conhecido que uma música de mesmo nome, com [fame]. */
    private fun artist(order: Command.Play, others: List<Command.Play>, fame: Int, note: (String) -> Unit): Artist? {
        fun best(name: String) = runCatching { artists(fetch(ARTISTS + encode(name), null)) }
            .onFailure { note("Artistas: falhou (${it.javaClass.simpleName})") }.getOrDefault(emptyList())
            .filter { same(it.name, name) }.maxByOrNull { it.fans }
        val said = best(order.query)
        if (said != null && said.fans >= KNOWN && said.fans > fame) return said
        if (fame > KNOWN && order.artist == null) return null
        // Um nome curto costuma ganhar uma vogal na transcrição: "Sant" vira "Santi".
        return (others.filter { it.song == null }.map { it.query } + variants(order.query)).distinct().filter { !same(it, order.query) }.take(4)
            .mapNotNull(::best).maxByOrNull { it.fans }?.takeIf { it.fans >= KNOWN && it.fans > (said?.fans ?: 0) * 20L }
            ?: said?.takeIf { order.artist != null || fame == 0 }
    }

    /** Uma música do artista, entre as que têm endereço; varia a cada pedido. */
    private fun byArtist(name: String, id: Long?, note: (String) -> Unit): Found? {
        val heard = memory?.tracks().orEmpty().filter { track -> track.artist.split(",", ";").any { same(it, name) } }
            .sortedByDescending { it.plays }.take(SOME).map { Found(Song(it.title, it.artist), it.id) }
        val top = if (id == null || heard.size >= SOME) emptyList() else {
            runCatching {
                val songs = deezer(fetch("https://api.deezer.com/artist/$id/top?limit=50", null)).filter { same(it.artist, name) }
                addresses(songs.take(FIRST)).ifEmpty { addresses(songs.drop(FIRST)) }
            }
                .onFailure { note("Mais tocadas: falhou (${it.javaClass.simpleName})") }.getOrDefault(emptyList())
        }
        note("Do artista: ${heard.size} já ouvidas, ${top.size} com endereço")
        return (heard + top).distinctBy { it.id }.take(SOME).randomOrNull(random)?.also { note("Endereço: ${it.id} (${it.song.title}, ${it.song.artist})") }
    }

    private fun remembered(order: Command.Play): MusicMemory.Track? = memory?.tracks().orEmpty().filter { track ->
        if (order.song != null && order.artist != null) same(core(track.title), order.song) && resembles(order.artist, track.artist)
        else if (order.artist != null) false
        else same(core(track.title), order.query) || words(order.query) == words(core(track.title)) + words(track.artist)
    }.maxByOrNull { it.plays }

    private fun known(track: MusicMemory.Track, why: String, note: (String) -> Unit): Found {
        note("$why: ${track.title}, ${track.artist}")
        return Found(Song(track.title, track.artist), track.id)
    }

    private fun address(songs: List<Song>, note: (String) -> Unit): Found? = runCatching { addresses(songs).firstOrNull() }
        .onFailure { note("ListenBrainz: falhou (${it.javaClass.simpleName})") }.getOrNull()
        .also { note("Endereço: ${it?.run { "$id (${song.title}, ${song.artist})" } ?: "não encontrado"}") }

    private fun addresses(songs: List<Song>): List<Found> {
        if (songs.isEmpty()) return emptyList()
        // O ListenBrainz às vezes derruba a ligação ou demora. Quem já esperou muito não espera de novo.
        val began = System.nanoTime()
        val body = runCatching { fetch(LISTENBRAINZ, question(songs)) }.recoverCatching {
            if (System.nanoTime() - began > 5e9) throw it
            fetch(LISTENBRAINZ, question(songs))
        }.getOrThrow()
        return match(songs, body)
    }

    companion object {
        private class Catalog(val name: String, val address: String, val read: (String) -> List<Song>)

        private const val LISTENBRAINZ = "https://labs.api.listenbrainz.org/spotify-id-from-metadata/json"
        private const val ARTISTS = "https://api.deezer.com/search/artist?limit=15&q="
        private const val MANY = 8
        private const val SOME = 8
        private const val FIRST = 15
        private const val KNOWN = 10_000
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

        private fun artists(body: String) = JSONObject(body).optJSONArray("data").let { all ->
            (0 until (all?.length() ?: 0)).mapNotNull { all?.optJSONObject(it) }.map { Artist(it.optLong("id"), it.optString("name"), it.optInt("nb_fan")) }
        }

        private fun encode(text: String) = URLEncoder.encode(text, "UTF-8")

        private fun plain(text: String) = AppointmentParser.fold(text).replace(" & ", " e ").replace(Regex("[^a-z0-9]"), "")

        private fun same(a: String, b: String) = plain(a).let { it.isNotEmpty() && it == plain(b) }

        /** "Santi" pode ser "Sant", e "Veighe" pode ser "Veigh". */
        fun variants(name: String): List<String> = listOfNotNull(
            name.dropLast(1).takeIf { name.length >= 4 && name.last().lowercaseChar() in "iey" && it.last().lowercaseChar() !in "aeiou" },
        )

        /** Igual ou com uma letra de diferença, como "esse" e "este". */
        private fun near(a: String, b: String): Boolean {
            if (a == b) return true
            if (minOf(a.length, b.length) < 4 || abs(a.length - b.length) > 1) return false
            val start = a.commonPrefixWith(b).length
            val end = a.substring(start).commonSuffixWith(b.substring(start)).length
            return maxOf(a.length, b.length) - start - end <= 1
        }

        private fun resembles(asked: String, name: String): Boolean {
            val has = words(name)
            return words(asked).let { all -> all.count { word -> has.any { near(it, word) } } >= all.size * 0.6 }
        }

        private fun list(items: JSONArray?, read: (JSONObject) -> Song) =
            (0 until (items?.length() ?: 0)).mapNotNull { items?.optJSONObject(it) }.map(read)
                .filter { it.title.isNotBlank() && it.artist.isNotBlank() }

        /** Só o que tem a ver com o pedido. O mais famoso vem primeiro, com vantagem para quem bate exatamente. */
        fun pick(order: Command.Play, songs: List<Song>): List<Song> {
            val query = words(order.query)
            fun covers(wanted: Set<String>, has: Set<String>, part: Double) = wanted.count { word -> has.any { near(it, word) } } >= wanted.size * part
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
                val exact = if (query == title || query == title + artist) 8.0 else if (query == artist) 2.0 else 1.0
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

        /** [playing] é o título com o artista depois da vírgula. Ignora "(feat. Fulano)" e "Ao vivo". */
        fun sameTitle(playing: String, title: String): Boolean {
            val (now, asked) = listOf(playing, title).map { plain(core(it)) }
            return asked.isNotEmpty() && (now.startsWith(asked) || resembles(core(title), core(playing.substringBeforeLast(","))) || AppointmentParser.fold(playing).startsWith(AppointmentParser.fold(title)))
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

        /** As que têm endereço, na ordem pedida; a resposta pode vir fora de ordem. */
        fun match(songs: List<Song>, body: String): List<Found> {
            val answers = JSONArray(body).let { all -> (0 until all.length()).mapNotNull(all::optJSONObject) }
                .filter { (it.optJSONArray("spotify_track_ids")?.length() ?: 0) > 0 }
                .associateBy { it.optString("artist_name").lowercase() + "\n" + it.optString("track_name").lowercase() }
            return songs.mapNotNull { song ->
                spellings(listOf(song)).firstNotNullOfOrNull { name ->
                    answers[name.artist.lowercase() + "\n" + name.title.lowercase()]
                        ?.optJSONArray("spotify_track_ids")?.optString(0)?.takeIf(ID::matches)
                }?.let { Found(song, it) }
            }
        }

        private val ID = Regex("[A-Za-z0-9]{22}")

        private fun request(address: String, body: String?): String {
            val connection = URL(address).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 4_000
                connection.readTimeout = if (body == null) 6_000 else 12_000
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
