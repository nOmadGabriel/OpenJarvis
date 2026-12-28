package app.assistente

import android.content.Context
import java.io.File

/**
 * Músicas que já tocaram no Spotify deste celular, com o endereço delas. Os catálogos públicos não têm muita música
 * brasileira recente, então o assistente aprende com o que a pessoa ouve. Fica só no aparelho.
 */
class MusicMemory(private val file: File) {
    constructor(context: Context) : this(File(context.filesDir, "musicas.tsv"))

    data class Track(val id: String, val title: String, val artist: String, val plays: Int = 1)

    private class Data(val tracks: LinkedHashMap<String, Track>, val asked: LinkedHashMap<String, String>)

    fun size() = read().tracks.size

    fun tracks(): List<Track> = read().tracks.values.toList()

    /** O que a pessoa escolheu da última vez que fez este pedido. */
    fun chosen(query: String): Track? = read().run { tracks[asked[key(query)]] }

    /** Quem mais tocou, para o reconhecedor de voz acertar os nomes. */
    fun artists(limit: Int): List<String> = tracks().groupBy { it.artist }.entries
        .sortedByDescending { (_, tracks) -> tracks.sumOf { it.plays } }.map { it.key }.take(limit)

    /** Anota uma faixa que começou. Se um pedido esperava a escolha da pessoa, liga os dois. */
    fun heard(id: String, title: String, artist: String, now: Long = System.currentTimeMillis()): Unit = synchronized(LOCK) {
        if (!ID.matches(id) || title.isBlank() || artist.isBlank() || id == last) return
        last = id
        val data = read()
        val before = data.tracks.remove(id)
        data.tracks[id] = Track(id, clean(title), clean(artist), (before?.plays ?: 0) + 1)
        if (now < waitUntil) {
            waiting.forEach {
                data.asked.remove(it)
                data.asked[it] = id
            }
        }
        waiting = emptyList()
        write(data)
    }

    /** A próxima faixa que começar é a resposta para [queries]. */
    fun wait(queries: List<String>, now: Long = System.currentTimeMillis()) = synchronized(LOCK) {
        waiting = queries.map(::key).filter { it.isNotEmpty() }.distinct()
        waitUntil = now + WAIT_MS
    }

    fun stopWaiting() = synchronized(LOCK) { waiting = emptyList() }

    fun clear() {
        synchronized(LOCK) {
            waiting = emptyList()
            last = null
            file.delete()
        }
    }

    private fun read(): Data = synchronized(LOCK) {
        val data = Data(LinkedHashMap(), LinkedHashMap())
        if (file.exists()) file.forEachLine { line ->
            val p = line.split('\t')
            if (p.size == 5 && p[0] == "m") data.tracks[p[1]] = Track(p[1], p[2], p[3], p[4].toIntOrNull() ?: 1)
            if (p.size == 3 && p[0] == "p") data.asked[p[1]] = p[2]
        }
        data
    }

    private fun write(data: Data) {
        val tracks = data.tracks.values.toList().takeLast(TRACKS)
        val known = tracks.map { it.id }.toSet()
        val asked = data.asked.entries.filter { it.value in known }.takeLast(ASKED)
        val draft = File(file.path + ".novo")
        draft.writeText(
            tracks.joinToString("") { "m\t${it.id}\t${it.title}\t${it.artist}\t${it.plays}\n" } +
                asked.joinToString("") { "p\t${it.key}\t${it.value}\n" },
        )
        draft.renameTo(file)
    }

    private fun key(query: String) = AppointmentParser.fold(query).replace(Regex("[^a-z0-9]+"), " ").trim()

    private fun clean(text: String) = text.replace(Regex("\\s+"), " ").trim()

    companion object {
        private const val TRACKS = 3000
        private const val ASKED = 500
        private const val WAIT_MS = 90_000L
        private val ID = Regex("[A-Za-z0-9]{22}")
        private val ADDRESS = Regex("spotify:track:([A-Za-z0-9]{22})")
        private val LOCK = Any()
        private var last: String? = null
        private var waiting = emptyList<String>()
        private var waitUntil = 0L

        fun id(address: String?) = address?.let { ADDRESS.find(it)?.groupValues?.get(1) }
    }
}
