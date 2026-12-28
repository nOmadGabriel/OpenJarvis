package app.assistente

import android.app.KeyguardManager
import android.content.Context
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Pede uma música ao Spotify e confere se ela começou. O Spotify nem sempre obedece ao primeiro pedido,
 * então insiste: na ligação direta ou na sessão aberta, abrindo o app com a busca, na sessão que apareceu e abrindo a busca de novo.
 */
class SpotifySearch(private val context: Context, private val music: MusicController) {
    enum class Result { PLAYING, OPENED, UNSURE, LOCKED, NOT_ALLOWED, NOT_INSTALLED }

    private class Sound(val track: String?, val playing: Boolean)

    private val main = Handler(Looper.getMainLooper())
    private val link = SpotifyLink(context)
    private var search = 0
    private var began = 0L
    private val notes = mutableListOf<String>()

    /** O que aconteceu na última busca, para mostrar em Testes e medições. */
    val report get() = notes.joinToString("\n")

    fun cancel() {
        search++
        link.close()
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
            link.close()
            note("Resultado: $result, ${describe(sound())}")
            done(result)
        }
        if (version == null) return end(Result.NOT_INSTALLED)
        link.connect { answer ->
            if (search != current) return@connect
            note("Ligação direta: $answer")
            begin(order, current, locked, access, allowed, ::end)
        }
    }

    private fun begin(order: Command.Play, current: Int, locked: Boolean, access: Boolean, allowed: Boolean, end: (Result) -> Unit) {
        val before = sound()
        note("Antes: ${describe(before)}")

        fun open() {
            if (!allowed) return end(Result.NOT_ALLOWED)
            val opened = music.openSearch(order)
            note("Abrir com a busca: ${yes(opened)}")
            if (!opened) return end(Result.NOT_INSTALLED)
            // Sem o controle de música não dá para saber o que está tocando.
            if (!access && link.controller == null) return end(Result.UNSURE)
            await(current, OPEN_MS, { started(before) }) { playing ->
                if (playing) return@await end(Result.PLAYING)
                note("Depois de abrir: ${describe(sound())}")
                val loaded = sound()?.track.let { it != null && it != before?.track }
                // Já carregou o que foi pedido, só falta tocar; senão, repete a busca com o app aberto.
                val asked = if (loaded) ask { it.play() } else ask { it.playFromSearch(order.query, music.details(order)) }
                note(if (loaded) "Tocar o que carregou: ${yes(asked)}" else "Repetir na sessão: ${yes(asked)}")
                await(current, if (asked) SESSION_MS else 0, { started(before) }) { again ->
                    if (again) return@await end(Result.PLAYING)
                    // Quando estava fechado, o Spotify pode perder a busca enquanto carrega. Agora já está aberto.
                    note("Abrir a busca de novo, como música: ${yes(music.openSearch(order, asSong = true))}")
                    await(current, AGAIN_MS, { started(before) }) { finally ->
                        end(if (finally) Result.PLAYING else if (locked) Result.LOCKED else Result.OPENED)
                    }
                }
            }
        }

        if (before == null) return open()
        val asked = ask { it.playFromSearch(order.query, music.details(order)) }
        note("Pedir a música: ${yes(asked)}, busca ${yes(canSearch())}")
        await(current, if (canSearch()) SESSION_MS else SHORT_MS, { started(before) }) { playing ->
            if (playing) end(Result.PLAYING) else open()
        }
    }

    private fun ask(what: (android.media.session.MediaController.TransportControls) -> Unit) =
        session()?.let { session -> runCatching { what(session.transportControls) }.isSuccess } ?: false

    private fun canSearch() = (session()?.playbackState?.actions ?: 0) and PlaybackState.ACTION_PLAY_FROM_SEARCH != 0L

    private fun session() = link.controller ?: music.spotify()

    private fun sound(): Sound? = session()?.let { session ->
        val data = session.metadata
        val track = data?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?.let { "$it, ${data.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()}" }
        Sound(track, session.playbackState?.state in PLAYING)
    }

    /** Começou se está tocando e a faixa mudou, ou se antes nada tocava. */
    private fun started(before: Sound?): Boolean {
        val now = sound() ?: return false
        return now.playing && now.track != null && (now.track != before?.track || !before.playing)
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
        const val SESSION_MS = 4_000L
        const val SHORT_MS = 1_500L
        const val OPEN_MS = 6_000L
        const val AGAIN_MS = 6_000L
        val PLAYING = setOf(PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING)
    }
}
