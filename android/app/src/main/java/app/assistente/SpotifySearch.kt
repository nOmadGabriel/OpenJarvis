package app.assistente

import android.app.KeyguardManager
import android.content.Context
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlin.concurrent.thread

/**
 * Toca uma música no Spotify e confere se ela começou. Pedido por busca ele só mostra na tela, sem tocar;
 * o endereço exato da música ele toca. Por isso descobre o endereço primeiro e só usa a busca se não achar.
 */
class SpotifySearch(
    private val context: Context,
    private val music: MusicController,
    private val finder: TrackFinder = TrackFinder(),
) {
    enum class Result { PLAYING, OPENED, UNSURE, LOCKED, NOT_ALLOWED, NOT_INSTALLED }

    private class Sound(val track: String?, val playing: Boolean)

    private val main = Handler(Looper.getMainLooper())
    private var search = 0
    private var began = 0L
    private val notes = mutableListOf<String>()

    /** O que aconteceu na última busca, para mostrar em Testes e medições. */
    val report get() = notes.joinToString("\n")

    fun cancel() {
        search++
    }

    fun play(order: Command.Play, done: (Result) -> Unit) {
        val current = ++search
        began = SystemClock.elapsedRealtime()
        notes.clear()
        val version = music.spotifyVersion()
        val locked = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        val access = music.hasAccess()
        val allowed = ClockControl.canOpenApps(context)
        note("Pedido: ${order.query} (música: ${order.song ?: "-"}, artista: ${order.artist ?: "-"})")
        note("Spotify ${version ?: "não encontrado"}, controle ${yes(access)}, assistente ${yes(allowed)}, tela ${if (locked) "bloqueada" else "livre"}")
        fun end(result: Result) {
            note("Resultado: $result, ${describe(sound())}")
            done(result)
        }
        if (version == null) return end(Result.NOT_INSTALLED)
        if (!allowed) return end(Result.NOT_ALLOWED)

        fun openSearch() {
            val opened = music.openSearch(order)
            note("Abrir a busca: ${yes(opened)}")
            end(if (!opened) Result.NOT_INSTALLED else if (locked) Result.LOCKED else Result.OPENED)
        }

        thread(name = "musica") {
            val steps = mutableListOf<String>()
            val found = finder.find(order) { steps += it }
            main.post {
                if (search != current) return@post
                steps.forEach(::note)
                if (found == null) return@post openSearch()
                val before = sound()
                val opened = music.openTrack(found.address)
                note("Abrir a música: ${yes(opened)}")
                if (!opened) return@post openSearch()
                // Sem o controle de música não dá para conferir, mas o endereço costuma tocar.
                if (!access) return@post end(Result.UNSURE)
                await(current, OPEN_MS, { started(before, found.song.title) }) { playing ->
                    if (playing) return@await end(Result.PLAYING)
                    val loaded = sound()?.track.let { it != null && it != before?.track }
                    // Com o Spotify fechado, o primeiro pedido pode se perder enquanto ele carrega.
                    val again = if (loaded) resume() else music.openTrack(found.address)
                    note("${if (loaded) "Tocar o que carregou" else "Abrir a música de novo"}: ${yes(again)}")
                    await(current, AGAIN_MS, { started(before, found.song.title) }) { finally ->
                        end(if (finally) Result.PLAYING else if (locked) Result.LOCKED else Result.OPENED)
                    }
                }
            }
        }
    }

    private fun resume() = music.spotify()?.let { runCatching { it.transportControls.play() }.isSuccess } ?: false

    private fun sound(): Sound? = music.spotify()?.let { session ->
        val data = session.metadata
        val track = data?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?.let { "$it, ${data.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()}" }
        Sound(track, session.playbackState?.state in PLAYING)
    }

    /** Começou se está tocando e a faixa mudou, se antes nada tocava ou se é a própria [title], já no ar. */
    private fun started(before: Sound?, title: String): Boolean {
        val now = sound() ?: return false
        if (!now.playing || now.track == null) return false
        return now.track != before?.track || !before.playing ||
            AppointmentParser.fold(now.track).startsWith(AppointmentParser.fold(title))
    }

    private fun await(current: Int, limit: Long, done: () -> Boolean, then: (Boolean) -> Unit) {
        val end = SystemClock.elapsedRealtime() + limit
        main.postDelayed(object : Runnable {
            override fun run() {
                if (search != current) return
                val ok = done()
                if (ok || SystemClock.elapsedRealtime() >= end) then(ok) else main.postDelayed(this, 200)
            }
        }, 200)
    }

    private fun describe(sound: Sound?) = when {
        sound == null -> "sem sessão do Spotify"
        sound.playing -> "tocando ${sound.track}"
        else -> "parado em ${sound.track}"
    }

    private fun yes(value: Boolean) = if (value) "sim" else "não"

    private fun note(text: String) {
        notes += "%.1f s  %s".format((SystemClock.elapsedRealtime() - began) / 1000f, text)
    }

    private companion object {
        const val OPEN_MS = 8_000L
        const val AGAIN_MS = 6_000L
        val PLAYING = setOf(PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING)
    }
}
